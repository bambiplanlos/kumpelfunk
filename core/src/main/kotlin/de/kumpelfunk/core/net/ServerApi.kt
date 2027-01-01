package de.kumpelfunk.core.net

import de.kumpelfunk.core.wire.ClientFrame
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.RegisterRequest
import de.kumpelfunk.core.wire.RegisterResponse
import de.kumpelfunk.core.wire.RelayResponse
import de.kumpelfunk.core.wire.ServerFrame
import de.kumpelfunk.core.wire.SignedKeysUpload

/** Der Server hat geantwortet, aber abgelehnt. */
/** Mehr Daten als erlaubt. Der Rest wird nicht geladen. */
class AnswerTooLargeException : java.io.IOException("answer too large")

/** So groß darf eine Datei auf dem Server höchstens sein. */
const val MAX_BLOB = 30L * 1024 * 1024

class ApiRejected(val status: Int, val code: String, val until: Long? = null) : Exception("server rejected request: $status")

/** Alle Aufrufe werfen [ApiRejected] oder bei Netzproblemen [java.io.IOException]. */
interface ServerApi {
    suspend fun register(request: RegisterRequest): RegisterResponse
    /** 401, wenn es das Konto nicht mehr gibt oder der Name inzwischen jemand anderem gehört. */
    suspend fun restoreAccount(username: String, authKey: ByteArray, keys: KeyUpload, sign: (ByteArray) -> ByteArray): RegisterResponse
    suspend fun login(username: String, sign: (ByteArray) -> ByteArray)
    suspend fun keyBundle(username: String): KeyBundle
    suspend fun uploadOneTimeKeys(keys: List<OneTimeKey>)
    suspend fun uploadSignedKeys(keys: SignedKeysUpload)

    /** Hält die Verbindung und kehrt zurück, wenn sie endet. */
    suspend fun connect(onOpen: suspend () -> Unit, onFrame: suspend (ServerFrame) -> Unit)
    suspend fun send(frame: ClientFrame)
    suspend fun uploadBlob(data: ByteArray): String

    /** Datei eines Moments. Der Server löscht sie nach 24 Stunden, vorher darf es nur das eigene Konto. */
    suspend fun uploadMoment(data: ByteArray): String

    /** Ebenso für einen Clip, aber 7 Tage. */
    suspend fun uploadClip(data: ByteArray): String
    /** [AnswerTooLargeException], wenn es mehr als [max] Bytes sind. */
    suspend fun downloadBlob(id: String, max: Long = MAX_BLOB): ByteArray
    suspend fun deleteBlob(id: String)

    /** Ein Blockierter erfährt davon nichts. */
    suspend fun setBlocked(username: String, blocked: Boolean)
    suspend fun deleteAccount()

    /** Macht [code] für eine Person gültig und liefert, bis wann. Wiederholen zählt nicht doppelt. */
    suspend fun createInvite(code: String): Long

    /** Zugang für einen Anruf. 404 oder 503, wenn der Server keine Anrufe vermittelt. */
    suspend fun callRelay(): RelayResponse

    /** Kennung zum Wecken dieses Handys, null zum Abmelden. */
    suspend fun setPushToken(token: String?)
}
