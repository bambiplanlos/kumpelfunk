package de.kumpelfunk.core.crypto

import de.kumpelfunk.core.store.Contact
import de.kumpelfunk.core.store.KumpelfunkStore
import de.kumpelfunk.core.store.signalAddress
import de.kumpelfunk.core.wire.KeyBundle
import de.kumpelfunk.core.wire.KeyUpload
import de.kumpelfunk.core.wire.OneTimeKey
import de.kumpelfunk.core.wire.SignedKey
import de.kumpelfunk.core.wire.SignedKeysUpload
import de.kumpelfunk.core.wire.WireJson
import org.signal.libsignal.protocol.DuplicateMessageException
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.InvalidMessageException
import org.signal.libsignal.protocol.InvalidVersionException
import org.signal.libsignal.protocol.LegacyMessageException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.UntrustedIdentityException
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.util.KeyHelper
import java.time.Clock
import kotlinx.serialization.Serializable
import de.kumpelfunk.core.wire.Bytes

/** Umzug auf dieses Handy, den der Server noch nicht bestätigt hat. Enthält nur öffentliche Schlüssel. */
@Serializable
internal class PendingRestore(val username: String, val authKey: Bytes, val keys: KeyUpload)

class SignalCryptoEngine(
    private val store: KumpelfunkStore,
    private val clock: Clock = Clock.systemUTC(),
) : CryptoEngine {

    override fun createAccountKeys(now: Long): KeyUpload = store.transaction {
        val identity = IdentityKeyPair.generate()
        val registrationId = KeyHelper.generateRegistrationId(false)
        store.resetLocalKeys(identity, registrationId, ECKeyPair.generate())
        val signed = createSignedKeys(now)
        store.markSignedKeysUploaded(signed.signedPreKey.id, now)
        KeyUpload(
            identity.publicKey.serialize(), registrationId, signed.signedPreKey, signed.kyberPreKey,
            createOneTimeKeys(100),
        )
    }

    override fun restoreAccountKeys(username: String, identity: ByteArray, lastKeyId: Int, now: Long) =
        store.transaction {
            val pair = try {
                IdentityKeyPair(identity)
            } catch (e: InvalidKeyException) {
                throw UndecryptableException(e)
            }
            val registrationId = KeyHelper.generateRegistrationId(false)
            store.resetLocalKeys(pair, registrationId, ECKeyPair.generate())
            // Das alte Handy hat nach der Sicherung weitere Nummern vergeben. Mehr als 24 Bit sind nicht erlaubt.
            store.skipKeyIds((lastKeyId + SKIP_KEY_IDS).takeIf { it < MAX_KEY_ID } ?: 0)
            val signed = createSignedKeys(now)
            store.markSignedKeysUploaded(signed.signedPreKey.id, now)
            val keys = KeyUpload(
                pair.publicKey.serialize(), registrationId, signed.signedPreKey, signed.kyberPreKey, createOneTimeKeys(100),
            )
            store.savePendingRestore(
                WireJson.encodeToString(PendingRestore.serializer(), PendingRestore(username, authPublicKey(), keys)).toByteArray(),
            )
        }

    override fun signRestore(username: String, nonce: ByteArray): ByteArray =
        AuthSignature.signRestore(store.identityKeyPair.privateKey, username, nonce)

    private fun createSignedKeys(now: Long): SignedKeysUpload {
        val identity = store.identityKeyPair
        val signed = ECKeyPair.generate()
        val signedSignature = identity.privateKey.calculateSignature(signed.publicKey.serialize())
        val kyber = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kyberSignature = identity.privateKey.calculateSignature(kyber.publicKey.serialize())
        // Beide Schlüssel eines Satzes tragen dieselbe Nummer, so lassen sie sich gemeinsam aufräumen.
        val id = store.nextKeyId()
        store.storeSignedPreKey(id, SignedPreKeyRecord(id, now, signed, signedSignature))
        store.storeKyberPreKey(id, KyberPreKeyRecord(id, now, kyber, kyberSignature))
        return SignedKeysUpload(
            SignedKey(id, signed.publicKey.serialize(), signedSignature),
            SignedKey(id, kyber.publicKey.serialize(), kyberSignature),
        )
    }

    override fun rotateSignedKeys(now: Long): SignedKeysUpload? = store.transaction {
        val sets = store.loadSignedPreKeys().sortedBy { it.id }
        for ((old, next) in sets.zipWithNext()) {
            val replacedAt = store.signedKeysUploadedAt(next.id) ?: continue
            if (now - replacedAt >= KEEP_OLD_MILLIS) store.removeSignedKeys(old.id)
        }
        val current = sets.last()
        when {
            store.signedKeysUploadedAt(current.id) == null -> {
                val kyber = store.loadKyberPreKey(current.id)
                SignedKeysUpload(
                    SignedKey(current.id, current.keyPair.publicKey.serialize(), current.signature),
                    SignedKey(current.id, kyber.keyPair.publicKey.serialize(), kyber.signature),
                )
            }
            now - current.timestamp >= ROTATE_MILLIS -> createSignedKeys(now)
            else -> null
        }
    }

    override fun signedKeysUploaded(now: Long) = store.transaction {
        val current = store.loadSignedPreKeys().maxOf { it.id }
        if (store.signedKeysUploadedAt(current) == null) store.markSignedKeysUploaded(current, now)
    }

    override fun createOneTimeKeys(count: Int): List<OneTimeKey> = store.transaction {
        List(count) {
            val id = store.nextKeyId()
            val pair = ECKeyPair.generate()
            store.storePreKey(id, PreKeyRecord(id, pair))
            OneTimeKey(id, pair.publicKey.serialize())
        }
    }

    override fun authPublicKey(): ByteArray = store.authKeyPair().publicKey.serialize()

    override fun signChallenge(username: String, nonce: ByteArray): ByteArray =
        AuthSignature.sign(store.authKeyPair().privateKey.serialize(), username, nonce)

    override fun hasSession(username: String): Boolean = sessionKey(username) != null

    override fun sessionDevice(username: String): Int? =
        if (hasSession(username)) store.loadSession(signalAddress(username)).takeIf { it.hasSenderChain() }?.remoteRegistrationId else null

    /**
     * null auch dann, wenn nur noch abgelegte Sitzungen da sind: Kreuzen sich die ersten Nachrichten, legt libsignal
     * die eigene manchmal ab, ohne Ersatz. Zum Senden braucht es dann eine neue, lesen lassen sich die alten weiter.
     */
    override fun sessionKey(username: String): ByteArray? = try {
        store.loadSession(signalAddress(username)).remoteIdentityKey?.serialize()
    } catch (_: NoSessionException) {
        null
    }

    /**
     * Haben beide gleichzeitig eine Sitzung begonnen, entscheidet libsignal, welche gilt, und das kann die zum alten
     * Handy sein. Die liest dort niemand mehr. Archiviert bleibt sie für Nachrichten, die noch unterwegs sind.
     */
    private fun leaveOldDevice(username: String, message: PreKeySignalMessage) {
        val device = sessionDevice(username) ?: return
        if (device == message.registrationId) return
        endSession(username)
    }

    override fun startSession(username: String, bundle: KeyBundle) {
        try {
            val oneTime = bundle.oneTimeKey
            val preKeyBundle = PreKeyBundle(
                bundle.registrationId,
                DEVICE,
                oneTime?.id ?: PreKeyBundle.NULL_PRE_KEY_ID,
                oneTime?.let { ECPublicKey(it.publicKey) },
                bundle.signedPreKey.id,
                ECPublicKey(bundle.signedPreKey.publicKey),
                bundle.signedPreKey.signature,
                IdentityKey(bundle.identityKey),
                bundle.kyberPreKey.id,
                KEMPublicKey(bundle.kyberPreKey.publicKey),
                bundle.kyberPreKey.signature,
            )
            SessionBuilder(store, signalAddress(username), localAddress()).process(preKeyBundle, clock.instant())
        } catch (_: UntrustedIdentityException) {
            store.saveIdentity(signalAddress(username), IdentityKey(bundle.identityKey))
            throw IdentityChangedException(username)
        } catch (e: InvalidKeyException) {
            throw InvalidBundleException(e)
        }
    }

    override fun endSession(username: String) {
        val address = signalAddress(username)
        if (hasSession(username)) store.storeSession(address, store.loadSession(address).apply { archiveCurrentState() })
    }

    override fun encrypt(username: String, plain: ByteArray): Ciphertext = try {
        val message = cipher(username).encrypt(plain, clock.instant())
        Ciphertext(message.type, message.serialize())
    } catch (_: UntrustedIdentityException) {
        throw IdentityChangedException(username)
    } catch (_: NoSessionException) {
        throw SessionExpiredException()
    }

    override fun decrypt(username: String, message: Ciphertext): Decrypted = try {
        val witness = KeyWitness(store)
        val cipher = SessionCipher(witness, localAddress(), signalAddress(username))
        val plain = when (message.type) {
            CiphertextMessage.PREKEY_TYPE -> PreKeySignalMessage(message.body).let {
                leaveOldDevice(username, it)
                cipher.decrypt(it)
            }
            CiphertextMessage.WHISPER_TYPE -> cipher.decrypt(SignalMessage(message.body))
            else -> throw UndecryptableException()
        }
        Decrypted(plain, witness.keys.singleOrNull() ?: throw UndecryptableException())
    } catch (e: Exception) {
        when (e) {
            is InvalidMessageException, is InvalidKeyException, is InvalidKeyIdException,
            is InvalidVersionException, is DuplicateMessageException, is NoSessionException,
            is UntrustedIdentityException, is LegacyMessageException,
            -> throw UndecryptableException(e)
            else -> throw e
        }
    }

    override fun acceptIdentity(username: String, identityKey: ByteArray) = store.transaction {
        val contact = store.contact(username) ?: Contact(username)
        store.saveContact(contact.copy(identityKey = identityKey, pendingIdentityKey = null, verified = false))
        // Hat das neue Handy schon eine Sitzung begonnen, muss sie bleiben, auch abgelegt, sonst wären
        // seine bereits verschickten Nachrichten nicht mehr lesbar.
        if (!sessionKey(username).contentEquals(identityKey)) endSession(username)
    }

    /**
     * Merkt sich, welchen Schlüssel libsignal beim Entschlüsseln nennt: Je gelesener Nachricht kommt genau einer der
     * beiden Aufrufe, [recordReceivedIdentity] bei abgelegten Sitzungen, sonst [saveIdentity].
     */
    private class KeyWitness(private val store: SignalProtocolStore) : SignalProtocolStore by store {
        val keys = mutableListOf<ByteArray>()

        override fun saveIdentity(address: SignalProtocolAddress, key: IdentityKey): IdentityKeyStore.IdentityChange {
            keys += key.serialize()
            return store.saveIdentity(address, key)
        }

        override fun recordReceivedIdentity(address: SignalProtocolAddress, key: IdentityKey) {
            keys += key.serialize()
            store.recordReceivedIdentity(address, key)
        }
    }

    // Achtung: SessionCipher erwartet (local, remote), SessionBuilder (remote, local).
    private fun cipher(username: String) = SessionCipher(store, localAddress(), signalAddress(username))

    private fun localAddress() = signalAddress(checkNotNull(store.username()) { "not registered" })

    private companion object {
        const val DEVICE = 1
        const val SKIP_KEY_IDS = 100_000
        const val MAX_KEY_ID = 0xFFFFFF - 1_000_000
        const val DAY_MILLIS = 86_400_000L
        const val ROTATE_MILLIS = 30 * DAY_MILLIS

        /** Umschläge liegen höchstens 30 Tage auf dem Server, dazu ein Tag Reserve. */
        const val KEEP_OLD_MILLIS = 31 * DAY_MILLIS
    }
}
