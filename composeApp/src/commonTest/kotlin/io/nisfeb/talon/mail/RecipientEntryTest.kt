package io.nisfeb.talon.mail

import kotlin.test.Test
import kotlin.test.assertEquals

class RecipientEntryTest {
    @Test
    fun `a ship followed by a space is settled`() = assertEquals(listOf("~zod") to "", settleRecipients("~zod "))

    @Test
    fun `the unfinished tail stays`() =
        assertEquals(listOf("~zod", "~nec") to "~bu", settleRecipients("~zod, ~nec ~bu"))

    @Test
    fun `a name with no separator after it is not settled`() = assertEquals(emptyList<String>() to "~zod", settleRecipients("~zod"))

    @Test
    fun `a token that is not a ship stays in the field`() =
        assertEquals(emptyList<String>() to "nonsense ", settleRecipients("nonsense "))

    @Test
    fun `the same ship twice is one`() = assertEquals(listOf("~zod") to "", settleRecipients("~zod,~zod "))

    @Test
    fun `a ship without its sig is read`() = assertEquals(listOf("~sampel-palnet") to "", settleRecipients("sampel-palnet "))

    @Test
    fun `empty gives nothing`() = assertEquals(emptyList<String>() to "", settleRecipients(""))

    @Test
    fun `a trailing newline settles like a space`() {
        assertEquals(listOf("~zod") to "", settleRecipients("~zod\n"))
        assertEquals(listOf("~zod") to "", settleRecipients("~zod\t"))
    }

    @Test
    fun `a good ship settles and a bad one beside it stays`() =
        assertEquals(listOf("~zod") to "nonsense x", settleRecipients("~zod nonsense x"))
}
