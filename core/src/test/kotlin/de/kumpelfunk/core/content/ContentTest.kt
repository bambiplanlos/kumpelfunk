package de.kumpelfunk.core.content

import de.kumpelfunk.core.call.CallSignal
import de.kumpelfunk.core.call.EndReason
import de.kumpelfunk.core.store.MessageState
import de.kumpelfunk.core.store.StoredMessage
import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ContentTest {
    @Test
    fun textUeberstehtHinUndZurueck() {
        val text = Content.Text("Moin 😁 ÄÖÜ\nZeile 2")
        assertEquals(text, Content.decode(text.encode()))
    }

    @Test
    fun loeschauftragUeberstehtHinUndZurueck() {
        val order = Content.Reaction("m1", null, delete = true)
        assertEquals(order, Content.decode(order.encode()))
        assertEquals(Content.Deleted, Content.decode(Content.Deleted.encode()))
    }

    @Test
    fun bildUeberstehtHinUndZurueck() {
        val image = Content.Image("blob", ByteArray(32) { 1 }, ByteArray(32) { 2 }, 1000, 2048, 1536)
        val back = Content.decode(image.encode()) as Content.Image
        assertContentEquals(image.key, back.key)
        assertContentEquals(image.sha256, back.sha256)
        assertEquals(listOf<Any>("blob", 1000, 2048, 1536), listOf(back.blobId, back.size, back.width, back.height))
    }

    @Test
    fun sprachnachrichtUeberstehtHinUndZurueck() {
        val voice = Content.Voice("blob", ByteArray(32) { 1 }, ByteArray(32) { 2 }, 1000, 4_200)
        val back = Content.decode(voice.encode()) as Content.Voice
        assertContentEquals(voice.key, back.key)
        assertContentEquals(voice.sha256, back.sha256)
        assertEquals(listOf<Any>("blob", 1000, 4_200), listOf(back.blobId, back.size, back.durationMillis))
    }

    @Test
    fun ablaufzeitUeberstehtHinUndZurueckUndFehltSonst() {
        assertEquals(60, Content.decode(Content.Text("a", 60).encode()).expiresAfter)
        assertEquals("""{"t":"text","text":"a"}""", Content.Text("a").encode().decodeToString())
        for (timer in listOf(Content.Timer(60), Content.Timer(null))) assertEquals(timer, Content.decode(timer.encode()))
        val image = Content.Image("b", ByteArray(1), ByteArray(1), 1, 1, 1, 60)
        assertEquals(60, image.withBlob("c", ByteArray(1), ByteArray(1)).expiresAfter)
    }

    @Test
    fun antwortNenntNurDieKennung() {
        val reply = Content.Text("Ja", replyTo = "abc")
        assertEquals("""{"t":"text","text":"Ja","replyTo":"abc"}""", reply.encode().decodeToString())
        assertEquals(reply, Content.decode(reply.encode()))
        val voice = Content.Voice("b", ByteArray(1), ByteArray(1), 1, 1, replyTo = "abc")
        assertEquals("abc", voice.withBlob("c", ByteArray(1), ByteArray(1)).replyTo)
        val image = Content.Image("b", ByteArray(1), ByteArray(1), 1, 1, 1, replyTo = "abc")
        assertEquals("abc", image.withBlob("c", ByteArray(1), ByteArray(1)).replyTo)
    }

    @Test
    fun reaktionUeberstehtHinUndZurueck() {
        for (emoji in Content.REACTIONS + null) {
            assertEquals(Content.Reaction("abc", emoji), Content.decode(Content.Reaction("abc", emoji).encode()))
        }
    }

    @Test
    fun anrufsignalUeberstehtHinUndZurueckOhneZiel() {
        for (kind in CallSignal.Kind.entries) {
            val sent = Content.Reaction("", null, call = CallSignal("ruf", kind, 7, "ton", EndReason.BUSY))
            assertEquals(sent, Content.decode(sent.encode()))
        }
        // Bis 1.12 bleibt davon eine Reaktion ohne Ziel übrig, und die übergeht die App still.
        val sent = Content.Reaction("", null, call = CallSignal("ruf", CallSignal.Kind.OFFER, 7)).encode().decodeToString()
        // Arten und Gründe aus späteren Versionen machen die Nachricht nicht unlesbar.
        val newer = sent.replace("OFFER", "VIDEO").replace("\"id\":\"ruf\"", "\"id\":\"ruf\",\"reason\":\"NEU\"")
        assertEquals(CallSignal("ruf", CallSignal.Kind.UNKNOWN, 7), (Content.decode(newer.toByteArray()) as Content.Reaction).call)
        val old = sent.replace("\"call\"", "\"unbekannt\"").toByteArray()
        assertEquals(Content.Reaction("", null), Content.decode(old))
    }

    @Test
    fun unbekannterTypErgibtUnknown() {
        assertEquals(Content.Unknown, Content.decode("""{"t":"umfrage","frage":"?"}""".toByteArray()))
    }

    @Test
    fun kaputterInhaltWirftIllegalArgument() {
        assertFailsWith<IllegalArgumentException> { Content.decode("kein json".toByteArray()) }
    }

    @Test
    fun anrufEintragMerktSichVideoUndLiestAlteEintraege() {
        val video = Content.CallNotice(EndReason.HANGUP, 200, video = true)
        assertEquals(video, Content.decode(video.encode()))
        val old = """{"t":"callNotice","reason":"HANGUP","seconds":5}""".toByteArray()
        assertEquals(Content.CallNotice(EndReason.HANGUP, 5, video = false), Content.decode(old))
    }

    /** Sonst stürzte die App ab, bevor sie den Empfang bestätigt, und bekäme dieselbe Nachricht immer wieder. */
    @Test
    fun tiefVerschachteltesIstUnlesbarStattEinAbsturz() {
        val open = """{"t":"group","group":"g","id":"i","content":"""
        val deep = open.repeat(1_400) + """{"t":"text","text":"x"}""" + "}".repeat(1_400)
        kotlin.test.assertFailsWith<IllegalArgumentException> { Content.decode(deep.toByteArray()) }
        // Klammern im Text zählen nicht.
        val text = Content.Text("{[".repeat(500) + "\\\"{")
        assertEquals(text, Content.decode(text.encode()))
    }

    @Test
    fun schluesselangabenFehlenBisVersion114() {
        val state = """{"t":"group","group":"g","id":"i","content":{"t":"groupState","name":"G","members":["anna"],"admin":"anna","revision":1}}"""
        val old = Content.decode(state.toByteArray()) as Content.InGroup
        assertEquals(null, old.keys)
        assertEquals(emptyMap(), (old.content as Content.GroupState).keys)
        assertEquals(state, old.encode().decodeToString())
        val new = Content.InGroup("g", "i", Content.GroupState("G", listOf("anna"), "anna", 1, keys = mapOf("anna" to "k")), keys = mapOf("anna" to "k"))
        assertEquals(new, Content.decode(new.encode()))
    }

    /** Der Speicher der App fragt nur nach diesem Anfang. */
    @Test
    fun anfangVerraetObEsEineNachrichtOderEinAnrufIst() {
        val blob = ByteArray(32)
        val contents = listOf(
            Content.Text("hallo"), Content.Image("b", blob, blob, 1, 1, 1), Content.Voice("b", blob, blob, 1, 1),
            Content.Video("b", blob, blob, 1, 1, 1, 1, blob), Content.CallNotice(EndReason.HANGUP), Content.Once("b", blob, blob, 1, 1, 1),
            Content.Reaction("1", "👍"), Content.Timer(60), Content.Unknown, Content.GroupLeave,
            Content.GroupNotice(Content.GroupChange.TIMER_UNSURE), Content.GroupState("Runde", listOf("anna"), "anna", 1),
            Content.InGroup("g", "i", Content.Text("hallo")),
        )
        for (content in contents) {
            val message = StoredMessage("1", "bob", true, content, MessageState.SENT, 1, true)
            assertEquals(message.isContact, Content.CONTACT_STARTS.any(content.encode().decodeToString()::startsWith), "$content")
        }
    }

    @Test
    fun treffenUndAntwortUeberstehenHinUndZurueck() {
        val text = Content.Text("Treffen: Grillen", 60, meeting = Meeting("Grillen", 1_800_000_000_000, "See", MeetingSign.GRILL, 3, 2, true, "m1"))
        assertEquals(text, Content.decode(text.encode()))
        for (going in listOf(true, false, null)) {
            val answer = Content.Reaction("m1", null, answer = Answer(going, 3))
            assertEquals(answer, Content.decode(answer.encode()))
        }
        val interests = Content.Reaction("", null, interests = listOf("Angeln"))
        assertEquals(interests, Content.decode(interests.encode()))
        assertEquals("""{"t":"reaction","target":"m1","emoji":"👍"}""", Content.Reaction("m1", "👍").encode().decodeToString())
    }

    @Test
    fun unbekanntesZeichenWirdSonstiges() {
        val text = Content.decode("""{"t":"text","text":"a","meeting":{"title":"b","at":5,"sign":"RAKETE"}}""".encodeToByteArray()) as Content.Text
        assertEquals(Meeting("b", 5), text.meeting)
    }

    @Test
    fun umfrageUndStimmeUeberstehenHinUndZurueck() {
        val text = Content.Text("Umfrage: Was?", 60, poll = Poll("Was?", listOf("A", "B"), many = true, closed = true))
        assertEquals(text, Content.decode(text.encode()))
        for (reaction in listOf(
            Content.Reaction("p1", "👍", vote = Vote(listOf(0, 1))), Content.Reaction("p1", null, vote = Vote()), Content.Reaction("p1", null, pollEnd = true),
        )) assertEquals(reaction, Content.decode(reaction.encode()))
        // Ohne das Neue sieht alles aus wie bisher.
        assertEquals("""{"t":"text","text":"a"}""", Content.Text("a").encode().decodeToString())
        assertEquals("""{"t":"reaction","target":"m1","emoji":"👍"}""", Content.Reaction("m1", "👍").encode().decodeToString())
    }

    @Test
    fun einmalAnsehenUebersteht() {
        val once = Content.Once("b", byteArrayOf(1), byteArrayOf(2), 3, 4, 5, 6_000, expiresAfter = 60, replyTo = "r")
        val back = Content.decode(once.encode()) as Content.Once
        assertEquals(listOf<Any?>("b", 3, 4, 5, 6_000, false, null, 60, "r"), listOf<Any?>(back.blobId, back.size, back.width, back.height, back.durationMillis, back.gone, back.until, back.expiresAfter, back.replyTo))
        assertEquals(listOf<Byte>(1, 2), listOf(back.key.single(), back.sha256.single()))
        assertEquals(true, back.isFilm)
        val gone = back.opened()
        assertEquals(listOf<Any?>(true, "", 0, 0, null, 6_000), listOf<Any?>(gone.gone, gone.blobId, gone.key.size, gone.sha256.size, gone.until, gone.durationMillis))
    }

    /** So liest eine App, die den Inhaltstyp nicht kennt. Der Schlüssel bleibt dort nirgends stehen. */
    @Test
    fun neuererInhaltstypIstUnbekannt() {
        assertEquals(Content.Unknown, Content.decode("""{"t":"once2","blobId":"b","key":"AQ=="}""".encodeToByteArray()))
    }
}
