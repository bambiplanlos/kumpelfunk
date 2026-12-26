package de.kumpelfunk.app.data

import de.kumpelfunk.core.crypto.BlobCipher
import de.kumpelfunk.core.crypto.UndecryptableException
import de.kumpelfunk.core.store.ImageFiles
import java.io.File

class EncryptedImageFiles(private val dir: File, private val key: ByteArray) : ImageFiles {
    override fun write(name: String, jpeg: ByteArray) {
        dir.mkdirs()
        File(dir, name).writeAtomically(BlobCipher.encrypt(key, jpeg))
    }

    override fun exists(name: String) = File(dir, name).exists()
    override fun delete(name: String) { File(dir, name).delete() }
    override fun clear() { dir.deleteRecursively() }
    override fun names(): Set<String> = dir.list()?.toSet().orEmpty()

    override fun read(name: String): ByteArray? {
        val file = File(dir, name)
        if (!file.exists()) return null
        return try {
            BlobCipher.decrypt(key, file.readBytes())
        } catch (_: UndecryptableException) {
            null
        }
    }
}
