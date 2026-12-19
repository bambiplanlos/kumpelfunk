package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.SignedKeysUpload

class Ciphertext(val type: Int, val body: ByteArray)

/** Der Sicherheitsschlüssel des Kontakts ist neu und noch nicht bestätigt. */
class IdentityChangedException(val username: String) : Exception("identity changed")

/** Der Kontakt hat einen Monat lang nie geantwortet. Es braucht eine neue Sitzung. */
class SessionExpiredException : Exception("session expired")

class UndecryptableException(cause: Throwable? = null) : Exception("undecryptable", cause)

/** Das Schlüsselpaket vom Server ist ungültig oder falsch signiert. */
class InvalidBundleException(cause: Throwable) : Exception("invalid key bundle", cause)

interface CryptoEngine {
    fun createAccountKeys(now: Long = System.currentTimeMillis()): KeyUpload
    fun createOneTimeKeys(count: Int): List<OneTimeKey>

    /**
     * Neue Schlüssel zum Hochladen, wenn die aktuellen 30 Tage alt sind oder das letzte Hochladen
     * nicht mit [signedKeysUploaded] bestätigt wurde. Räumt nebenbei abgelöste Schlüssel weg.
     */
    fun rotateSignedKeys(now: Long): SignedKeysUpload?
    fun signedKeysUploaded(now: Long)
    fun authPublicKey(): ByteArray
    fun signChallenge(username: String, nonce: ByteArray): ByteArray
    fun hasSession(username: String): Boolean

    /** Wirft [IdentityChangedException] oder [InvalidBundleException]. */
    fun startSession(username: String, bundle: KeyBundle)

    fun endSession(username: String)

    /** Wirft [IdentityChangedException] oder [SessionExpiredException]. Setzt eine Sitzung voraus. */
    fun encrypt(username: String, plain: ByteArray): Ciphertext

    /** Wirft [UndecryptableException]. Muss innerhalb einer Speicher-Transaktion laufen. */
    fun decrypt(username: String, message: Ciphertext): ByteArray
    fun acceptIdentity(username: String, identityKey: ByteArray)
}
