package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.SignedKeysUpload

class Ciphertext(val type: Int, val body: ByteArray)

/** Klartext und der Schlüssel, unter dem genau diese Nachricht kam. Ob er dem Kontakt gehört, sagt das nicht. */
class Decrypted(val plain: ByteArray, val identityKey: ByteArray)

/** Der Sicherheitsschlüssel des Kontakts ist neu und noch nicht bestätigt. */
class IdentityChangedException(val username: String) : Exception("identity changed")

/** Der Kontakt hat einen Monat lang nie geantwortet. Es braucht eine neue Sitzung. */
class SessionExpiredException : Exception("session expired")

class UndecryptableException(cause: Throwable? = null) : Exception("undecryptable", cause)

/** Das Schlüsselpaket vom Server ist ungültig oder falsch signiert. */
class InvalidBundleException(cause: Throwable) : Exception("invalid key bundle", cause)

interface CryptoEngine {
    fun createAccountKeys(now: Long = System.currentTimeMillis()): KeyUpload
    /**
     * Neue Schlüssel für ein Konto aus einer Sicherung. Nur die Identität bleibt, sonst nichts, was das alte Handy
     * noch benutzen könnte. Merkt sich, was der Server dafür bekommen muss.
     */
    fun restoreAccountKeys(username: String, identity: ByteArray, lastKeyId: Int, now: Long)

    /** Beweist dem Server mit dem Identitätsschlüssel, dass das Konto einem gehört. */
    fun signRestore(username: String, nonce: ByteArray): ByteArray
    fun createOneTimeKeys(count: Int): List<OneTimeKey>

    /**
     * Neue Schlüssel zum Hochladen, wenn die aktuellen 30 Tage alt sind oder das letzte Hochladen
     * nicht mit [signedKeysUploaded] bestätigt wurde. Räumt nebenbei abgelöste Schlüssel weg.
     */
    fun rotateSignedKeys(now: Long): SignedKeysUpload?
    fun signedKeysUploaded(now: Long)
    fun authPublicKey(): ByteArray
    fun signChallenge(username: String, nonce: ByteArray): ByteArray
    /** Ob es eine geltende Sitzung gibt, über die man senden kann. Abgelegte zählen nicht, die sind nur noch zum Lesen da. */
    fun hasSession(username: String): Boolean

    /** Kennung des Handys, zu dem die geltende Sitzung gehört, sonst null. Nach einem Umzug ist es ein anderes. */
    fun sessionDevice(username: String): Int?

    /**
     * Schlüssel des Gegenübers in der geltenden Sitzung, also der, an den man senden würde. Sagt nichts über empfangene
     * Nachrichten: Die können über eine abgelegte Sitzung kommen. Deren Schlüssel nennt [decrypt].
     */
    fun sessionKey(username: String): ByteArray?

    /** Wirft [IdentityChangedException] oder [InvalidBundleException]. */
    fun startSession(username: String, bundle: KeyBundle)

    /** Legt die geltende Sitzung ab. Was darüber noch unterwegs ist, bleibt lesbar. */
    fun endSession(username: String)

    /** Wirft [IdentityChangedException] oder [SessionExpiredException]. Setzt eine Sitzung voraus. */
    fun encrypt(username: String, plain: ByteArray): Ciphertext

    /** Wirft [UndecryptableException]. Muss innerhalb einer Speicher-Transaktion laufen. */
    fun decrypt(username: String, message: Ciphertext): Decrypted

    /** Ab jetzt gilt [identityKey]. Eine Sitzung zu einem anderen Schlüssel gilt danach nicht mehr. */
    fun acceptIdentity(username: String, identityKey: ByteArray)
}
