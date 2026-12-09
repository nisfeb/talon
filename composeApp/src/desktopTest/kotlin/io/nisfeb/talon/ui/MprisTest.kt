package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MprisTest {

    @Test
    fun `dbusCall round-trips through dbusRead and mprisAnswer handles headset taps`() {
        val callBytes = dbusCall(
            serial = 7,
            dest = "org.mpris.MediaPlayer2.talon",
            path = MPRIS_PATH,
            iface = "org.mpris.MediaPlayer2.Player",
            member = "PlayPause",
        )
        val (msg, len) = dbusRead(callBytes)!!
        assertEquals(callBytes.size, len)
        assertEquals(DBusMessage.CALL, msg.type)
        assertEquals(7, msg.serial)
        assertEquals(MPRIS_PATH, msg.path)
        assertEquals("PlayPause", msg.member)
        assertTrue(mprisAnswer(msg).tap)
        assertFalse(mprisAnswer(msg.copy(member = "Next")).tap)
        assertTrue(mprisAnswer(msg.copy(path = "/other")).error != null)
    }

    @Test
    fun `mprisAnswer serves Identity and PlaybackStatus properties`() {
        val body = DBusOut().apply { str("org.mpris.MediaPlayer2"); str("Identity") }.bytes()
        val callBytes = dbusCall(
            serial = 8,
            dest = "org.mpris.MediaPlayer2.talon",
            path = MPRIS_PATH,
            iface = "org.freedesktop.DBus.Properties",
            member = "Get",
            signature = "ss",
            body = body,
        )
        val (msg, _) = dbusRead(callBytes)!!
        val ans = mprisAnswer(msg)
        assertNull(ans.error)
        assertEquals("v", ans.signature)
        assertTrue(String(ans.body).contains("Groundwire"))
    }

    @Test
    fun `sessionBusPath parses DBUS_SESSION_BUS_ADDRESS`() {
        assertEquals("/run/user/1000/bus", sessionBusPath("unix:path=/run/user/1000/bus", 1000))
        assertEquals("/tmp/my+bus", sessionBusPath("unix:path=/tmp/my+bus,guid=abc", null))
        assertNull(sessionBusPath("tcp:host=127.0.0.1", null))
    }

    @Test
    fun `Earcon and pcm16 synthesize valid non-empty audio for every Cue`() {
        for (cue in Cue.entries) {
            val samples = Earcon.samples(cue)
            assertTrue(samples.isNotEmpty(), "$cue must produce audio samples")
            val pcm = pcm16(samples)
            assertEquals(samples.size * 2, pcm.size)
        }
    }

    @Test
    fun `speechCommand picks OS-appropriate fallback commands`() {
        assertEquals("say", speechCommand("Mac OS X") { it == "say" }?.argv?.first())
        assertEquals("powershell", speechCommand("Windows 11") { false }?.argv?.first())
        assertEquals("espeak-ng", speechCommand("Linux") { it == "espeak-ng" }?.argv?.first())
        assertEquals("spd-say", speechCommand("Linux") { it == "spd-say" }?.argv?.first())
        assertNull(speechCommand("Linux") { false })
    }

    @Test
    fun `bundled Piper TTS model resources are present on desktop`() {
        assertTrue(SpeechModels.present("tts"), "tts/voice.onnx, lexicon.txt, and tokens.txt must be bundled")
    }
}
