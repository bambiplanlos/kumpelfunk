package de.kumpelfunk.core.content

import de.kumpelfunk.core.call.CallSignal
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.wire.Bytes
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic

/** Ein CLIP bleibt 7 Tage, die anderen 24 Stunden. Versionen bis 1.22 kennen ihn nicht und verwerfen ihn still. */
enum class MomentKind { PHOTO, VIDEO, CLIP }

/** SEEN meldet der Empfänger, alles andere der Besitzer. WITHDRAW nimmt alle seine Clips auf einmal zurück. */
enum class MomentAction { SHARE, DELETE, SEEN, WITHDRAW }

enum class MeetingSign { GRILL, CINEMA, FOOD, SPORT, PARTY, OTHER }

/**
 * Ein vorgeschlagenes Treffen. [at] ist ein fester Zeitpunkt, die Zeitzone reist nicht mit, denn sie verriete die Gegend.
 * [revision] steigt mit jeder Änderung. Antworten gelten ab dem Stand [asked], dem letzten mit neuer Zeit oder neuem Ort. [of] nennt den Vorschlag, den diese Nachricht ändert oder absagt.
 */
@Serializable
data class Meeting(
    val title: String, val at: Long, val place: String = "", val sign: MeetingSign = MeetingSign.OTHER, val revision: Int = 1,
    val asked: Int = 1, val cancelled: Boolean = false, val of: String? = null,
    /** Wann die letzte Änderung hier ankam. Setzt nur das eigene Handy, nie der Absender. */
    val changedAt: Long? = null,
    /** Unter welchen Kennungen die Änderungen hinausgingen. Bleibt auf dem eigenen Handy und wird nur zum Löschen gebraucht. */
    val notes: List<String> = emptyList(),
)

/** Zu- oder Absage zum Stand [revision] eines Treffens. Ohne [going] ist sie zurückgenommen. */
@Serializable
data class Answer(val going: Boolean? = null, val revision: Int = 1)

/** Eine Umfrage. Beenden kann sie nur, wer sie gestellt hat. Auch wer sie erst danach bekommt, sieht an [closed], dass sie vorbei ist. */
@Serializable
data class Poll(val question: String, val options: List<String>, val many: Boolean = false, val closed: Boolean = false)

/** Die Nummern der gewählten Antworten, ab 0. Leer nimmt die Stimme zurück. */
@Serializable
data class Vote(val choices: List<Int> = emptyList())

/** Der Teil einer Nachricht, den nur Absender und Empfänger lesen können. */
@Serializable
sealed interface Content {
    /** Sekunden bis zum Löschen: beim Absender ab dem Senden, beim Empfänger ab dem Lesen. null heißt nie. */
    val expiresAfter: Int?

    /**
     * Kennung der Nachricht, auf die diese antwortet. Bewusst ohne deren Text, denn ein mitgeschicktes
     * Zitat würde eine selbstlöschende Nachricht überleben.
     */
    val replyTo: String? get() = null

    @Serializable
    @SerialName("text")
    data class Text(
        val text: String, override val expiresAfter: Int? = null, override val replyTo: String? = null,
        /** Antwort auf einen Moment. Welcher es war, steht nicht dabei, denn der ist bald weg. */
        val toMoment: Boolean = false,
        /** Ebenso auf einen Clip. */
        val toClip: Boolean = false,
        /** Ältere Versionen zeigen nur [text], deshalb steht darin alles Wichtige noch einmal. */
        val meeting: Meeting? = null,
        /** Ebenso. */
        val poll: Poll? = null,
        /** Ebenso. Nur der Name, das Bild steckt in der App. */
        val sticker: String? = null,
    ) : Content

    /**
     * Reaktion auf die Nachricht [target]. null nimmt sie zurück. Erscheint nie als eigene Nachricht.
     * [picture] macht daraus das Profilbild des Absenders. Versionen ohne Profilbild übergehen so eine
     * Reaktion ohne Ziel still, einen eigenen Inhaltstyp würden sie als unlesbare Nachricht anzeigen.
     * Ebenso nennt [name] den Namen des Absenders, und [invite] beweist, dass er eine Einladung des Empfängers hatte.
     * [call] gehört zu einem Anruf, [status] zur Absprache über den Status, [moment] zu einem Moment.
     */
    @Serializable
    @SerialName("reaction")
    data class Reaction(
        val target: String, val emoji: String?, val picture: Picture? = null, val name: String? = null, val invite: String? = null,
        val call: CallSignal? = null, val status: StatusKey? = null,
        /** Der Absender nimmt seine Nachricht [target] zurück. Ältere Versionen nehmen so höchstens seine Reaktion zurück. */
        val delete: Boolean = false,
        val moment: Moment? = null,
        /** Antwort auf das Treffen [target]. */
        val answer: Answer? = null,
        /** Die Interessen des Absenders. Leer heißt, er hat sie entfernt. */
        val interests: List<String>? = null,
        /** Stimme zur Umfrage [target]. */
        val vote: Vote? = null,
        /** Der Absender beendet seine Umfrage [target]. */
        val pollEnd: Boolean = false,
    ) : Content {
        /** Ob sie ein Smiley setzt oder zurücknimmt. Mit Antworten und Stimmen reist es nur für ältere Versionen mit. */
        val isSmiley: Boolean get() = answer == null && vote == null && !pollEnd

        override val expiresAfter: Int? get() = null
    }

    /** Ohne [jpeg] hat der Absender sein Bild entfernt. */
    @Serializable
    class Picture(val jpeg: Bytes? = null)

    /**
     * Mit diesem [key] versiegelt der Absender ab jetzt seine Statuszettel. Ohne ihn ist es eine Absage.
     * [ask] bittet den Empfänger, seinen eigenen noch einmal zu schicken. Keine data class, damit der Schlüssel nie
     * in einer Textausgabe landet.
     */
    @Serializable
    class StatusKey(val key: Bytes? = null, val ask: Boolean = false)

    /**
     * Ein Moment oder etwas, das ihn betrifft. Die Datei liegt verschlüsselt auf dem Server und ist für alle Empfänger
     * dieselbe. [age] ist sein Alter beim Absenden, denn auf die Uhr des anderen ist kein Verlass. Mit [asks] möchte der
     * Absender wissen, wer ihn gesehen hat. Unbekanntes aus neueren Versionen wird zu null. Keine data class, damit der
     * Schlüssel nie in einer Textausgabe landet.
     */
    @Serializable
    class Moment(
        val id: String,
        val action: MomentAction? = null,
        val kind: MomentKind? = null,
        val blobId: String = "",
        val key: Bytes = ByteArray(0),
        val sha256: Bytes = ByteArray(0),
        val size: Int = 0,
        val width: Int = 0,
        val height: Int = 0,
        val durationMillis: Int = 0,
        val preview: Bytes = ByteArray(0),
        val text: String = "",
        val age: Long = 0,
        val asks: Boolean = false,
    ) {
        internal fun copy(blobId: String = this.blobId, key: ByteArray = this.key, sha256: ByteArray = this.sha256, age: Long = this.age) =
            Moment(id, action, kind, blobId, key, sha256, size, width, height, durationMillis, preview, text, age, asks)
    }

    /** Stellt selbstlöschende Nachrichten für beide Seiten ein. null schaltet sie aus. */
    @Serializable
    @SerialName("timer")
    data class Timer(val seconds: Int?) : Content {
        override val expiresAfter: Int? get() = null
    }

    /** Inhalt, dessen Datei verschlüsselt auf dem Server liegt, bis der Empfänger sie abholt. */
    @Serializable
    sealed interface Attachment : Content {
        val blobId: String
        val key: Bytes
        val sha256: Bytes
        val size: Int

        fun withBlob(blobId: String, key: Bytes, sha256: Bytes): Attachment
    }

    @Serializable
    @SerialName("image")
    class Image(
        override val blobId: String,
        override val key: Bytes,
        override val sha256: Bytes,
        override val size: Int,
        val width: Int,
        val height: Int,
        override val expiresAfter: Int? = null,
        override val replyTo: String? = null,
    ) : Attachment {
        override fun withBlob(blobId: String, key: Bytes, sha256: Bytes) =
            Image(blobId, key, sha256, size, width, height, expiresAfter, replyTo)
    }

    @Serializable
    @SerialName("voice")
    class Voice(
        override val blobId: String,
        override val key: Bytes,
        override val sha256: Bytes,
        override val size: Int,
        val durationMillis: Int,
        override val expiresAfter: Int? = null,
        override val replyTo: String? = null,
    ) : Attachment {
        override fun withBlob(blobId: String, key: Bytes, sha256: Bytes) =
            Voice(blobId, key, sha256, size, durationMillis, expiresAfter, replyTo)
    }

    /** [preview] ist ein kleines JPEG, damit man vor dem Laden sieht, worum es geht. */
    @Serializable
    @SerialName("video")
    class Video(
        override val blobId: String,
        override val key: Bytes,
        override val sha256: Bytes,
        override val size: Int,
        val width: Int,
        val height: Int,
        val durationMillis: Int,
        val preview: Bytes,
        override val expiresAfter: Int? = null,
        override val replyTo: String? = null,
    ) : Attachment {
        override fun withBlob(blobId: String, key: Bytes, sha256: Bytes) =
            Video(blobId, key, sha256, size, width, height, durationMillis, preview, expiresAfter, replyTo)
    }

    /**
     * Foto oder Video, das sich nur einmal öffnen lässt. Ein eigener Inhaltstyp, denn ältere Versionen behielten es sonst.
     * Ohne [durationMillis] ist es ein Foto. Die Datei bleibt verschlossen auf dem Handy liegen, bis jemand sie öffnet.
     */
    @Serializable
    @SerialName("once")
    class Once(
        override val blobId: String,
        override val key: Bytes,
        override val sha256: Bytes,
        override val size: Int,
        val width: Int,
        val height: Int,
        val durationMillis: Int = 0,
        /** Hier nicht mehr zu öffnen: schon angesehen oder, beim Absender, verschickt. Setzt nur das eigene Handy, ebenso [until]. */
        val gone: Boolean = false,
        /** Bis wann es sich öffnen lässt. Steht hier, damit die Frist auch gilt, solange die Nachricht noch auf etwas wartet. */
        val until: Long? = null,
        override val expiresAfter: Int? = null,
        override val replyTo: String? = null,
    ) : Attachment {
        override fun withBlob(blobId: String, key: Bytes, sha256: Bytes) =
            Once(blobId, key, sha256, size, width, height, durationMillis, gone, until, expiresAfter, replyTo)

        fun arrived(until: Long) = Once(blobId, key, sha256, size, width, height, durationMillis, false, until, expiresAfter, replyTo)

        /** Die Kennung bleibt, damit „für alle löschen“ auch den Server erreicht. */
        fun cleared() = Once(blobId, ByteArray(0), ByteArray(0), 0, width, height, durationMillis, true, null, expiresAfter, replyTo)

        fun opened() = Once("", ByteArray(0), ByteArray(0), 0, width, height, durationMillis, true, null, expiresAfter, replyTo)
    }

    /** Ob es ein Video ist. Die sind groß und laden deshalb anders. */
    val isFilm: Boolean get() = this is Video || this is Once && durationMillis > 0

    /**
     * Nachricht an eine Gruppe. Jedes Mitglied bekommt einen eigenen Umschlag, [id] ist in allen gleich,
     * damit sich Antworten und Reaktionen darauf beziehen können. Der Server sieht nichts davon.
     * [name] ist der Name des Absenders, denn nicht jedes Mitglied ist ein Kontakt.
     * [keys] sind die Fingerabdrücke der Schlüssel, die der Absender bei den Mitgliedern sieht, [revision] der Stand
     * der Gruppe dabei. So ersetzt eine verspätete Angabe des Verwalters keine neuere.
     */
    @Serializable
    @SerialName("group")
    data class InGroup(
        val group: String, val id: String, val content: Content, val name: String? = null, val keys: Map<String, String>? = null,
        val revision: Int? = null,
    ) : Content {
        override val expiresAfter: Int? get() = null
    }

    /**
     * Vollständiger Stand einer Gruppe. Gilt nur vom Verwalter und mit höherer [revision] als bisher.
     * [names] sagt, wie sich die Mitglieder nennen, bis sie es selbst tun.
     * Mit [keys] bürgt der Verwalter für ihre Schlüssel.
     */
    @Serializable
    @SerialName("groupState")
    data class GroupState(
        val name: String, val members: List<String>, val admin: String, val revision: Int, val timer: Int? = null,
        val names: Map<String, String> = emptyMap(), val keys: Map<String, String> = emptyMap(),
    ) : Content {
        override val expiresAfter: Int? get() = null
    }

    @Serializable
    @SerialName("groupLeave")
    data object GroupLeave : Content {
        override val expiresAfter: Int? get() = null
    }

    /** TIMER_UNSURE steht im Einzelchat: Eine wartende Einstellung aus 1.15 oder älter ist verfallen. */
    enum class GroupChange { JOINED, RENAMED, ADDED, REMOVED, LEFT, ADMIN, TIMER, TIMER_UNSURE }

    /** Hinweis im Verlauf einer Gruppe. Entsteht nur auf dem Handy und wird nie verschickt. */
    @Serializable
    @SerialName("groupNotice")
    data class GroupNotice(val change: GroupChange, val names: List<String> = emptyList(), val seconds: Int? = null) : Content {
        override val expiresAfter: Int? get() = null
    }

    /** Eintrag über einen Anruf. Entsteht nur auf dem Handy und wird nie verschickt. [seconds] nur nach einem Gespräch. */
    @Serializable
    @SerialName("callNotice")
    data class CallNotice(
        val reason: EndReason, val seconds: Int? = null, override val expiresAfter: Int? = null, val video: Boolean = false,
    ) : Content

    /** Stand hier eine Nachricht, die für alle gelöscht wurde. Schreibt nur das eigene Handy. */
    @Serializable
    @SerialName("deleted")
    data object Deleted : Content {
        override val expiresAfter: Int? get() = null
    }

    /** Inhaltstyp aus einer neueren App-Version. */
    @Serializable
    @SerialName("unknown")
    data object Unknown : Content {
        override val expiresAfter: Int? get() = null
    }

    fun encode(): ByteArray = json.encodeToString(serializer(), this).toByteArray()

    companion object {
        /** Womit gespeicherte Inhalte beginnen, die für [de.kumpelfunk.core.store.StoredMessage.isContact] zählen. */
        val CONTACT_STARTS = listOf("text", "image", "voice", "video", "once", "callNotice").map { "{\"t\":\"$it\"" }

        val REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

        private val json = Json {
            classDiscriminator = "t"
            ignoreUnknownKeys = true
            // Unbekannte Werte aus neueren Versionen werden zum Standardwert, statt alles unlesbar zu machen.
            coerceInputValues = true
            serializersModule = SerializersModule {
                polymorphic(Content::class) { defaultDeserializer { Unknown.serializer() } }
            }
        }

        /** Echte Inhalte kommen auf höchstens fünf Ebenen. */
        private const val MAX_DEPTH = 16

        fun decode(bytes: ByteArray): Content {
            val text = bytes.decodeToString()
            require(depth(text) <= MAX_DEPTH) { "nested too deeply" }
            return json.decodeFromString(serializer(), text)
        }

        /** Klammertiefe außerhalb von Zeichenketten. Zu viel davon brächte beim Lesen die ganze App zum Absturz. */
        private fun depth(text: String): Int {
            var depth = 0
            var deepest = 0
            var quoted = false
            var index = 0
            while (index < text.length) {
                when (text[index]) {
                    '\\' -> if (quoted) index++
                    '"' -> quoted = !quoted
                    '{', '[' -> if (!quoted) deepest = maxOf(deepest, ++depth)
                    '}', ']' -> if (!quoted) depth--
                }
                index++
            }
            return deepest
        }
    }
}
