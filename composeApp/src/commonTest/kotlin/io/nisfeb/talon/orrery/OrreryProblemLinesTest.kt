package io.nisfeb.talon.orrery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrreryProblemLinesTest {
    @Test
    fun `a read problem keeps the sentence and puts the raw error behind Details`() {
        val e = kotlinx.io.IOException("Connect timeout [url=https://o.test/api/state]")
        val p = readProblem(e)
        assertEquals(readProblemSentence(e), p.line)
        assertTrue("https://o.test/api/state" in p.details.orEmpty())
        assertTrue("https://" !in p.line)
    }
}
