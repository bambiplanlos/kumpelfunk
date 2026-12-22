package de.kumpelfunk.core.backup

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Falscher Code oder beschädigte Datei. Beides lässt sich nicht unterscheiden. */
class BackupUnreadableException(cause: Throwable? = null) : Exception("backup unreadable", cause)

/** Gar keine Sicherung oder eine aus einer neueren Version. */
class NotABackupException : Exception("not a backup")

/** 30 Ziffern, rund 100 Bit. */
object BackupCode {
    const val LENGTH = 30
    private val random = SecureRandom()

    fun create(): String = String(CharArray(LENGTH) { '0' + random.nextInt(10) })

    /** null, wenn es keine 30 Ziffern sind. Leerzeichen und Striche stören nicht. */
    fun normalize(text: String): String? =
        text.filterNot { it.isWhitespace() || it == '-' }.takeIf { it.length == LENGTH && it.all { c -> c in '0'..'9' } }

    fun format(code: String): String = code.chunked(5).joinToString(" ")
}

private val MAGIC = "KUMPELFUNK-SICHERUNG-1\n".toByteArray()
private const val SALT = 16
private const val CHUNK = 64 * 1024
private const val TAG = 16
private const val ROUNDS = 200_000

private fun key(code: String, salt: ByteArray) = SecretKeySpec(
    SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256)).encoded, "AES",
)

/** Jeder Block hat seine Nummer und das Ende-Kennzeichen im Nonce. So fällt jedes Kürzen, Vertauschen und Anhängen auf. */
private fun cipher(mode: Int, key: SecretKeySpec, header: ByteArray, number: Long, last: Boolean): Cipher =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).putLong(number).putInt(if (last) 1 else 0).array()))
        updateAAD(header)
    }

/** Verschlüsselt fortlaufend. Erst [close] macht die Datei gültig. */
internal class BackupOutput(private val out: OutputStream, code: String) : OutputStream() {
    private val header = MAGIC + ByteArray(SALT).also(SecureRandom()::nextBytes)
    private val key = key(code, header.copyOfRange(MAGIC.size, header.size))
    private val buffer = ByteArray(CHUNK)
    private var filled = 0
    private var number = 0L
    private var closed = false

    init { out.write(header) }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(data: ByteArray, offset: Int, length: Int) {
        var from = offset
        var left = length
        while (left > 0) {
            if (filled == CHUNK) flushChunk(last = false)
            val count = minOf(left, CHUNK - filled)
            data.copyInto(buffer, filled, from, from + count)
            filled += count
            from += count
            left -= count
        }
    }

    private fun flushChunk(last: Boolean) {
        out.write(cipher(Cipher.ENCRYPT_MODE, key, header, number++, last).doFinal(buffer, 0, filled))
        filled = 0
    }

    override fun close() {
        if (closed) return
        closed = true
        flushChunk(last = true)
        out.close()
    }
}

/** Gibt nur geprüfte Daten heraus. */
internal class BackupInput(private val input: InputStream, code: String) : InputStream() {
    private val header = ByteArray(MAGIC.size + SALT)
    private val key: SecretKeySpec
    private var ahead: ByteArray
    private var plain = ByteArray(0)
    private var position = 0
    private var number = 0L
    private var ended = false

    init {
        val head = readFully(header.size)
        if (head.size != header.size || !head.copyOf(MAGIC.size).contentEquals(MAGIC)) throw NotABackupException()
        head.copyInto(header)
        key = key(code, header.copyOfRange(MAGIC.size, header.size))
        ahead = readFully(CHUNK + TAG)
        next()
    }

    private fun readFully(size: Int): ByteArray {
        val result = ByteArrayOutputStream(size)
        val part = ByteArray(minOf(size, 16 * 1024))
        while (result.size() < size) {
            val count = input.read(part, 0, minOf(part.size, size - result.size()))
            if (count < 0) break
            result.write(part, 0, count)
        }
        return result.toByteArray()
    }

    private fun next() {
        val current = ahead
        ahead = if (current.size == CHUNK + TAG) readFully(CHUNK + TAG) else ByteArray(0)
        val last = ahead.isEmpty()
        plain = try {
            cipher(Cipher.DECRYPT_MODE, key, header, number++, last).doFinal(current)
        } catch (e: GeneralSecurityException) {
            throw BackupUnreadableException(e)
        }
        position = 0
        ended = last
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (position == plain.size) if (ended) return -1 else next()
        val count = minOf(length, plain.size - position)
        plain.copyInto(target, offset, position, position + count)
        position += count
        return count
    }

    override fun close() = input.close()
}
