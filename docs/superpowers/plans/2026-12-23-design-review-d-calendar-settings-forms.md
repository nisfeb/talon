# Design Review, Part D: Calendar, Settings, Forms Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Each proposal (7, 8, 9) can be built alone, in order, by a different engineer.

**Goal:** A month you can read, a Settings that can be seen and searched, and forms that ask in plain words with one dialog order everywhere.

**Architecture:** Three independent layers. Calendar colour and cell logic become small pure functions that the screen only draws. Settings gets one public `SettingsPage` that the shells, the phone list, the rail and the search all share, so a deep link names a page and cannot land elsewhere. Forms get four shared pieces (`TalonDialog`, `formWidth`, `PicturePickerSheet`, a folded `MoreRow`) and then the two screens that use them.

**Tech Stack:** Kotlin, Compose Multiplatform, Material 3, kotlin.test, Compose UI tests on desktop, `FakeShip`.

**Spec:** the design review of 2026-12-22, proposals 7, 8 and 9 (approved, no changes). Parts A (colours, `selectedLook`, `accentInk`) and B (`AppFrame`, `LocalNavRoot`, `NavIcon`, the "Edit menu" and "Moderation" rows) are in this branch's base.

## Global Constraints

- No new colour, no colour picker, no new synced setting, no change to any default. The owner's saved themes, arrangement, order and hidden items are never reset.
- Colours come from `MaterialTheme.colorScheme` and `accentInk`. No palette hex outside `Theme.kt`. Selected things use `selectedLook` / `ChoiceButton`.
- Platform differences are by width, not by platform: no new `expect val is*Supported` flag is needed in this part (say so in each gate step). Anything pure goes in `commonMain` with its test in `commonTest`.
- A write to the ship runs on a repo scope (`CalendarRepo` methods, `TlonChatRepo.carry`), never a screen's `rememberCoroutineScope`.
- A new full-screen section would use `sections.flag()` in both shells. This part adds none: Settings and group settings page inside their own screen.
- Back must leave an inner page before it leaves the screen, on the screen's own arrow and on the system gesture (`PlatformBackHandler`, registered after the shell's, so it wins).
- Both shells (`androidMain/ui/TalonApp.kt`, `commonMain/compose/App.kt`) change together, and `AppShellTest` covers the shared one.
- `DESIGN.md` is updated in the same task that changes what it describes.
- Do not edit `gradle.properties`. Run Gradle with `--no-daemon`. Commits use the nisfeb identity, local only, no AI attribution, no scope, subject at most 72 characters, hook never bypassed.
- Prose in code comments and docs: no em-dashes, simple direct sentences.

## Review Focus

1. A calendar with its own colour keeps it. Only a blank or unreadable colour is replaced, and nothing is written to the ship. (Task 7.1)
2. Settings opened from the assistant's key prompt, the top-up sheet, Orrery's set-up prompt and the local-ship banner lands on AI, AI, Assistant and Experimental, at 390dp and at 1280dp, on both shells. (Task 8.1)
3. A phone's Back from a Settings page goes to the list, and the next Back leaves Settings. (Task 8.1, 8.4)
4. Search cannot go stale: every page has index entries and every entry names a real page. (Task 8.5)
5. Half-typed group name, then Channels, then Back: the draft is still there. A refused save says so and keeps the draft. (Task 9.4)
6. Every dialog shows Cancel as text, the main action filled, and a red action apart from both. No direct `AlertDialog(` is left outside the allow-list. (Task 9.1)
7. An event of 50 hours edited by name only is sent with the same length. (Task 9.5)

Paths below are under `composeApp/src/commonMain/kotlin/io/nisfeb/talon/` unless they name a source set. Tests are under `composeApp/src/<set>/kotlin/io/nisfeb/talon/`.

---

# Proposal 7: Calendar, a month you can read

### Task 7.1: A calendar with no colour takes one from the theme

**Spec bullet:** a calendar with no colour takes the next one from the theme. No colour picker added.

**Files:**
- Create: `calendar/CalendarColours.kt`
- Modify: `ui/screens/CalendarScreen.kt` (`colourOf`, chips, tasks, week grid, `CalendarsDialog` rows, share-offer rows), `ui/screens/HomeScreen.kt` (the Today widget's `colour =`), `DESIGN.md`
- Test: `commonTest/calendar/CalendarColoursTest.kt`, `desktopTest/ui/CalendarScreenTest.kt`, `desktopTest/ui/HomeListTest.kt` (or the Home test that already draws the Today widget)

**Interfaces:**
- Consumes: `CalendarInfo(id, color)`, `calendarHexColor(String?)`, `MaterialTheme.colorScheme`.
- Produces:
  - `fun fallbackSlots(calendars: List<CalendarInfo>): Map<String, Int>`: for each calendar whose `color` does not parse as `#rrggbb`, its slot, counted from 0 in the order the ship lists them. A calendar with a colour has no slot.
  - `@Composable fun rememberCalendarColours(calendars: List<CalendarInfo>): (calId: String?, own: String?) -> Color`: an entry's own colour, else its calendar's, else the slot's theme colour (`primary`, `secondary`, `tertiary`, then around again), else `primary`.
  - `internal val FALLBACK_ROLES = 3`.

- [ ] **Step 1: Write the failing tests.**
  - `CalendarColoursTest`: `three colourless calendars take slots 0, 1, 2 in the ship's order`; `a fourth goes round to slot 0`; `a calendar with a colour has no slot and does not use one up` (colourless, coloured, colourless gives 0 and 1); `"#12" and "red" count as colourless`; `an empty list gives an empty map`.
  - `CalendarScreenTest`: `colourless calendars show three different dots in the filter chips` (read the dot colours from the chips' bounds with `captureToImage`; assert three distinct pixels, equal to the theme's primary, secondary and tertiary); `a calendar with its own colour keeps it`; `an entry's own colour wins over its calendar's`; `nothing is written to the ship for a fallback colour` (assert `FakeShip.requests` holds no calendar write after the screen has drawn).
  - Home test: `the Today widget colours a colourless calendar's event as the calendar screen does` (rule 2 of the testing standard: every screen that shows it).
- [ ] **Step 2: Run them.** Expected: do not compile, FAIL for the screens.
- [ ] **Step 3: Implement.** Replace every `calendarHexColor(x) ?: primary` for a calendar in `CalendarScreen.kt` and `HomeScreen.kt` with the one lookup. The entry editor's colour swatches, the wheel and `ENTRY_COLOURS` stay as they are.
- [ ] **Step 4: DESIGN.md** gets one paragraph: calendars without a colour take primary, secondary, tertiary in turn, so they follow the theme.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `feat: give a calendar with no colour one from the theme`

**Testing standard:** 1 (nothing written), 2 (calendar, tasks, week, Home), 7 (no platform gate; width only), 8 (PIT on `fallbackSlots`).

### Task 7.2: Names in wide cells, dots in narrow ones, today as a filled number

**Spec bullets:** desktop cells show event names, phones show one dot for each event; today is a filled number, not a filled cell.

**Files:**
- Create: `calendar/MonthCell.kt`
- Modify: `ui/screens/CalendarScreen.kt` (`monthView`)
- Test: `commonTest/calendar/MonthCellTest.kt`, `desktopTest/ui/CalendarScreenTest.kt`

**Interfaces:**
- Produces:
  - `enum class CellStyle { Names, Dots }` and `fun cellStyle(cellWidthDp: Float): CellStyle`: `Names` from 96dp up.
  - `fun cellSummary(style: CellStyle, rows: List<CalendarRow>, room: Int): CellSummary`, with `data class CellSummary(val shown: List<CalendarRow>, val more: Int)`. Names: `room` rows (the cell's height decides, at least 1 and at most 4), the rest in `more`. Dots: every row up to 6, the rest in `more`.
  - A cell's tap target and `selectedLook` are unchanged. The today fill is removed from the cell. Today's number sits on a `primary` circle with `onPrimary` digits, tagged `Modifier.testTag("month-today")`.

- [ ] **Step 1: Write the failing tests.**
  - `MonthCellTest`: `95dp is dots and 96dp is names`; `names show as many as there is room for and count the rest`; `dots show every event up to six and count the rest`; `a done task keeps its row in the summary` (it is drawn faint, as today); `no events gives no rows and no more`.
  - `CalendarScreenTest`, at 1280dp: `a wide month names the day's events` (assert "Standup" and "Planning" appear inside the month grid, not only in the day list); `a day with more than fit says "+2"`.
  - At 390dp: `a phone month draws one dot per event and no names` (no event name is in the grid; count the dots by tag `month-dot` on a day with three events, equal 3).
  - `today is a filled number, not a filled cell`: `captureToImage` of today's cell. The pixel at the cell's top-left corner is the page colour. The pixel at the centre of `month-today` is `primary`.
  - `the selected day takes selectedLook, and today stays unfilled when it is selected`.
  - `a selected other day and today are told apart without colour`: today's number carries the `stateDescription` "Today" so it does not rely on fill.
- [ ] **Step 2: Run them.** Expected: FAIL (dots and the cell fill exist today).
- [ ] **Step 3: Implement.** Measure the cell with `BoxWithConstraints` per cell. A name is one line, `labelSmall`, a 3dp bar in the entry's colour on its left, truncated. Remove `rest = ... surfaceVariant` for today.
- [ ] **Step 4: Run them.** Expected: PASS, in light and dark.
- [ ] **Step 5: Commit** `feat: name events in wide month cells and fill only today's number`

**Testing standard:** 2 (the month and the day list agree), 7 (width only; no flag), 8 (PIT on `cellStyle`, `cellSummary`).

### Task 7.3: One add button

**Spec bullet:** one add button, not two. Same in Tasks.

**Files:**
- Modify: `ui/screens/CalendarScreen.kt` (`dayPane` header, `TasksView`)
- Test: `desktopTest/ui/CalendarScreenTest.kt`

**Interfaces:**
- Consumes: the existing `FloatingActionButton` (the one main action). Calendar keeps "New event". Tasks keeps "Add task", which opens the full form.
- Produces: `TasksView` loses `onAdd`, `onMore` and its `adding`, `name`, `note`, `due`, `cal` quick-add state. `CalendarScreen.addTask` goes too. `CalendarRepo.addTask` stays (Orrery and the message dialog use it).

- [ ] **Step 1: Write the failing tests.**
  - `one control makes a new event` (`onAllNodesWithContentDescription("New event").size == 1`, at 390dp and 1280dp).
  - `Tasks has one add control, and it opens the full form with the name focused`.
  - Rewrite (with the reason "the inline row is gone, the form is the one way in"): `a task added in the list goes to the ship, due when asked` and `opened for its tasks, the screen is the task list, and a task is added there` now add through the form and assert the same request body.
  - Existing `[0]` on "New event" in the tests stays valid; change it to a single-node query so a second button fails the build again.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement** by deleting the header "+" in `dayPane` and the Tasks header "+" with its inline row.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: keep one add button in Calendar and in Tasks`

**Testing standard:** 1 (the new event and task reach the ship with the same body), 4 (a refused add is said, as `a save the ship refuses still says the ship did not take it`), 5 (kept: the write is `repo.addTask`).

### Task 7.4: Month and Week as a visible switch

**Spec bullet:** Month and Week become a visible switch.

**Files:**
- Create: `ui/ViewSwitch.kt`
- Modify: `ui/screens/CalendarScreen.kt` (`monthSteps`)
- Test: `desktopTest/ui/ViewSwitchTest.kt`, `desktopTest/ui/CalendarScreenTest.kt`, `DESIGN.md`

**Interfaces:**
- Produces: `@Composable fun ViewSwitch(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier)`: joined `ChoiceButton`s, the chosen one with `selectedLook`, each exposing `selected` to a screen reader. It replaces the "Week"/"Month" text button. It reads and writes `repo.weekView` as today.
- On a phone it sits on its own line under the filter chips. On desktop it sits in the bar beside Today and the arrows.

- [ ] **Step 1: Write the failing tests.**
  - `ViewSwitchTest`: `the chosen option is selected and the other is not`; `tapping the other reports its index`; `each option is at least 48dp high`.
  - `CalendarScreenTest`: `both Month and Week are on screen, Month chosen` (replaces the toggling-label assertions in `the month moves on and back, and Today comes home`); `Week switches the grid and the arrows then step a week`; `the choice survives leaving the screen and coming back` (it is `repo.weekView`).
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them, then the whole `CalendarScreenTest`, `CalendarsDialogTest`, `HomeListTest` and `AppShellTest`'s calendar tests.** Expected: PASS.
- [ ] **Step 5: Mutation.** Run PIT, sandboxed (a read-only worktree, its own `user.home`, classes copied outside it), over `calendar/CalendarColours.kt` and `calendar/MonthCell.kt`. Kill survivors in the 95dp and 96dp boundary, the six-dot cap, and the slot wrap. Say why any other stays.
- [ ] **Step 6: Gap report** in the commit body of the last commit of this proposal: what is covered, and that the touch targets and dot spacing are checked by screenshot at 390, 1000 and 1280dp, light and dark, against the mockup.
- [ ] **Step 7: Commit** `feat: show Month and Week as a switch`

**Testing standard:** 1, 5 (the choice is kept by the repo), 7 (no gate), 8, 9.

---

# Proposal 8: Settings, a list on phones, a steady rhythm

### Task 8.1: One page type, and deep links that cannot miss

**Spec bullet:** settings opened from another screen still land on the right page.

**Files:**
- Create: `ui/screens/SettingsPage.kt`
- Modify: `ui/screens/SettingsScreen.kt` (`SettingsTab` goes, `startOnLocalShip` / `startOnAi` / `startOnOrrery` become `startOn: SettingsPage? = null`), `compose/App.kt`, `androidMain/ui/TalonApp.kt`
- Test: `commonTest/ui/SettingsNavTest.kt`, `desktopTest/ui/SettingsScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Produces:
  - `enum class SettingsPage(val label: String)`: `Appearance, General, Home, Chats, Notifications, Ai ("AI"), Orrery ("Assistant"), Calls, Shortcuts ("Keyboard shortcuts"), Node ("Your node"), Experimental, About`. Same order as today. This is the one place a page is named.
  - `class SettingsNav(visible: List<SettingsPage>, start: SettingsPage?, wide: Boolean)` with `val page: SettingsPage?` (null is the phone's list), `fun open(p)`, `fun back(): Boolean` (true when it went from a page to the list, false when there was nothing to leave), and `fun resolve(): SettingsPage` for the wide layout (the page, else the first visible). A `start` that is not visible (Calls with no calling, Shortcuts on a phone) falls back to the list on a phone and to the first page on a wide window.
  - The shells hold `var settingsStart by remember { mutableStateOf<SettingsPage?>(null) }` in place of the three booleans, and reset it where they reset them now (`LaunchedEffect(showSettings)` and the `onBack`).

- [ ] **Step 1: Write the failing tests.**
  - `SettingsNavTest`: `a phone with no start shows the list`; `a start opens that page on a phone`; `back from a page goes to the list, and back from the list is not taken`; `a wide window resolves to the start, else the first page`; `a start that is hidden falls back (phone: list, wide: first page)`; `opening a page on a wide window does not change the list`.
  - `AppShellTest`, at 390dp and 1280dp, each shell's shared path: `the assistant's key prompt opens Settings on AI`; `the top-up sheet opens Settings on AI with the sheet open`; `Orrery's set-up prompt opens Settings on Assistant`; `the local-ship banner opens Settings on Experimental`; `Settings opened from the menu afterwards opens on the list (phone) or Appearance (wide), not the earlier page`. Assert the page by its heading and, wide, by the rail row being `selected`.
  - `SettingsScreenTest`: `startOn = Ai opens AI`, `startOn = Node opens Your node`; the existing `the way in to the local ship opens the tab it lives on` now passes `startOn = SettingsPage.Experimental`.
- [ ] **Step 2: Run them.** Expected: do not compile.
- [ ] **Step 3: Implement.** Replace the three Boolean params and the `tab` state. Android has no local-ship path, so it passes only Ai and Orrery; both shells use the same enum. Add a `SettingsDeepLinkGuardTest` (source guard, in `desktopTest`) that fails when either shell still declares `settingsStartOn`.
- [ ] **Step 4: Update the tests that pin the old name**, each with its reason: the `settings(startOnLocalShip = ...)` helper in `SettingsScreenTest` takes a `SettingsPage?` now.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `refactor: name Settings pages once so a deep link cannot miss`

**Testing standard:** 1 (end to end through `AppShellTest`), 7 (the Android shell is source-guarded; its device wiring stays untested, say so), 8 (PIT on `SettingsNav`).

### Task 8.2: One heading, one gap, 640dp, and "Your node"

**Spec bullets:** one heading style, one gap, content no wider than 640dp; "Urbit" becomes "Your node".

**Files:**
- Create: `ui/screens/SettingsParts.kt`
- Modify: `ui/screens/SettingsScreen.kt`, `ui/screens/AiSettingsSection.kt`, `DESIGN.md`
- Test: `desktopTest/ui/SettingsRhythmGuardTest.kt`, `desktopTest/ui/SettingsScreenTest.kt`

**Interfaces:**
- Produces:
  - `@Composable fun SettingsHeading(text: String)`: `titleSmall` SemiBold, `accentInk` is not used (a heading is not a link). The one style. The 16 `titleSmall.copy(...)` sites, the three `titleMedium` section headings (`Who can reach you`, `Who can call you`, `Call servers`) and `bodyMedium` pseudo-headings (`Custom themes`) all call it.
  - `@Composable fun SettingsHint(text: String)`: `bodySmall` `onSurfaceVariant`, the caption under a heading.
  - `val SettingsGap = 16.dp` and `Body`'s `verticalArrangement = spacedBy(SettingsGap)`. The 55 `Spacer(Modifier.height(...))` of 4, 8, 12, 16dp are removed, except one `SettingsGap` before a heading that follows a block that has no spacing of its own.
  - The body column is `widthIn(max = 640.dp)` (was 760).

- [ ] **Step 1: Write the failing tests.**
  - `SettingsRhythmGuardTest` (source guard, like `SectionFlagsGuardTest`): `Settings code names a heading only through SettingsHeading` (no `titleSmall.copy(fontWeight` and no `titleMedium` in `SettingsScreen.kt`, `AiSettingsSection.kt`); `no Spacer of a literal height in a Settings body` (allow-list: the About block, with a reason).
  - `SettingsScreenTest`: `every page's content is at most 640dp wide at 1280dp` (loop the rail; read the `Body` root bounds); `no page's first heading is bold on one page and regular on another` (loop the pages, collect the heading nodes' text style weight through a `Modifier.semantics { heading() }` that `SettingsHeading` sets, and assert one weight and one size); `the gap between consecutive headings' blocks is the same on every page` (read bounds of two blocks per page).
  - `the page is called "Your node", and "Urbit" is not a page name`; the intro there no longer begins "Your Groundwire is an instance of the Urbit operating system" and says what the page does for the owner in one sentence.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** `SettingsPage.Node` already carries the label (Task 8.1).
- [ ] **Step 4: Update tests that pin old text.** Any test that taps "Urbit" or reads "Account" (`the login QR generator opens from Account`) takes "Your node", with the reason "the page was renamed".
- [ ] **Step 5: DESIGN.md**: a short "Settings rhythm" paragraph (heading, hint, gap, 640dp).
- [ ] **Step 6: Run them.** Expected: PASS.
- [ ] **Step 7: Commit** `feat: give Settings one heading, one gap and a 640dp column`

**Testing standard:** 2 (every page), 7 (no gate), 9.

### Task 8.3: Built-in and custom themes in one row

**Spec bullet:** built-in and custom themes share one row.

**Files:**
- Modify: `ui/screens/SettingsScreen.kt` (the Appearance page's "Theme" and "Custom themes" blocks)
- Test: `desktopTest/ui/SettingsScreenTest.kt`, `desktopTest/ui/SettingsSyncBootstrapTest.kt`

**Interfaces:**
- Produces: one `FlowRow` headed "Theme": System, Light, Dark, then each custom theme by name, then "New theme". The selected chip is the active custom theme if `themeSettings.activeId != null`, else the mode. Picking a mode calls `themePreference.setMode(mode)` and clears `activeId`; picking a custom theme sets `activeId` and leaves the mode. Edit and Delete show only while a custom theme is active, in a line under the row. The "Built-in" chip goes.

- [ ] **Step 1: Write the failing tests.**
  - `the theme row holds System, Light, Dark and every custom theme together` (one container; assert the five labels share a parent).
  - `choosing Dark while a custom theme is active turns the custom theme off` (`activeId == null`, mode Dark).
  - `choosing a custom theme sets it and leaves the mode`.
  - `Edit and Delete show only for a custom theme`; keep `a new theme saves only when named with good colours, is used, and is deleted` (its taps on "Built-in" become "System").
  - `SettingsSyncBootstrapTest`: `choosing a theme pushes the same theme setting as before, with no new key` (assert the pushed entry's keys and its `schemaVersion` equal the old ones), and `an older theme entry still cannot undo a newer choice`.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: show built-in and custom themes in one row`

**Testing standard:** 2 (the shells' theme follows: assert `TalonTheme` colours after the choice), 3 (sync), 4 (a delete of the active theme still asks first).

### Task 8.4: A list on phones, with each line's value

**Spec bullet:** phones get a list, each line showing its current value. Tap in, back out.

**Files:**
- Create: `ui/screens/SettingsList.kt`
- Modify: `ui/screens/SettingsScreen.kt` (phone branch of the `BoxWithConstraints`, and `SettingsTabRow` goes), `ui/AdaptiveTabRow.kt` only if nothing else uses it (check first; otherwise leave it)
- Test: `commonTest/ui/SettingsValuesTest.kt`, `desktopTest/ui/SettingsListTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `SettingsNav` (8.1), `UiSettings`, `ThemePreference`, `AiSettings.Config`, `HomeLayoutCodec`, `RelaySettings`.
- Produces:
  - `data class SettingsValues(val themeMode: String, val density: String, val font: String, val homeWidgets: Int, val bubbles: Boolean, val quietHours: String?, val aiOn: Boolean, val orreryOn: Boolean, val callPolicy: String?, val twentyFourHour: Boolean, val ship: String?, val experimentalOn: Int, val version: String)`
  - `fun settingsValue(page: SettingsPage, v: SettingsValues): String`: Appearance "Dark, comfortable, system font"; Home "6 widgets" ("1 widget"); Chats "Bubbles" or "Rows"; Notifications "Quiet 10 PM to 7 AM" or "Always on"; AI "Off" or the provider; Assistant "Orrery on" or "Off"; Calls the policy; General "12-hour time" or "24-hour time"; Your node the ship ("~zod", "Not signed in" when null); Experimental "Off" or "2 on"; About the version; Keyboard shortcuts "Desktop shortcuts".
  - `@Composable fun SettingsList(pages, values, onOpen)`: grouped cards of rows (icon from `TalonIcons`, label, value line, chevron), grouping as the mockup: look, assistants, device.
  - On a window under 720dp the screen shows the list, and the page opens under the same header with its own back arrow to the list. The wide layout (rail) is unchanged.

- [ ] **Step 1: Write the failing tests.**
  - `SettingsValuesTest`: one test per page, with the singular ("1 widget"), the empty (no key means "Off"), and quiet hours crossing midnight; `a value never repeats the label`; `an unknown state says nothing rather than a guess` (null ship, no calls).
  - `SettingsListTest` (390dp): `every visible page is a row with its value`; `the list hides Calls where calling is unsupported and Shortcuts on a touch device`; `tapping a row opens the page and Back returns to the list, scroll position kept`; `a page's switches write to the same settings as on desktop` (flip one switch from a page opened from the list; assert `ui.swipeQuotes`); `a changed value shows in the list on return` (change density, back, row says it).
  - `AppShellTest`: with Part B's frame, Settings is a root place (no arrow) on the list and has its own arrow on a page. `Edit menu, from More, opens the menu's settings over Settings` and its "still where it was in Settings" assertion are rewritten for the list (it checks the list row "General" is where Back returns). Reason: "Notifications is no longer a selected tab on a phone".
  - `a deep link from 8.1 opens the page with Back going to the list, not out of Settings`.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** Inside Settings the header's arrow uses `CompositionLocalProvider(LocalNavRoot provides false)` while a page is open, with `onBack = { nav.back() }`. Register `PlatformBackHandler(enabled = nav.page != null) { nav.back() }` inside `SettingsScreen`, which composes after the shell's section handler and so wins. Extend `BackStackGuardTest` with the order check for it.
- [ ] **Step 4: Update the existing tests that tap tabs on a phone width**, each with its reason: any phone-width test that tapped a tab now taps a list row first.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `feat: list Settings on phones with each page's value`

**Testing standard:** 1, 2 (list value and page agree), 7 (system back is `PlatformBackHandler`, which desktop does not run; the pure `SettingsNav.back` carries the test, and the gesture stays untested on device), 8 (PIT on `settingsValue`, `SettingsNav`).

### Task 8.5: Search across settings

**Spec bullet:** search across settings, on both.

**Files:**
- Create: `ui/screens/SettingsIndex.kt`
- Modify: `ui/screens/SettingsScreen.kt` (header), `ui/screens/SettingsList.kt`
- Test: `commonTest/ui/SettingsIndexTest.kt`, `desktopTest/ui/SettingsSearchTest.kt`

**Interfaces:**
- Produces:
  - `data class SettingsEntry(val label: String, val page: SettingsPage, val words: List<String> = emptyList())`
  - `val SETTINGS_INDEX: List<SettingsEntry>`: one per row, switch and section the owner can set, written by hand with the words people use ("dark", "font", "quiet hours", "mute", "login qr").
  - `fun searchSettings(query: String, index: List<SettingsEntry> = SETTINGS_INDEX, visible: Set<SettingsPage>): List<SettingsEntry>`: case-insensitive, matches label or words by word prefix, label matches first, entries on hidden pages dropped, blank query gives empty.
  - A search field in the header: on a phone behind the search icon, on a wide window inline at the right of the title. Results list label and page name; a tap runs `nav.open(page)` (phone) or selects the rail row (wide) and clears the search. Back closes the field before it leaves.

- [ ] **Step 1: Write the failing tests.**
  - `SettingsIndexTest`: `every page has at least one entry`; `every entry's page exists`; `labels are unique within a page`; `"dar" finds Theme on Appearance`; `"quiet" finds the quiet-hours row`; `label matches rank before keyword matches`; `blank gives nothing`; `a hidden page's entries are dropped`; `no match returns empty, and the screen says "Nothing matches"`.
  - `SettingsSearchTest` (390 and 1280dp): `typing a word lists where it is, and a tap lands on that page`; `Back closes the search before leaving Settings`; `search from a deep-linked page works`; and a drift guard `every switch label drawn on a page is in the index` (walk each page, collect `Switch` labels, assert each is an index label or word). It is the guard that stops the index going stale.
- [ ] **Step 2: Run them.** Expected: do not compile.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Mutation.** PIT, sandboxed, over `SettingsNav`, `settingsValue`, `searchSettings`. Kill survivors in the ranking, the midnight quiet-hours text and the singular forms.
- [ ] **Step 6: Run the full suite and `:androidApp:assembleDebug`.** Expected: PASS and BUILD SUCCESSFUL. Screenshots at 390, 1000 and 1280dp, light and dark, against the mockup.
- [ ] **Step 7: Gap report** in the commit body: covered, and that search opens a page and does not scroll to the row.
- [ ] **Step 8: Commit** `feat: search Settings by what you want to change`

**Testing standard:** 1, 2, 7, 8, 9.

---

# Proposal 9: Forms that ask in plain words

### Task 9.1: One dialog order

**Spec bullet:** every dialog: text Cancel, filled main button, red actions kept apart.

**Files:**
- Create: `ui/TalonDialogs.kt`
- Modify: `ui/TalonButtons.kt` (`ConfirmDestructive` is built on `TalonDialog`), every file with a direct `AlertDialog(` except the allow-list, `DESIGN.md`
- Test: `desktopTest/ui/TalonDialogTest.kt`, `desktopTest/ui/DialogOrderGuardTest.kt`

**Interfaces:**
- Produces:
  - `data class DialogAction(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)`
  - `@Composable fun TalonDialog(onDismissRequest: () -> Unit, title: String?, confirm: DialogAction?, modifier: Modifier = Modifier, cancel: DialogAction? = DialogAction("Cancel", onClick = onDismissRequest), danger: DialogAction? = null, secondary: List<DialogAction> = emptyList(), text: (@Composable () -> Unit)? = null)`. Layout, left to right: `danger` (red text, at the start), a gap, `secondary` (text), `cancel` (text), `confirm` (filled `Button`). With no `confirm` there is only Cancel. A destructive confirm (delete, kick) is passed as `danger` with no `confirm`, so the dialog's one filled button is never red.
  - `ConfirmDestructive(title, text, confirm, dismiss, onConfirm, onDismiss)` keeps its signature and its callers: it renders Cancel and the red `danger`, apart.

- [ ] **Step 1: Write the failing tests.**
  - `TalonDialogTest`: `Cancel is text, the main button is filled` (compare the nodes' background pixels with `captureToImage`: Cancel has the dialog surface colour, main has `primary`); `Cancel sits left of the main button`; `a danger action is at the start, at least 24dp from Cancel, and red`; `a dialog has at most one filled button`; `Cancel always closes it and calls only onDismissRequest`; `a disabled main button is shown disabled and not clickable`; `at 1.5 times text size no label is cut`; `Esc closes it on desktop`.
  - `DialogOrderGuardTest` (source guard): `app code opens dialogs through TalonDialog` (no `AlertDialog(` outside `TalonDialogs.kt`), with an allow-list of files that belong to part E (invites, moderation, orrery, assistant, calls). A second test fails if an allow-listed file no longer has a direct `AlertDialog(`, so part E removes its names as it migrates.
- [ ] **Step 2: Run them.** Expected: do not compile.
- [ ] **Step 3: Implement the wrapper** over Material's `AlertDialog` with the whole row in `confirmButton` and an empty `dismissButton`, so that Material's own arrangement cannot reorder it.
- [ ] **Step 4: Migrate every direct `AlertDialog(` outside the allow-list**, in this order, running the file's own test after each group: (a) `CalendarScreen` (the entry editor, the calendars dialog, the share dialogs), `MessageToCalendar`, `ClockTimeButton`; (b) `GroupAdminScreen`, `GroupInfoPane`, `GroupHomeScreen`; (c) `SettingsScreen`, `AiSettingsSection`, `McpUi`, `StickersUi`, `NotificationSetupDialog`, `BugReport`; (d) notes, notebook, gallery, bookmarks, mail, search, status, location, and every other file the guard names. Rule for a dialog with extra choices: a destructive choice is `danger`; other non-main choices are `secondary`; only one is `confirm`. The calendar editor's "Skip this one" is `secondary` and "Delete series" is `danger`.
- [ ] **Step 5: Update tests that pin old behaviour**, each with its reason: any test that clicked a dismiss `TextButton` by position now clicks "Cancel" by text; dialogs that had two `TextButton`s as confirm and dismiss keep their texts.
- [ ] **Step 6: DESIGN.md** gets a "Dialogs" paragraph with the order.
- [ ] **Step 7: Run the migrated files' tests and the guard.** Expected: PASS.
- [ ] **Step 8: Commit** `feat: give every dialog the same button order`

**Testing standard:** 1 (a dialog's action still does what it did, kept by each screen's own test), 4 (a refusal inside a dialog still keeps it open, as `a channel the ship refuses says why in the dialog, which stays`), 7 (no gate), 8 (PIT on nothing pure here; say so).

### Task 9.2: Fields never wider than 640dp

**Spec bullet:** fields never wider than 640dp.

**Files:**
- Create: `ui/FormWidth.kt`
- Modify: `ui/screens/ProfileEditScreen.kt`, `ui/screens/MailComposer.kt`, `ui/screens/NotebookComposeScreen.kt`, `ui/screens/GalleryComposeScreen.kt`, `ui/screens/MailOrganise.kt`, `ui/screens/ContactsScreen.kt`, `ui/screens/LoopsScreen.kt`, `ui/screens/NewDmScreen.kt`, and the group settings page in 9.4
- Test: `desktopTest/ui/FormWidthTest.kt`

**Interfaces:**
- Produces: `val FORM_MAX_WIDTH = 640.dp` and `fun Modifier.formWidth(): Modifier = fillMaxWidth().widthIn(max = FORM_MAX_WIDTH)`. A form's column uses `Modifier.formWidth().align(Alignment.CenterHorizontally)` wrapper in a full-width scroll container, so the scrollbar stays at the window's edge. Every field in one form shares the one column, so "same width within a form" holds.

- [ ] **Step 1: Write the failing tests.** `FormWidthTest`, at 1280dp: `the profile editor's fields are at most 640dp and equal`; `the mail composer's To, Subject and body are at most 640dp and equal`; `the notebook and gallery composers are`; `at 390dp a field fills the window less its padding`. Each reads the bounds of every `TextField` node on screen.
- [ ] **Step 2: Run them.** Expected: FAIL (fields run over 1000dp today).
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them, with each screen's own test.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: stop form fields at 640dp`

**Testing standard:** 2 (every form that has fields), 7 (width only).

### Task 9.3: A picture picker that leads with Upload

**Spec bullet:** pictures are picked or uploaded. Pasting a link moves inside the picker.

**Files:**
- Create: `ui/PicturePickerSheet.kt`
- Test: `desktopTest/ui/PicturePickerSheetTest.kt`

**Interfaces:**
- Consumes: `ModalBottomSheet` (`TalonSheets.kt`), `rememberImagePicker()`, `PickedImage`.
- Produces: `@Composable fun PicturePickerSheet(title: String, current: String, upload: suspend (PickedImage) -> String, onPick: (String) -> Unit, onDismiss: () -> Unit)`. Rows: "Upload a picture" (runs the platform picker then `upload`, shows progress, then `onPick(url)`), "Use a link or #RRGGBB" (a field that opens inline, with a "Use" button, accepts a URL or a six-digit colour and says what it refused), "Remove" (only when `current` is not blank, `onPick("")`). A failed pick or upload is said inside the sheet in plain words and the sheet stays.
- `fun pictureValueProblem(text: String): String?` is pure: null for blank, `http(s)` URLs and `#rrggbb`; else a plain-words problem.

- [ ] **Step 1: Write the failing tests.** `PicturePickerSheetTest`: `Upload leads and the link field starts closed`; `a link is used only when it is a web address or a six-digit colour` (and the problem text for "kitten" says what is accepted); `an upload that fails is said in the sheet and nothing is picked`; `a successful upload hands back the url once`; `Remove shows only when there is a picture`; `the sheet closes on Esc and on a tap outside`. Pure cases for `pictureValueProblem` in `commonTest/ui/PicturePickerTest.kt`.
- [ ] **Step 2: Run them.** Expected: do not compile.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: pick a picture by upload first, with a link as the second way`

**Testing standard:** 4 (failure said), 7 (the platform picker itself, `rememberImagePicker`, is an `expect`: tests inject `upload` and a fake picked image; the OS file chooser stays untested), 8 (PIT on `pictureValueProblem`).

### Task 9.4: Group settings, a short page

**Spec bullet:** group settings becomes a short page: picture, name, about, then rows that open the rest.

**Files:**
- Modify: `ui/screens/GroupAdminScreen.kt` (`AdminBody` splits into `GroupSettingsHome` and one function per sub-page), `ui/screens/GroupInfoPane.kt` only if it names the old heading
- Create: `ui/screens/GroupSettingsRows.kt` (the pure summaries)
- Test: `commonTest/ui/GroupSettingsRowsTest.kt`, `desktopTest/ui/GroupAdminScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Produces:
  - `enum class GroupAdminPage { Channels, Members, Invite, Requests, Banned, PartyLine, Disappearing }`.
  - `fun channelsSummary(titles: List<String>, show: Int = 2): String` ("General, Seed swap and 2 more"), `fun membersSummary(members: Int, invited: Int): String` ("24 people, 2 invited"), `fun requestsSummary(ships: List<String>): String` ("~x wants to join", "3 want to join", "None"), `fun bannedSummary(n: Int): String`.
  - The main page, for an admin: the group's picture (avatar-size preview with "Change picture", from 9.3), the cover with "Change cover", Name, About, Save, then one card of rows: Channels, Members, Invite, Requests (with the count badge from `MenuBadges`' style when above 0), Party line (where calling is supported), Disappearing messages, Banned. A member sees Name and About read-only and only Members and the party line's state.
  - The page state is `var page by remember { mutableStateOf<GroupAdminPage?>(null) }` in the screen, with `PlatformBackHandler(enabled = page != null) { page = null }`. The draft fields (`title`, `description`, `image`, `cover`) live above the page switch so they survive it.
  - Save runs on `repo.carry { ... }` so leaving mid-save still writes. Where the screen is already gone, the refusal is kept by the repo for the next opening, as the Calendar does, or at least not lost silently: say which in the test.
  - Section headings read "Name and picture" no more; the page is headed with the group's name, as now.

- [ ] **Step 1: Write the failing tests.**
  - `GroupSettingsRowsTest`: summaries for 0, 1, 2, 3 and 5 channels; 1 and many members; 0, 1, many requests; the banned singular.
  - `GroupAdminScreenTest`: `an admin's page shows picture, name and about, and rows for the rest, and none of the old long page` (assert "Image URL or #RRGGBB" and "Metadata" are gone and "Channels", "Members", "Requests" are rows); `a row opens its page, and Back returns with the draft kept` (type a name, open Channels, back, the name is still typed and Save is enabled); `the system back leaves a page before the screen` (guard test below); `a member sees no Save, no Invite, no Banned`; `Requests shows its count on the row and opens the list with Accept and Deny`; `saving the metadata sends the new title` keeps its exact body, and a second test pins the body for a changed picture (`FakeShip.requests`); `a refused save says so in plain words and keeps the draft`; `leaving during a save still finishes it` (real time, the screen disposed mid-request, assert the request completes on the repo); `an upload that fails is said and the old picture stays`.
  - Existing tests that open a section now begin with the row: `accepting a request lets them in by name`, `denying a request`, `a ban is lifted by name`, `revoking takes back a link invite`, `an invite goes to the ship typed`, `the group's party line is switched on`, `a line is opened to listeners`, `listening on, a link is asked for`, `the group chooses its own server`, `a line's gates are asked of its host`, `fuzzy filtering members finds a ship past the first page`, `filtering a large banned list`, the channel tests (`withChannels` group) and the disappearing messages tests. Each gets a one-line helper `open(page)` and keeps its assertions. Reason: the section is now one tap in.
  - `AppShellTest`: `Moderation, from a group's page (part B), opens the short settings page, and Back goes to the group`.
  - `BackStackGuardTest`: `the group settings handler is registered inside GroupAdminScreen after the shell's`.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** Each sub-page is the existing section body moved as it is, under its own heading, in the 640dp column of 9.2. The existing optimistic updates, the 500ms refresh and the error banner stay exactly where they are.
- [ ] **Step 4: Run them, including `GroupInfoPaneTest`, `GroupAdminListScreenTest`.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: make group settings a short page with rows that open the rest`

**Testing standard:** 1, 2 (the Requests count on the row and on the list agree; the picture shows on the group card after a save, in `GroupHomeScreenTest`), 4, 5, 6 (the update body pinned against the ship app's own parser source, as the existing metadata test does), 7 (back handler by source guard plus the pure `GroupAdminPage` flow), 8 (PIT on the summaries).

### Task 9.5: New event, with start and end times and the rest folded away

**Spec bullet:** new event: start and end times, with zone and reminders folded away.

**Files:**
- Create: `calendar/EventTimes.kt`, `ui/MoreRow.kt`
- Modify: `ui/screens/CalendarScreen.kt` (`EventEditor`), `ui/screens/MessageToCalendar.kt`, `ui/ClockTimeButton.kt` (a `twentyFourHour` parameter), `DESIGN.md`
- Test: `commonTest/calendar/EventTimesTest.kt`, `desktopTest/ui/CalendarScreenTest.kt`, `desktopTest/ui/MessageToCalendarDialogTest.kt`

**Interfaces:**
- Produces:
  - `fun endMinute(start: Int, durMin: Int): Int` (the clock time, wrapping at midnight), `fun endDayOffset(start: Int, durMin: Int): Int`, `fun durationFor(start: Int, end: Int): Int` (an end before the start is the next day; equal is zero).
  - `@Composable fun MoreRow(label: String, summary: String?, open: Boolean, onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit)`: a row with a chevron that unfolds `content`, `summary` shown while folded.
  - The editor's timed layout, top to bottom: Name, kind switch, Date / Starts / Ends in one row (Starts and Ends are `ClockTimeButton`s), Repeats, Calendar, Where, then "Time zone, reminders, guests" as a `MoreRow`, then Note, Tags, Colour. The "Minutes" field is gone. Changing Starts moves Ends with it (the length is kept). Changing Ends sets the length with `durationFor`. The length is changed in no other way, so an event of 50 hours edited by name only keeps `durMin`.
  - The fold opens by itself for an existing event that has a zone, a reminder, guests or a video call, and for a refusal that is about its content (an unknown zone). A new event starts folded and its summary reads, for example, "Reminder 10 min before".
  - All-day, yearly-date and task forms keep their own fields (Days, Due) and fold the same row where it applies.

- [ ] **Step 1: Write the failing tests.**
  - `EventTimesTest`: `ends one hour after a 9:00 start`; `an end past midnight is the next day, offset 1`; `a 50 hour length ends at 11:00 two days on`; `equal start and end is zero`; `moving the start keeps the length`; `an end before the start is the next day`.
  - `CalendarScreenTest`: `a new event shows Starts and Ends, and no "Minutes"`; `zone and reminders are folded until opened`; `the fold's summary says what is set`; `an existing event with a reminder opens with it unfolded`; `a zone the calendar does not know opens the fold and says so`; `a new event goes to the ship with the start, the length from the end, and what was typed` (exact body, rule 6; adapts `a new event goes to the ship with what was typed, and Cancel sends nothing`); `an event of 50 hours edited by name only is sent with the same length`; `an end before the start is sent as the next day`; `the reminder tests still pass once opened` (`an event's reminders show on its row and in its details, and a new one can have one`, `an edit that leaves the reminders alone sends none`, `an edit to the reminders sends the whole list, keeping a kind this app does not edit`, `this one only takes the series' reminders with it`: each opens the fold first, with the reason "the reminders are folded away now"); `Cancel closes it and sends nothing`; `a dismiss closes the editor only while nothing was written in it` includes a changed End.
  - `MessageToCalendarDialogTest`: `the message dialog shows Starts and Ends too`, and `an event starts at the next hour, an hour long, today` still holds (Ends is one hour after Starts).
  - `leaving midway`: `a save and then leaving the screen still finishes` (the write is `CalendarRepo`'s, so the test uses real time as `a task edit is in the task list at Save` does).
  - `the form's fields are one width, at most 640dp` at 1280dp (reuse `formWidth` where the editor is a screen; the dialog's own width is checked in 9.1).
- [ ] **Step 2: Run them.** Expected: do not compile.
- [ ] **Step 3: Implement.** The zone text, reminder and guest state stay hoisted in `EventEditor`, so folding never loses what was typed.
- [ ] **Step 4: Run them, then the whole calendar test set.** Expected: PASS.
- [ ] **Step 5: Mutation.** PIT, sandboxed, over `EventTimes`, `channelsSummary`, `membersSummary`, `requestsSummary`, `pictureValueProblem`. Kill survivors in the midnight wrap and the 50 hour case.
- [ ] **Step 6: Run the full suite and `:androidApp:assembleDebug`.** Expected: PASS and BUILD SUCCESSFUL. Screenshots at 390 and 1280dp, light and dark, of group settings, the New event dialog and one dialog of each kind, against the mockup.
- [ ] **Step 7: Gap report** in the commit body: covered, and that PIT does not cover composables, so the folds and dialogs rest on the UI tests and the screenshots.
- [ ] **Step 8: Commit** `feat: ask for an event's start and end, and fold away zone and reminders`

**Testing standard:** 1, 4 (a save while the ship is down still comes back with the change to try again: existing test kept), 5, 6, 7, 8, 9.

---

# Rulings

- **Fallback colours are primary, secondary, tertiary, in the ship's order, derived and never written.** Why: the spec says "from the theme" and "no colour picker"; a write would also sync a choice nobody made. Cost if wrong: a calendar's colour shifts when an earlier colourless one is added or removed; a later setting to pin it would need a new synced field.
- **Names or dots is decided by cell width (96dp), not by platform.** Why: a 1000dp phone landscape has room, a narrow desktop pane does not. Cost: a tablet in a narrow split shows dots; one number to change.
- **Dots cap at six, then "+N".** Why: eight dots do not fit a 48dp cell. Cost: a very busy day undercounts by sight; the day list is exact.
- **The floating button is the one add control in Calendar and Tasks, and Tasks' inline quick-add is removed.** Why: "one add button, not two" and the mockup shows the floating one. Cost: adding a task is one tap more than typing in the inline row; the form opens with the name focused to make up for it.
- **Month/Week is two joined `ChoiceButton`s, not Material's segmented control.** Why: `ChoiceButton` already has the selected look and semantics. Cost: none beyond a later swap.
- **`SettingsPage` is one public enum, and the three `startOn*` booleans are removed.** Why: a deep link can then only name a page that exists, in both shells. Cost: every caller changes at once; a missed one fails to compile.
- **The phone list shows below 720dp, the rail's own threshold.** Why: one threshold, no third layout. Cost: a 700dp tablet gets the list.
- **A phone deep link lands on the page, and Back goes to the list first.** Why: the list is where Settings is rooted. Cost: one extra Back to leave from the assistant's key prompt; the alternative leaves the owner unable to see the neighbouring pages.
- **Your node's value is the ship's name only.** Why: Settings does not know connection state, and wiring it in is a new dependency. Cost: no "connected" word, as the mockup has it.
- **Search opens the page, not the row.** Why: scrolling to a row means an anchor in 3000 lines of one composable. Cost: the owner finds the row on the page; the drift guard keeps the index honest.
- **Picking a mode clears the custom theme; picking a custom theme leaves the mode.** Why: that is what the two stored values already mean. Cost: none; no new synced field, so no new schema version.
- **Group settings pages inside its own screen, with no new section flag.** Why: the screen is already one section; inner pages are not drawer destinations. Cost: none, but the back handler must be inside the screen (tested).
- **Group Save moves to `repo.carry`.** Why: testing standard 5, a write must not die with the screen. Cost: a refusal after leaving is not shown on that screen; the repo keeps it or the test says it is lost, whichever the implementer finds (decide at 9.4 and record it).
- **The picture picker keeps "#RRGGBB" inside the link field.** Why: groups already store a colour in the image field and removing it would break them. Cost: none.
- **An end before the start means the next day; equal means zero length.** Why: overnight events existed through Minutes. Cost: a typo of AM for PM makes a 20 hour event; the Ends button says "next day" so it is visible.
- **The fold holds zone, reminders, guests and the video call.** Why: the mockup's line is "Time zone, reminder, guests"; the call sits with guests. Cost: Note, Tags and Colour stay below it, so the form is shorter but not as short as it could be.
- **Dialogs: a destructive confirm is `danger` with no filled button.** Why: one filled button per dialog and it is never red. Cost: the delete dialogs have no filled button; an owner might expect one.
- **Part E's dialog files are on an allow-list the guard shrinks.** Why: part E redesigns those screens in parallel and would conflict. Cost: those dialogs are in the old order until part E lands; the guard fails if it is forgotten.
- **The form column is 640dp, Settings too (was 760).** Why: the spec says 640 for fields and for Settings content. Cost: wide, dense Settings pages (Home layout) wrap earlier.

# Conflicts and Known Limits

- Part E touches `GroupAdminListScreen`, `GroupInvitesScreen`, `InviteToGroupDialog`, `OrreryActionDialog`, `AssistantScreen`, `AssistantUi` and the call files. This part leaves their dialogs (allow-list) and does not touch Moderation's list. `GroupAdminScreen` is this part's: part E's "Moderation lists what is waiting first" works on the list, and the new Requests row here gives them the count.
- Part C edits `DmListScreen` and `DmChatScreen`, which hold four dialogs each. Task 9.1 migrates only their `AlertDialog(` blocks, so the conflict is small and mechanical.
- Part B's `SidebarSettingsScreen` ("Edit menu") and the row in General stay as they are. The About page and `AiSettingsSection` change only in headings (8.2).
- Part F's notebook and gallery cover-image fix should call `PicturePickerSheet` from 9.3.
- Not covered by any test here: the Android system back gesture and the OS file chooser (device wiring), and pixel-level looks beyond the sampled points, which the screenshots at 390, 1000 and 1280dp check by eye.
