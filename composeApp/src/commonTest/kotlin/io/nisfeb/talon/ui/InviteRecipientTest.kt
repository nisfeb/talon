package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What one typed value is: an email, a phone, or a ship's address. */
class InviteRecipientTest {
    @Test
    fun `an address is a ship, with or without its tilde, and a bare word is not`() {
        assertEquals(InviteRecipient.Ship("~zod"), classifyInviteRecipient("~zod"))
        assertTrue(classifyInviteRecipient("zod") is InviteRecipient.Invalid)
        assertEquals(InviteRecipient.Ship("~sampel-palnet"), classifyInviteRecipient("~sampel-palnet"))
        assertEquals(InviteRecipient.Ship("~sampel-palnet"), classifyInviteRecipient("sampel-palnet"))
        assertEquals(InviteRecipient.Ship("~sampel-palnet"), classifyInviteRecipient("  ~sampel-palnet  "))
        assertTrue(classifyInviteRecipient("~sampel-pal") is InviteRecipient.Invalid)
    }

    @Test
    fun `an email, a phone and nothing keep their kinds`() {
        assertEquals(InviteRecipient.Email("a@b.co"), classifyInviteRecipient("a@b.co"))
        assertEquals("+15552345678", (classifyInviteRecipient("+1 555-234-5678") as InviteRecipient.Phone).e164)
        assertEquals(InviteRecipient.Empty, classifyInviteRecipient(""))
        assertEquals(InviteRecipient.Empty, classifyInviteRecipient("   "))
    }

    @Test
    fun `a value with an at sign and a tilde is an email attempt, not a ship`() {
        assertTrue(classifyInviteRecipient("~sampel-palnet@x") is InviteRecipient.Invalid)
        assertTrue(classifyInviteRecipient("~zod@example.com").let { it is InviteRecipient.Email || it is InviteRecipient.Invalid })
    }

    @Test
    fun `the helper says what the button will do`() {
        val email = classifyInviteRecipient("a@b.co")
        val phone = classifyInviteRecipient("+1 555-234-5678")
        val ship = classifyInviteRecipient("~sampel-palnet")
        assertEquals("Opens an email to a@b.co", inviteHelper(email, portalSignedIn = false))
        assertEquals("Opens an email to a@b.co", inviteHelper(email, portalSignedIn = true))
        assertEquals("Opens a text to +15552345678", inviteHelper(phone, portalSignedIn = false))
        assertEquals(
            "Sends \"There's a message waiting for you on Groundwire\" via Infinitum SMS to +15552345678",
            inviteHelper(phone, portalSignedIn = true),
        )
        assertEquals("Opens a chat with ~sampel-palnet", inviteHelper(ship, portalSignedIn = false))
        assertNull(inviteHelper(InviteRecipient.Empty, portalSignedIn = false))
        val bad = classifyInviteRecipient("nope") as InviteRecipient.Invalid
        assertEquals(bad.reason, inviteHelper(bad, portalSignedIn = false))
    }
}
