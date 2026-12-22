package de.kumpelfunk.server

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Namen sind leicht zu raten, deshalb genügt ein einfacher Hash nicht. */
class NameHash(private val key: ByteArray) {
    fun of(username: String): String = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(username.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Liegt neben der Datenbank, nicht darin. So verraten auch deren Sicherungen keine Namen. */
        fun load(dir: Path): NameHash {
            val file = dir.resolve("names.key")
            if (!Files.exists(file)) Files.write(file, randomBytes(32), StandardOpenOption.CREATE_NEW)
            file.toFile().apply { setReadable(false, false); setReadable(true, true) }
            return NameHash(Files.readAllBytes(file).also { check(it.size == 32) { "names.key ist beschädigt" } })
        }
    }
}
