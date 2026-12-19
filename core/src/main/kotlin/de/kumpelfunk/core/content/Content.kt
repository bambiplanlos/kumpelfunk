package de.kumpelfunk.core.content

import de.kumpelfunk.core.wire.Bytes
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic

/** Der Teil einer Nachricht, den nur Absender und Empfänger lesen können. */
@Serializable
sealed interface Content {
    @Serializable
    @SerialName("text")
    data class Text(val text: String) : Content

    @Serializable
    @SerialName("image")
    class Image(
        val blobId: String,
        val key: Bytes,
        val sha256: Bytes,
        val size: Int,
        val width: Int,
        val height: Int,
    ) : Content

    /** Inhaltstyp aus einer neueren App-Version. */
    @Serializable
    @SerialName("unknown")
    data object Unknown : Content

    fun encode(): ByteArray = json.encodeToString(serializer(), this).toByteArray()

    companion object {
        private val json = Json {
            classDiscriminator = "t"
            ignoreUnknownKeys = true
            serializersModule = SerializersModule {
                polymorphic(Content::class) { defaultDeserializer { Unknown.serializer() } }
            }
        }

        fun decode(bytes: ByteArray): Content = json.decodeFromString(serializer(), bytes.decodeToString())
    }
}
