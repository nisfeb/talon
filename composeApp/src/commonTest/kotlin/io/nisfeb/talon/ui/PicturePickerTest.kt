package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PicturePickerTest {
    @Test
    fun `blank is nothing set and is fine`() {
        assertNull(pictureValueProblem(""))
        assertNull(pictureValueProblem("   "))
    }

    @Test
    fun `web addresses and six digit colours are fine`() {
        assertNull(pictureValueProblem("https://example.com/a.png"))
        assertNull(pictureValueProblem("HTTP://example.com/a.png"))
        assertNull(pictureValueProblem("HTTPS://example.com/a.png"))
        assertNull(pictureValueProblem(" #1a2B3c "))
    }

    @Test
    fun `anything else says what is accepted`() {
        val said = pictureValueProblem("kitten")
        assertNotNull(said)
        assertTrue("http" in said && "#" in said, said)
    }

    @Test
    fun `a colour needs six hex digits and the hash`() {
        for (bad in listOf("abcdefg", "#12", "#1234567", "123456", "#12345g", "#12345")) assertNotNull(pictureValueProblem(bad), bad)
    }

    @Test
    fun `a bare scheme or an address with a space is not complete`() {
        assertEquals("That web address is not complete.", pictureValueProblem("https://"))
        assertEquals("That web address is not complete.", pictureValueProblem("https://a b"))
    }
}
