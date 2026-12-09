package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VoiceTextTest {
    private val dict = setOf(
        "the", "hello", "world", "session", "sessions", "build", "passed", "version",
        "point", "one", "two", "three", "eight", "fifty", "percent", "user", "name",
        "camel", "case", "snake", "file", "path", "test", "code", "run", "back", "pack",
        "urbit", "orrery", "lattice", "talon",
    )

    @Test
    fun `numberWords handles negatives, teens, hundreds, and scales`() {
        assertEquals("zero", numberWords(0))
        assertEquals("minus seven", numberWords(-7))
        assertEquals("nineteen", numberWords(19))
        assertEquals("forty two", numberWords(42))
        assertEquals("one thousand two hundred thirty four", numberWords(1234))
        assertEquals("two million five hundred", numberWords(2_000_500))
    }

    @Test
    fun `voiceText expands numbers, ordinals, versions, identifiers, compounds, and spells unknown words`() {
        assertEquals("one point eight point fifty eight", voiceText("1.8.58") { it in dict })
        assertEquals("first second third twenty first", voiceText("1st 2nd 3rd 21st") { it in dict })
        assertEquals("fifty percent", voiceText("50%") { it in dict })
        assertEquals("camel case and snake case", voiceText("camelCase & snake_case") { it in dict })
        assertEquals("back pack", voiceText("backpack") { it in dict })
        assertEquals("sessions", voiceText("session's") { it in dict })

        val spelled = mutableListOf<String>()
        val out = voiceText("hello qzvxw!", spelled = { spelled += it }) { it in dict }
        assertEquals("hello q z v x w!", out)
        assertEquals(listOf("qzvxw"), spelled)
    }

    @Test
    fun `speechText strips markdown, names code blocks when requested, and expands dates and times`() {
        val md = """
            # Daily summary
            - Meeting on 2026-10-20 at 4:45 PM
            - Check **important** [link](https://example.com)

            ```kt
            val x = 1
            val y = 2
            ```
        """.trimIndent()
        val withCode = speechText(md, codeSaid = true)
        assertTrue("Daily summary." in withCode, withCode)
        assertTrue("Tuesday, October 20" in withCode, withCode)
        assertTrue("4 45 PM" in withCode, withCode)
        assertTrue("A 2 line Kotlin block." in withCode, withCode)
        assertTrue("https://" !in withCode, withCode)

        val withoutCode = speechText(md, codeSaid = false)
        assertTrue("Kotlin block" !in withoutCode, withoutCode)
    }

    @Test
    fun `speechChunks and voiceSentences respect sentence boundaries and max length`() {
        val sentences = voiceSentences("First sentence. Second sentence! Third one?")
        assertEquals(listOf("First sentence.", "Second sentence!", "Third one?"), sentences)
        val chunks = speechChunks("alpha beta gamma delta", max = 11)
        assertTrue(chunks.all { it.length <= 11 }, chunks.toString())
        assertEquals("alpha beta gamma delta", chunks.joinToString(" "))
    }
}
