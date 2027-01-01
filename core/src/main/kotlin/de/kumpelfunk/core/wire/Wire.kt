package de.kumpelfunk.core.wire

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import java.util.Base64

val WireJson = Json {
    serializersModule = SerializersModule {
        polymorphic(ServerFrame::class) { defaultDeserializer { ServerFrame.Unknown.serializer() } }
    }
    classDiscriminator = "t"
    ignoreUnknownKeys = true
}

object Base64Serializer : KSerializer<ByteArray> {
    override val descriptor = PrimitiveSerialDescriptor("Base64", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ByteArray) =
        encoder.encodeString(Base64.getEncoder().encodeToString(value))
    override fun deserialize(decoder: Decoder): ByteArray = Base64.getDecoder().decode(decoder.decodeString())
}

typealias Bytes = @Serializable(Base64Serializer::class) ByteArray

object ErrorCodes {
    const val BAD_INVITE = "BAD_INVITE"
    const val NAME_TAKEN = "NAME_TAKEN"
    const val BAD_REQUEST = "BAD_REQUEST"
    const val UNKNOWN_USER = "UNKNOWN_USER"
    const val ACCOUNT_CHANGED = "ACCOUNT_CHANGED"
    const val TOO_LARGE = "TOO_LARGE"
    /** Der Platz für alle Clips zusammen ist belegt. */
    const val CLIPS_FULL = "CLIPS_FULL"
    const val INVITE_LIMIT = "INVITE_LIMIT"
    const val INVITES_OFF = "INVITES_OFF"

    /** Gerade zu viel los, später erneut versuchen. */
    const val BUSY = "BUSY"
}

@Serializable
class SignedKey(val id: Int, val publicKey: Bytes, val signature: Bytes)

@Serializable
class OneTimeKey(val id: Int, val publicKey: Bytes)

@Serializable
class KeyUpload(
    val identityKey: Bytes,
    val registrationId: Int,
    val signedPreKey: SignedKey,
    val kyberPreKey: SignedKey,
    val oneTimeKeys: List<OneTimeKey>,
)

@Serializable
class SignedKeysUpload(val signedPreKey: SignedKey, val kyberPreKey: SignedKey)

@Serializable
class RegisterRequest(val inviteCode: String, val username: String, val authKey: Bytes, val keys: KeyUpload)

@Serializable
data class RegisterResponse(val accountId: String)

/** Holt ein Konto auf ein neues Handy. [signature] stammt vom Identitätsschlüssel, [authKey] ist der neue Anmeldeschlüssel. */
@Serializable
class RestoreRequest(val username: String, val nonce: Bytes, val signature: Bytes, val authKey: Bytes, val keys: KeyUpload)

@Serializable
data class ChallengeRequest(val username: String)

@Serializable
class ChallengeResponse(val nonce: Bytes)

@Serializable
class SessionRequest(val username: String, val nonce: Bytes, val signature: Bytes)

@Serializable
class SessionResponse(val token: String)

@Serializable
class KeyBundle(
    val accountId: String,
    val identityKey: Bytes,
    val registrationId: Int,
    val signedPreKey: SignedKey,
    val kyberPreKey: SignedKey,
    val oneTimeKey: OneTimeKey? = null,
)

@Serializable
class PushTokenRequest(val token: String)

@Serializable
data class InviteRequest(val code: String)

@Serializable
data class InviteResponse(val expiresAt: Long)

/** Befristeter Zugang zum Vermittler, über den der Ton eines Anrufs läuft. */
@Serializable
data class RelayResponse(val urls: List<String>, val username: String, val password: String, val expiresAt: Long)

/** [until] nur bei [ErrorCodes.INVITE_LIMIT]: Zeitpunkt, ab dem es wieder geht. */
@Serializable
data class ErrorResponse(val code: String, val until: Long? = null)

@Serializable
sealed interface ClientFrame {
    @Serializable
    @SerialName("send")
    class Send(
        val id: String,
        val to: String,
        val toAccountId: String,
        val type: Int,
        val body: Bytes,
        /** Dafür wird kein Handy geweckt, er kommt beim nächsten Verbinden an. */
        val quiet: Boolean = false,
        /** Gehört zu einem Moment. Der Server vergisst ihn nach 24 Stunden statt nach 30 Tagen. */
        val moment: Boolean = false,
        /** Dazu mit [moment]: gehört zu einem Clip, den vergisst der Server nach 7 Tagen. */
        val clip: Boolean = false,
    ) : ClientFrame

    /**
     * Kurzlebiger verschlüsselter Zettel. Der Server hält davon nur den neuesten und nur im Arbeitsspeicher und
     * antwortet nie, sonst verriete er, ob es ein Konto gibt oder ob es blockiert hat.
     */
    @Serializable
    @SerialName("slip")
    class Slip(val to: String, val toAccountId: String, val body: Bytes) : ClientFrame

    /** Erst danach stellt der Server dieser Verbindung Zettel zu. */
    @Serializable
    @SerialName("wantSlips")
    data object WantSlips : ClientFrame

    /** Nimmt den eigenen wartenden Zettel an dieses Konto zurück. */
    @Serializable
    @SerialName("dropSlip")
    data class DropSlip(val toAccountId: String) : ClientFrame

    @Serializable
    @SerialName("ack")
    data class Ack(val from: String, val id: String) : ClientFrame

    @Serializable
    @SerialName("receiptAck")
    data class ReceiptAck(val id: String) : ClientFrame

    fun encode(): String = WireJson.encodeToString(serializer(), this)

    companion object {
        fun decode(json: String): ClientFrame = WireJson.decodeFromString(serializer(), json)
    }
}

@Serializable
enum class ReceiptKind { DELIVERED, EXPIRED }

@Serializable
sealed interface ServerFrame {
    @Serializable
    @SerialName("accepted")
    data class Accepted(val id: String) : ServerFrame

    @Serializable
    @SerialName("rejected")
    data class Rejected(val id: String, val code: String) : ServerFrame

    @Serializable
    @SerialName("deliver")
    class Deliver(
        val id: String,
        val from: String,
        val fromAccountId: String,
        val type: Int,
        val body: Bytes,
        /** Millisekunden, die es beim Server lag. Damit braucht niemand eine richtig gestellte Uhr. */
        val age: Long = 0,
    ) : ServerFrame

    @Serializable
    @SerialName("receipt")
    data class Receipt(val id: String, val kind: ReceiptKind) : ServerFrame

    @Serializable
    @SerialName("keysLow")
    data class KeysLow(val remaining: Int) : ServerFrame

    @Serializable
    @SerialName("slip")
    class Slip(
        val from: String,
        val fromAccountId: String,
        val body: Bytes,
        /** Wie bei [Deliver.age]. */
        val age: Long = 0,
    ) : ServerFrame

    /**
     * Es wartet nichts mehr. [pushRegistered]: Der Server kann dieses Handy wecken. [slips]: Er kennt Zettel,
     * ein älterer trennt bei einem unbekannten Frame die Verbindung. [moments]: Er löscht Momente nach 24 Stunden.
     */
    @Serializable
    @SerialName("drained")
    data class Drained(val pushRegistered: Boolean, val slips: Boolean = false, val moments: Boolean = false, val clips: Boolean = false) : ServerFrame

    /** Aus einer neueren Server-Version, wird übergangen. */
    @Serializable
    @SerialName("unknown")
    data object Unknown : ServerFrame

    fun encode(): String = WireJson.encodeToString(serializer(), this)

    companion object {
        fun decode(json: String): ServerFrame = WireJson.decodeFromString(serializer(), json)
    }
}
