# Design Review, Part C: Home and Chat Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Tasks are labelled by proposal (4.x, 5.x, 6.x). A different engineer can build each proposal alone, in order, because no proposal needs another's code.

**Goal:** Make Home open on what the owner needs today, make the chat list scan the same way for groups as for DMs, and make a chat say who it is with and offer one menu order.

**Architecture:** Home keeps its 12-column grid and its stored arrangement. Only the default arrangement, the phone's stacking, the Today and Needs you widgets change. Needs you answers through `OrreryRepo.answer`, the same call the Actions page makes, so every screen reads one list. The group card takes the DM row's shape. The DM header gets one identity block. The desktop message menu is built from one ordered list of sections that the chat and the thread both draw.

**Tech Stack:** Kotlin, Compose Multiplatform, Material 3, kotlin.test, Compose UI tests on desktop, `FakeShip`.

**Spec:** the design review of 2026-12-22, proposals 4, 5 and 6 (approved, no changes). Parts A and B are the base of this branch: `accentInk`, `selectedLook`, `NotificationBadge`, `AppFrame`, `LocalNavRoot` and the sidebar already exist.

## Spec coverage

| Spec bullet | Task |
| --- | --- |
| 4: new default order Today, Needs you, Chat, Mail; dial a small card that can be made big | 4.1 |
| 4: widgets, sizes, drag-to-arrange stay; an existing arrangement is untouched | 4.1, 4.2 |
| 4: phones stack every widget full width | 4.2 |
| 4: Today mixes events and tasks with a line at the current time | 4.3 |
| 4: Orrery suggestions can be answered on Home ("suggested by Orrery") | 4.4 |
| 5: name gets the first line, time at the right | 5.1, 5.2 |
| 5: unread count under the time, same column | 5.1 |
| 5: "N channels" on the last line next to what is new | 5.1 |
| 5: still cards, tap anywhere to unfold, no pills, no faces | 5.1 (kept, pinned) |
| 5: the tab stops repeating the count Unread shows | 5.2 |
| 5: 240dp group name squeezed out by badge and "N channels" | 5.1 |
| 5: folder strip starts scrolled, showing "ead" | 5.3 |
| 6: header shows picture, address, status; tap opens profile | 6.1 |
| 6: desktop menu takes the phone's order | 6.2 |
| 6: Report and Delete last, under their own line | 6.2 |
| 6: reaction row on one line | 6.3 |
| 6: phone menu not changed | 6.2 (pinned) |

## Global Constraints

- The stored arrangement is never rewritten. `HOME_LAYOUT_VERSION` stays 5. `HomeLayoutCodec.decode` of any non-blank, parseable string with widgets returns what it returns today. Only a blank, corrupt or empty store reads as `HomeLayout.DEFAULT`, so only `DEFAULT` changes. No code path writes `DEFAULT` to the store; keep it that way.
- Stacking on a phone is a drawing rule. It never writes the layout. Arranging from a stacked page cannot move a widget, so a phone can never flatten a desktop arrangement.
- `HomeWidgetKind` constant names are stored text. `NEEDS` stays `NEEDS` whatever it is called on screen.
- Answering an Orrery suggestion calls `OrreryRepo.answer(id, status)`. Home adds no second path, no local list and no scope of its own for the write.
- The group card stays a card, tapped anywhere to unfold, with no pills and no faces. The folder tabs All and Unread stay.
- No new colour, no new setting, no new synced entry, no new dependency. Palette hexes stay in `Theme.kt`. Accent text uses `accentInk`, selection uses `selectedLook`.
- A message in a thread does what a message in the chat does. The menu's order and the reaction row are shared composables that `MessageActionMenu` and `ThreadActionMenu` both call. The phone's `TouchMenu` branches are not edited.
- Common code only (no `java.*`, no `String.format`). No capability flag is added: nothing here is platform specific. The one platform wiring is each shell passing Home's new parameters, and `HomeScreenTest` and `AppShellTest` cover the desktop shell. The Android shell's wiring stays untested on a device, and Task 4.4 says so in its gap report.
- Commits use the nisfeb identity, local only, no AI attribution, no scope, subject at most 72 characters, hook never bypassed. Pushing needs the owner's go. Do not edit `gradle.properties`. Run Gradle through the gate.
- Prose in code comments and docs: no em-dashes, short sentences.

## Review Focus

1. An owner with a stored arrangement sees no change at all, at any width. A page saved from the old default is still the old default. (Tasks 4.1, 4.2)
2. A phone opened, edited and closed leaves the stored layout byte for byte as it was. (Task 4.2)
3. Approve on Home when the ship refuses or does not answer: the row is back, the reason is on Home, and the Actions page, the badge and Home agree. (Task 4.4)
4. Tap Approve and leave Home at once: the write still reaches the ship. (Task 4.4)
5. A group name is never squeezed by its badge or its channel count, at 240dp and at 1280dp with the info pane open. (Task 5.1)
6. The folder strip never starts scrolled when Unread arrives late. (Task 5.3)
7. The chat menu and the thread menu agree in order, and Report and Delete are last in both. (Task 6.2)
8. The phone menu is byte for byte what it was. (Task 6.2)

Paths below are under `composeApp/src/commonMain/kotlin/io/nisfeb/talon/` unless they name a source set. Tests are under `composeApp/src/<set>/kotlin/io/nisfeb/talon/`.

---

## Proposal 4: Home, today first

### Task 4.1: The default arrangement, and the names

**Files:**
- Modify: `ui/HomeLayout.kt` (`HomeLayout.DEFAULT` only), `ui/screens/HomeScreen.kt` (`title(kind)` and the New panel's heading and empty line)
- Test: `commonTest/ui/HomeLayoutTest.kt`, `desktopTest/ui/HomeScreenTest.kt`, `desktopTest/ui/SettingsScreenTest.kt`

**Interfaces:**
- Consumes: `HomeLayout`, `HomeLayoutCodec`, `overlaps`.
- Produces: the new `DEFAULT`. No new type. `title(HomeWidgetKind.NEEDS)` reads "Needs you". The panel's empty line reads "Nothing needs you."

New default, in columns and row units (Ruling 1): Today (CALENDAR) col 0, row 0, span 6, rows 14. Needs you (NEEDS) col 6, row 0, span 6, rows 7, count 5. Chat (MESSAGES) col 6, row 7, span 6, rows 6, count 5. Mail (MAIL) col 6, row 13, span 6, rows 5, count 5. The dial (CLOCK) col 0, row 14, span 6, rows 4. Assistant col 0, row 18, span 3, rows 3. Status hidden at col 6, row 18, span 6, rows 4. Reading order by row then column is Today, Needs you, Chat, Mail, Dial, Assistant, which is what Task 4.2 stacks.

- [ ] **Step 1: Write the failing tests.**
  - `HomeLayoutTest`: `the default reads Today, Needs you, Chat, Mail, then the dial`. Assert `DEFAULT.shown.sortedBy(row, col).map { it.kind }` starts `CALENDAR, NEEDS, MESSAGES, MAIL, CLOCK`. Assert Today is at col 0 row 0.
  - `HomeLayoutTest`: `the dial in the default is a card, and can still be made big`. Assert `DEFAULT[CLOCK].rows` is at most 5, and `DEFAULT.with(DEFAULT[CLOCK].copy(rows = 12))[CLOCK].rows == 12`. Assert `dialSizeFor(12) > dialSizeFor(DEFAULT[CLOCK].rows)`.
  - `HomeLayoutTest`: `the default has no overlaps and survives a round trip`. Assert no pair of shown widgets overlaps, and `decode(encode(DEFAULT)).widgets == DEFAULT.widgets`.
  - `HomeLayoutTest`: `a page stored from the old default is still the old default`. Put the old default's JSON, a literal copied from the current `encode(DEFAULT)` before this change, in the test. Assert `decode(literal)` has CLOCK at col 0, row 0, span 5, rows 9 and MESSAGES at col 5, row 0, and equals what `decode` returned before (pin every widget's col, row, span, rows, visible, count).
  - `HomeLayoutTest`: `every older version still reads as it did`. Re-use the existing v1, v3 and v4 literals and assert they still decode to the same coordinates (the existing tests stay green and are not edited).
  - `HomeLayoutTest`: `a blank or corrupt store reads as the new default`. Assert `decode("") == DEFAULT` and `decode("{not json") == DEFAULT`.
  - `HomeScreenTest`: `a page with nothing stored opens on Today and Needs you` (promise, end to end through `HomeScreen` with `HomeLayout.DEFAULT`). Assert the Today heading's top is above the Needs you heading's top is above the Chat heading's top is above the Mail heading's top is above the dial's, and that Today is at the page's left edge.
  - `HomeScreenTest`: `a page arranged before this change opens as it was`. Pass `layout = decode(oldDefaultLiteral)`. Assert the dial's heading-free node is at the top left and Today is below it, as before.
  - `HomeScreenTest`: the widget is called "Needs you", its empty line is "Nothing needs you.", and the old `New` heading is gone. Update the existing `what is new holds the unread and the invitations` assertions that read "New" or "Nothing new." and say why in the commit body.
  - `SettingsScreenTest`: `the Home list in Settings names the widget Needs you`. Assert the row text.
  - Testing standard: promise end to end (HomeScreenTest); every screen that shows it (Settings lists the same names); sync does not apply because `homeLayout` is a per-device setting that no sync entry carries (assert by grep in the commit body); failure does not apply; wire and platform gates do not apply.
- [ ] **Step 2: Run them.** Expected: FAIL on order and on the names.
- [ ] **Step 3: Implement.** Change `DEFAULT` and `title`. Do not touch `migrate`, `complete`, `withNeeds` or the version. Add a comment above `DEFAULT` that says a stored layout never reads it.
- [ ] **Step 4: Run them.** Expected: PASS, with the whole `HomeLayoutTest` and `HomeScreenTest` classes green.
- [ ] **Step 5: Commit** `feat: open Home on Today and what needs you`

### Task 4.2: Phones stack every widget full width

**Files:**
- Modify: `ui/HomeLayout.kt` (two pure helpers), `ui/screens/HomeScreen.kt` (`HomeGrid`, the edit overlay, the guides)
- Test: `commonTest/ui/HomeStackTest.kt`, `desktopTest/ui/HomeScreenTest.kt`

**Interfaces:**
- Consumes: `HomeWidget`, `HOME_ROW_UNIT_DP`.
- Produces:
  - `const val HOME_STACK_BELOW_DP = 600`
  - `fun homeStacks(widthDp: Float): Boolean`, true below the breakpoint.
  - `fun stackedOrder(widgets: List<HomeWidget>): List<HomeWidget>`: the shown ones by row, then column, then kind. Each gets `col = 0`, `span = HOME_COLUMNS`, and `row` set so each starts where the one before ended. `rows` is kept. A square widget (the assistant) keeps its square size at the left. The stored widgets are not changed: it returns copies.

- [ ] **Step 1: Write the failing tests.**
  - `HomeStackTest`: `a width under 600dp stacks, 600dp and over does not`. Assert `homeStacks(599f)`, not `homeStacks(600f)`, not `homeStacks(1280f)`.
  - `HomeStackTest`: `stacking is reading order, one column, no gaps and no overlaps`. Feed the new `DEFAULT`. Assert kinds in order, every `span == HOME_COLUMNS`, every `col == 0`, each `row` equals the previous `row + rows`, and no pair overlaps.
  - `HomeStackTest`: `stacking does not change what is stored`. Assert the input list is equal after the call, and a widget switched off is not in the output.
  - `HomeStackTest`: `an arrangement with overlaps stacks without them`. Two widgets at the same place come out one after the other, in kind order.
  - `HomeScreenTest`: `at phone width every widget is as wide as the page, in order` (width 390dp via `Modifier.width`). Assert each shown widget's panel has the same left and right edge as the greeting row's content box, and tops increase in the order Today, Needs you, Chat, Mail.
  - `HomeScreenTest`: `at phone width the heading "Today" is on one line`. Assert the node's bounds are one text line high (no wrap: height below 1.5 times the label's single-line height measured at 1280dp).
  - `HomeScreenTest`: `a phone reads the arrangement a desktop made, and writes nothing`. Pass a stored arrangement with the mail widget at col 6. Compose at 390dp, long-press, tap a widget's remove, press Done. Assert `onLayoutChanged` was called only for the removal and that the other widgets' col, row, span and rows in that call equal the input's (nothing flattened).
  - `HomeScreenTest`: `arranging on a phone offers remove and no grips`. Assert after a long press that the remove buttons are present and that no drag or resize handle exists (by their content descriptions as `ResizeHandles` sets them).
  - `HomeScreenTest`: `at desktop width nothing changed`. The existing grid tests stay green and are not edited.
  - Testing standard: promise (phone width test); every screen that shows it (Settings' Home list reads the stored layout, unchanged: assert in `SettingsScreenTest` that the same stored string gives the same rows at both widths); failure and sync do not apply; leaving midway: a drag cut off by rotation to phone width ends with `drag = null` and the stored layout as it was (assert no `onLayoutChanged` after the width change); platform gate: the breakpoint is `homeStacks` in `commonTest`.
- [ ] **Step 2: Run them.** Expected: they do not compile (helpers) and the width tests FAIL.
- [ ] **Step 3: Implement.** In `HomeGrid`, when `homeStacks(maxWidth)` use `stackedOrder` for placement and measure each cell as the page width by `rows * unit - gap`. Keep the square rule. Draw no guides and show no grips while stacked. The comment in `HomeScreen` that says a narrow window already stacks is now true: leave it and point it at `stackedOrder`. `real` (the stored widget) is still what an edit writes to, which is how the page keeps desktop positions.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: stack Home's widgets full width on a phone`

### Task 4.3: Today mixes events and tasks, with a line at the current time

**Files:**
- Modify: `calendar/CalendarAgenda.kt`, `ui/screens/HomeScreen.kt` (`CalendarPanel`)
- Test: `commonTest/calendar/CalendarAgendaTest.kt` (new cases), `desktopTest/ui/HomeScreenTest.kt`

**Interfaces:**
- Consumes: `agenda`, `tasksInRange`, `CalendarRow.bounds`, `CalendarTask.dueMs`, `dueIsDate`, `overdue`, `dueDate`.
- Produces:
  - `sealed interface TodayLine { data class Event(val row: CalendarRow, val past: Boolean); data class Task(val task: CalendarTask, val late: Boolean); data object Now }`
  - `data class TodayPlan(val timed: List<TodayLine>, val undated: List<CalendarTask>)`
  - `fun todayPlan(events: List<CalendarRow>, tasks: List<CalendarTask>, range: CalendarRange, nowMs: Long, zone: TimeZone): TodayPlan`

Rules (Ruling 3): for `REST_OF_DAY` the events are the whole local day, so earlier ones show above the line, marked `past`. For every other range the events are `agenda`'s, none past. A task with a due time today that is not yet done joins `timed` at its time. A task due on a day, an overdue one, or one due on a later day in the window goes in `undated`, after a divider, overdue first (the existing `taskOrder`). `Now` is placed after the last line whose time is at or before now, so it is first when nothing has started and last when all has. The list always holds one `Now` when it holds any line, and none when it is empty.

- [ ] **Step 1: Write the failing tests.**
  - `todayPlan sorts events and timed tasks by time and puts one Now between the past and the coming`: events at 5:00 and 20:00, a task due 18:00, now 18:52. Assert `timed` is Event 5:00 (past), Task 18:00, Now, Event 20:00.
  - `with nothing started yet the line is first, with everything over it is last`.
  - `an event under way is not past, and sits above the line` (start before now, end after).
  - `a task due on a day, and an overdue one, go below, overdue first`: assert `undated.map { it.name }`.
  - `a done task is left out`, `a task due tomorrow is left out of "Rest of today" and in for "Next 24 hours"`.
  - `other ranges show no past events`: range `NEXT_3_HOURS` at 18:52 with a 5:00 event gives none above `Now`.
  - `an empty day has no line` and `Next only keeps its one row`.
  - `a day in a zone west of UTC puts a date-only task due today in undated, not overdue` (the existing UTC-midnight rule, `dueIsDate`).
  - `HomeScreenTest`: `Today shows events and tasks in one list with the time line between` using a `calendar()` seeded as above. Assert the vertical order of the four names and a node with content description "Now, 6:52 PM" (use the formatted time) between them. Assert the Now node sits between the Standup and Seed swap nodes.
  - `HomeScreenTest`: `a past event is dimmed and still opens the calendar on a tap`. Assert the click lands on `onOpenCalendar`.
  - `HomeScreenTest`: existing `today's events and tasks show, a task is ticked, and a tap opens the calendar`, `a long task title stops short of its day`, `a task's priority shows on the home page too`, `a tick outlasts going to another section and back`, `a tick the ship refuses says so on the home page` and the shared-calendar and install tests stay as they are. Edit only assertions that assumed tasks sit above events, and say so in the commit body.
  - Testing standard: promise (the list on Home); every screen that shows it: assert in `CalendarScreenTest` or `AppShellTest` that a task ticked on Home shows ticked in Tasks and the reverse (the repo's `ticking` map is the one source, so this is a pin, not new logic); failure: a tick the ship refuses still says so (existing test, must stay green); leaving midway: existing tick-survives test stays green; wire: ticking sends the same body (existing `CalendarWriteTest`, not edited); sync and platform gates do not apply beyond `todayPlan` being in common code.
- [ ] **Step 2: Run them.** Expected: they do not compile (`todayPlan`).
- [ ] **Step 3: Implement.** `CalendarPanel` draws `timed` then a `HorizontalDivider` then `undated`. The `Now` line is a thin accent-ink rule with the time in `labelSmall` at its left, and a content description "Now, <time>". Past rows use `onSurfaceVariant`. The day-change divider and the tick, overdue and priority behaviour are kept as they are.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: show Today's events and tasks together, with a line for now`

### Task 4.4: Answer Orrery's suggestions on Home

**Files:**
- Modify: `ui/WhatsNew.kt`, `ui/screens/HomeScreen.kt` (`NewPanel`, new `HomeScreen` parameters), `compose/App.kt` and `androidMain/ui/TalonApp.kt` (the `HomeScreen(...)` call in each)
- Test: `commonTest/ui/WhatsNewTest.kt`, `desktopTest/ui/HomeScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`, `desktopTest/orrery/OrreryAnswersStayTest.kt` (one case)

**Interfaces:**
- Consumes: `OrreryRepo.answer(id, status, note)`, `OrreryRepo.answerProblem`, `newActions`, `NewAction`, `NewKind.ACTION`.
- Produces:
  - `NewItem` gains `val answerId: String? = null`, set only for `ACTION` rows.
  - The ACTION row's `line` reads "Message, suggested by Orrery", "Event, suggested by Orrery", with the kind capitalised. A due still reads ", due Thu 24 Sep". The `by` field is not shown (Ruling 4). `OrreryActionDialog` and `OrreryActions.kt` are not edited: Part E owns those words.
  - `HomeScreen(..., onAnswerAction: ((id: String, approve: Boolean) -> Unit)? = null, answerProblem: String? = null)`. Null `onAnswerAction` shows no buttons, as a host without Orrery has none.
  - Both shells pass `onAnswerAction = { id, approve -> orreryRepo.answer(id, if (approve) "approved" else "dismissed") }` and `answerProblem = orreryRepo.answerProblem.collectAsState().value`. Reject is the Actions list's "No reason" reject, so it sends `dismissed` with an empty note.

- [ ] **Step 1: Write the failing tests.**
  - `WhatsNewTest`: `a suggestion reads "suggested by Orrery", whoever filed it`: `by = "claude-code"`, `by = ""` and `by = "generator"` all give "Task, suggested by Orrery". Update the existing assertion that expected "task proposed by claude-code, due Thu 24 Sep" and say why.
  - `WhatsNewTest`: `an action row carries its id for answering, and no other row does`.
  - `HomeScreenTest`: `each suggestion on Home has Approve and Reject, and a tap on the words still opens it`. Two actions. Assert two "Approve" and two "Reject" nodes, each at least 48dp high, labelled for a screen reader as "Approve <title>" and "Reject <title>" (content descriptions), and a tap on the title calls `onOpenAction`.
  - `HomeScreenTest`: `Approve and Reject report which one, and only that one` with a recording `onAnswerAction`.
  - `HomeScreenTest`: `no answer handler means no buttons`.
  - `HomeScreenTest`: `an answer the ship refused is said on Home` with `answerProblem = "Orrery did not take that answer: already answered"`. Assert the line shows in the Needs you widget in the error colour, and the buttons are enabled.
  - `HomeScreenTest`: `phone width keeps both buttons on the row` (390dp, long title): assert Approve and Reject are fully inside the panel and the title ellipsises.
  - `AppShellTest` (the end-to-end promise, `FakeShip.orrery`-style setup with one proposed action `a1` and one `a2`): `Approve on Home reaches the ship, and every screen agrees`. Assert `ship.api` holds a POST to `/apps/orrery/api/actions/a1` whose body carries `approved` (pin the exact body to what `OrreryApi.setAction` sends), then Home no longer lists `a1`, the Orrery Actions page lists it as approved and not as waiting on you, and the sidebar's Orrery count fell from 2 to 1 (the count comes from `NavBadges`, which counts `proposed`).
  - `AppShellTest`: `Reject on Home sends dismissed, and the action is gone everywhere`.
  - `AppShellTest`: `a refused answer puts the suggestion back and says why on Home and on Actions`. Use `answerApiStatus` to return 409 `{"error":"already answered"}` for the POST. Assert (with `waitUntil`) the row is back on Home, Home shows "Orrery did not take that answer: already answered", and the Actions page shows the same line (it reads `answerProblem`). Then the next answer clears it.
  - `AppShellTest`: `a ship that does not answer puts it back with the try-again line`. `answerApiOther` returns 502. Assert "Your Groundwire node did not answer, so that answer was not given. Try it again."
  - `AppShellTest`: `leaving Home right after Approve still sends it` on real time. Tap Approve and click Chats in the same frame; `waitUntil` the POST is in `ship.api`. Then make the ship refuse a second one the same way, return to Home, and assert the refused row is back with its line. This proves the write is on the repo's scope and not on Home's.
  - `AppShellTest`: `two taps on Approve send one answer`. Assert exactly one POST for `a1` (the row leaves at once, so the second tap has nothing to hit).
  - `OrreryAnswersStayTest`: no new test unless Step 3 changes the repo. It must stay green: `answer` is not edited.
  - Wire: the POST body and path are pinned in the `AppShellTest` cases above against the ship app's own parser source for `/api/actions/<id>` (cite the file in the test comment).
  - Testing standard: promise, every screen, failure, leaving midway and wire are all covered above. Sync does not apply. Platform gates: the Android shell's two new arguments are the one untested device wiring. Say so in the gap report.
- [ ] **Step 2: Run them.** Expected: FAIL (no buttons, old caption).
- [ ] **Step 3: Implement.** `NewPanel` renders an ACTION row as `QuickRow` plus a trailing `Row` of two small buttons from `TalonButtons.kt` (filled Approve, text Reject, Cancel-style, not red). Buttons live inside the row but outside the tap-to-open area. A long press on a row still arranges. Show `answerProblem` under the widget's header while it is non-null. Do not hold any "answering" state in Home: `OrreryRepo.answer` already takes the row off the list at once and restores it on failure.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: answer Orrery's suggestions on Home`

### Task 4.5: Prove proposal 4

**Files:** none changed unless a gap appears.

- [ ] **Step 1: Run the Home and Orrery classes.** `HomeLayoutTest`, `HomeStackTest`, `CalendarAgendaTest`, `WhatsNewTest`, `HomeScreenTest`, `SettingsScreenTest`, `OrreryAnswersStayTest`, `OrreryAnswerProblemTest`, `OrreryActionsTest`, `AppShellTest`.
- [ ] **Step 2: Mutation.** Run PIT, sandboxed as the testing standard says, over `HomeLayout.kt` (`DEFAULT`, the stack helpers), `CalendarAgenda.kt` (`todayPlan`) and `WhatsNew.kt`. Kill the survivors that matter. Say why for any left (for example the exact column numbers of `DEFAULT`, pinned only by order and no-overlap).
- [ ] **Step 3: Look at it.** Screenshots of Home at 390, 1000 and 1280dp, light and dark, with a calendar, three suggestions and a mail thread. Each agrees with mockup 4.
- [ ] **Step 4: Write the gap report** in the PR body: what is covered, and that the Android shell's pass-through and the stored arrangement on a real device are not.
- [ ] **Step 5: Commit** only if a test was added: `test: pin Home's gaps`

---

## Proposal 5: Chat list

### Task 5.1: The group card takes the DM row's shape

**Files:**
- Modify: `ui/screens/DmListScreen.kt` (`GroupCard`, `CardLatest`, `ChannelsToggle`), `ui/screens/HomeRows.kt` (one pure function)
- Test: `commonTest/ui/GroupCardLineTest.kt`, `desktopTest/ui/HomeListTest.kt`

**Interfaces:**
- Consumes: `HomeRow.GroupHead`, `HomeRow.GroupChild`, `newInLine`, `formatRelative`, `NotificationBadge`, `accentInk`.
- Produces:
  - `fun cardTime(children: List<HomeRow.GroupChild>): Long?`: the newest `m.sentMs`, null when no child has a message.
  - `GroupCard` layout: first line is the name (`weight(1f)`, one line, ellipsis) and the time at the right. Second line is `CardLatest` and the unread badge at the right, so the badge is under the time in one column. Third line is "New in ..." (weight 1, ellipsis) and "N channels" with the chevron at the right, shown only when there is more than one channel. The third line is absent when there is neither.
  - `CardLatest` no longer appends the relative time. The draft line and the blocked line keep their wording, minus the time.
  - The time is `accentInk` when the group has unread, else `onSurfaceVariant`, as `ConversationRow` has it.

- [ ] **Step 1: Write the failing tests.**
  - `GroupCardLineTest`: `cardTime is the newest message of any channel, and null with none`.
  - `HomeListTest`: `a group's name has the whole first line, with the time at the right`. Seed a group with an unread count and 4 channels. Assert the name node's right edge is at most the time node's left edge, the time's right edge is at the card's content right edge, and no node but the name and the time is on that line (compare tops).
  - `HomeListTest`: `the unread count sits under the time, in the same column for every card`. Seed three groups, two with unread. Assert each badge's right edge equals its card's time's right edge, and that all the badges' right edges are equal across cards.
  - `HomeListTest`: `"4 channels" is on the last line, next to what is new`. Assert the "4 channels" node's top equals the "New in General 3" node's top, and both are below the preview. A group with no unread and four channels has "4 channels" alone on the last line. A group of one channel has no such line.
  - `HomeListTest`: `the preview no longer ends in the time`. Assert the preview text equals "You: In." and not "You: In. · 6:36 PM".
  - `HomeListTest`: `a tap anywhere on the card unfolds it, and it is still a card`. Existing tests for unfolding, edge-to-edge cards and no faces stay green and are not edited (`as a card, a group shows its newest words`, `cards run edge to edge`, `a card shows no faces`, `a tap on a card unfolds`).
  - `HomeListTest`: `at 240dp the name is not squeezed out by the badge and the count` (paneWidth 240dp, a long name, 12 unread, 4 channels). Assert the name node's width is at least 40 percent of the card's width, and it is on the first line alone with the time. "4 channels" and the badge are fully inside the card.
  - `HomeListTest`: `at 1280dp with the info pane open the name is whole` (paneWidth 340dp). Assert the name's text layout did not overflow for a name that fits (use the `GetTextLayoutResult` semantics action).
  - `HomeListTest`: `a screen reader hears the group, its unread and its channels` (merged description includes "12 unread" once and "4 channels" once).
  - Testing standard: promise (the cards in the list); every screen that shows it: the same card appears under a folder tab (existing `in a folder of the owner's, a group is a card too` stays green); sync, failure, wire and leaving midway do not apply (a pure layout change); platform gate: `cardTime` is in `commonTest`.
- [ ] **Step 2: Run them.** Expected: FAIL (badge beside the name, time on the preview).
- [ ] **Step 3: Implement.** Match `ConversationRow`'s row structure, and the density tokens it uses (`listPreviewMaxLines`, `listRowSpacing`). Share the time-and-badge column with the DM row only if the two come out identical in code. Otherwise leave `ConversationRow` as it is.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: give a group card the name line, the time and the count in a column`

### Task 5.2: Channel rows keep their time at the right, and the tab stops repeating the count

**Files:**
- Modify: `ui/screens/DmListScreen.kt` (`GroupChannelRow`, the `homeTabs` labels)
- Test: `desktopTest/ui/HomeListTest.kt`

**Interfaces:**
- Consumes: `GroupChannelRow`, `AdaptiveTabRow`, `groupsUnread`, `dmsUnread`, `threadsUnread`.
- Produces: `GroupChannelRow` puts `timestamp` at the right of the name line and the badge under it, as the card does. Its second line is the author and the words, with no time inside. The tab labels are "Groups", "DMs", "Party lines". "Threads" keeps its count (Ruling 5).

- [ ] **Step 1: Write the failing tests.**
  - `HomeListTest`: `an unfolded channel has its time at the right and its count under it`. Assert the time's right edge equals the badge's, the badge is below the time, and the preview line has no " · " time in it.
  - `HomeListTest`: `the Groups and DMs tabs carry no count, and the Unread tab still does`. Seed unread in a DM and a group. Assert the nodes "Groups" and "DMs" exist and "Groups · 2" and "DMs · 7" do not, and the Unread chip shows the total.
  - `HomeListTest`: `the Threads tab keeps its own count`. Assert "Threads · 3" with a `threadsTab`.
  - Update the existing tests that tap "DMs · 7", "DMs · 2" and `tap("Groups", substring = true)` comments to the plain labels, and say so in the commit body: they only used the count to find the tab.
  - Testing standard: promise; every screen that shows it (the Unread tab's total and the sidebar's Chats badge from Part B agree: assert both read the same number in `AppShellTest`'s list case); other points do not apply.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: show channel times at the right and drop the tab counts`

### Task 5.3: The folder strip starts where it should

**Files:**
- Modify: `ui/screens/DmListScreen.kt` (`FolderTabs`)
- Test: `desktopTest/ui/HomeListTest.kt`

**Interfaces:**
- Consumes: `FolderTabs`, `LazyListState`, `interactionSource`.
- Produces: an effect keyed on `showUnread` and `showMentions`. When either changes and the owner has not scrolled the strip by hand (a `DragInteraction.Start` on `rowState.interactionSource` sets a remembered flag), the strip scrolls to item 0. A strip the owner has dragged is left where it is. The effect runs after the item is inserted, so the anchoring on `__all` cannot win.

The cause: `LazyRow` keeps the first visible item by key. When `Unread` arrives late and is inserted before `All`, the row stays on `All` and the new chip is scrolled off to the left, so it shows "ead".

- [ ] **Step 1: Write the failing tests.**
  - `HomeListTest`: `Unread arriving late does not scroll the strip` (paneWidth 240dp, folders "Work" and "Family", start with nothing unread, then upsert an unread row after first composition). Assert the "Unread" chip's left edge is at or after the strip's left edge and its text is complete (the node exists with text "Unread", not clipped: its unclipped width equals its measured width).
  - `HomeListTest`: `Mentions arriving late does the same`.
  - `HomeListTest`: `a strip the owner has scrolled stays put when Unread arrives` (swipe the strip, then add unread, assert the first visible chip is unchanged).
  - `HomeListTest`: `Unread leaving does not strand the strip` (clear the unread rows and assert All is visible).
  - `HomeListTest`: `at 240dp creating a folder still reveals the new chip`. The existing narrow-pane folder tests (`many folders scroll sideways`, `creating folders in a narrow 240dp split pane`, `an inline narrow 280dp pane`) stay green and are not edited.
  - Testing standard: promise (the strip at narrow widths); leaving midway and others do not apply. The race is real, so run the late-arrival tests on real time (`waitUntil`), not the virtual clock.
- [ ] **Step 2: Run them.** Expected: FAIL, "Unread" clipped at the left.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Mutation and screenshots.** PIT over `cardTime` and the strip's scroll rule where a pure function can hold it. Screenshots of the groups list at 240, 390, 1000 and 1280dp, light and dark, with a long group name and 12 unread. Each agrees with mockup 5. Write the gap report: covered are layout geometry and the strip race on desktop, not covered is Android's touch scrolling of the strip.
- [ ] **Step 6: Commit** `fix: keep the folder strip at its start when Unread arrives late`

---

## Proposal 6: Inside a chat

### Task 6.1: A DM header that says who it is

**Files:**
- Create: `ui/ChatHeaderIdentity.kt`
- Modify: `ui/screens/DmChatScreen.kt` (the header `Row`)
- Test: `desktopTest/ui/DmChatScreenTest.kt`, `desktopTest/ui/ChatHeaderRoomTest.kt`

**Interfaces:**
- Consumes: `Avatar`, `ContactMap.conversationAvatar`, `conversationColor`, `conversationLabel`, `ContactEntity.status`, `LocalGuardedContent`.
- Produces: `@Composable fun ChatHeaderIdentity(whom: String, contactMap: ContactMap, guarded: Boolean, onOpenProfile: (() -> Unit)?, modifier: Modifier = Modifier)`. A 32dp avatar, then the name (titleMedium, semibold, one line) over one small line of "address" and "status" joined by a middle dot. The address is left out when it is the name (a ship with no nickname), and the status when blank. When both are absent there is one line, as today. The whole block is one tap target labelled "Open profile" when `onOpenProfile` is not null.
- DMs only (`whom` starts with `~`). A group channel's header is not changed. In a request (`guarded`) the avatar is the monogram, as `Avatar` already does, and there is no tap, as today.

- [ ] **Step 1: Write the failing tests.**
  - `DmChatScreenTest`: `a DM header shows their picture, address and status`. Seed a contact with a nickname "Mara", `avatarUrl = null` (monogram "M"), status "Potting on". Assert the header has nodes "Mara", "~bus" and "Potting on", and the monogram.
  - `DmChatScreenTest`: `a ship with no name shows its address once` (name "~bus", no status): assert one "~bus" node in the header.
  - `DmChatScreenTest`: `tapping the picture, the name or the status opens their profile`. Click each and assert "Add to contacts" shows. This extends the existing `the name atop a DM opens their profile, and atop a request does not`, which must stay green: its `assertTextEquals("~bus")` still holds for a no-nickname, no-status contact. Where a merged node now reads more text, change the matcher to the header block and say why.
  - `DmChatScreenTest`: `a request shows no profile tap and no fetched picture` (guarded: the `opensProfile` matcher finds nothing and no image request reaches `FakeShip`).
  - `DmChatScreenTest`: `a long status stops short of the call button` (an 80-character status, width 360dp). Assert the status is one line with an ellipsis and the Voice call button is fully visible.
  - `ChatHeaderRoomTest`: the existing room tests for a compact screen, a group's header and a DM keeping its threads stay green and are not edited. Add `a DM's header with a status still shows the threads and notify buttons at 360dp`.
  - `DmChatScreenTest`: `a status the contact has since cleared leaves the line` (update the contact; assert the status node is gone). Every screen that shows it: the same contact status in the profile sheet and in Home's Statuses widget reads the same row (pin with one assertion on `db.contacts()`).
  - Testing standard: promise; every screen; failure: a contact the ship has not sent yet gives the address only, no blank line (assert); the other points do not apply.
- [ ] **Step 2: Run them.** Expected: FAIL (no avatar, no address).
- [ ] **Step 3: Implement.** Replace the title `Text` and its clickable in the header with `ChatHeaderIdentity`. The back arrow and the buttons are not moved. Add `Modifier.semantics(mergeDescendants = true)` on the block.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: show who a DM is in its header`

### Task 6.2: One menu order on desktop, for the chat and the thread

**Files:**
- Modify: `ui/screens/TouchMenu.kt` (the pure ordering and the shared drawing), `ui/screens/DmChatScreen.kt` (`MessageActionMenu`, the desktop branch only), `ui/screens/ThreadList.kt` (`ThreadActionMenu`, the desktop branch only)
- Test: `commonTest/ui/MenuOrderTest.kt`, `desktopTest/ui/DmChatScreenTest.kt`, `desktopTest/ui/ThreadListTest.kt`

**Interfaces:**
- Consumes: `MenuAct`, `group`, `TouchMenu`.
- Produces:
  - `internal fun desktopMenuSections(reply: MenuAct?, quote: MenuAct?, edit: MenuAct?, copies: List<MenuAct>, bookmark: MenuAct?, rest: List<MenuAct>, report: MenuAct?, delete: MenuAct?): List<List<MenuAct>>`: the sections reply, quote and edit; the copies; bookmark and the rest (follow, pin, event, task, publish); then report and delete. An empty section is dropped. The order inside each is the order given.
  - `@Composable internal fun DesktopMenuBody(sections: List<List<MenuAct>>, header: @Composable () -> Unit)`: draws the header (the reaction row), then each section, with a `HorizontalDivider` tagged `"menuRule"` between sections. Danger actions use the error colour.
  - The phone branches (`LocalTouchMenuSide.current?.let { ... }`) are not edited. In the chat the sections are fed: reply, quote, edit; copyText, copyMarkdown, copyLink; bookmark; follow, pin, event, task, publish; report, delete. In the thread: edit; copies; report, delete.
- Delete reads "Delete" or "Delete (admin)" as today. An admin's delete is still last.

- [ ] **Step 1: Write the failing tests.**
  - `MenuOrderTest`: `the sections come in the phone's order` with every action present: assert the labels in order are Reply in thread, Quote, Edit, Copy text, Copy as Markdown, Copy link, Bookmark, Follow thread, Pin, New event, New task, Publish to Lattice, Report, Delete.
  - `MenuOrderTest`: `Report and Delete are always the last section`, with each combination of missing actions; assert the last section's labels are a subset of Report and Delete and that nothing else follows.
  - `MenuOrderTest`: `an empty section is dropped, so there are no two rules in a row`.
  - `MenuOrderTest`: `a message of ours has Delete and no Report, and another's has Report then Delete (admin)`.
  - `DmChatScreenTest`: `the desktop menu lists reply and quote before the copies, and Report and Delete last under their own line`. Open the menu from the hover dots on another person's channel post. Assert the tops of the labels increase in the order above, and that a `menuRule` node sits between Quote and Copy text, and between Publish to Lattice and Report, and nowhere else but between sections.
  - `DmChatScreenTest`: `the phone menu is what it was`. With `LocalTapOpensMenu` on, assert the top level is Reply in thread, Quote, Copy, Bookmark, More, and that Report is inside More. This pins the branch this task must not touch. If an equivalent test exists, assert it is unedited by naming it.
  - `DmChatScreenTest`: `Report asks before it sends and Delete asks before it deletes` (the existing confirmations stay green; the order change must not have moved their handlers). Run the existing `report` and `delete` tests unedited.
  - `ThreadListTest`: `a thread's menu has the chat's order: edit, copies, then Report and Delete under their own line`, and the same `menuRule` count.
  - `ThreadParityGuardTest`: stays green. If `DesktopMenuBody` is new to the chat's row but is called by the menu, not the row, no `chatOnly` entry is needed. Add one with a reason only if the guard fails.
  - Testing standard: promise (both menus); every screen that shows it (chat, thread: the shared body is the proof, and both tests above); failure: a Report the ship refuses still says "Reported..." failure as before (existing test unedited); leaving midway: the existing delete-and-leave tests unedited; wire: `reportMessage` and the delete poke bodies are asserted by existing tests, unedited; platform gate: the ordering function is in `commonTest`.
- [ ] **Step 2: Run them.** Expected: they do not compile (`desktopMenuSections`) and the order tests FAIL.
- [ ] **Step 3: Implement.** Build the sections from the `MenuAct` values already made at the top of each menu. Remove the flat `listOfNotNull(...)` list. Keep the item sizing and padding.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: give the desktop message menu the phone menu's order`

### Task 6.3: The reaction row stays on one line

**Files:**
- Create: `ui/screens/QuickReactions.kt`
- Modify: `ui/screens/DmChatScreen.kt`, `ui/screens/ThreadList.kt` (both desktop branches call it)
- Test: `desktopTest/ui/DmChatScreenTest.kt`, `desktopTest/ui/ThreadListTest.kt`

**Interfaces:**
- Consumes: `rememberSuggestedReactions`, `ReactionPalette.display`, `EmojiFontFamily`.
- Produces: `@Composable internal fun QuickReactions(db: AppDatabase, onPick: (String) -> Unit, onBrowse: () -> Unit)`: a single `Row` of six suggested reactions and the browse button, no wrapping. It is the `header` of `DesktopMenuBody`. The thread's "React" heading and its separate search button go; the thread uses the same row. Six, not eight (Ruling 6): six at 32dp each and the 28dp browse button is 220dp, inside the menu's 200 to 260dp width.

- [ ] **Step 1: Write the failing tests.**
  - `DmChatScreenTest`: `the reaction row is on one line, with the browse button last`. Assert the six reaction nodes and the "Browse emojis" node have the same top (within 1px) and increasing left edges, and all lie inside the menu's bounds.
  - `DmChatScreenTest`: `a tap on a reaction sends it and closes the menu` (the existing react tests stay green; assert the wire body is unchanged: same `react` poke as before).
  - `DmChatScreenTest`: `with no usage yet the row is the palette's first six, and a used one leads` (via `suggestedReactions(used, 6)`, also pinned in `commonTest/ui/SuggestedReactionsTest.kt` if it does not exist, with assertions that a used reaction comes first, none repeats, and exactly six come back).
  - `DmChatScreenTest`: `a message the ship has not taken has no reaction row` (existing `onShip` rule; assert no "Browse emojis").
  - `ThreadListTest`: `a thread's reaction row is the same row, on one line`, and the old "React" heading is gone.
  - `DmChatScreenTest`: `the phone's reactions are as they were` (`TouchReactions` is not touched: the existing phone test stays green and unedited).
  - Testing standard: promise; every screen (chat and thread); wire (react poke body pinned, unchanged); failure (a refused react says so, existing test unedited); leaving midway: existing; sync and platform gates do not apply beyond `suggestedReactions` being in `commonTest`.
- [ ] **Step 2: Run them.** Expected: FAIL (the `FlowRow` wraps its last icon).
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Mutation, screenshots, gap report.** PIT over `desktopMenuSections` and `suggestedReactions`. Screenshots of a DM at 390dp and 1280dp, and the desktop menu in a chat and a thread, light and dark. Each agrees with mockup 6. Gap report: covered are the order, the one-line row and the header on desktop. Not covered are the Android header on a real device and the menu opened by a real right-click.
- [ ] **Step 6: Commit** `fix: keep the reaction row on one line`

---

## Rulings

1. **The new default's numbers.** Today left 6 wide and 14 tall, Needs you, Chat and Mail stacked on the right at 7, 6 and 5 rows, the dial a 4-row card under Today, the assistant a 3 by 3 tile under that. Why: Today leads at the top left, the dial is small, and reading order (row, then column) is exactly Today, Needs you, Chat, Mail, Dial, which is what a phone stacks. Cost if wrong: only the pixels. Tests pin the order, the no-overlap rule and Today at the origin, not the numbers, so a design tweak is one edit in `DEFAULT`.
2. **Phones cannot drag or resize.** On a stacked page long press still arranges, but only offers remove. Why: a drag would have to invent coordinates for a one-column page and would flatten the desktop arrangement stored on the same ship. Cost if wrong: a phone owner cannot reorder widgets from the phone. Fix then is a reorder control that writes row order, in its own change. Settings still switches widgets on and off.
3. **Today's span.** The default range, "Rest of today", shows the whole local day, so earlier events show above the line, dimmed. Other ranges show nothing past. A task with a due time joins the timed list. A date-only or overdue task goes below a divider. Why: the mockup shows a past event above the line, and a date-only task has no moment to sort on. Cost if wrong: more rows of the past on a busy day. The widget scrolls, and a shorter range hides them.
4. **"Suggested by Orrery", always.** Why: the `by` field holds plumbing names such as "generator" or "claude-code", which the review calls out as the thing to drop. Cost if wrong: an owner who wants to tell sources apart does not see it on Home. The dialog still shows `by` until Part E rewrites it.
5. **Threads keeps its tab count.** Why: the Unread chip does not count followed threads, so the number is not a repeat. Cost if wrong: one number too many on one tab. Removing it is one line.
6. **Six quick reactions on desktop, not eight.** Why: eight plus the browse button is 284dp and the menu is at most 260dp, which is why it wrapped. The mockup shows six. Cost if wrong: owners lose two quick picks on desktop and reach them through the browser. The phone keeps its own row.
7. **The thread menu takes the chat's order and row.** Why: the repo's rule is that a thread does what the chat does, and the guard cannot see menus. Cost if wrong: none for owners. The thread has fewer actions, so its sections are fewer.
8. **A stored arrangement is never migrated for this change.** No version bump, no hidden default. Why: the owner's arrangement is theirs, and a bump runs `migrate`. Cost if wrong: an owner who saved the old default through Settings keeps the old order. They can rearrange, or this can ship as an offer later.
9. **A stale answer problem stays until the next answer.** Home shows `answerProblem` as the Actions page does. Why: it is one source and clears the same way. Cost if wrong: an old refusal can show on Home after the owner has moved on. A clear-on-leave would be a repo change and belongs with Part E's error card.
10. **The folder strip scrolls to the start only when the owner has not scrolled it.** Why: a drag is the owner's intent, and a late Unread chip is not. Cost if wrong: a strip the owner scrolled may hide a chip that just arrived. The fade at the edge still shows there is more.
11. **A list card on a phone is as tall as its rows, up to 18 grid rows.** Why: the height is chosen on a desktop, and at phone width it cut off the last line of a suggestion, which held Approve and Reject. Cost if wrong: a longer Home page on a phone.
12. **List cards scroll inside on a desktop.** Why: the card's size is the owner's there, and rows past its end could not be reached. Cost if wrong: a wheel over a card scrolls the card before the page.
13. **Unread mail shows a dot, not a number.** Why: the inbox listing says whether a thread is unread and not how much. Cost if wrong: none until the ship sends a count.
14. **Desktop menu rows have icons, a phone's do not.** Why: this is what the mockups show. Cost if wrong: one shared line to add them to the phone.
15. **Small differences from the mockups are left.** The Clock card stays a centred dial. The browse button stays a magnifier and not a plus. "New in general 3" keeps its count. Previews follow the density setting, so they may be two lines. A direct message's preview still repeats the sender's name. Needs you has no "Orrery" link, because that card mixes chats, mail and invites. Cost if wrong: each is a small change in one composable.

## Conflicts to watch

- `DmListScreen.kt` and `DmChatScreen.kt` are large and shared with other parts. Tasks 5.1 to 5.3 and 6.1 to 6.3 touch separate functions (`GroupCard`, `FolderTabs`, the header row, `MessageActionMenu`). Rebase before each task.
- `HomeScreen.kt` is touched by 4.2, 4.3 and 4.4 in different functions (`HomeGrid`, `CalendarPanel`, `NewPanel`). Land them in order.
- Part E rewrites Orrery's words and the error card. Leave `OrreryActionDialog.kt` and `OrreryActions.kt` alone here, and let Part E reuse `answerProblem` as it stands.
- Part D's calendar work changes `CalendarScreen.kt` and the task row. `todayPlan` reads `CalendarTask` and `CalendarRow` only and does not depend on it.
