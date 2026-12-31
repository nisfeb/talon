package io.nisfeb.talon.urbit

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What a posted message would run: the commands, and nothing for what is not one. */
class DojoCodeTest {
    private fun of(story: String) = Story.parse(Json.parseToJsonElement(story)).flatMap(::dojoCommands)
    private fun block(code: String, lang: String?) =
        dojoCommands(StoryPart.Code(code, lang))

    @Test
    fun installsAreFoundInWords() {
        assertEquals(listOf("|install ~zod %groups"), installCommands("try |install ~zod %groups, it is good"))
        assertEquals(listOf("|install ~sampel-palnet %my-app2"), installCommands("|install   ~sampel-palnet  %my-app2."))
        assertEquals(listOf("|install ~zod %a, =local %b"), installCommands("|install ~zod %a, =local %b"))
        assertEquals(listOf("|install ~zod %a", "|install ~bus %b"), installCommands("|install ~zod %a\n|install ~bus %b\n|install ~zod %a"))
    }

    @Test
    fun whatIsNoRealInstallIsNone() {
        for (t in listOf("|install ~wisdom %groups", "|install our %groups", "|install ~zod groups", "install ~zod %groups", "|uninstall %groups", "|install ~zod %9x", ""))
            assertEquals(emptyList(), installCommands(t), t)
    }

    // The composer sends ~zod as a mention, drawn as the reader's own name for the ship.
    @Test
    fun aMentionedPublisherIsTheShipAgain() {
        assertEquals(
            listOf("|install ~sampel-palnet %groups"),
            of("""[{"inline":["get it: |install ",{"ship":"~sampel-palnet"}," %groups now ",{"ship":"~bus"}]}]"""),
        )
        assertEquals(listOf("|install ~zod %groups"), of("""[{"inline":["run ",{"inline-code":"|install ~zod %groups"}]}]"""))
        assertEquals(listOf("|install ~sampel-palnet %groups"), Story.parse(chatTextToStory("|install ~sampel-palnet %groups")).flatMap(::dojoCommands))
    }

    @Test
    fun onlyHoonOrNoLanguageIsRun() {
        for (l in listOf(null, "", "hoon", "Hoon", "dojo", "text", "plaintext")) assertEquals(listOf("(add 2 2)"), block("(add 2 2)", l), "$l")
        for (l in listOf("python", "json", "bash")) assertEquals(emptyList(), block("(add 2 2)", l), l)
        // An install is an install whatever its block is called.
        assertEquals(listOf("|install ~zod %groups"), block("|install ~zod %groups", "bash"))
        assertEquals(listOf("(add 2 2)"), of("""[{"block":{"code":{"code":"(add 2 2)","lang":"hoon"}}}]"""))
        assertEquals(emptyList(), of("""[{"block":{"code":{"code":"print(2)","lang":"python"}}}]"""))
    }

    @Test
    fun hoonGoesWholeAndCommandsGoOneByOne() {
        assertEquals(listOf("=/  a  1\n=/  b  2\n(add a b)"), codeCommands("=/  a  1\n=/  b  2\n(add a b)"))
        assertEquals(listOf("|=  a=@\n(add a 1)"), codeCommands("|=  a=@\n(add a 1)"))
        assertEquals(listOf("|commit %base", "+code", ":dojo|wipe", "-time ~s1", "=a 5"), codeCommands("|commit %base\n\n+code\n:dojo|wipe\n::  then\n-time ~s1\n=a 5"))
        assertEquals(listOf("=fn |=  a=@\n    (add a 1)", "+code"), codeCommands("=fn |=  a=@\n    (add a 1)\n+code"))
    }

    // Dojo refuses each of these as it was posted.
    @Test
    fun whatDojoRefusesAroundCodeIsTakenOff() {
        assertEquals(listOf("(add 1 1)"), codeCommands("\n  (add 1 1)  \n"))
        assertEquals(listOf("(add 1 1)"), codeCommands("::  a sum\n\n(add 1 1)\n::  done\n"))
        assertEquals(listOf("|=  a=@\n::  one more\n(add a 1)"), codeCommands("|=  a=@\r\n::  one more\r\n(add a 1)\r\n"))
        assertEquals(emptyList(), codeCommands("::  only words"))
        assertEquals(emptyList(), codeCommands("   \n"))
    }

    @Test
    fun aPastedSessionRunsOnlyWhatWasTyped() {
        assertEquals(listOf("(add 1 2)", "|commit %base"), codeCommands("> (add 1 2)\n3\n> |commit %base\n>=\n> "))
        assertEquals(listOf("+code"), codeCommands("~sampel-palnet:dojo> +code\nlidlut-tabwed-pillex-ridrup"))
    }

    // Trojan source: text shown in another order than it runs.
    @Test
    fun codeWithHiddenMarksIsNotOffered() {
        for (c in listOf("\u202A", "\u202E", "\u200B", "\u200F", "\u2028", "\u2029", "\u2060", "\u2066", "\u2069", "\uFEFF", "\u0007", "\u061C", "\u00AD", "\r", "\uDB40\uDC41")) assertEquals(emptyList(), codeCommands("(add 1$c 1)"), c)
        assertEquals(listOf("(add 1\t1)"), codeCommands("(add 1\t1)"))
        assertEquals(listOf("(add 1\n1)"), codeCommands("(add 1\r\n1)"))
    }

    @Test
    fun anInstallNamesItsPublisherAndDesk() {
        assertEquals("~zod" to "groups", installOf("|install ~zod %groups"))
        assertNull(installOf("(add 1 1)"))
        assertNull(installOf("::  |install ~zod %groups"))
    }
}
