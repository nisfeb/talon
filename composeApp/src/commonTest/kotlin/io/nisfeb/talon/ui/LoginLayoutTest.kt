package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.screens.LoginPart
import io.nisfeb.talon.ui.screens.loginLayout
import kotlin.test.Test
import kotlin.test.assertEquals

class LoginLayoutTest {
    @Test
    fun `with a scanner scanning leads, then the fields, then Connect`() {
        assertEquals(listOf(LoginPart.Scan, LoginPart.Or, LoginPart.Fields, LoginPart.Connect), loginLayout(true))
    }

    @Test
    fun `without one the fields lead and nothing offers a scan`() {
        assertEquals(listOf(LoginPart.Fields, LoginPart.Connect), loginLayout(false))
    }
}
