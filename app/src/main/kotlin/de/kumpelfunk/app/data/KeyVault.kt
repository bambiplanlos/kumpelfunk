package de.kumpelfunk.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Zufallsschlüssel, die nur verpackt auf dem Gerät liegen. Den Hauptschlüssel gibt der Android Keystore nie heraus. */
class KeyVault(private val dir: File) {
    @Synchronized
    fun key(name: String): ByteArray {
        val file = File(dir, name)
        if (file.exists()) return unwrap(file.readBytes())
        dir.mkdirs()
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        file.writeAtomically(wrap(key))
        return key
    }

    private fun wrap(key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, masterKey()) }
        return cipher.iv + cipher.doFinal(key)
    }

    private fun unwrap(data: ByteArray): ByteArray {
        val parameters = GCMParameterSpec(128, data, 0, NONCE)
        return Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, masterKey(), parameters) }
            .doFinal(data, NONCE, data.size - NONCE)
    }

    private fun masterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(ALIAS, purposes)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "kumpelfunk-master"
        const val CIPHER = "AES/GCM/NoPadding"
        const val NONCE = 12
    }
}

/** Nie halb geschriebene Dateien hinterlassen. */
internal fun File.writeAtomically(data: ByteArray) {
    val part = File(parentFile, "$name.part")
    part.outputStream().use { it.write(data); it.fd.sync() }
    // Ein Dateifehler wie jeder andere, den fangen die Aufrufer schon ab.
    if (!part.renameTo(this)) throw IOException("rename failed")
}
