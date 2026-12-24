package de.kumpelfunk.core.call

import kotlinx.serialization.Serializable

/**
 * Was sich zwei Handys rund um einen Anruf mitteilen. Reist verschlüsselt wie jede Nachricht. [sdp] beschreibt die
 * Tonverbindung samt Fingerabdruck ihrer Verschlüsselung, deshalb kann sich der Server nicht dazwischensetzen.
 * [waited] sagt in Millisekunden, wie lange es beim Absender lag. Uhrzeiten vergleicht niemand, die gehen oft falsch.
 */
@Serializable
data class CallSignal(
    val id: String, val kind: Kind = Kind.UNKNOWN, val waited: Long = 0, val sdp: String? = null, val reason: EndReason? = null,
    /** Der Anruf begann als Videoanruf. Steht nur im Angebot, Version 1.13 übergeht es. */
    val video: Boolean = false,
) {
    /** UNKNOWN kommt von neueren Versionen und wird übergangen. */
    enum class Kind { OFFER, RINGING, ANSWER, END, UNKNOWN }
}

enum class EndReason { HANGUP, DECLINED, BUSY, MISSED, FAILED }

/** [age]: Millisekunden, seit der Anrufer es losgeschickt hat. */
data class IncomingSignal(val from: String, val signal: CallSignal, val age: Long = 0)
