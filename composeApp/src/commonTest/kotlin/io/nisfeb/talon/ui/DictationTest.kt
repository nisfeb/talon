package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DictationTest {

    @Test
    fun `dictationInto inserts after the selection while keeping selected text`() {
        val d = dictationInto("hello world", selMin = 0, selMax = 5)
        assertEquals("hello", d.before)
        assertEquals(" world", d.after)
        assertEquals("hello world", d.text)
        assertEquals(5, d.cursor)
    }

    @Test
    fun `heard replaces partial words and spaces cleanly against adjacent text`() {
        val start = dictationInto("hi", 2, 2)
        val p1 = start.heard("there")
        assertEquals("hi there", p1.text)
        assertEquals(8, p1.cursor)

        val p2 = p1.heard("there friend")
        assertEquals("hi there friend", p2.text)
        assertEquals(15, p2.cursor)

        val mid = dictationInto("hi,bye", 3, 3)
        val p3 = mid.heard("and")
        assertEquals("hi, and bye", p3.text)

        val beforePunct = dictationInto("hello.", 5, 5)
        assertEquals("hello world.", beforePunct.heard("world").text)

        assertEquals("hi ", p1.heard("   ").text)
    }

    @Test
    fun `edited keeps dictation alive outside the spoken span and cancels inside it`() {
        val active = dictationInto("foo bar", 4, 4).heard("baz")
        assertEquals("foo baz bar", active.text)

        // Edit before the spoken span
        val editedBefore = active.edited("fooo baz bar")
        assertEquals(DictationDraft("fooo ", " bar", "baz"), editedBefore)

        // Edit after the spoken span
        val editedAfter = active.edited("foo baz barr")
        assertEquals(DictationDraft("foo ", " barr", "baz"), editedAfter)

        // Edit inside the spoken span -> cancels dictation
        assertNull(active.edited("foo bax bar"))
    }

    @Test
    fun `SpeechEnd judges no-speech timeout, post-speech pause, and max length`() {
        val rate = 16_000
        val end = SpeechEnd(rate = rate, noSpeechS = 2f, pauseS = 1f, longestS = 5f)
        assertFalse(end.heard(rate, ""))
        assertTrue(end.heard(rate, ""), "2 s with no speech ends")

        val end2 = SpeechEnd(rate = rate, noSpeechS = 2f, pauseS = 1f, longestS = 5f)
        assertFalse(end2.heard(rate, "hello"))
        assertFalse(end2.heard(rate / 2, "hello"))
        // New word resets the pause timer
        assertFalse(end2.heard(rate / 2, "hello world"))
        assertFalse(end2.heard(rate / 2, "hello world"))
        assertTrue(end2.heard(rate / 2, "hello world"), "1 s pause after last new word ends")

        val end3 = SpeechEnd(rate = rate, noSpeechS = 10f, pauseS = 10f, longestS = 3f)
        assertFalse(end3.heard(rate * 2, "one"))
        assertTrue(end3.heard(rate, "two"), "longestS cap ends even while talking")
    }

    @Test
    fun `DictationState active and Noop behave as contracted`() {
        assertFalse(DictationState.Idle.active)
        assertTrue(DictationState.Starting.active)
        assertTrue(DictationState.Listening.active)
        assertTrue(DictationState.Working.active)
        assertFalse(DictationState.Error("boom").active)

        assertFalse(Dictation.Noop.available)
        assertEquals(DictationState.Idle, Dictation.Noop.state.value)
    }
}
