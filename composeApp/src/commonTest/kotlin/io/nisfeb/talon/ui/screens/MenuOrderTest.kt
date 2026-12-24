package io.nisfeb.talon.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The desktop message menu takes the phone menu's order, with Report and Delete last. */
class MenuOrderTest {
    private fun act(label: String, danger: Boolean = false) = MenuAct(label, Icons.Filled.Star, {}, danger)

    private val all = mapOf(
        "reply" to act("Reply in thread"), "quote" to act("Quote"), "edit" to act("Edit"),
        "text" to act("Copy text"), "md" to act("Copy as Markdown"), "link" to act("Copy link"),
        "bookmark" to act("Bookmark"),
        "follow" to act("Follow thread"), "pin" to act("Pin"), "event" to act("New event"),
        "task" to act("New task"), "publish" to act("Publish to Lattice"),
        "report" to act("Report", danger = true), "delete" to act("Delete", danger = true),
    )

    private fun sections(without: Set<String> = emptySet()): List<List<String>> {
        fun a(k: String) = all.getValue(k).takeIf { k !in without }
        return desktopMenuSections(
            reply = a("reply"), quote = a("quote"), edit = a("edit"),
            copies = listOfNotNull(a("text"), a("md"), a("link")),
            bookmark = a("bookmark"),
            rest = listOfNotNull(a("follow"), a("pin"), a("event"), a("task"), a("publish")),
            report = a("report"), delete = a("delete"),
        ).map { s -> s.map { it.label } }
    }

    @Test
    fun `the sections come in the phone's order`() {
        assertEquals(
            listOf(
                listOf("Reply in thread", "Quote", "Edit"),
                listOf("Copy text", "Copy as Markdown", "Copy link"),
                listOf("Bookmark", "Follow thread", "Pin", "New event", "New task", "Publish to Lattice"),
                listOf("Report", "Delete"),
            ),
            sections(),
        )
    }

    @Test
    fun `Report and Delete are always the last section`() {
        val keys = all.keys.toList()
        // Every subset of the actions, by bit mask.
        for (mask in 0 until (1 shl keys.size)) {
            val without = keys.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            val s = sections(without)
            val last = s.lastOrNull() ?: continue
            val danger = listOf("Report", "Delete")
            val others = s.dropLast(1).flatten()
            assertTrue(danger.none { it in others }, "a danger action above the last section: $s")
            if (last.any { it in danger }) assertTrue(last.all { it in danger }, "something else shares the last section: $s")
        }
    }

    @Test
    fun `an empty section is dropped, so there are no two rules in a row`() {
        val s = sections(without = setOf("reply", "quote", "edit", "text", "md", "link", "report"))
        assertEquals(listOf(listOf("Bookmark", "Follow thread", "Pin", "New event", "New task", "Publish to Lattice"), listOf("Delete")), s)
        assertTrue(sections(all.keys).isEmpty())
        assertTrue(sections().none { it.isEmpty() })
    }

    @Test
    fun `a message of ours has Delete and no Report, and another's has Report then Delete (admin)`() {
        assertEquals(listOf("Delete"), sections(without = setOf("report")).last())
        val theirs = desktopMenuSections(
            reply = null, quote = null, edit = null, copies = listOf(act("Copy text")), bookmark = null, rest = emptyList(),
            report = act("Report", danger = true), delete = act("Delete (admin)", danger = true),
        )
        assertEquals(listOf("Report", "Delete (admin)"), theirs.last().map { it.label })
        assertTrue(theirs.last().all { it.danger })
    }
}
