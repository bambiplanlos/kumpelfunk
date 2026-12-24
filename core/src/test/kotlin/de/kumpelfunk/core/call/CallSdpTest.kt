package de.kumpelfunk.core.call

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Version 1.13 stürzt ab, sobald in einem Angebot ein Bildteil steht. Sie darf davon nichts sehen. */
class CallSdpTest {
    private fun sdp(vararg lines: String) = lines.joinToString("") { "$it\r\n" }
    private val head = arrayOf("v=0", "o=- 1 2 IN IP4 127.0.0.1", "s=-", "t=0 0")
    private val audio = arrayOf("m=audio 9 UDP/TLS/RTP/SAVPF 111", "a=candidate:1 1 udp 1 127.0.0.1 5000 typ relay", "a=mid:0", "a=rtpmap:111 opus/48000/2")
    private val video = arrayOf("m=video 9 UDP/TLS/RTP/SAVPF 96 97", "a=mid:1", "a=rtpmap:96 VP8/90000")
    private val data = arrayOf("m=application 9 UDP/DTLS/SCTP webrtc-datachannel", "a=mid:2", "a=sctp-port:5000")
    private val full = sdp(*head, "a=group:BUNDLE 0 1 2", *audio, *video, *data)

    @Test
    fun alteVersionSiehtNurDenTon() {
        val lines = CallSdp.compatible(full).split("\r\n")
        assertEquals(listOf(audio[0]), lines.filter { it.startsWith("m=") })
        assertTrue("a=group:BUNDLE 0" in lines)
        assertTrue(lines.filter { it.isNotEmpty() }.drop(4).all { it.startsWith("a=") || it.startsWith("m=audio") })
    }

    @Test
    fun neueVersionBekommtAllesZurueck() {
        assertEquals(full, CallSdp.full(CallSdp.compatible(full)))
        val old = sdp(*head, "a=group:BUNDLE 0", *audio)
        assertEquals(old, CallSdp.full(old))
        assertEquals(old, CallSdp.compatible(old))
    }

    @Test
    fun antwortDerAltenVersionLehntDenRestAb() {
        val answer = sdp(*head, "a=group:BUNDLE 0", *audio)
        val completed = CallSdp.completed(answer, full)
        assertTrue(completed.startsWith(answer))
        assertEquals(
            listOf("m=audio 9 UDP/TLS/RTP/SAVPF 111", "m=video 0 UDP/TLS/RTP/SAVPF 96 97", "m=application 0 UDP/DTLS/SCTP webrtc-datachannel"),
            completed.split("\r\n").filter { it.startsWith("m=") },
        )
        assertEquals(listOf("a=mid:0", "a=mid:1", "a=mid:2"), completed.split("\r\n").filter { it.startsWith("a=mid:") })
        assertFalse("a=group:BUNDLE 0 1" in completed)
        assertEquals(full, CallSdp.completed(full, full))
    }
}
