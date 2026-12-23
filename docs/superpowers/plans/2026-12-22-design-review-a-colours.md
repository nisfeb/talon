# Design Review, Part A: Readable Colours Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make every amber word and icon readable in light mode, and give "selected" one look across the app.

**Architecture:** The theme gains two derived values, an accent ink for text and a selected tint. Shared wrappers (buttons, chips, fields) take them as defaults, so most screens change without being touched. Guard tests keep new code on them.

**Tech Stack:** Kotlin, Compose Multiplatform, Material 3, kotlin.test, Compose UI tests on desktop.

**Spec:** lattice wiki `specs/2026-12-22-talon-design-review` (all 13 proposals approved 2026-12-22, no changes).

## Order of work for all 13

Each part ships by itself. A later part gets its detailed plan when the one before it lands, because B builds on A's selected look and C to F build on B's navigation.

| Part | Proposals | What you get |
| --- | --- | --- |
| A | 1 | Readable amber, one selected look (this plan) |
| B | 2, 3 | Phone bottom bar and More sheet, labelled desktop sidebar with counts |
| C | 4, 5, 6 | Home order, chat list, chat header and message menu |
| D | 7, 8, 9 | Calendar, settings, forms |
| E | 10, 11, 12 | Invites, moderation, Orrery, Assistant, calls, sign-in |
| F | 13 | The 16 small fixes |

One decision for B, stated now: the bottom bar's four come from the first four of the owner's order, skipping Settings and My profile, because More always holds those two.

## Global Constraints

- Amber text on light is `#B45309`. Amber fills stay `#F59E0B` (light) and `#FBBF24` (dark).
- Text in an accent is at least 4.5:1 against what it sits on, for the brand, a profile colour and a custom theme.
- Selected is an accent tint with an accent outline. Solid accent means the main action on the screen.
- Unread badges, switches, progress, the focus ring and the logo keep the solid accent. They are not "selected".
- Bubble colours, link blue and theme extras do not change. No new colour picker or setting.
- Palette hexes live only in `ui/theme/Theme.kt`.
- The ship accent stays always on.
- Chat rows and thread rows change together (`ThreadParityGuardTest`).
- Do not edit `gradle.properties`. Run Gradle with `--no-daemon`.
- Work on branch `feat/readable-colours` in a worktree. Commits use the nisfeb identity, local only, no AI attribution, no scope, subject at most 72 characters, hook never bypassed. Pushing and releasing need the owner's go.

## Review Focus

1. A custom theme whose page is dark and surface is light: no single ink reads on both. Text on the surface must still read. (Task 1)
2. A profile colour nearly the same as the page, such as pale yellow on white: the ink darkens until it reads and does not vanish. (Task 1)
3. Amber text on a raised grey card (`#E7E5E4`), where `#B45309` measures only 4.0:1: the ink darkens further. (Task 1, used in Task 3)
4. A disabled button or chip must still look disabled, not take the full-strength ink. (Task 2)
5. A selected thing with a profile colour of blue must be tinted blue, not brand amber. (Task 2)

Paths below are under `composeApp/src/commonMain/kotlin/io/nisfeb/talon/` unless they name a source set. Tests are under `composeApp/src/<set>/kotlin/io/nisfeb/talon/`.

---

### Task 1: The ink and the tint

**Files:**
- Create: `ui/theme/Accent.kt`
- Modify: `ui/theme/Theme.kt` (provide the ink; `DarkColors.primaryContainer`), `ui/MessageBubble.kt` (`contrast` goes from private to internal)
- Test: `commonTest/ui/theme/AccentTest.kt`

**Interfaces:**
- Produces, all in package `io.nisfeb.talon.ui.theme`:
  - `fun accentInkOn(accent: Color, first: Color, vararg others: Color): Color`
  - `fun ColorScheme.accentInk(): Color`, which is `accentInkOn(primary, surface, background, surfaceVariant, selectedTint())`
  - `fun ColorScheme.selectedTint(): Color`, which is `primary.copy(alpha = 0.13f).compositeOver(surface)`, opaque
  - `val MaterialTheme.accentInk: Color` and `val MaterialTheme.selectedTint: Color`, both `@Composable` getters
  - `internal fun contrast(a: Color, b: Color): Float` in `io.nisfeb.talon.ui`

- [ ] **Step 1: Write the failing tests**

```kotlin
class AccentTest {
    private val light = talonColors(false)
    private val dark = talonColors(true)
    private fun assertReads(ink: Color, on: Color, what: String) =
        assertTrue(contrast(ink, on) >= 4.5f, "$what: ${contrast(ink, on)}")

    @Test fun brandInkIsTheDarkAmberInLight() = assertEquals(Color(0xFFB45309), light.accentInk())
    @Test fun brandInkIsTheAccentItselfInDark() = assertEquals(dark.primary, dark.accentInk())

    @Test fun fillsKeepTheirAmber() {
        assertEquals(Color(0xFFF59E0B), light.primary)
        assertEquals(Color(0xFFFBBF24), dark.primary)
    }

    @Test fun inkReadsOnEverythingItSitsOn() {
        val accents = listOf(0xFFFEF9C3, 0xFFFFFFFF, 0xFF000000, 0xFF2563EB, 0xFF808080, 0xFFEF4444).map { Color(it) }
        for (base in listOf(light, dark)) for (accent in accents) {
            val s = base.copy(primary = accent)
            for (under in listOf(s.surface, s.background, s.surfaceVariant, s.selectedTint()))
                assertReads(s.accentInk(), under, "$accent on $under")
        }
    }

    @Test fun aRaisedCardGetsADarkerInk() {
        val ink = accentInkOn(light.primary, light.surfaceContainerHighest)
        assertReads(ink, light.surfaceContainerHighest, "raised")
        assertTrue(ink.luminance() < Color(0xFFB45309).luminance())
    }

    // No ink reads on both a dark page and a light surface: the surface wins.
    @Test fun aThemeAtOddsWithItselfStillReadsOnItsSurface() {
        val s = light.copy(background = Color(0xFF111111), surface = Color(0xFFFFFFFF))
        assertReads(s.accentInk(), s.surface, "surface")
    }

    @Test fun theTintIsOpaqueAndTheThemesOwn() {
        assertEquals(1f, light.selectedTint().alpha)
        val blue = light.copy(primary = Color(0xFF2563EB)).selectedTint()
        assertTrue(blue.blue > blue.red, "a blue accent tints blue")
    }

    @Test fun darkContainersAreATintNotBrown() {
        assertEquals(dark.selectedTint(), dark.primaryContainer)
        assertReads(dark.onPrimaryContainer, dark.primaryContainer, "container text")
    }
}
```

- [ ] **Step 2: Run them and see them fail**

Run: `./gradlew :composeApp:desktopTest --tests '*AccentTest' --no-daemon`
Expected: compile failure, `Unresolved reference: accentInk`.

- [ ] **Step 3: Implement `Accent.kt`**

`accentInkOn` tries candidates in this order and returns the first that is at least 4.5:1 on every ground: the accent, then `#B45309` when the accent is the light brand amber, then the accent blended 2% at a time toward black, then toward white. If none reads on every ground, run the same search against `first` alone. The brand ink is a named constant in `Theme.kt`.

- [ ] **Step 4: Wire the theme**

`TalonTheme` computes `effective.accentInk()` once per scheme with `remember(effective)` and provides it through a nullable `LocalAccentInk`. The `MaterialTheme.accentInk` getter falls back to `colorScheme.accentInk()` where nothing provided one, as in a test with a bare `MaterialTheme`. Set `DarkColors.primaryContainer` to `Color(0xFF372C25)`, the tint over the dark surface. If the equality test is off by rounding, take the value the test prints.

- [ ] **Step 5: Run the tests and see them pass**

Run: `./gradlew :composeApp:desktopTest --tests '*AccentTest' --tests '*PaletteTest' --tests '*CustomTheme*' --tests '*MessageBubbleTest' --no-daemon`
Expected: PASS.

- [ ] **Step 6: Commit** `feat: derive a readable accent ink and one selected tint`

---

### Task 2: One look for "selected"

**Files:**
- Create: `ui/TalonChips.kt`, `ui/Selected.kt`
- Modify: `ui/Pressable.kt`, `ui/DesktopShell.kt` (`RailIconButton`), `ui/SectionsDrawer.kt`, and the sites listed in Step 4
- Test: `desktopTest/ui/SelectedLookTest.kt`, `desktopTest/ui/MaterialChipsGuardTest.kt`

**Interfaces:**
- Consumes: `MaterialTheme.accentInk`, `MaterialTheme.selectedTint` (Task 1)
- Produces, in package `io.nisfeb.talon.ui`:
  - `@Composable fun Modifier.selectedLook(selected: Boolean, shape: Shape = RoundedCornerShape(8.dp), rest: Color = Color.Transparent): Modifier`. Selected draws the tint and a 1dp ink outline. Otherwise it draws `rest` and no outline. Size never changes between the two.
  - `@Composable fun FilterChip(...)` with Material's parameters. Selected takes tint, ink label, ink icons and a 1dp ink border. Disabled takes Material's disabled colours.

- [ ] **Step 1: Write the failing tests**

`SelectedLookTest` renders on `TalonTheme` and reads pixels with `captureToImage().toPixelMap()`, as `DesktopShellTest` does.

```kotlin
@Test fun `a chosen chip is a tint with an outline, in light and dark`()
    // centre of the chip's padding == selectedTint; its edge pixel == accentInk
@Test fun `a chosen chip follows a blue profile colour`()
    // accentOverride = Color(0xFF2563EB): fill.blue > fill.red
@Test fun `a disabled chosen chip is not full strength`()
    // no pixel of the label == accentInk
@Test fun `choosing does not move anything`()
    // boundsInRoot of a pressable() is equal with selected = false and true
@Test fun `a chosen folder tab is a tint, and New message is still solid`()
    // AppShellTest-style app {}: "All" tab fill == selectedTint, New message fill == colorScheme.primary
```

`MaterialChipsGuardTest` copies `MaterialButtonsGuardTest`'s walk and fails on `import androidx.compose.material3.FilterChip` or a qualified `androidx.compose.material3.FilterChip(` outside `TalonChips.kt`.

- [ ] **Step 2: Run them and see them fail**

Run: `./gradlew :composeApp:desktopTest --tests '*SelectedLookTest' --tests '*MaterialChipsGuardTest' --no-daemon`
Expected: FAIL. The guard lists about 20 files.

- [ ] **Step 3: Add `selectedLook` and `FilterChip`, and move every chip import**

`pressable` uses `selectedLook(selected, shape, rest = surfaceContainerHighest)` and keeps its half-strength disabled fill.

- [ ] **Step 4: Move the hand-made selected fills**

Use `selectedLook`, with `accentInk` for the label, at each of these:
  - Lists: `InviteToGroupDialog.kt:173`, `EmojiPicker.kt:52`, `MentionPicker.kt:61`, `StickersUi.kt:521`, `screens/MailList.kt:522`, `screens/MailFolders.kt:133`, `screens/SettingsScreen.kt:2298`, `screens/LoopsScreen.kt:275`, `screens/AssistantScreen.kt:2397`
  - Tabs: `screens/DmListScreen.kt:2624`, `screens/ProfileEditScreen.kt:505`, `screens/GroupInfoPane.kt:576`
  - Choices: `screens/GroupAdminScreen.kt:462` and `:1456`, `screens/CalendarScreen.kt:779`, `:2440` and `:2510`
  - Reactions: `screens/DmChatScreen.kt:2275`. `ReactionChip` is shared, so threads follow.
  - Navigation: `RailIconButton` gets the tint behind the icon and loses its 3dp bar. `SectionsDrawer` items take the same colours.

Leave these alone, because they are not a selection: party line and voice bars, the update and catch-up banners, attachment tiles, the "On" and admin labels, pending images, contact answer cards.

- [ ] **Step 5: Run the tests for every screen touched**

Run: `./gradlew :composeApp:desktopTest --tests '*SelectedLookTest' --tests '*Guard*' --tests '*DesktopShellTest' --tests '*SectionsDrawerTest' --tests '*Calendar*' --tests '*DmList*' --tests '*Mail*' --tests '*GroupAdmin*' --tests '*ThreadListTest' --no-daemon`
Expected: PASS.

- [ ] **Step 6: Commit** `feat: give everything selected one tint and outline`

---

### Task 3: Amber words and icons take the ink

**Files:**
- Create: `ui/TalonTextField.kt`
- Modify: `ui/TalonButtons.kt`, every file `AccentTextGuardTest` names (about 35), `androidMain/QuickDictationActivity.kt`
- Test: `desktopTest/ui/AccentTextGuardTest.kt`, `desktopTest/ui/AccentTextOnScreenTest.kt`

**Interfaces:**
- Consumes: `MaterialTheme.accentInk`, `accentInkOn` (Task 1)
- Produces: `io.nisfeb.talon.ui.OutlinedTextField`, both the `String` and `TextFieldValue` forms, with Material's parameters and the focused label in the ink. The focused border stays `primary`.

- [ ] **Step 1: Write the failing tests**

`AccentTextGuardTest` walks the four source sets and fails on:
  - a line where `color =` or `tint =` is followed by `colorScheme.primary`, `scheme.primary` or `cs.primary` with no `.copy(` after it
  - a direct use of Material's `OutlinedTextField` outside `TalonTextField.kt`

It keeps a `fills` map of `"File.kt" to "why"` for shapes that rightly stay solid, such as `UnreadDivider`'s line, `TalonLogo`, call rings and the send button. A test in the same class fails if a `fills` entry no longer matches anything.

`AccentTextOnScreenTest` reads the colour a `Text` is laid out in from `SemanticsActions.GetTextLayoutResult`:

```kotlin
@Test fun `a text button reads in light mode`()          // TextButton label colour == Color(0xFFB45309)
@Test fun `a disabled text button is not full strength`() // label colour != accentInk
@Test fun `a focused field's label reads`()              // label colour == accentInk after requestFocus
@Test fun `an unread thread's line reads on its own band, in the chat and in the thread list`()
    // contrast(text, tint 0.20 over surfaceVariant) >= 4.5 for ThreadIndicator and FollowedThreadsUi
@Test fun `an unread group's news line reads on its card`()
    // AppShellTest-style app {}, light: contrast(text, card fill) >= 4.5
```

- [ ] **Step 2: Run them and see them fail**

Run: `./gradlew :composeApp:desktopTest --tests '*AccentText*' --no-daemon`
Expected: FAIL. The guard prints the list to work through.

- [ ] **Step 3: Change the wrappers' defaults**

`TextButton` and `OutlinedButton` default to `contentColor = MaterialTheme.accentInk`. Add the `OutlinedTextField` wrapper and move the imports. Tab rows and date and time pickers have few call sites, so pass the ink there directly.

- [ ] **Step 4: Work through the guard's list**

Text and icons take `MaterialTheme.accentInk`. Where the ground is a raised card or an accent band, use `accentInkOn(primary, thatGround)`. That covers group cards, answer cards, `ThreadIndicator`, `FollowedThreadsUi:108` and `UnreadDivider`'s word. A local `val accent = colorScheme.primary` that colours both a fill and text is split into two. The guard cannot see those, so check `ThreadIndicator.kt:60`, `MailThreadPane.kt:586`, `MailThreadTree.kt`, `CallOverlay.kt:623`, `NotebookPostScreen.kt:314`, `GalleryPostScreen.kt:317` and `ChatComposer.kt:1448` by hand.

- [ ] **Step 5: Run the tests, and compile Android**

Run: `./gradlew :composeApp:desktopTest --tests '*AccentText*' --tests '*Guard*' --tests '*AppShellTest' --no-daemon`, then `./gradlew :androidApp:assembleDebug --no-daemon`
Expected: PASS, BUILD SUCCESSFUL.

- [ ] **Step 6: Commit** `fix: draw accent text in an ink that reads`

---

### Task 4: Look at it, and prove it

**Files:**
- Modify: `DESIGN.md` (role list: accent ink, selected tint, "solid accent is the main action")
- Test: any screen the captures show to be wrong gets a case in `AccentTextOnScreenTest`

- [ ] **Step 1: Capture the 15 screens the mockups use**, desktop and phone width, light and dark, and with a blue profile colour. Compare each with the approved mockup. Fix what differs.
- [ ] **Step 2: Mutation-test `Accent.kt`** with PIT, sandboxed: read-only worktree, its own `user.home`, classes copied outside it. Kill the survivors that matter or record why not.
- [ ] **Step 3: Run the full desktop suite** with `./gradlew :composeApp:desktopTest --no-daemon`. Expected: 0 failures. If it stops making progress on the known AWT deadlock, stop that run and run it again. `OrreryKeysTest` is a known flake, so rerun it alone before calling it a pass.
- [ ] **Step 4: Write the gap report**: what is covered and what is not. iOS is compiled only by CI. The Android dictation screen has no automated check of its colours.
- [ ] **Step 5: Commit** `docs: record the accent ink and selected look`, then ask the owner before any push or release.
