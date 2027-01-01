package de.kumpelfunk.server

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Clock
import java.time.Duration
import kotlin.io.path.deleteIfExists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.outputStream

@Serializable
data class BlobResponse(val blobId: String)

/** Was für eine Datei. Ein Clip gilt in der Datenbank zusätzlich als Moment, damit ein zurückgespielter alter Server ihn nicht 30 Tage behält. */
enum class BlobKind(val moment: Boolean, val clip: Boolean, val max: Int = Blobs.MAX_SIZE) { NORMAL(false, false), MOMENT(true, false), CLIP(true, true, Blobs.MAX_CLIP) }

/** Verschlüsselte Bilder, Sprachnachrichten und Videos als Dateien. Den Schlüssel kennt der Server nie, das Konto merkt er sich nur für die Grenze. */
class Blobs(
    private val dir: Path,
    private val db: Database,
    private val clock: Clock,
    private val limits: Limits = Limits(),
) {
    /** Laufende Uploads mit dem Platz, den sie höchstens brauchen. */
    private class Running(val accountId: String, val size: Long)

    private val running = ArrayList<Running>()

    init { Files.createDirectories(dir) }

    /** Belegt den Platz schon vor dem Schreiben. Sonst könnten viele Uploads zugleich die Festplatte füllen. */
    private fun begin(accountId: String, size: Long): Running? = synchronized(running) {
        if (running.count { it.accountId == accountId } >= limits.uploadsAtOnce) return null
        val free = Files.getFileStore(dir).usableSpace - running.sumOf { it.size }
        if (free - size < limits.freeDiskBytes) return null
        Running(accountId, size).also(running::add)
    }

    sealed interface Saved {
        class Ok(val id: String) : Saved
        data object TooLarge : Saved
        /** Alle Clips zusammen belegen ihren Platz. */
        data object ClipsFull : Saved
        /** Zu viele auf einmal, kein Platz oder die Leitung stockt. Später geht es wieder. */
        data object Busy : Saved
    }

    suspend fun save(accountId: String, input: ByteReadChannel, size: Long? = null, kind: BlobKind = BlobKind.NORMAL): Saved {
        // Vor dem Empfang, sonst lüde das Handy 8 MB umsonst hoch.
        if (kind.clip && db.tx { clipsFull(size ?: 0) }) return Saved.ClipsFull
        val upload = begin(accountId, size ?: kind.max.toLong()) ?: return Saved.Busy
        try {
            return withTimeoutOrNull(limits.uploadTime) { write(accountId, input, kind) } ?: Saved.Busy
        } finally {
            synchronized(running) { running.remove(upload) }
        }
    }

    /** Zu groß heißt: die Daten selbst oder alle wartenden Bilder des Kontos zusammen. */
    private suspend fun write(accountId: String, input: ByteReadChannel, kind: BlobKind): Saved = withContext(Dispatchers.IO) {
        val id = randomId(32)
        val part = dir.resolve("$id.part")
        try {
            var total = 0L
            val buffer = ByteArray(64 * 1024)
            part.outputStream().use { output ->
                while (true) {
                    val count = withTimeoutOrNull(limits.uploadStall) { input.readAvailable(buffer) } ?: return@withContext Saved.Busy
                    if (count < 0) break
                    total += count
                    if (total > kind.max) return@withContext Saved.TooLarge
                    output.write(buffer, 0, count)
                }
            }
            reserve(id, accountId, Files.size(part), kind)?.let { return@withContext it }
            Files.setLastModifiedTime(part, FileTime.from(clock.instant()))
            Files.move(part, dir.resolve(id))
            Saved.Ok(id)
        } finally {
            part.deleteIfExists()
        }
    }

    private fun Database.Tx.clipsFull(size: Long) =
        query("SELECT coalesce(sum(size), 0) FROM blobs WHERE clip = 1") { it.getLong(1) }.single() + size > limits.clipBytesTotal

    /** null, wenn es passt. */
    private fun reserve(id: String, accountId: String, size: Long, kind: BlobKind): Saved? = db.tx {
        val used = query(
            "SELECT coalesce(sum(size), 0) FROM blobs WHERE account_id = ? AND moment = ? AND clip = ?", accountId, kind.moment, kind.clip,
        ) { it.getLong(1) }.single()
        val limit = when (kind) {
            BlobKind.NORMAL -> limits.blobBytesPerAccount
            BlobKind.MOMENT -> limits.momentBytesPerAccount
            BlobKind.CLIP -> limits.clipBytesPerAccount
        }
        if (used + size > limit) return@tx Saved.TooLarge
        if (kind.clip && clipsFull(size)) return@tx Saved.ClipsFull
        update("INSERT INTO blobs (id, account_id, size, moment, clip) VALUES (?, ?, ?, ?, ?)", id, accountId, size, kind.moment, kind.clip)
        null
    }

    private fun forget(id: String) { db.tx { update("DELETE FROM blobs WHERE id = ?", id) } }

    fun file(id: String): Path? = id.takeIf(VALID_ID::matches)?.let(dir::resolve)?.takeIf { it.isRegularFile() }

    /** Wie [file], aber ohne Momente und Clips, deren Zeit um ist. */
    fun served(id: String): Path? = file(id)?.takeIf { path -> moment(id)?.let { isOver(path, it.second) } != true }

    /** Wem diese Datei eines Moments oder Clips gehört und wie lange es sie gibt, null bei allen anderen Dateien. */
    private fun moment(id: String): Pair<String, Duration>? =
        db.tx { query("SELECT account_id, clip FROM blobs WHERE id = ? AND moment = 1", id) { it.getString(1) to retention(it.getInt(2)) } }.singleOrNull()

    private fun retention(clip: Int) = if (clip == 1) CLIP_RETENTION else MOMENT_RETENTION

    /**
     * Im Einzelchat löscht der Empfänger die Datei nach dem Laden. Einen Moment oder Clip laden viele, den löscht nur, wer ihn
     * hochgeladen hat. false, wenn [accountId] das nicht darf.
     */
    fun deleteFor(accountId: String, id: String): Boolean {
        val owner = moment(id)?.first
        if (owner != null && owner != accountId) return false
        delete(id)
        return true
    }

    fun delete(id: String) {
        file(id)?.deleteIfExists()
        forget(id)
    }

    /** Nach einem Umzug: Das neue Handy kennt die alten Clips nicht und könnte sie nie mehr löschen. */
    fun deleteClips(accountId: String) =
        db.tx { query("SELECT id FROM blobs WHERE account_id = ? AND clip = 1", accountId) { it.getString(1) } }.forEach(::delete)

    fun cleanup() {
        for (file in dir.listDirectoryEntries()) {
            if (!isOver(file, RETENTION)) continue
            file.deleteIfExists()
            forget(file.fileName.toString())
        }
    }

    fun cleanupMoments() {
        for ((id, retention) in db.tx { query("SELECT id, clip FROM blobs WHERE moment = 1") { it.getString(1) to retention(it.getInt(2)) } }) {
            if (file(id)?.let { isOver(it, retention) } ?: lost(id)) delete(id)
        }
    }

    /** Ein gescheiterter Upload zählte sonst für immer gegen die Grenze. In dieser Reihenfolge, denn ein laufender wird gerade umbenannt. */
    private fun lost(id: String) = !dir.resolve("$id.part").isRegularFile() && file(id) == null

    private fun isOver(file: Path, after: Duration) = file.getLastModifiedTime() <= FileTime.from(clock.instant().minus(after))

    companion object {
        /** 29 MB Video plus Reserve für die Verschlüsselung. */
        const val MAX_SIZE = 30 * 1024 * 1024
        /** 8 MB Clip plus Reserve für die Verschlüsselung. */
        const val MAX_CLIP = 8 * 1024 * 1024 + 1024
        private val VALID_ID = Regex("[A-Za-z0-9_-]{43}")
    }
}
