package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.ui.theme.selectedTint
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import io.nisfeb.talon.ai.CardDay
import io.nisfeb.talon.ai.CardEvent
import io.nisfeb.talon.ai.DictationCard
import io.nisfeb.talon.call.AudioDevice
import io.nisfeb.talon.call.AudioDevices
import io.nisfeb.talon.call.AudioRouteKind
import io.nisfeb.talon.call.MediaState
import io.nisfeb.talon.call.PartyMember
import io.nisfeb.talon.call.PartyState
import io.nisfeb.talon.data.ReactionEntity
import io.nisfeb.talon.urbit.StoryPart
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What is selected is one tint and one outline, whatever draws it. */
@OptIn(ExperimentalTestApi::class)
class SelectedLookTest {
    private class Look(var tint: Color = Color.Unspecified, var ink: Color = Color.Unspecified)

    /** Same colour, give or take the rounding of an 8-bit channel. */
    private fun close(a: Color, b: Color) =
        abs(a.red - b.red) < 0.012f && abs(a.green - b.green) < 0.012f && abs(a.blue - b.blue) < 0.012f

    private fun assertClose(want: Color, got: Color, what: String) = assertTrue(close(want, got), "$what: wanted $want, got $got")

    private fun ComposeUiTest.pixels(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()

    private fun PixelMap.any(c: Color) = (0 until width).any { x -> (0 until height).any { y -> close(this[x, y], c) } }

    private fun themed(dark: Boolean = false, accent: Color? = null, content: @Composable () -> Unit, check: ComposeUiTest.(Look) -> Unit) =
        runComposeUiTest {
            val look = Look()
            setContent {
                TalonTheme(darkTheme = dark, accentOverride = accent) {
                    look.tint = MaterialTheme.selectedTint
                    look.ink = MaterialTheme.accentInk
                    Surface { content() }
                }
            }
            waitForIdle()
            check(look)
        }

    /** The tag is on the chip's own surface: 32dp tall, no touch padding around it on desktop. */
    private fun PixelMap.assertSelected(look: Look, what: String) {
        assertClose(look.ink, this[0, height / 2], "$what outline")
        assertClose(look.tint, this[4, height / 2], "$what fill")
    }

    @Test
    fun `a chosen chip is a tint with an outline, in light and dark`() {
        for (dark in listOf(false, true)) themed(dark, content = {
            FilterChip(selected = true, onClick = {}, label = { Text("Unread") }, modifier = Modifier.testTag("chip"))
        }) { look ->
            pixels("chip").assertSelected(look, "dark=$dark")
            assertTrue(pixels("chip").any(look.ink), "the label is in the ink")
        }
    }

    @Test
    fun `a chosen chip follows a blue profile colour`() = themed(accent = Color(0xFF2563EB), content = {
        FilterChip(selected = true, onClick = {}, label = { Text("Unread") }, modifier = Modifier.testTag("chip"))
    }) { look ->
        val img = pixels("chip")
        img.assertSelected(look, "blue")
        val fill = img[4, img.height / 2]
        assertTrue(fill.blue > fill.red, "a blue tint: $fill")
    }

    @Test
    fun `a disabled chosen chip is not full strength`() = themed(content = {
        FilterChip(selected = true, enabled = false, onClick = {}, label = { Text("Going") }, modifier = Modifier.testTag("chip"))
        // The same chip enabled, to know the ink would have been found.
        Column(Modifier.padding(top = 60.dp)) {
            FilterChip(selected = true, onClick = {}, label = { Text("Going") }, modifier = Modifier.testTag("live"))
        }
    }) { look ->
        assertTrue(pixels("live").any(look.ink))
        assertTrue(!pixels("chip").any(look.ink), "no part of a disabled chip is in the full ink")
    }

    @Test
    fun `a disabled chosen control is not full strength`() = themed(content = {
        Box(Modifier.testTag("p").pressable(enabled = false, selected = true, onClick = {}).size(60.dp, 30.dp))
        Box(Modifier.padding(top = 60.dp).testTag("live").pressable(selected = true, onClick = {}).size(60.dp, 30.dp))
    }) { look ->
        pixels("live").assertSelected(look, "pressable")
        assertTrue(!pixels("p").any(look.ink), "its outline is faded")
    }

    @Test
    fun `a disabled choice still shows which one was chosen, faded`() = themed(content = {
        Column {
            Box(Modifier.testTag("chosen")) { ChoiceButton(selected = true, onClick = {}, enabled = false) { Text("Chat") } }
            Box(Modifier.testTag("other")) { ChoiceButton(selected = false, onClick = {}, enabled = false) { Text("Chat") } }
            Box(Modifier.testTag("live")) { ChoiceButton(selected = true, onClick = {}) { Text("Chat") } }
        }
    }) { look ->
        val (chosen, other, live) = listOf("chosen", "other", "live").map { pixels(it) }
        fun PixelMap.fill() = this[8, height / 2]
        fun PixelMap.edge() = (0 until height).map { y -> this[width / 2, y] }.first { !close(it, fill()) && !close(it, this[0, 0]) }
        assertClose(look.tint, live.fill(), "enabled")
        assertTrue(!close(chosen.fill(), other.fill()), "the same fill as one not chosen: ${chosen.fill()}")
        assertTrue(!close(chosen.edge(), other.edge()), "the same outline as one not chosen: ${chosen.edge()}")
        assertTrue(!chosen.any(look.ink), "no part of it is at full strength")
    }

    @Test
    fun `both floating buttons are the solid accent, in light and dark, whatever the accent`() {
        for (dark in listOf(false, true)) for (accent in listOf(null, Color(0xFF2563EB))) {
            var primary = Color.Unspecified
            themed(dark, accent, content = {
                primary = MaterialTheme.colorScheme.primary
                Column {
                    FloatingActionButton(onClick = {}, modifier = Modifier.testTag("big")) {}
                    SmallFloatingActionButton(onClick = {}, modifier = Modifier.testTag("small")) {}
                }
            }) {
                for (tag in listOf("big", "small")) pixels(tag).let { assertClose(primary, it[it.width / 2, it.height / 2], "$tag dark=$dark accent=$accent") }
            }
        }
    }

    @Test
    fun `what looks selected is said to be, and the rest says nothing`() = themed(content = {
        Column {
            for (chosen in listOf(false, true)) {
                Box(Modifier.testTag("look$chosen").selectedLook(chosen).size(40.dp))
                Box(Modifier.testTag("press$chosen").pressable(selected = chosen, onClick = {}).size(40.dp))
            }
            for (mine in listOf(false, true)) io.nisfeb.talon.ui.screens.ReactionChip(if (mine) "🔥" else "👀", 2, mine, "", onClick = {})
        }
    }) {
        for (tag in listOf("look", "press")) {
            onNodeWithTag("${tag}true").assertIsSelected()
            // "Not selected" would be read out on every row of a list.
            onNodeWithTag("${tag}false").assert(isSelectable().not())
        }
        onNodeWithText("🔥", substring = true).assertIsSelected()
        onNodeWithText("👀", substring = true).assert(isSelectable().not())
    }

    @Test
    fun `my reaction is tinted and outlined, and another's is not`() = everyTheme({
        Column {
            for (mine in listOf(false, true)) io.nisfeb.talon.ui.screens.ReactionChip(if (mine) "🔥" else "👀", 2, mine, "", onClick = {})
        }
    }) { look, what ->
        // Along the top: the ends are round, and blended a little.
        val chip = onNodeWithText("🔥", substring = true).captureToImage().toPixelMap()
        assertClose(look.ink, chip[chip.width / 2, 0], "mine, $what outline")
        assertClose(look.tint, chip[chip.width / 2, 2], "mine, $what fill")
        assertTrue(!onNodeWithText("👀", substring = true).captureToImage().toPixelMap().any(look.ink), "$what: only mine")
    }

    @Test
    fun `choosing does not move anything`() = themed(content = {
        Column {
            for (chosen in listOf(false, true)) {
                Box(Modifier.testTag("p$chosen").pressable(selected = chosen, onClick = {}).padding(8.dp)) { Text("Mentions") }
                FilterChip(selected = chosen, onClick = {}, label = { Text("Mentions") }, modifier = Modifier.testTag("c$chosen"))
            }
        }
    }) {
        for (k in listOf("p", "c")) {
            val (off, on) = listOf(false, true).map { onNodeWithTag("$k$it").getUnclippedBoundsInRoot() }
            assertEquals(off.right - off.left, on.right - on.left, "$k width")
            assertEquals(off.bottom - off.top, on.bottom - on.top, "$k height")
        }
    }

    @Test
    fun `what is not chosen has no tint and no outline`() = themed(content = {
        Box(Modifier.testTag("rest").selectedLook(selected = false, rest = Color.Red).size(40.dp))
    }) {
        val img = pixels("rest")
        assertClose(Color.Red, img[0, 20], "edge")
        assertClose(Color.Red, img[20, 20], "fill")
    }

    @Test
    fun `a chosen density card is the same tint and outline, and so is its dot`() = themed(content = {
        DensityPresetPicker(selected = Density.entries.first(), bubbles = false, onSelect = {}, modifier = Modifier.size(500.dp, 200.dp))
    }) { look ->
        val card = pixels("density-preset-${Density.entries.first().name.lowercase()}")
        card.assertSelected(look, "density card")
        // The dot is under the title's left, in the card's last 45dp.
        val dot = (card.height - 45 until card.height - 2).flatMap { y -> (8..23).map { x -> card[x, y] } }
        assertTrue(dot.count { close(it, look.ink) } > 20, "its dot is in the ink")
    }

    @Test
    fun `the sidebar's chosen place has its whole outline`() = themed(content = {
        Sidebar(RailItem.entries.toList(), RailItem.Chats, MenuBadges(), NavProfile("~zod", null, null, null), false, {}, null, {}, {}, null)
    }) { look ->
        val img = onNodeWithContentDescription("Chats").captureToImage().toPixelMap()
        // A round button cut the corners off, leaving four short arcs.
        for (at in listOf(9, img.width / 2, img.width - 10)) {
            assertClose(look.ink, img[at, 0], "top at $at")
            assertClose(look.ink, img[at, img.height - 1], "bottom at $at")
        }
        for (at in listOf(9, img.height / 2, img.height - 10)) {
            assertClose(look.ink, img[0, at], "left at $at")
            assertClose(look.ink, img[img.width - 1, at], "right at $at")
        }
    }

    /** Light and dark, the brand's accent and a blue one. */
    private fun everyTheme(content: @Composable () -> Unit, check: ComposeUiTest.(Look, String) -> Unit) {
        for (dark in listOf(false, true)) for (accent in listOf(null, Color(0xFF2563EB))) {
            themed(dark, accent, content) { check(it, "dark=$dark accent=$accent") }
        }
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test
    fun `the clock shows whether the hour or the minute is being set`() = everyTheme({
        TimePicker(androidx.compose.material3.rememberTimePickerState(initialHour = 10, initialMinute = 37, is24Hour = false))
    }) { _, what ->
        // The two boxes are the first things to choose from; the dial and AM and PM follow.
        val (hour, minute) = onAllNodes(isSelectable()).let { all -> listOf(0, 1).map { all[it].captureToImage().toPixelMap() } }
        val (on, off) = listOf(hour, minute).map { it[8, it.height / 2] }
        assertTrue(contrast(on, off) >= 1.5f, "$what: $on beside $off is ${contrast(on, off)}:1")
    }

    @Test
    fun `the poll answer you gave is tinted and outlined, and is said to be chosen`() = everyTheme({
        StoryRenderer(
            listOf(StoryPart.PollWidget("Lunch?", listOf("pizza", "tacos"))),
            reactions = listOf(ReactionEntity("~bus", "1", "~zod", ReactionPalette.normalize(VOTE_EMOJIS[1]))), ourPatp = "~zod", onPollVote = {},
        )
    }) { look, what ->
        onNodeWithText("tacos").assertIsSelected()
        onNodeWithText("pizza").assertIsNotSelected()
        onNodeWithText("tacos").captureToImage().toPixelMap().assertSelected(look, "the vote, $what")
        assertTrue(!onNodeWithText("pizza").captureToImage().toPixelMap().any(look.ink), "$what: only the vote")
    }

    @Test
    fun `a call's speaker button shows that it is on`() = everyTheme({
        val out = object : AudioDevices {
            private val all = listOf(AudioDevice("ear", "Earpiece", AudioRouteKind.Earpiece), AudioDevice("spk", "Speaker", AudioRouteKind.Speaker))
            override val supported = true
            override val unifiedRoute = true
            override val route = kotlinx.coroutines.flow.MutableStateFlow(AudioRouteKind.Speaker)
            override fun inputs() = all
            override fun outputs() = all
            override val selectedInput get() = "spk"
            override val selectedOutput get() = "spk"
            override fun selectInput(id: String?) = Unit
            override fun selectOutput(id: String?) = Unit
        }
        PartyLineFullScreen(
            state = PartyState.Live(room = "garden", members = listOf(PartyMember(id = "1", ship = "~zod")), muted = true, canSpeak = true, media = MediaState.Live),
            roomName = "Garden", directCall = true, nameFor = { it }, selfShip = "~zod", onToggleMute = {}, onLeave = {}, onMinimize = {}, audioDevices = out,
        )
    }) { look, what ->
        val on = onNodeWithContentDescription("Speaker on", useUnmergedTree = true).captureToImage().toPixelMap()
        // A circle's edge pixel is blended a little, so it is held to being seen, not to the exact ink.
        assertTrue(contrast(on[on.width / 2, 0], look.tint) >= 3f, "$what: no outline")
        assertClose(look.tint, on[on.width / 2, 6], "$what fill")
        val muted = onNodeWithContentDescription("Unmute", useUnmergedTree = true).captureToImage().toPixelMap()
        assertTrue(!muted.any(look.ink), "$what: one that is off has none")
    }

    @Test
    fun `what is on now stands out on an answer's day`() = everyTheme({
        AnswerCard(DictationCard(days = listOf(CardDay("Today", listOf(
            CardEvent("9:00", "Standup", "", null, now = true, over = false), CardEvent("11:00", "Review", "", null, now = false, over = false),
        ))))) {}
    }) { look, what ->
        val (now, later) = listOf("Standup", "Review").map { onNodeWithText(it).captureToImage().toPixelMap() }
        now.assertSelected(look, what)
        assertClose(later[4, later.height / 2], later[0, later.height / 2], "$what: a later one has no outline")
    }

    @Test
    fun `a call's speaker is outlined in the accent ink, and says it in words`() = everyTheme({
        PeopleTiles(
            members = listOf(PartyMember(id = "1", ship = "~zod"), PartyMember(id = "2", ship = "~bus", speaking = true)),
            selfShip = "~zod", nameFor = { it }, ops = false, onMessage = null, onRevokeSpeaking = null, onRestoreSpeaking = null,
            modifier = Modifier.size(400.dp, 300.dp),
        )
    }) { look, what ->
        val outline = onNodeWithTag("speaker-outline", useUnmergedTree = true)
        outline.assertContentDescriptionEquals("Speaking")
        val px = outline.captureToImage().toPixelMap()
        assertClose(look.ink, px[px.width / 2, 0], "$what: the outline's ink")
        assertEquals(1, onAllNodesWithTag("speaker-outline", useUnmergedTree = true).fetchSemanticsNodes().size, what)
    }
}
