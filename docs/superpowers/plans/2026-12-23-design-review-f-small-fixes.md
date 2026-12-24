# Design Review, Part F: Small Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix the sixteen small things the design review listed for screens that had no mockup, one row at a time, so that each can be built, reviewed and reverted alone.

**Architecture:** There is none to add. Every row reuses what parts A and B left: `Avatar`'s `colorHex`, `ContactMap.conversationColor`, `railIcon`, `TalonIcons`, `pressable`, `FitText`, `ProblemLine`, the shared button set. Two small shared pieces are new and used by more than one row: `CappedColumn` (a width cap, centred) and `emptyPaneLine` (what an empty right pane says). The wording row is last and is a sweep over user-visible strings with a guard test that keeps it done.

**Tech Stack:** Kotlin, Compose Multiplatform, Material 3, kotlin.test, Compose UI tests on desktop, FakeShip.

**Spec:** the design review of 2026-12-22, proposal 13, the table of small fixes (approved, no rows skipped). Its row "Threads and followed threads" was fixed by part A (proposal 1). Parts C, D and E land before this plan runs and touch Tasks, group info, the chat list and settings.

## Global Constraints

- Each task below is one row of the table, labelled `13.n` in the order of the table. A task changes only its row. If a task finds a neighbour that is also wrong, it writes the neighbour down under "Left alone" in its commit body and does not fix it.
- Parts C, D and E come first. Before every task, `git log -3 -- <the task's files>` and read the file as it now is: line numbers here are from the tree this plan was written on and will have moved. Where a task says "call site", find it by the symbol, not the line.
- No new colour, no colour picker, no new synced setting, no change to any item's default visibility. Palette hexes stay in `Theme.kt`.
- Flat monochrome icons only. Icons come from material-icons-core or `ui/icons/TalonIcons.kt`. A new one is added through `desktopTest/.../ui/icons/TalonIconSources.kt` and the generator (`TALON_GENERATE_ICONS=1 ./gradlew :composeApp:desktopTest --tests '*GenerateTalonIcons'`), never by hand, and `TalonIconsFidelityTest` must stay green.
- Width caps are `widthIn(max = ...)` inside `CappedColumn`, so a window narrower than the cap is unaffected. A phone looks the same as before.
- A message in a thread does what a message in the chat does. Tasks 13.6 and 13.1 touch neither `MessageRow` nor `ThreadMessage`.
- No new `expect val is*Supported` flag. Local node is already gated by `isLocalCometSupported`, and nothing else here is platform-specific. Say so in each task that could be asked.
- No wire change. Every request body a task's screen sent before, it sends after, byte for byte. Where a test pins a body, the task says which.
- New user-visible words follow the wording rule of 13.16 from the start: "your node", never "ship" or "host" for the person's own node.
- Do not edit `gradle.properties`. Run Gradle with `--no-daemon`.
- Commits use the nisfeb identity, local only, no AI attribution, no scope, subject at most 72 characters, hook never bypassed. Pushing needs the owner's go.

## Review Focus

1. A row that moved a button into a menu (13.10 Contacts, 13.15 Local node, 13.7 Mail composer): the action still works, still shows its failure, and still cannot be done twice by a double tap. (Tasks 13.7, 13.10, 13.15)
2. A screen that now shows before it edits (13.9 My profile): unsaved edits still ask before anything leaves them, from the back arrow, Escape, the sidebar and the bottom bar. (Task 13.9)
3. A read that has not answered (13.4 Group home, 13.12 Search people): nothing is shown as a zero or as "none". (Tasks 13.4, 13.12)
4. The empty pane on a window that is wide, then dragged narrow and back, in each section that has a list and no chat. (Task 13.5)
5. The wording sweep touched only what the person reads. Request bodies, identifiers, `@p` handling, text sent to other people, text a model reads, and the terminal are exactly as they were. (Task 13.16)

Paths below are under `composeApp/src/commonMain/kotlin/io/nisfeb/talon/` unless they name a source set. Tests are under `composeApp/src/<set>/kotlin/io/nisfeb/talon/`.

## Rulings

- **Group home width cap is 720dp, Tasks 760dp, the reading page 680dp.** The spec names 760 and 680 and says only "cap" for the group page. 720 sits between them and fits a row with a label and a count. Cost if wrong: change one constant.
- **Same-bug avatars beside the two the spec names are fixed too** (`NewDmScreen`, `ActivityList`, and the channel info header in 13.13), and `AvatarColourGuardTest` lists the rest with a reason. Leaving them would ship the same "Theo is red here and teal there" in the next screen over. The chat list's own two calls (`DmListScreen` search and suggestion rows) and the call tiles belong to parts C and E, and are listed as exceptions with that reason. Cost if wrong: three one-line reverts.
- **Notes' file and folder icons and Group info's media icons are all replaced**, not just the two the spec cites, because `GroupInfoPane.StatCell` is one `when` of seven emoji and fixing one leaves six. New icons: Folder, Description, MusicNote, Gif, generated into `TalonIcons`. Photo uses Image, Video uses Videocam, Voice uses Mic, Link uses Link, all already there. Cost if wrong: icons are cosmetic and one file.
- **Emoji that go into a message the person sends or that a chat renders** (poll, location, calendar and link previews, reaction palette, `SlashCommands`) stay. They are content, not interface icons.
- **Mail thread keeps the per-message Reply and Forward icons and drops the buttons only where they double up**: the selected message's own row, where the text buttons under it already say it. The icons stay on every other message, which is why they were added ("answering one never means selecting it"). Cost if wrong: the other choice is one `if`.
- **The "signed messages travel" line is dropped from the thread pane and kept in the composer**, where it sits beside the thing it warns about and goes red for a forward. The tree still lights the path that travels. `MailIntent.travels` is still counted, so the composer's notice is unchanged. Cost if wrong: restoring `TravelLine` is one call.
- **Mail To field commits a ship when a separator is typed, on Enter or Next, on a pick, and when the field loses focus.** A token that does not parse stays in the field, and the existing "Not an address" line names it on send or blur, as now. Cost if wrong: a person who types a space inside a nickname search sees a chip too early. The suggestions list still shows names, so a space inside a name is not something that works today either.
- **My profile saves, then goes back, as today.** The view is the first page of the screen, Edit opens the form, Cancel returns to the view, and Save keeps its present behaviour (writes, then `onBack`). Cost if wrong: staying on the view after saving is one line.
- **Search's blank page shows people the owner has chatted with (up to six), not every contact**, after recent searches and before highlights. With none of the three it shows one line saying what Search finds. Typing one character shows the same blank page and one line, "One more letter to search messages." Cost if wrong: a list of contacts instead of chat partners.
- **Local node keeps its name.** "Local node" names a different thing from "your node" (a comet run on this computer), so the sweep leaves it. Cost if wrong: one string.
- **The wording sweep's canonical phrase is "your node".** "Groundwire node" after "your", "this", "a" or "the" becomes "node" (so "your Groundwire node" is "your node"), 293 strings and about 170 test literals. "A Groundwire comet" and the product name stay. "Ship" for a person's own node becomes "node". "Host" stays where it is a role (a group's host, a party line's host, a notebook's host). "Server" stays in text sent to other people and in "Infinitum server", which is a named service. Cost if wrong: the other choice is the same sweep with another phrase, and the guard test makes it one list.
- **Text a model reads, logs, identifiers and text sent to other people are not swept**: `ai/ToolCatalog.kt` and `ai/OrreryTools.kt` descriptions, `Log` calls, the invite message, the bug report body, mail. Cost if wrong: a second sweep over `ai/`, with the model's behaviour to re-check.

---

### Task 13.1: Statuses and Bookmarks take the person's colour

**Files:**
- Modify: `ui/screens/StatusFeedScreen.kt` (`StatusRow`), `ui/screens/BookmarksScreen.kt` (`BookmarkRow`), `ui/screens/NewDmScreen.kt` (the contact row), `ui/screens/ActivityList.kt` (`ActivityRow`)
- Test: `desktopTest/ui/ContactsAndStatusTest.kt`, `desktopTest/ui/BookmarksScreenTest.kt`, `desktopTest/ui/AvatarColourGuardTest.kt` (new)

**Interfaces:**
- Consumes: `Avatar(colorHex = ...)`, `ContactEntity.color`, `ContactMap.conversationColor(whom)`, `ContactMap.shipColor(ship)`.
- Produces: nothing new. A test helper `fun ComposeUiTest.avatarTint(monogram: String): Color` in the test file samples the avatar's circle at a point left of its monogram with `captureToImage()` and returns the pixel.

- [ ] **Step 1: Write the failing tests.**
  - `ContactsAndStatusTest`: `a status row's avatar takes the colour the person chose`. Seed a contact with `color = "#2A9D8F"` and no avatar url. The tint of its monogram equals that colour, and a contact with no colour keeps the tint `colorForLabel` gives its name.
  - `BookmarksScreenTest`: `a bookmark's avatar takes the colour of the chat it is from`. A bookmark from a DM with a contact coloured "#E63946" shows that tint. One from a group channel whose group image is the hex "#264653" shows that. One from a channel whose group has a picture shows the monogram tint it showed before. A bookmark of a blocked author, masked, still shows "?" in the label's own tint (not the author's colour, which would unmask them).
  - `AvatarColourGuardTest`: reads every `.kt` under `commonMain` and `androidMain`, finds each `Avatar(` call that passes a `url =` argument other than `null` and has no `colorHex`, and fails listing `file:line`. Its exception list names each with why: `DmListScreen` search row and suggestion row (part C owns them), `CallVideoTiles` and `PartyLineFullScreen` (part E owns them, and they pass `url = null`).
- [ ] **Step 2: Run them.** Expected: the two tint tests and the guard FAIL.
- [ ] **Step 3: Implement.** Pass `colorHex = c.color` in `StatusRow` and the two contact rows. In `BookmarkRow`, pass `contactMap.conversationColor(b.whom)` unless masked. In `ActivityRow`, pass `contactMap.shipColor(author)` unless the author is blocked.
- [ ] **Step 4: Run them.** Expected: PASS, with `ContactsAndStatusTest`, `BookmarksScreenTest`, `ActivityListTest` and `NewDmScreenTest` green.
- [ ] **Step 5: Commit** `fix: give statuses and bookmarks the person's own colour`

**Testing standard:** 2 (every screen that shows a person: Statuses, Bookmarks, Activity, New DM, each asserted; the chat list and Contacts already do). 4 is not applicable. 8 is not applicable (no new logic; the guard is the mutation net).
**Gap report:** the guard proves a colour is passed, not that the colour is right on a screen it does not list. Pixel sampling is checked in light theme only.

### Task 13.2: Flat icons in place of emoji, in Notes and Group info

**Files:**
- Modify: `ui/icons/TalonIcons.kt` (generated), `desktopTest/ui/icons/TalonIconSources.kt`, `ui/screens/NotesChannelScreen.kt` (`FolderRow`, `NoteRow`), `ui/screens/GroupInfoPane.kt` (`StatCell`)
- Test: `desktopTest/ui/icons/TalonIconsFidelityTest.kt` (existing), `desktopTest/ui/NotebookScreensTest.kt`, `desktopTest/ui/GroupInfoPaneTest.kt`, `desktopTest/ui/NoEmojiIconsGuardTest.kt` (new)

**Interfaces:**
- Produces: `TalonIcons.Folder`, `TalonIcons.Description`, `TalonIcons.MusicNote`, `TalonIcons.Gif`.
- Produces: `internal fun mediaIcon(category: MediaCategory): ImageVector` in `GroupInfoPane.kt`, the one table from category to icon.

- [ ] **Step 1: Write the failing tests.**
  - `NoEmojiIconsGuardTest`: for `NotesChannelScreen.kt` and `GroupInfoPane.kt` no string literal holds a code point in the emoji blocks (U+1F300 to U+1FAFF, U+2600 to U+27BF). A note with a comment saying why content emoji elsewhere are allowed.
  - `NotebookScreensTest`: `a folder and a note each show a drawn icon with a description`. A folder row has a node with content description "Folder", a note row "Note". Neither row's text holds an emoji.
  - `GroupInfoPaneTest`: `each kind of shared media is drawn with its own icon and its count`. For one of each of the seven categories the cell for each shows its count, and a node with the content description "Photos", "Videos", "GIFs", "Voice", "Audio", "Files", "Links" (the same words the cell's click already reports). Add a pure test, `mediaIcon covers every category and no two share an icon`, in `commonTest/ui/MediaIconTest.kt`.
- [ ] **Step 2: Run them.** Expected: FAIL, and the fidelity test does not know the new icons yet.
- [ ] **Step 3: Implement.** Add the four icons to `TalonIconSources.kt`, run the generator, run `TalonIconsFidelityTest`. Replace each emoji `Text` with an `Icon` tinted `onSurfaceVariant`, size 20dp in rows and 24dp in cells, with the content descriptions above.
- [ ] **Step 4: Run them.** Expected: PASS, with `TalonIconsFidelityTest` proving the copies equal the originals.
- [ ] **Step 5: Commit** `fix: draw Notes and media icons instead of emoji`

**Testing standard:** 2 (both screens that show a media kind: the pane and the media list header that shares `MediaCategory`; check `MediaListScreen` has no emoji and add it to the guard if it does). 7 is not applicable, no platform gate. 8: PIT over `mediaIcon`.
**Gap report:** the look of the four icons is judged by eye in the mockup comparison, not by a test.

### Task 13.3: Notebook and gallery: upload first, a reading column

**Files:**
- Create: `ui/CappedColumn.kt`
- Modify: `ui/screens/NotebookComposeScreen.kt`, `ui/screens/GalleryComposeScreen.kt`, `ui/screens/NotebookPostScreen.kt`
- Test: `desktopTest/ui/CappedColumnTest.kt` (new), `desktopTest/ui/NotebookDiaryScreensTest.kt`, `desktopTest/ui/NotebookPostScreenTest.kt`, `desktopTest/ui/GalleryScreensTest.kt`

**Interfaces:**
- Produces: `@Composable fun CappedColumn(max: Dp, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit)`. A box that fills its parent, centres its content horizontally, and gives the content at most `max` width and the full height. Before writing it, grep for a helper part D added for the 640dp cap on forms. If one exists, use it and skip the file.
- Consumes: `rememberImagePicker`, `OutlinedButton`, `TextButton`, `AsyncImage`.

- [ ] **Step 1: Write the failing tests.**
  - `CappedColumnTest`: in a 1200dp box the content is 680dp wide and centred (left edge 260dp). In a 400dp box it is 400dp wide. Its content keeps the full height.
  - `NotebookDiaryScreensTest`: `the cover starts with Upload, and a link is a second choice`. The compose screen shows an "Upload cover image" button and no field labelled "Cover image URL". Tapping "Use a link instead" shows the field. A cover already set (edit of a post that has one, or after an upload) shows the picture with "Replace" and "Remove", and "Remove" posts with `image = ""`. The body of the post request for a link is the same as before the change (pin the exact JSON). Uploading reaches `repo.uploadImage` and the new url is what goes out.
  - `NotebookDiaryScreensTest`: `an upload the ship refuses says so and keeps the cover as it was`.
  - `GalleryScreensTest`: `the image tab leads with a real Upload button`. A button named "Upload image" is first in the tab and is enabled until an upload starts, and the loose "Pick image" text is gone. The post body for an upload is unchanged.
  - `NotebookPostScreenTest`: `the reading page is a column no wider than 680dp` in a 1200dp window: the title, the body and the comment rows are each at most 680dp wide, and the comment box at the bottom is not capped (it spans the window like a composer).
- [ ] **Step 2: Run them.** Expected: FAIL (no helper, URL field first, no cap).
- [ ] **Step 3: Implement.** Cover row becomes an `OutlinedButton("Upload cover image")` with the picker, a `TextButton("Use a link instead")` that reveals the URL field, and a 16:9 preview with Replace and Remove once there is a cover. The gallery's image tab gets the same button in place of the `TextButton`. The reading page's scroll content sits in `CappedColumn(680.dp)`. The compose screens' forms are not capped here, since part D caps forms at 640dp.
- [ ] **Step 4: Run them.** Expected: PASS, with `NotebookComposeGuardTest` green.
- [ ] **Step 5: Commit** `fix: lead the cover with Upload and cap the reading page`

**Testing standard:** 1 (the whole compose-to-post path through `NotebookDiaryScreensTest` with FakeShip, bodies pinned), 4 (refused upload), 5 (leaving during an upload: the existing discard guard asks, and the upload result is dropped, not applied to a screen that is gone; assert with the existing draft test), 6 (bodies pinned against `NotebookComposeScreen`'s own JSON, unchanged). 7 not applicable.
**Gap report:** the picker itself is a platform call and stays untested; the 680dp is measured on desktop only.

### Task 13.4: Group home on desktop

**Files:**
- Modify: `ui/screens/GroupHomeScreen.kt`
- Test: `desktopTest/ui/GroupHomeScreenTest.kt`

**Interfaces:**
- Consumes: `CappedColumn` (13.3), `TlonChatRepo.fetchGroupAdmin(flag): AdminGroup?` (`description`, `members`).
- Produces: `internal fun groupFacts(description: String?, members: Int?): String?`, the one line under the header: the description, then "N members" only when the count is known. Null when both are absent.

- [ ] **Step 1: Write the failing tests.**
  - `GroupHomeScreenTest`: `the channel list is a column no wider than 720dp, with its type under the name`. At 1280dp a channel row's label and its name are within 720dp of each other and the type word ("Bulletin", "Notebook", "Gallery") sits under the name, not at the far edge.
  - `the header says what the group is about and how many are in it`. With `ship.scries["groups/v3/groups/~bus/crew"]` holding a description and three seats, the page shows the description and "3 members".
  - `a group the ship cannot read shows no description and no count, not zero`. The scry answers nothing: no "0 members", and the channel list still shows.
  - `groupFacts` (in `commonTest/ui/GroupFactsTest.kt`): both gives "About line · 3 members"; only a count gives "3 members"; one member gives "1 member"; a blank description counts as none; neither gives null; a count of zero from a ship that answered with no seats gives "0 members" only when the answer was read (the caller passes null for unread).
  - The existing tests (`a member sees the channels`, `a host is not offered Leave group`, leave, join) stay and pass.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** Read the group once in a `LaunchedEffect(flag)` with `runCatching`, as `GroupInfoPane` does. Wrap the list and the join pane in `CappedColumn(720.dp)`. Move the type label under the name as a `labelSmall` line.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `fix: cap the group home and say what the group is`

**Testing standard:** 1, 4 (the unanswered scry), 6 (the scry path is the same two paths `fetchGroupAdmin` already uses; assert `ship.scried` holds the v3 path), 8 (PIT over `groupFacts`). 5 does not apply: the screen writes only through the existing leave and join, which this task does not change.
**Gap report:** phones are unchanged and not re-tested here.

### Task 13.5: The empty pane says what its screen opens

**Files:**
- Create: `ui/EmptyPaneLine.kt`
- Modify: `ui/EmptyChatPane.kt`, `ui/ChatPaneScaffold.kt`, `ui/DesktopShell.kt`, `compose/App.kt` (the `DesktopShell(` call)
- Test: `commonTest/ui/EmptyPaneLineTest.kt` (new), `desktopTest/ui/ChatPaneScaffoldTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Produces: `fun emptyPaneLine(tab: RailTab): String`, total over `RailTab`. `Chats` is "Select a chat to begin", `Statuses` "Pick someone to see their profile", `Bookmarks` "Pick a bookmark to open it in its chat", `Activity` "Pick something to open where it happened". Home, Mail, Calendar and Tasks take the whole area and never reach the pane, so they return the chat line as a safe default and the test says so.
- Produces: `EmptyChatPane(line: String = emptyPaneLine(RailTab.Chats), modifier)`, `ChatPaneScaffold(..., empty: @Composable () -> Unit = { EmptyChatPane() })`, and `DesktopShell(..., empty: @Composable () -> Unit = { EmptyChatPane() })`, which passes it on.

- [ ] **Step 1: Write the failing tests.**
  - `EmptyPaneLineTest`: every `RailTab` gives a non-blank line. The three list tabs give three different lines and none says "chat" except Chats and Bookmarks (which says "its chat"). Chats' line is exactly the old text.
  - `ChatPaneScaffoldTest`: `a wide window with no detail draws the pane it was given`; the default still says "Select a chat to begin".
  - `AppShellTest`: at 1280dp, open Statuses, Bookmarks and Activity from the sidebar in turn: each shows its own line and none shows "Select a chat to begin". Open Chats: it does. Pick a status: the line goes (the profile sheet shows). Narrow the window to 700dp and widen it again on Bookmarks: the line is still Bookmarks'.
  - The existing waits on "Select a chat to begin" in `AppShellTest` are on Chats and stay.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** In `App.kt` pass `empty = { EmptyChatPane(emptyPaneLine(activeRailTab)) }`. No phone code changes.
- [ ] **Step 4: Run them, including the six `AppShellTest` shards.** Expected: PASS.
- [ ] **Step 5: Commit** `fix: say what an empty pane opens in each section`

**Testing standard:** 1 (through `AppShellTest`), 2 (each section that shows a list with no chat), 7: the pure function is in `commonTest`, and no device wiring is involved. 8: PIT over `emptyPaneLine`.
**Gap report:** Android has no split pane, so it has no empty pane and nothing to test.

### Task 13.6: Mail thread says each thing once

**Files:**
- Modify: `ui/screens/MailThreadPane.kt` (`MailMessageCard`, the `TravelLine` call and function)
- Test: `desktopTest/mail/MailThreadPaneTest.kt`, `desktopTest/mail/MailThreadViewTest.kt`, `desktopTest/mail/MailAnsweringTest.kt`

**Interfaces:**
- Consumes: `MailIntent.travels`, `pathTo`.
- Produces: nothing. `MailMessageCard` shows the per-message Reply and Forward icons only when `!full`.

- [ ] **Step 1: Write the failing tests.**
  - `MailThreadPaneTest`: `the selected message has Reply and Forward once, and the others keep their icons`. In a three-message list, the selected message exposes exactly one "Reply" node and one "Forward" node (its text buttons), and each other message exposes one "Reply" and one "Forward" icon.
  - In tree view the one card shown has exactly one of each.
  - `a reply from the thread still carries what the tree lights`. Replace the two assertions in `the tree says what a reply from the selected message would carry`: the sentence "signed messages travel with a reply from here." is not on the pane, and a captured `MailIntent` from tapping Reply has `travels == 2` for the default branch and `travels == 1` after selecting the root. This keeps the count tested without the line.
  - `MailAnsweringTest` (existing) still finds the composer's own notice. Add `a forward says it goes to people who have not seen it, once`, asserting exactly one node with that text.
- [ ] **Step 2: Run them.** Expected: FAIL (two Replies, the line present).
- [ ] **Step 3: Implement.** Gate the header icons with `if (onAnswer != null && !full)`. Delete `TravelLine` and its call, and the now unused `HorizontalDivider()` under it.
- [ ] **Step 4: Change the tests that pin the old behaviour**, with their reasons: `MailThreadViewTest` taps the last "Reply" and "Forward" by content description and so assumed the doubled set; it now taps the one in the selected row. The sentence test is replaced as above.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `fix: say Reply, Forward and what travels once in a mail thread`

**Testing standard:** 1 (reply and forward through to the composer, which `MailAnsweringTest` does), 2 (the composer is the other screen that says what travels: asserted once), 6: no wire change, and `MailThreadActionsTest` stays green as the pin. 8: no new logic.
**Gap report:** a forged copy has no Reply and keeps its explanation line (`a forged copy says why it cannot be answered` stays).

### Task 13.7: Mail composer: To takes names as you type

**Files:**
- Modify: `mail/MailAddress.kt`, `ui/screens/MailComposer.kt`
- Test: `commonTest/mail/RecipientEntryTest.kt` (new), `desktopTest/mail/MailComposerTest.kt`

**Interfaces:**
- Produces: `fun settleRecipients(raw: String): Pair<List<String>, String>` in `mail/MailAddress.kt`. It splits `raw` at its last separator (space, comma, newline, tab). The head goes through `parseRecipients`; the ships it reads are the first value; whatever is in the head that did not parse, and the unfinished tail, are the second value.
- Consumes: `parseRecipients`, `ShipSuggestions`, `MailEdits.recipientDraft`, `commitRecipients()`.

- [ ] **Step 1: Write the failing tests.**
  - `RecipientEntryTest`: `"~zod "` gives (["~zod"], ""); `"~zod, ~nec ~bu"` gives (["~zod", "~nec"], "~bu"); `"~zod"` gives ([], "~zod"); `"nonsense "` gives ([], "nonsense "); `"~zod,~zod "` gives one ship; `"sampel-palnet "` (no sig) gives ["~sampel-palnet"]; empty gives ([], ""); a trailing newline settles like a space.
  - `MailComposerTest`: `a ship typed and followed by a space becomes a chip`. Type "~nec " in To: a chip "Nec" (or the address) shows, the field is empty, no "Add recipient" button exists. `Enter in To settles what is typed`. `leaving the field settles what is typed`. `picking a suggestion makes a chip at once, as before`. `an unreadable token stays in the field and is named when the message is sent`: "Not an address: nonsense", and nothing goes to the ship. `Send with a half-typed valid ship in the field still goes to it` (the existing `to` getter).
  - The list buttons ("+ Friends") still add their members.
  - The body sent for a message is unchanged: pin the exact JSON in the existing send test.
- [ ] **Step 2: Run them.** Expected: FAIL (no function, the button exists).
- [ ] **Step 3: Implement.** In `onValueChange`, run `settleRecipients`, add the ships to `recipients`, and set the draft to the rest. Add `keyboardOptions`/`keyboardActions` for Enter and Next and an `onFocusChanged` that settles on loss. Remove the "Add recipient" `TextButton` and keep the lists row.
- [ ] **Step 4: Change the tests that pin the old behaviour**, each with its reason: the three clicks on "Add recipient" in `MailComposerTest` now type a trailing space, because the button is gone and typing is the way.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `fix: let the mail To field take names as you type`

**Testing standard:** 1, 3 not applicable (drafts sync as before; the existing draft-keeps-recipients test is the guard), 4 (the unreadable token), 5 (leaving with a half-typed recipient keeps the draft, as `asDraft()` reads both; the existing test `leaving keeps what was written` is extended with a typed-but-unsettled ship), 6 (send body pinned), 8: PIT over `settleRecipients`.
**Gap report:** IME Next on a phone is not exercised by the desktop test.

### Task 13.8: Tasks: rows no wider than 760dp

**Files:**
- Modify: `ui/screens/CalendarScreen.kt` (the `TasksView(` call site only)
- Test: `desktopTest/ui/CalendarScreenTest.kt`

**Interfaces:**
- Consumes: `CappedColumn` (13.3).

- [ ] **Step 1: Write the failing test.** `CalendarScreenTest`: `at 1280dp a task and its date are within 760dp of each other`. The distance from the checkbox's left edge to the date's right edge is at most 760dp and the block is centred. At 400dp the row is unchanged. The filter chips and the add field share the same column.
- [ ] **Step 2: Run it.** Expected: FAIL.
- [ ] **Step 3: Implement.** Wrap the one call in `CappedColumn(760.dp, Modifier.weight(1f))`. Do not touch `TasksView`'s body, which part D changes for its single add button.
- [ ] **Step 4: Run it.** Expected: PASS, with the existing task tests green.
- [ ] **Step 5: Commit** `fix: keep task rows and their dates together on wide windows`

**Testing standard:** 2 (Home's Today list also shows tasks; check its width is its own widget's and leave it). Others not applicable: no write changes.
**Gap report:** if part D has wrapped the Tasks view already, the task is to confirm it and add only the test.

### Task 13.9: My profile shows the profile first

**Files:**
- Modify: `ui/screens/ProfileEditScreen.kt`
- Test: `desktopTest/ui/ProfileEditScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Produces: inside `ProfileEditScreen`, `var editing by remember { mutableStateOf(false) }`. The Profile section draws a view (avatar 96dp with the person's colour, nickname or address, status, bio, the colour as a swatch, an Edit button) when `!editing`, and the existing form with Cancel and Save when `editing`. The header says "My profile" in the view and "Edit profile" in the form. The function name stays.
- Consumes: `Avatar`, `ColorSwatchRow`, the existing `dirty` and `askDiscard` guard.

- [ ] **Step 1: Write the failing tests.**
  - `ProfileEditScreenTest`: `it opens on the profile, not on a form`. No text field is on screen, the nickname, status and bio show as text, and an "Edit" button is there. `Edit opens the form with what is kept`. `Cancel from the form with no change goes back to the view; with a change it asks first, and Discard returns to the view`. `Save sends the same edits and leaves, as before` (the body pinned as in the existing test). `a save the ship refuses stays in the form and says why`. `a profile that is empty says so and offers Edit` (no nickname: the address shows, "Nothing here yet" for the bio).
  - `AppShellTest`: `unsaved profile edits ask before a tab leaves them` keeps passing once it taps Edit first. Add `the sidebar's My profile opens the view`, and Escape on the view leaves it with no question.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** The guard (`dirty && !saving`) is unchanged and only ever true while editing. Back on the view goes back; back in the form with no edit returns to the view.
- [ ] **Step 4: Change the tests that pin the old behaviour**, each with its reason. `the form starts from what is kept` and the two refusal tests tap Edit first. In `AppShellTest`, the waits on "Edit profile" after opening My profile now wait on "My profile" and tap Edit where they type.
- [ ] **Step 5: Run them, with the six `AppShellTest` shards.** Expected: PASS.
- [ ] **Step 6: Commit** `fix: show the profile first and edit it on request`

**Testing standard:** 1, 2 (the sidebar's profile row and the More sheet's both land on the view), 4 (refused save), 5 (leave midway: Escape and the bottom bar from the form ask first, and `a save in flight finishes when the screen is left` is asserted by leaving after Save with a held response and finding the poke on the ship), 6 (body pinned).
**Gap report:** the Keys and Invite sections are untouched.

### Task 13.10: Contacts: Remove goes into the row's menu

**Files:**
- Modify: `ui/screens/ContactsScreen.kt` (`ContactRow`)
- Test: `desktopTest/ui/ContactsAndStatusTest.kt`

**Interfaces:**
- Consumes: `IconButton`, `DropdownMenu`, `DropdownMenuItem`, the existing `removing` set and `onRemove`.
- Produces: `ContactRow` has a "Contact actions" overflow button (content description includes the name) whose menu has one item, "Remove from contacts", in the error colour.

- [ ] **Step 1: Write the failing tests.**
  - `ContactsAndStatusTest`: `no row shows Remove until its menu is opened`. `Remove from the menu removes that contact once` (a double tap on the item calls `onRemoveContact` once, via `removing`). `the book lists only its own, searches, opens and removes` is updated: open the row's menu, tap "Remove from contacts". `a removal the ship refuses says so and the row stays` (the existing `removeProblem` line). `the menu item reads "Removing..." and is disabled while it works`.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Change the test that pins the old behaviour**: the existing remove test clicked the text "Remove" on the row, which is now inside the menu.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `fix: move Remove into the contact row's menu`

**Testing standard:** 1 (`onRemoveContact` is the shell's write on the repo scope; the call is asserted), 4, 5 (the shell runs the write on the repo's scope; test that leaving Contacts while it is held does not cancel it, as the add test does), 6: the request is the shell's and not changed.
**Gap report:** part E's dialog rule ("red actions kept apart") may add a confirmation; if it has, keep it.

### Task 13.11: Threads and followed threads (confirm only)

**Files:**
- Test only: `desktopTest/ui/AccentTextOnScreenTest.kt`, `desktopTest/ui/ThreadParityGuardTest.kt`

- [ ] **Step 1: Run** `AccentTextOnScreenTest` and `ThreadParityGuardTest`. Expected: PASS. Part A made amber on amber read: `an unread thread's pill and the chip above the chat read on their own bands` covers `ThreadIndicator` and `FollowedThreadsChip` in amber and a pale colour.
- [ ] **Step 2: Check the sheet.** `FollowedThreadsUi.kt` draws its unread count in `accentInk` on a plain surface and its band text in `accentInkOnGround`. If no test names the followed threads sheet's own rows, add `the followed threads sheet's counts read, in amber and in a pale colour` to `AccentTextOnScreenTest`, asserting the count's contrast on its row, and say so in the commit. If one exists, change nothing.
- [ ] **Step 3: Commit** only if a test was added: `test: pin the followed threads sheet's counts as readable`.

**Testing standard:** 1 to 8 are part A's and are not repeated. Nothing is built here, which is the point: this row is closed by A, and this task proves it.

### Task 13.12: Search: a blank page that offers something

**Files:**
- Create: `ui/BlankSearch.kt`
- Modify: `ui/screens/SearchScreen.kt`
- Test: `commonTest/ui/BlankSearchTest.kt` (new), `desktopTest/ui/SearchScreenTest.kt`

**Interfaces:**
- Produces: `fun searchPeople(contacts: List<ContactEntity>, chatted: Set<String>, max: Int = 6): List<ContactEntity>`. Those the owner has a chat with, named ones first, then by name, at most `max`, the owner's own ship never in it.
- Consumes: `activeWhomSet` (already in `SearchScreen`), `PersonRow`, `SectionHeader`, `recents`, `highlights`.

- [ ] **Step 1: Write the failing tests.**
  - `BlankSearchTest`: only chatted contacts are chosen; named come before unnamed; at most six; ties break by name, case-folded; an empty set gives none.
  - `SearchScreenTest`: `a blank search shows recent searches, then people, then highlights`. With recents and chatted contacts, both headings show and "Type at least two characters." does not. `with no recents, people show`. `with nothing at all, one line says what search finds and how to narrow it, with the syntax help`. `one character shows the same page and "One more letter to search messages."`. `a person from the blank page opens their chat, and Search keeps what was typed` (the same `SearchDraft` behaviour as results). `too short asks for more, and nothing found says so` is changed (see Step 4).
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** The blank branch (`trimmed.length < 2`) always draws the list: Recent searches if any, People if any, Highlights if shown, else the one-line text. The people are read from the contacts the screen already collects; no new query.
- [ ] **Step 4: Change the test that pins the old behaviour**: `too short asks for more` asserted the sentence "Type at least two characters."
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `fix: show recent searches and people on a blank search`

**Testing standard:** 1, 2 (Search is the only screen that shows it), 4 (contacts that have not loaded give no People heading, not an empty one), 8: PIT over `searchPeople`. 3: recent searches already sync as a setting and are not changed.
**Gap report:** smart search's highlights branch is unchanged.

### Task 13.13: Channel and group info: one heading, one row

**Files:**
- Modify: `ui/screens/GroupInfoPane.kt`
- Test: `desktopTest/ui/GroupInfoPaneTest.kt`

**Interfaces:**
- Produces: `PaneHeading(text)` as the only heading, in `onSurfaceVariant`, `labelLarge`, with `Modifier.semantics { heading() }`. `NotifyHeading` is deleted: the off state is said in the text ("Notifications · off"). `InfoActionRow(icon, label, detail, onClick, trailing: (@Composable () -> Unit)? = chevron, tint: Color? = null)` is the only row, used by Party line, Threads, Members, Moderation, Invite, Group reference (with `trailing = CopyButton`) and Leave group (with `tint = error` and no chevron).
- Consumes: `pressable`, the existing media and level pickers, `ContactMap.conversationColor` for the header avatar's `colorHex` when the group's image is a hex.

- [ ] **Step 1: Write the failing tests.**
  - `GroupInfoPaneTest`: `every heading is one style`. All nodes with the heading semantics ("This channel", "Notifications", "Shared media", "Group · The Crew", "Notifications for the whole group") share one text colour, taken from a captured `onSurfaceVariant`, and none is the accent. `every pressable row starts its label at the same place and is at least 48dp high` (Members, Moderation for an admin, Invite, Group reference, Leave group, and Party line and Threads when present). `Leave group is still in the error colour and still asks first`. `Group reference still copies Tlon's form`. `a group whose image is a colour draws its avatar in it`.
  - The existing tests stay: `everything that can be pressed stands out from the pane`, members, moderation, invite, leave, levels.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** Re-read the file first: parts C and E touch this pane, and their moderation and invite rows may already have moved. Fold whichever rows exist into `InfoActionRow`.
- [ ] **Step 4: Run them, with `ThreadParityGuardTest`.** Expected: PASS.
- [ ] **Step 5: Commit** `fix: one heading style and one row style on channel info`

**Testing standard:** 1, 2 (`GroupInfoScreen`, the phone's page, hosts the same pane: assert its headings too), 4 (a leave the ship refuses, existing), 7 not applicable.
**Gap report:** the notification pill picker keeps its own look: it is a choice, not a row.

### Task 13.14: Loops: a short notice and a "How this works" link

**Files:**
- Modify: `ui/screens/LoopsScreen.kt` (the read-only notice in the loop's detail)
- Test: `desktopTest/ui/LoopsScreenTest.kt`

**Interfaces:**
- Produces: the notice is two lines, "Read-only on this device" and "It can read your chats but cannot send or change anything.", then a "How this works" link and the existing "Authorize writes on this device" button. The link opens an `AlertDialog` holding the long text that is there today, word for word.

- [ ] **Step 1: Write the failing tests.**
  - `LoopsScreenTest`: `a read-only loop says two short lines and offers How this works`. The two lines show and the long sentence ("The write grant is per-device") does not. `How this works shows the full explanation, and closing it leaves the loop alone`. `Authorize writes on this device still turns writes on once and reschedules` (assert `writesAuthorized` in the database, and that the partial update, not a whole-row upsert, was used: a `lastRunAt` stamped between open and tap survives).
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `fix: shorten the loop permission notice and explain it on request`

**Testing standard:** 1, 5 (the authorise write goes through the DAO on the screen's scope, as it does now: do not change it; the test above is the guard), 7 not applicable. Loops run on Android and desktop alike.
**Gap report:** the form's own switch captions ("Off: read-only ...") are left as they are.

### Task 13.15: Local node: Start or Stop first, the rest in a menu

**Files:**
- Modify: `ui/screens/LocalShipSection.kt`
- Test: `desktopTest/ui/LocalShipSectionTest.kt`

**Interfaces:**
- Consumes: `Button`, `OutlinedButton`, `IconButton`, `DropdownMenu`, the existing `localShip` calls.
- Produces: one primary action (`Start` as `Button`, `Stop` as `OutlinedButton`; one style per state, never both), then a "More" overflow with "Copy address", "Show login code" or "Hide login code", and "Check for runtime update". When an update is found the line "vere X is available" and a filled "Upgrade" button replace the check, as now.

- [ ] **Step 1: Write the failing tests.**
  - `LocalShipSectionTest`: `a running node leads with Stop and a stopped one with Start, and only one of them shows`. `the rest is in the menu`: before it is opened there is no "Copy address", "Show login code" or "Check for runtime update". `Copy address from the menu copies the address and says so`. `the login code is shown from the menu on asking, and copied` and `without a kept code it says when one is read` keep their assertions after one extra tap. `a newer runtime is offered and upgraded to` and `an up-to-date runtime says so` start from the menu. `a start that fails says why`, `a comet still booting cannot be started again` and the busy tests are unchanged.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** The menu's items are disabled while `busy`, as the buttons were.
- [ ] **Step 4: Change the tests that pin the old behaviour**, each with its reason: they clicked "Copy address", "Show login code" and "Check for runtime update" directly.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `fix: lead the local node with Start or Stop and fold the rest`

**Testing standard:** 1, 4 (start and stop failures, upgrade failure), 5 (a start or stop in flight finishes if the section is left: `localShip` owns it, and the test holds `start()` open, leaves, and sees it complete), 7: the section is only drawn where `isLocalCometSupported`; its test is a desktop test, and Android has no such section. 3 and 6 do not apply.
**Gap report:** Settings' own page layout belongs to part D; this task changes only what is inside the section.

### Task 13.16: Wording: "your node", everywhere outside the terminal

**Files:**
- Modify: user-visible string literals under `ui/`, `compose/`, `androidMain/.../ui/`, `ai/LoopRunner.kt`, `armillary/BraveLeo.kt`, and `notify/` and `orrery/` strings that a notice or dialog shows. Found with the guard below, not by hand.
- Test: `desktopTest/ui/WordingGuardTest.kt` (new), and every test whose assertion holds an old phrase.

**Interfaces:**
- Produces: `WordingGuardTest`, reading source files and failing with `file:line: phrase` for a user-visible literal that holds any of: `Groundwire node` (after your, this, a, the), `your ship`, `the ship` meaning the person's own, `Not signed in to a ship`, `ship's` for the own node. User-visible means a literal that is an argument of `Text`, `label`, `title`, `placeholder`, `contentDescription`, `tip`, `confirm`, `text =`, a `ProblemLine` or `problemOf` message, or a `const val` or `fun` in a file under `ui/` whose result is drawn. Its allow list is a map from `file` to the phrases that are fine there with a one-line reason each.
- Allowed, with reasons: `ai/ToolCatalog.kt`, `ai/OrreryTools.kt`, `ai/AssistantActions.kt` (read by a model); every `Log` call; the invite message and the bug report body (sent to other people); `LocalShipSection`'s "Local node (beta)" title; group host, party line host and notebook host (roles); "Infinitum server" (a named service).

- [ ] **Step 1: Write the guard first.** Run it. Expected: FAIL, listing the sweep's whole work. Save the list as the task's checklist in the commit body.
- [ ] **Step 2: Sweep in four commits' worth of edits, one commit each**, so a review is bearable: (a) `ui/` dialogs, banners and notices ("your Groundwire node" becomes "your node", with its grammar: "Your Groundwire node's terminal" becomes "Your node's terminal"); (b) `ui/screens/` and `compose/`; (c) `androidMain` and the notices from `ai/LoopRunner.kt` and `armillary/BraveLeo.kt`; (d) the tests that assert the old phrases. After each, run the classes that assert the changed strings.
- [ ] **Step 3: Leave alone, and check by diff.** `git diff -U0 | grep '^[-+]'` over the four commits shows only changed string literals. No change to a JSON key, a `put(...)`, a route, a mark, an `app =` value, a `Regex`, a `startsWith`, an identifier, or a `Log`. A scripted check in the test (`sweepTouchedOnlyLiterals`) is not needed: the diff check is the gate, and it is run by the reviewer.
- [ ] **Step 4: Run the guard and then the full suite.** Expected: PASS. `ComposeResourceGuard`-style tests that read strings from source (`NavLabelsTest`, `AccentTextOnScreenTest`) still pass.
- [ ] **Step 5: Mutation.** PIT over the guard's phrase matcher (extract `fun offending(line: String): String?` into the test's helper and keep a table test of twelve lines: six that must be flagged, six that must not, including a group host and a `Log` call).
- [ ] **Step 6: Commit** `fix: say "your node" everywhere outside the terminal` for the guard, and `fix: ...` per sweep commit with the subject naming the folder.

**Testing standard:** 1 to 7 as the strings' own screens already have them: every changed string is asserted by the test that already names it, updated. 8 as above. The guard is greppability (principle 5) made a test.
**Gap report:** a string built from parts (`"Your " + noun`) can slip past a line-based guard; the review reads the sweep's diff once. Text a model reads is deliberately left, so the Assistant can still say "ship" in its own words.

---

## What each part of the spec maps to

Every row of the table, in order: Statuses and Bookmarks (13.1), Notes (13.2), Notebook and gallery (13.3), Group home (13.4), Empty pane (13.5), Mail thread (13.6), Mail composer (13.7), Tasks (13.8), My profile (13.9), Contacts (13.10), Threads (13.11, confirm), Search (13.12), Channel and group info (13.13), Loops (13.14), Local node (13.15), Wording (13.16, last).

## Known limits, for the owner

- Part D's own single add button and 640dp form caps decide how much of 13.3's `CappedColumn` is shared. If D wrote one, 13.3 uses it.
- The sweep's phrase is "your node", where the app has said "your Groundwire node" 134 times. If the owner prefers the long form, only the guard's list and the replacement change.
