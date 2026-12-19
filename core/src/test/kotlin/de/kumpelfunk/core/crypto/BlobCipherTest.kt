package de.kumpelfunk.core.crypto

import org.junit.jupiter.api.Test
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class BlobCipherTest {
    private val plain = Random(1).nextBytes(100_000)

    @Test
    fun hinUndZurueck() {
        val (key, data) = BlobCipher.encrypt(plain)
        assertEquals(32, key.size)
        assertEquals(plain.size + 28, data.size)
        assertContentEquals(plain, BlobCipher.decrypt(key, data))
    }

    @Test
    fun jedeVerschluesselungIstAnders() {
        val (key1, data1) = BlobCipher.encrypt(plain)
        val (key2, data2) = BlobCipher.encrypt(plain)
        assertFalse(key1.contentEquals(key2))
        assertFalse(data1.contentEquals(data2))
    }

    @Test
    fun veraenderteDatenWerdenErkannt() {
        val (key, data) = BlobCipher.encrypt(plain)
        for (position in listOf(0, 12, 5_000, data.size - 1)) {
            val bad = data.clone().also { it[position] = (it[position].toInt() xor 1).toByte() }
            assertFailsWith<UndecryptableException> { BlobCipher.decrypt(key, bad) }
        }
        assertFailsWith<UndecryptableException> { BlobCipher.decrypt(ByteArray(32), data) }
        assertFailsWith<UndecryptableException> { BlobCipher.decrypt(ByteArray(3), data) }
        assertFailsWith<UndecryptableException> { BlobCipher.decrypt(key, ByteArray(5)) }
    }
}
