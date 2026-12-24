# Design Review, Part E: Invites, Orrery, Calls Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Tasks are labelled by proposal (10.1, 10.2, 11.1 and so on) so that one engineer can build one proposal alone, and the proposals can follow one another. Build them in the order written: 10.1 comes before everything else in the part, because proposals 11 and 12 call the error card it makes.

**Goal:** Give Invites, Moderation, Orrery, the Assistant, calls and first sign-in one thing to do each, say failures in plain words behind one shared error card, and keep the screens calm.

**Architecture:** One new shared composable, `ErrorCard`, becomes the only way a screen shows a failure. `ProblemLine` keeps its name and its 40 callers and draws an `ErrorCard`, so every `problemOf(...)` site changes at once. The Assistant takes the chat composer's pill and send disc, extracted into one file that both call. Calls reuse the conference tile grid for people without cameras. No call signalling, ship wire or sign-in behaviour changes: only what the screens draw and where the controls sit.

**Tech Stack:** Kotlin, Compose Multiplatform, Material 3, kotlin.test, Compose UI tests on desktop, `FakeShip`.

**Spec:** the design review of 2026-12-22, proposals 10, 11 and 12 (approved, no changes). Parts A (colours) and B (navigation) are already in this branch. The Home page belongs to part C. Calendar, settings and group settings belong to part D. Part F owns the small fixes.

## Global Constraints

- Colours belong to the theme. No new picker, no new setting, no new synced entry. Palette hexes live only in `ui/theme/Theme.kt`. Text and icons in the accent take `MaterialTheme.accentInk`. A chosen thing takes `selectedLook` and says so in words (`saysSelected`).
- Flat monochrome icons from `TalonIcons`. No emoji as icons.
- Buttons come from `TalonButtons.kt` (`MaterialButtonsGuardTest`). Fields from `TalonTextField.kt`. Sheets from `TalonSheets.kt`.
- Every new full-screen section uses `sections.flag()` in both shells. This part adds none. If a task finds it needs one, it declares it in `androidMain/ui/TalonApp.kt` and `commonMain/compose/App.kt`.
- A capability flag is added for any feature one platform lacks, with its row in `Capabilities.kt`. This part adds none. Sign-in scanning already has `isQrScanSupported`, and the sign-in task uses it.
- The chat's message row and the thread's stay in parity. This part does not touch either.
- Never change call signalling, the sign-in request, the Infinitum request, or any ship poke or scry. Where a control moves, its test still asserts the same request body.
- Ship writes run on a repo scope (`repo.carry`), never a screen's `rememberCoroutineScope`.
- Paths below are under `composeApp/src/commonMain/kotlin/io/nisfeb/talon/` unless they name a source set. Tests are under `composeApp/src/<set>/kotlin/io/nisfeb/talon/`.
- Do not edit `gradle.properties`. Commits use the nisfeb identity, local only, no attribution, no scope, subject at most 72 characters, hook never bypassed. Pushing needs the owner's go.
- Prose in comments and docs has no em-dashes and no hard-wrapped markdown.

## Spec map

| Spec bullet | Task |
|---|---|
| 10. Invites: one field that takes an email, phone or address, and one button | 10.2 |
| 10. Link, QR and Infinitum SMS stay, as quiet links | 10.3 |
| 10. Moderation lists what is waiting first | 10.4 |
| 10. Errors say what failed in plain words, the raw text behind Details | 10.1 |
| 10. That error card is used everywhere | 10.1 (every `ProblemLine` site), 10.5 (every other site, and the guard) |
| 11. Cards are neutral, a thin edge marks late in red and waiting in amber | 11.1 |
| 11. Captions drop the plumbing | 11.1 |
| 11. The Assistant uses the chat composer | 11.3 |
| 11. Clear all, Pause, Refresh and "Not high" move into the overflow menu | 11.2 (Pause, Refresh, Not high), 11.3 (Clear all) |
| 11. A screen that needs set-up says what it does and has one button | 11.4 |
| 12. People fill the screen as tiles, the speaker is outlined | 12.1 |
| 12. Leave is solid red and set apart | 12.2 |
| 12. A muted person shows it on their tile | 12.2 |
| 12. Sign-in leads with scanning on phones, desktop keeps the fields first | 12.3 |
| 12. It says what the access code is and where it comes from | 12.3 |

## Rulings

Each is `what - why - cost if wrong`.

1. **Moderation counts join requests only, not reports.** Talon does not read a group's flagged content anywhere today: `AdminGroup` holds `pendingShips` and no reports, and no scry or parser reads them. Reading them is a new wire shape that this part's no-wire-change rule forbids. The list shows "N requests" and "Nothing waiting". Cost if wrong: the mock's "1 request, 1 report" line says only "1 request" until a follow-up adds a `flagged-content` parser against the groups app's own source.
2. **A `~address` typed in the invite field opens a chat with that ship.** Someone with an address is already on Groundwire, so there is nothing to invite them to, and a chat is the useful act. The button stays "Send invite" and the helper line under the field says "Opens a chat with ~x". It goes through `OpenChatRequests.request(whom, null)`, which both shells already collect, so no shell wiring is needed. Cost if wrong: if the owner meant a group invite, a later task adds a group picker; the field and button are unchanged.
3. **"Waiting" on Invites is a device-local list of invites sent from this device, with Resend.** The mock shows it, and the card today forgets every invite when the screen closes (`invitedRecipients` is a screen `remember`). It is stored beside the drafts, per ship, not synced, so no `schemaVersion` entry is needed. An entry is dropped when the owner dismisses it, or after 30 days. Cost if wrong: another device does not show it. Syncing later needs a versioned %settings entry.
4. **`ProblemLine` stays and draws an `ErrorCard`.** Forty call sites already pass a `Problem`. Replacing each would be a large diff with the same result. The in-composer strip (`NoteLine`) takes the compact form of the same card: one line and a Details link, no box. Cost if wrong: none to behaviour, only a second name for one thing.
5. **Amber for "waiting" is a theme token.** `WaitingAmber` and its dark pair sit in `Theme.kt`, exposed as `MaterialTheme.waitingEdge` in `theme/Accent.kt`, next to `accentInk`. It is not the owner's accent, which can be any colour and could collide with red. Cost if wrong: one token to change.
6. **The Assistant shares the chat composer's pill and send disc, not the whole `ChatComposer`.** `ChatComposer` needs a database, the chat repo, a draft store and a send strategy, and 2,500 lines of attachment, sticker, slash and voice logic that the Assistant does not have. The look is the pill and the disc. Both are extracted to `ui/ComposerPill.kt` and both composers call them, with a guard test. Cost if wrong: the two composers can still drift in behaviour such as Enter and Shift+Enter, which the guard does not see.
7. **Voice and Brief me stay as two text chips above the pill, shown when the assistant is idle.** They are a daily action, not plumbing, and putting them in a menu hides them. Attach picture and the glasses camera move into the pill as its paperclip. Cost if wrong: they move into the overflow menu, a small change.
8. **When Pause is on, its banner with Resume stays on screen.** The banner is state, not a control. Only the Pause control, which only exists while not paused, moves into the menu. Cost if wrong: none.
9. **In calls, tiles replace the roster only while nobody's camera is on.** With any camera on, the existing speaker and gallery views and the roster under them stay, because the roster is where an admin moderates people who are not on camera. In the tile view the same tap and long-press (`CallPersonRow`) sit on each tile, so Message and Mute for everyone still work. Cost if wrong: a mixed call looks as it does today.
10. **Leave is solid red in the full-screen and meeting views, which `CallOverlay` also uses for a 1:1 call.** The compact bar's hang-up icon is not changed. Cost if wrong: one more button to colour.
11. **Sign-in order follows whether a scan trigger exists, which the shells set from `isQrScanSupported`.** A phone is a platform with a camera. No new form-factor flag. Cost if wrong: a tablet or a Chromebook with no camera shows the fields first, which is the desktop behaviour anyway.
12. **Other files' raw error text is not all converted here.** The calendar, mail and settings screens keep their inline red lines where they are part D's or are not in this proposal's screens. The guard in 10.5 pins each of them by file and count, so the list can only shrink. Cost if wrong: "used everywhere" is true for every screen this part owns and for every `Problem`, but not yet for the rest.

## Review Focus

1. A raw error never reaches the screen's first line: no URL, class name, "HTTP 502" or "scry groups/v2/groups". It sits behind Details only. (Task 10.1)
2. One typed value, one button: an email opens mail, a phone sends the text, a `~address` opens a chat, and nothing else sends. Each still sends exactly what it sent before. (Task 10.2)
3. The list of groups for Moderation puts a group with something waiting first, and approving a request updates both that list and the group's own page. (Task 10.4)
4. A late card and a waiting card read the same neutral on the page, with only a thin edge and a word telling them apart, in light and dark and at 1.5 times text size. (Task 11.1)
5. Pause, Refresh, Not high and Clear all still send exactly the request they sent, from their new place. (Tasks 11.2, 11.3)
6. The Assistant's text still sends on Enter, keeps dictation, pasted images and mentions, and a run that is stopped or fails keeps the question. (Task 11.3)
7. Leave never sits where Mute is. Leaving still ends the call once. (Task 12.2)
8. On a phone with a scanner the sign-in screen offers scanning first. Desktop shows the fields first and no scan button. A scan that is backed out of keeps what was typed. (Task 12.3)

---

## Proposal 10: Invites and moderation

### Task 10.1: The shared error card

**Files:**
- Create: `ui/ErrorCard.kt`
- Modify: `ui/ProblemLine.kt` (becomes a delegate), `util/NetErrors.kt` (one helper), `ui/ChatComposer.kt` (the strip takes the compact card)
- Test: `commonTest/util/ProblemOfTest.kt`, `desktopTest/ui/ErrorCardTest.kt`, `desktopTest/ui/ComposerFailureTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `Problem(line, details, calm)`, `problemOf`, `errorDetailsOf`, `CopyButton`, `OutlinedButton`, `TextButton`.
- Produces:
  - `@Composable fun ErrorCard(problem: Problem, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null, retryLabel: String = "Try again", compact: Boolean = false)`. The line is the first thing. Beneath it the row `Try again` (when `onRetry` is set) and `Details`. Details toggles the raw text open under the line, in a selectable monospace block with "Copy error details" beside it. With `details == null` there is no Details. A calm problem (a slow ship) is drawn in `onSurfaceVariant` on a neutral surface and an error one in the error colour's edge and icon, never a red slab. The card is a live region, so a screen reader reads it when it appears.
  - `fun Problem.shownLine(): String`, the line with a lone trailing full stop, so a card never shows two.
  - `fun problemOfLine(line: String, cause: Throwable? = null): Problem` in `util/NetErrors.kt`, for the string sites: the line is kept as the words, and `cause` becomes the details through `errorDetailsOf`.
  - `ProblemLine(problem)` becomes `ErrorCard(problem)`. `NoteLine(text, calm, details)` becomes `ErrorCard(Problem(text, details, calm), compact = true)`.

- [ ] **Step 1: Write the failing tests.**
  - `ProblemOfTest`, new test `a line from a string keeps its words, and the cause goes to the details`: `problemOfLine("Couldn't reach Infinitum", IOException("Connect timeout [url=https://x.test/a]"))` has `line == "Couldn't reach Infinitum"` and `details` containing `"https://x.test/a"`. With no cause, `details` is null.
  - `ProblemOfTest`, new test `no line ever carries a path, a status or a class name`: for each of `"scry groups/v2/groups: HTTP 404"`, `"channel PUT: HTTP 500"`, `"java.net.UnknownHostException: nope"`, `"kotlinx.io.IOException: x"`, `problemOf("Couldn't load your groups", RuntimeException(raw)).line` equals `"Couldn't load your groups: something went wrong."` and `details` contains `raw`. For the 404 wording from the Moderation screen the line says it plainly: the existing `readableReason` already maps 502 to 504 to "your Groundwire node is down or out of reach"; add `"scry <app>/<path>: HTTP 404"` and `"HTTP 500"` scry paths to say "your node does not have that" so a missing app is not "something went wrong". Assert `problemOf("Couldn't load your groups", RuntimeException("scry groups/v2/groups: HTTP 404")).line == "Couldn't load your groups: your Groundwire node does not have that."`.
  - `ErrorCardTest` (desktop), `the line shows and the raw text does not until Details is tapped`: show `ErrorCard(Problem("Could not load your groups: your Groundwire node did not answer.", details = "IOException: Connect timeout [url=https://ship.test/x]"))`. Assert the line is displayed, `"https://ship.test/x"` and `"IOException"` are not, and `Details` is. Click Details: the raw text is displayed and `Copy error details` exists. Click Details again: the raw text goes.
  - `ErrorCardTest`, `with no details there is no Details`.
  - `ErrorCardTest`, `Try again shows only where there is something to try, and runs it once`: `onRetry` null shows no `Try again`. With `onRetry` set and `retryLabel = "Refresh"`, the label reads `Refresh` and one click gives one call.
  - `ErrorCardTest`, `a slow ship is calm`: with `calm = true` the card is not in the error colour (compare the line's text colour against `colorScheme.error` through a theme with distinct colours) and says the same words.
  - `ErrorCardTest`, `the card is announced`: the root node has a live-region semantics property.
  - `ErrorCardTest`, `compact is one line with Details beside it` at 320dp width and 1.5 text scale: no label is cut (`assertIsDisplayed` on both, and the card's height is under 80dp).
  - `ErrorCardTest`, `light and dark both read`: the line's contrast against its surface is at least 4.5 in `TalonTheme(darkTheme = false)` and `true`, using the existing `contrast` helper.
  - `ComposerFailureTest`: the strip over the composer for a failed send shows the line and Details, not "Copy error details" by default. Update the assertions that looked for the old copy button: they click Details first.
- [ ] **Step 2: Run them.** Expected: they do not compile (`ErrorCard`, `problemOfLine` missing) or fail on the 404 wording.
- [ ] **Step 3: Implement.** `ErrorCard` owns the layout. `ProblemLine` and `NoteLine` call it. Extend `readableReason` for the scry 404 and 500 shapes only; nothing else about what counts as readable changes.
- [ ] **Step 4: Run them.** Expected: PASS, with `ProblemOfTest`, `ErrorCardTest`, `ComposerFailureTest` and `GroupInvitesScreenTest`, `GroupAdminListScreenTest` still green apart from the assertions that name "Copy error details", which now click Details first.
- [ ] **Step 5: End to end in `AppShellTest`**, test `a groups list the ship cannot read is an error card with Details, and Try again asks the ship again`: open Moderation with `scries` lacking `groups/v2/groups`. Assert the card line is shown, the raw path is not, Details shows it, and Try again adds a second `groups/v2/groups` entry to `FakeShip.requests`.
- [ ] **Step 6: Mutation.** Run PIT, sandboxed, over `problemOfLine`, `Problem.shownLine` and the `readableReason` change. Kill the survivors that matter (the 404 and 500 branches, the full stop trim) or say why not.
- [ ] **Step 7: Commit** `feat: show a failure as one card with the raw text behind Details`

**Testing standard:** 1 end to end (Step 5), 2 every screen that shows it (the composer strip, a group list, and Invites each have a test, and 10.5's guard covers the rest), 4 failure (the whole task), 6 wire n/a (no request changes, stated), 8 mutation (Step 6). Points 3, 5 and 7 do not apply: no setting, no write, no platform gate.

---

### Task 10.2: Invites, one field and one button

**Files:**
- Modify: `ui/FriendInviteService.kt` (`InviteRecipient.Ship`), `ui/InviteFriend.kt` (the card's top half), `ui/screens/GroupInvitesScreen.kt`
- Test: `commonTest/ui/InviteRecipientTest.kt`, `desktopTest/ui/InviteFriendCardTest.kt`, `desktopTest/ui/GroupInvitesScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `classifyInviteRecipient`, `inviteMailtoUri`, `inviteSmsUri`, `NameToShip.resolve`, `OpenChatRequests`, `isDeviceContactsImportSupported`.
- Produces:
  - `data class InviteRecipient.Ship(val ship: String)` and `classifyInviteRecipient(raw)` returning it for anything `isValidPatp` accepts after trimming, with or without the leading `~`.
  - `fun inviteHelper(recipient: InviteRecipient, portalSignedIn: Boolean): String?`, the one line under the field: Email `"Opens an email to <address>"`, Phone `"Opens a text to <e164>"` or, with the portal signed in, `"Sends "message waiting" via Infinitum SMS to <e164>"`, Ship `"Opens a chat with <ship>"`, Invalid its reason, otherwise null. The words are the card's existing ones moved to one function so they are tested.
  - `InviteFriendCard` shows: the title "Invite someone", one field labelled "Email, phone or ~address" with placeholder "Type or pick a contact", the helper, and one `Button("Send invite")`. The old second button ("Invite a friend") and the per-type labels ("Send SMS invite", "Send email invite") go. Where `canImportContacts`, a trailing icon button "Pick a contact" opens the existing contacts list under the field.

- [ ] **Step 1: Write the failing tests.**
  - `InviteRecipientTest` (common): `~zod`, `zod` is not a ship (it is Invalid), `~sampel-palnet` and `sampel-palnet` are `Ship("~sampel-palnet")`, `a@b.co` is Email, `+1 555-234-5678` is Phone, `""` is Empty. A `~` ship with trailing spaces is trimmed. A string with `@` and `~` is an email attempt, not a ship.
  - `InviteRecipientTest`: `inviteHelper` for each recipient, with and without the portal signed in, exactly the words above.
  - `InviteFriendCardTest`, `one field and one button`: the card shows exactly one node with text `Send invite`, none with `Invite a friend`, `Send SMS invite` or `Send email invite`, and one text field. Update the existing tests that clicked those labels (`entering an email opens pre-filled mailto invite and clears the input`, the phone and the fallback ones) to click `Send invite`. Their assertions about what opened and what was sent do not change.
  - `InviteFriendCardTest`, `a ~address opens a chat and sends nothing`: collect `OpenChatRequests.requests`; type `~sampel-palnet`, click `Send invite`; one request with `whom == "~sampel-palnet"`; the uri handler saw nothing and the Infinitum fake saw nothing. The field clears.
  - `InviteFriendCardTest`, `an invalid value says why and sends nothing`: unchanged behaviour, now asserted through the helper line.
  - `InviteFriendCardTest`, `Send invite waits while a text is going`: with the Infinitum fake held, the button is disabled and shows `Sending…`, and a second click sends once.
  - `InviteFriendCardTest`, `on a phone's width the card reads on one line each`: keep the existing 320dp test, with the new labels.
  - `GroupInvitesScreenTest`: the first node under the title is the card's field. `invites screen sends SMS invite by phone number and supports 1-tap contact invite alongside group invites` keeps its assertions on `smsSent` and the contact row, with the new button label.
- [ ] **Step 2: Run them.** Expected: do not compile (`InviteRecipient.Ship` missing).
- [ ] **Step 3: Implement.** The `sendToRecipient` function keeps its branches. Add the `Ship` branch. Move the helper words into `inviteHelper`.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: End to end in `AppShellTest`**, test `an email typed on Invites opens the mail app with the invite, and a ~address opens that chat`: open Invites from the menu, type `friend@example.com`, click `Send invite`, assert the custom `uriHandler` saw `inviteMailtoUri("friend@example.com", "~zod", name)` exactly. Then type `~bus` with a seeded DM list and assert the chat opens and `FakeShip.requests` holds no request to `/apps/groups` for the invite.
- [ ] **Step 6: Wire.** In `InviteFriendCardTest`, pin the exact `mailto:` and `sms:` strings and the Infinitum fake's arguments (`phoneE164`, default billing mode, default expiry days) for each of the three paths, so a refactor cannot change them. These are already built by `inviteMailtoUri`, `inviteSmsUri` and `sendSmsInvite`, which this task does not touch.
- [ ] **Step 7: Mutation.** PIT over `classifyInviteRecipient` (the new branch) and `inviteHelper`.
- [ ] **Step 8: Commit** `feat: invite from one field with one button`

**Testing standard:** 1 end to end (Step 5), 2 every screen that shows it (Invites is the only screen showing the card, asserted), 4 failure (invalid input, Infinitum refusal still falls back to the device, covered by the existing tests that remain), 5 leaving midway is handled in 10.3 with the Waiting list, 6 wire (Step 6), 7 platform gate (`canImportContacts` hides "Pick a contact" on desktop: existing test `contacts import button is hidden when unsupported and no importer is wired` stays; the iOS contacts importer wiring stays untested here and is said so in the gap report), 8 mutation (Step 7). Point 3 does not apply: no synced setting.

---

### Task 10.3: Quiet links, and the Waiting list

**Files:**
- Create: `ui/SentInvites.kt`
- Modify: `ui/InviteFriend.kt`, `ui/screens/GroupInvitesScreen.kt`, `ui/DraftStore.kt` (a sibling store file, not the drafts themselves), both shells (provide the store, as the draft store is provided)
- Test: `commonTest/ui/SentInvitesTest.kt`, `desktopTest/ui/InviteFriendCardTest.kt`, `desktopTest/ui/GroupInvitesScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `FileDraftStore`'s per-ship file pattern, `InviteRecipient`, `SmsInviteResult`.
- Produces:
  - `data class SentInvite(val key: String, val label: String, val how: SentVia, val atMs: Long)` with `enum class SentVia { Email, Text, Link }`. `key` is the recipient's existing `dedupeKey`.
  - `interface SentInvites { val all: StateFlow<List<SentInvite>>; fun add(invite: SentInvite); fun dismiss(key: String) }` with `NoopSentInvites` and `InMemorySentInvites` next to it, and `FileSentInvites(dir, ship)`. Entries older than 30 days are dropped on load. Newest first. One entry per key.
  - `val LocalSentInvites = staticCompositionLocalOf<SentInvites> { NoopSentInvites }`.
  - The card's quiet links, in one row of `TextButton`s under the button: `Copy link` (copies `groundwireInviteMessage`), `Show QR`, and `Infinitum SMS`. Where `LocalTextSharer` is not the Noop, `Copy link` reads `Share link` and uses `rememberInviteFriend`, which is the share sheet with a copy fallback, so the share sheet is not lost. `Infinitum SMS` opens the existing sign-in section (or shows "connected" with Sign out when signed in).
  - Screen: a "Waiting" card listing `SentInvites.all`, each row with the label, "Sent by text, Dec 20", and `Resend` (runs the same send as the button for that key) and a dismiss. An empty list shows no card. The screen's "Invites to groups" keeps its place after it.

- [ ] **Step 1: Write the failing tests.**
  - `SentInvitesTest` (common): add then list gives newest first. Adding the same key twice keeps one, updated. Dismiss removes it. An entry 31 days old is gone after a reload from the same file, and a 29 day old one is not. A second ship's file is separate. A corrupt file loads as empty and is not thrown (failure).
  - `InviteFriendCardTest`, `the three quiet links are links, not buttons`: nodes `Copy link`, `Show QR`, `Infinitum SMS` exist; none of them is the filled `Send invite` button (assert the filled button count is one). `Copy link` puts the invite message on the clipboard fake. With a sharer, the label is `Share link` and the share sheet gets the text, and with the sharer returning false the text is copied and the owner is told. The existing tests that clicked `Copy invite`, `Invite a friend` and `Connect Infinitum SMS` use the new labels, with unchanged assertions.
  - `InviteFriendCardTest`, `a sent invite is recorded, once, with how it went`: after an email, a text through the portal and a text through the device, `SentInvites.all` holds three entries with `Email`, `Text`, `Text`. An invite that failed and fell back to "Send via device" is recorded only when that opens. A refusal records nothing.
  - `GroupInvitesScreenTest`, `Waiting lists what was sent, Resend sends it again, and dismissing removes it`: seed `InMemorySentInvites` with one text entry; assert the row, click Resend and assert `smsSent` has the phone, click dismiss and assert the row is gone. With none, there is no "Waiting" text.
  - `GroupInvitesScreenTest`, `leaving midway: an accept finishes after the screen is left` (leaving midway): hold the `group-join` poke in `FakeShip`, click Accept, tear the screen down, release the poke, and assert the ship got the poke exactly once and the repo's joining flow lists the group. If this fails because the accept runs on the screen's scope, run `repo.acceptInvite`, `rejectInvite` and `cancelJoin` through `repo.carry` in the screen. Do the same test for Decline.
  - `GroupInvitesScreenTest`, `every screen that shows the invite count agrees`: after Accept, the menu badge (`MenuBadges.invites`) and the screen list both drop the invite. Assert both in `AppShellTest`.
- [ ] **Step 2: Run them.** Expected: do not compile (`SentInvites` missing).
- [ ] **Step 3: Implement.** Provide `FileSentInvites` where `FileDraftStore` is provided in `Main.kt` and Android's app class; the tests provide `InMemorySentInvites`.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: End to end in `AppShellTest`**, test `an invite sent is Waiting on Invites after leaving and coming back`: send an email invite from Invites, go to Chats, return, and see the row. Leave the app (new `App()` on the same file) and see it still.
- [ ] **Step 6: Mutation.** PIT over `FileSentInvites` (age cutoff, one per key, order).
- [ ] **Step 7: Commit** `feat: quiet invite links, and a list of invites waiting`

**Testing standard:** 1 end to end (Step 5), 2 every screen that shows it (the screen list and the menu badge, both asserted), 3 sync n/a (device-local, stated in Ruling 3), 4 failure (corrupt file, Infinitum refusal, no share sheet), 5 leaving midway (the accept test), 6 wire (unchanged, asserted in 10.2 Step 6), 7 platform gate (`Share link` depends on `LocalTextSharer`, tested with and without; Android's and iOS's real sharers stay untested), 8 mutation (Step 6).

---

### Task 10.4: Moderation lists what is waiting first

**Files:**
- Modify: `ui/screens/GroupAdminListScreen.kt`, `urbit/GroupAdmin.kt` (a pure ordering helper), `urbit/TlonChatRepo.kt` (optimistic request removal), both shells' call (no new parameters)
- Test: `commonTest/urbit/ModerationOrderTest.kt`, `desktopTest/ui/GroupAdminListScreenTest.kt`, `desktopTest/ui/GroupAdminScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `AdminGroup.pendingShips`, `adminGroupsFlow`, `ErrorCard`.
- Produces:
  - `fun waitingFirst(groups: List<AdminGroup>): List<AdminGroup>`: groups with `pendingShips` first, most requests first, then the rest by title ignoring case, stable.
  - `fun moderationLine(group: AdminGroup): String`: `"1 request"`, `"3 requests"` or `"Nothing waiting"`.
  - The list: a muted intro "Groups you run. What needs an answer is at the top.", a count badge on a row with requests, the existing chevron on the rest, the error card with `Try again` and Details (replacing the thin line and the separate "Try again" button), and one add: the `+` in the top bar, tip "New group". The full-width "Start a group" button goes, except in the empty state, which says "You don't run any groups yet. Start one" and has that one button.
  - `TlonChatRepo.approveRequest` and `denyRequest` remove the ship from that group's `pendingShips` in `adminGroupsFlow` as soon as the poke is accepted, and put it back if the poke is refused, so the list and the group page agree at once.

- [ ] **Step 1: Write the failing tests.**
  - `ModerationOrderTest` (common): three groups with 0, 2 and 1 requests order 2, 1, 0. Equal counts order by title ignoring case. An empty list gives an empty list. The input is not mutated. `moderationLine` for 0, 1, 2 gives the three phrases.
  - `GroupAdminListScreenTest`, `a group with requests leads, says how many, and the rest say nothing is waiting`: two groups, one with a `requests` entry in its `admissions`. The first row is that group with `1 request` and a badge, the second `Nothing waiting`.
  - `GroupAdminListScreenTest`, `there is one way to add a group`: one node `New group` (the icon) and no `Start a group` while groups exist. With no groups, one `Start a group` button and no icon. Update `the Start a group button opens the same new-group form as the plus` to `the one add opens the new-group form`.
  - `GroupAdminListScreenTest`, `a list the ship will not give is an error card`: with the scry removed, the card line, `Details`, and `Try again`; no separate `TextButton` named `Try again` exists besides the card's. Update `a list the ship will not give says it failed, rather than spinning, and Try again asks again` accordingly.
  - `GroupAdminListScreenTest`, `a refresh that fails over a list keeps the list and shows the card above it`.
  - `GroupAdminScreenTest`, `approving a request takes it off the list at once, and a refusal puts it back`: seed the repo's admin groups with a request, approve with the poke held, assert the list's count dropped before the ship answers; refuse the poke (`refuse = { it.mark == "group-action-4" }`) and assert the count returns and the card says the node refused it.
  - `GroupAdminListScreenTest`, `a new group is still made with its title and then opened`: the existing tests for create stay unchanged.
- [ ] **Step 2: Run them.** Expected: do not compile (`waitingFirst`).
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: End to end in `AppShellTest`**, test `moderation lists the group with a request first, opens it, and approving there empties the list`: `FakeShip` has two admin groups, one with `"requests":{"~nec":...}`. Open Moderation from More (phone width) and from the sidebar (wide). Assert the order, open the first, see `Requests · 1`, click Accept, go back, and see `Nothing waiting` on both rows and the badge gone. Assert the poke body is the `ask` approve body that `aGroupAskResolve(ship, approve = true)` builds, unchanged.
- [ ] **Step 6: Mutation.** PIT over `waitingFirst` and `moderationLine`, and the optimistic remove and restore in the repo.
- [ ] **Step 7: Commit** `feat: moderation lists what is waiting first`

**Testing standard:** 1 end to end (Step 5), 2 every screen that shows it (the list, the group's own page and the badge, all asserted after one approve), 3 sync n/a (no setting; the data is the ship's), 4 failure (the list not answering, the refusal), 5 leaving midway (the approve already runs on the repo scope through `pokeAGroup`; add one test that leaves the list while the approve is held and asserts the poke still lands once), 6 wire (Step 5 pins the existing approve body), 8 mutation (Step 6). Point 7 does not apply. Reports are not read (Ruling 1): the gap report says so.

---

### Task 10.5: The error card everywhere, and the guard

**Files:**
- Modify: `ui/InviteFriend.kt` (the error notes), `ui/screens/LoginScreen.kt` (the status line when it is an error), `ui/screens/OrreryScreen.kt`, `ui/screens/OrreryActionsScreen.kt`, `orrery/OrreryViewStore.kt` (`readProblem`), `ui/screens/EveningReviewScreen.kt`, `ui/screens/AssistantScreen.kt`, `ui/PartyLineBar.kt`, `ui/PartyLineFullScreen.kt` (their inline error `Text`s)
- Test: `desktopTest/ui/ErrorCardGuardTest.kt`, `commonTest/orrery/OrreryProblemLinesTest.kt`, plus each screen's existing test class

**Interfaces:**
- Consumes: `ErrorCard`, `problemOfLine`.
- Produces: `fun readProblem(e: Throwable): Problem` in `orrery/OrreryViewStore.kt`, which is `problemOfLine(readProblemSentence(e), e)`. The string functions `readProblemLine` and `readProblemSentence` stay, because other places use them as words.

- [ ] **Step 1: Write the failing tests.**
  - `ErrorCardGuardTest`: reads the commonMain and androidMain sources and fails for any file, not on the pinned list, that has a `Text(` whose arguments contain `colorScheme.error` and that is not inside `ErrorCard.kt`, `TalonButtons.kt` (destructive actions) or a `DestructiveTextButton`. The pinned list is `mapOf(file to count)` for each file that still has inline error text, with the counts as they are when this task lands, and the test also fails when a pinned file's count goes up or when a file is pinned with a count of zero (so it is removed). The message names the file and says to use `ErrorCard`. Files this part owns (Invites, Moderation, Orrery, Assistant, calls, sign-in) are not on the list.
  - `OrreryProblemLinesTest`: `readProblem(IOException("Connect timeout [url=https://o.test/api/state]"))` has the same line as `readProblemSentence`, and `details` holding the URL. Existing assertions on the strings stay.
  - `InviteFriendCardTest`: `Couldn't reach Infinitum SMS invites` shows the line without the exception text, and Details shows it. `portalAuthError` and `contactsError` do the same. The helper line for an invalid value is not an error card: it is the field's own supporting text and stays.
  - `OrreryScreenTest`: update `a ship that never answered says so, and the Actions tab still works`, `what was kept shows at once while the ship does not answer, and says how old it is` and `setting up that fails says why`: each finds the line and, for the first, clicks Details to find the raw text. The "as of 10:42" suffix stays in the line.
  - `LoginScreenTest`: `a wrong code says so and leaves the form to try again` and the unreachable ship test: the status is an error card, and the words are unchanged. Progress and success ("Connecting…", "Connected as") stay plain text.
  - Each test class that already covers a converted screen keeps its other tests unchanged.
- [ ] **Step 2: Run them.** Expected: the guard fails on the unconverted files, the rest do not compile.
- [ ] **Step 3: Implement.** Convert each site. Keep each site's words. Pin the remaining files in the guard.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: End to end in `AppShellTest`**, test `orrery that stops answering is an error card, and a refused login is one`: reuse the fixtures of `orrery 157 prep, radar, and pause failures report clearly and allow retry` and `a login the ship refuses is said on the login form, the ship kept`, now asserting `Details` exists beside each line and the raw text is hidden until it is tapped.
- [ ] **Step 6: Commit** `feat: use the error card on every screen of the part`

**Testing standard:** 1 end to end (Step 5), 2 every screen that shows it (the guard is the check across all screens), 4 failure (the whole task), 6 wire n/a, 8 mutation: the guard's own count logic is a pure function, `fun inlineErrorCount(source: String): Int`, mutation-tested with PIT in the desktop sandbox.

---

## Proposal 11: Orrery and Assistant

### Task 11.1: Neutral cards, a thin edge, and captions without plumbing

**Files:**
- Create: `orrery/ActionCaption.kt`
- Modify: `ui/screens/OrreryActionsScreen.kt`, `ui/theme/Theme.kt` (`WaitingAmber`, `WaitingAmberDark`), `ui/theme/Accent.kt` (`MaterialTheme.waitingEdge`, `MaterialTheme.lateEdge`), `ui/OrreryActionDialog.kt` (the same caption)
- Test: `commonTest/orrery/ActionCaptionTest.kt`, `desktopTest/ui/OrreryLateScreenTest.kt`, `desktopTest/ui/OrreryActionsTest.kt`, `desktopTest/ui/AccentTextGuardTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `OrreryAction`, `lateLine`, `OrreryText.dueText`, `selectedLook` style outline helpers.
- Produces:
  - `fun actionCaption(a: OrreryAction, nowMs: Long, zone: TimeZone, twentyFourHour: Boolean): String` in `orrery/ActionCaption.kt`. Rules: a late action says `lateLine` unchanged, so its words stay "due <time>, <span> late". A message says `"Message to <recipient>"` where the payload names one, else `"Message"`. An event says `"Event, answer by <time>"` when it has a due. A task says `"Due <time>"` or nothing. `by` is shown as `"from <name>"` only when it is a person's name or ship, never for the generator, the analyst, `talon` or `orrery`: `fun isSystemAuthor(by: String): Boolean`. The raw kind word is never shown. `status` other than proposed is shown in words ("Approved", "Waiting on another step").
  - `val MaterialTheme.waitingEdge: Color` and `val MaterialTheme.lateEdge: Color` (the error colour), both `@Composable` getters.
  - `OrreryActionsScreen` draws each card in `surfaceVariant`, with a 3dp left edge: `lateEdge` for late, `waitingEdge` for waiting for you, none for the rest. The text on a card is `onSurface` and `onSurfaceVariant`, never `onPrimaryContainer` or `onErrorContainer`. The edge is also said: a late card has the word "Late" in its heading and its caption, and a waiting one is under "Waiting for you", so colour is never the only signal.

- [ ] **Step 1: Write the failing tests.**
  - `ActionCaptionTest` (common): the generator's message to `~nec` named "Theo Park" in the payload gives `"Message to Theo Park"` and does not contain `"message ·"`, `"from generator"` or `"·"`. An action `by = "~nec"` shows `"from ~nec"` after its caption; `by = "generator"`, `"analyst"`, `"talon"`, `"orrery"`, any casing, show no "from". An event with a due gives `"Event, answer by "` plus the time in the owner's zone and clock (12 and 24 hour). A task with no due gives an empty caption. A late one keeps `lateLine`. Status `approved` appends "Approved". `isSystemAuthor` is true for the four and false for a ship and a name.
  - `OrreryLateScreenTest`, `a late card and a waiting card are the same neutral, with an edge and a word`: draw a late and a waiting action. Assert the card background of both equals `surfaceVariant` (read through `InkedSurface`'s color via a test tag exposing it), the late card's edge node (tag `edge-late`) is `lateEdge` and the waiting card's (`edge-waiting`) is `waitingEdge`, and the words `Late` and `Waiting for you` are present.
  - `OrreryLateScreenTest`: the existing tests (`late ones lead newest due first with their three buttons` and the rest) change their button expectations in 11.2, not here.
  - `OrreryActionsTest`, `a proposal's caption has no plumbing`: a `kind = "message"`, `by = "generator"` action shows no node containing `generator` or ` · `.
  - `AccentTextGuardTest` and a new `WaitingEdgeContrastTest` in desktop: `waitingEdge` against `surface` is at least 3:1 in light and dark (a non-text edge), and `lateEdge` too, for the default theme and for a custom theme with a yellow surface.
  - At 1.5 text scale and 320dp, a card's title, caption and buttons are all displayed.
- [ ] **Step 2: Run them.** Expected: do not compile (`actionCaption`, `waitingEdge`).
- [ ] **Step 3: Implement.** Remove `detail(...)` from the screen and the dialog; both call `actionCaption`.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: End to end in `AppShellTest`**, test `orrery's actions are neutral cards with a late edge, and Done still answers the ship`: `orrery(110)` with one late high action and one waiting. Assert the edges and captions, click `Done` on the late one, and assert the ship got the same `POST /apps/orrery/api/actions/<id>` body the existing late test pins. The existing `a late high action leads Orrery and Snooze 1 h reaches the ship and empties Late` stays and is rerun.
- [ ] **Step 6: Mutation.** PIT over `actionCaption` and `isSystemAuthor`.
- [ ] **Step 7: Commit** `feat: calm orrery cards with a thin edge and plain captions`

**Testing standard:** 1 end to end (Step 5), 2 every screen that shows it (the page and the action dialog both use `actionCaption`, asserted in `OrreryActionsTest` and its dialog tests; Home's orrery suggestions belong to part C and use its own text), 4 failure n/a here, 6 wire (the answer body is unchanged and asserted), 8 mutation (Step 6). Points 3, 5, 7 do not apply.

---

### Task 11.2: Orrery's overflow menu

**Files:**
- Modify: `ui/screens/OrreryScreen.kt`, `ui/screens/OrreryActionsScreen.kt`
- Test: `desktopTest/ui/OrreryScreenTest.kt`, `desktopTest/ui/OrreryLateScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`, `desktopTest/ui/AccentTextOnScreenTest.kt`

**Interfaces:**
- Consumes: `DropdownMenu`, `DropdownMenuItem`, `ErrorCard`, `readProblem`, `onPause`, `onResume`, `onRefreshActions`.
- Produces: the header row is back, the title, and a `⋮` icon button with the description "More". The menu holds `Refresh`, and while not paused and `onPause != null`, `Pause for 2 hours` and `Pause for 8 hours` (the two items the Pause menu has now). The Pause text button and the Refresh icon button leave the header. While a refresh runs, the `⋮` shows the progress ring in its place. A late card's `Done` and `Snooze 1 h` stay as buttons, and `Not high` moves into a `⋮` on that card with the one item `Not high`. The pause banner keeps `Resume` (Ruling 8). Pause failures show as an `ErrorCard` with `Try again` for the last action.

- [ ] **Step 1: Write the failing tests.**
  - `OrreryScreenTest`, `Pause and Refresh are in the menu, not the header`: no node with text `Pause` and no `Refresh` content description exist until the `More` button is clicked, then `Refresh`, `Pause for 2 hours`, `Pause for 8 hours` do. Update `quick pause menu pauses for 2h and paused banner offers resume` to open More first.
  - `OrreryScreenTest`, `Refresh in the menu asks again, once`: `onRefreshActions` and `onOpen(true)` each called once.
  - `OrreryScreenTest`, `while paused the menu has no Pause and the banner has Resume`.
  - `OrreryScreenTest`, `a pause the ship refuses is an error card`: with the pause call returning a failure, an `ErrorCard` shows the node's reason, and Details is there. `Try again` repeats that pause.
  - `OrreryLateScreenTest`, `Not high is on the card's menu`: no `Not high` text until the card's `More` is clicked; then it sends `mark(id, high = false)`. Update `snooze and not high and done each reach the ship and empty Late` to open the card menu.
  - `OrreryLateScreenTest`, `a late card has two buttons and a menu`: `Done`, `Snooze 1 h` and `More`, and no `Not high` on the face. A card the ship carries out has `Snooze 1 h` and `More` only.
  - Leaving midway: `OrreryLateScreenTest`, `a snooze given and the page left still lands` (existing) is kept and reread: the snooze runs on the repo's scope.
- [ ] **Step 2: Run them.** Expected: they fail because the controls are in the header.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: End to end in `AppShellTest`**: update `orrery 157 prep dossier, chained waiting, server browse search, radar in evening review, and cross-screen pause work end to end` and `orrery 157 prep, radar, and pause failures report clearly and allow retry` to open More. Assert the request bodies are unchanged (`POST /apps/orrery/api/pause` with `{"hours":2}` and `{"paused":false}`), and that `orrery older than 157 does not call prep, radar, query, or pause` still holds (no Pause item on a 156 ship).
- [ ] **Step 6: Commit** `feat: move Pause, Refresh and Not high into the overflow menu`

**Testing standard:** 1 end to end (Step 5), 2 every screen that shows it (Pause state also shows in Settings and in the evening review: the cross-screen test keeps asserting both), 4 failure (the refused pause), 5 leaving midway (the snooze test), 6 wire (bodies pinned), 7 n/a, 8 mutation: no new logic, so none, and the gap report says so. Point 3 does not apply.

---

### Task 11.3: The Assistant takes the chat composer

**Files:**
- Create: `ui/ComposerPill.kt`
- Modify: `ui/ChatComposer.kt` (use the pill and the disc), `ui/screens/AssistantScreen.kt` (the composer dock, the header, the conversations list)
- Test: `desktopTest/ui/ComposerPillGuardTest.kt`, `desktopTest/ui/ComposerHeightTest.kt`, `desktopTest/ui/TelegramComposerTest.kt`, `desktopTest/ui/AssistantScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: the pill's shape, colours and focus border from `ChatComposer`, `PILL_ACTION`, `PILL_ACTION_TOUCH`, `LocalChatLook`, `TalonIcons`.
- Produces:
  - `@Composable internal fun ComposerPill(focused: Boolean, onPicture: Boolean, start: Dp, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit)`: the rounded 26dp row, 52dp minimum, with the fill, the border (accent when focused) and the padding, exactly as `ChatComposer` draws now.
  - `@Composable internal fun ComposerSendDisc(sendable: Boolean, label: String, onClick: () -> Unit, icon: ImageVector)`: the 48dp touch target around the 40dp accent disc, grey when not sendable.
  - `@Composable internal fun ComposerField(...)`: the `BasicTextField` decoration with the placeholder, 4dp inset and 10dp vertical padding, shared so the two fields have the same height at every font scale.
  - The Assistant's dock: the same `ComposerPill` holding the attach paperclip (`Attach picture`, and the glasses camera in the same place as a second icon only where `glasses != null`), the field with placeholder `Ask or tell`, the dictation mic where `dictation != null`, and the send disc. While busy the disc becomes Stop. The "Working…" row, the confirm card, the mention and resource pickers and the image strip stay above the pill. `Voice` and `Brief me` become two text chips above the pill, shown when idle (Ruling 7). The label "Ask or tell your assistant…" becomes the placeholder.
  - Header: the title is once, in the app bar. The sidebar's inner title and the `Clear all` text button go. `New conversation` becomes an icon button (description `New conversation`) in the bar. A `⋮` holds `Conversations` (narrow only), `Inspect tools` (where MCP is configured), and `Clear all conversations`, which opens the existing confirm dialog (text Cancel, red Delete).

- [ ] **Step 1: Write the failing tests.**
  - `ComposerPillGuardTest`: the sources of `ChatComposer.kt` and `AssistantScreen.kt` each contain a call to `ComposerPill(` and `ComposerSendDisc(`, and neither contains `RoundedCornerShape(26.dp)` or `PILL_ACTION_TOUCH` outside `ComposerPill.kt`. The message says to change the shared piece.
  - `ComposerHeightTest`: add `the assistant's empty and typed field are the chat's height at 1x, 1.5x and 2x text`, comparing the two fields' heights through their test tags (`composer-field`) at each scale.
  - `TelegramComposerTest`: its pill assertions keep passing unchanged (the extraction does not change the chat's look). Add a golden-free check that the chat's pill height and the assistant's pill height are equal at 1x.
  - `AssistantScreenTest`:
    - `the question box is the chat's pill`: node tag `composer-pill` exists once, the placeholder `Ask or tell` is shown, the old `Ask or tell your assistant…` is not.
    - `Enter sends and Shift+Enter makes a line`, keeping the behaviour the current field has: type, press Enter, the model gets the question; Shift+Enter adds a newline and sends nothing.
    - `Send and Stop share one disc`: when idle the disc says `Send` and is disabled for an empty field; while busy it says `Stop` and one click stops the run, giving the question back (the existing `Stop ends a stalled run at once and gives the question back` is rerun through it).
    - `dictation keeps typed draft and does not auto-submit on manual tap` and `Voice button delegates to shell-provided LocalVoiceController and binds desk` are updated for the chips and the in-pill mic, with unchanged assertions.
    - `Brief me opens the day...` and its two siblings click the chip.
    - `a picture attached shows in the strip and goes with the question` through the paperclip; `a file that is not an image is refused in words` (an `ErrorCard`).
    - `the title is shown once`: exactly one node with text `Assistant` on a phone and on a wide window.
    - `New conversation is an icon, and Clear all is in the menu`: no node with text `Clear all`. Open `More`, click `Clear all conversations`, see the dialog `Delete all conversations?`, click `Cancel` and nothing is deleted, click `Delete` and the conversation DAO is empty and the ship's history clear is called once (the ship call stays on the repo scope). Update the three tests that click the text `New conversation` to use the description.
    - `a mention picker, a slash prompt picker and an image paste work above the pill` (the existing ones kept).
  - Leaving midway: `AssistantScreenTest`, `a run that was started and the screen left still finishes and is kept` (extends `Stop reaches a run after the screen is left and opened again`).
  - `AppShellTest`, `the assistant answers through the chat composer's pill`, end to end with the fake model: type, press the disc, see the answer, the conversation listed, and `Clear all conversations` empties it and sends the ship's clear-history poke exactly once with the body the existing test pins.
- [ ] **Step 2: Run them.** Expected: do not compile (`ComposerPill`).
- [ ] **Step 3: Implement.** Extract first with no behaviour change and rerun the chat's composer tests, then move the Assistant onto it.
- [ ] **Step 4: Run them.** Expected: PASS, with `ChatComposerDictationTest`, `ComposerHeightTest`, `ComposerFailureTest`, `TelegramComposerTest` and `InviteComposerTest` still green.
- [ ] **Step 5: Mutation.** PIT is of little use over drawing code. Run it over the one pure function this task adds, `fun composerSendState(busy: Boolean, hasText: Boolean, hasImages: Boolean, ready: Boolean): SendState` (`Send`, `SendDisabled`, `Stop`), which the Assistant's disc uses and which has its own `commonTest/ui/ComposerSendStateTest.kt` covering the sixteen input combinations.
- [ ] **Step 6: Commit** `feat: give the assistant the chat's composer and a calmer header`

**Testing standard:** 1 end to end (the `AppShellTest` test), 2 every screen that shows it (the Assistant on a phone and wide, the voice overlay's desk, asserted), 4 failure (a model that fails keeps the question: the existing tests stay), 5 leaving midway (the run test), 6 wire (the ship's clear-history body, unchanged), 7 platform gate (dictation and voice depend on `isDictationSupported`, `LocalVoiceController`: tested with and without; the Android and iOS recorders are untested here and the gap report says so), 8 mutation (Step 5). Point 3 does not apply.

---

### Task 11.4: A screen that needs set-up says what it does and has one button

**Files:**
- Create: `ui/NeedsSetup.kt`
- Modify: `ui/screens/OrreryScreen.kt` (`OrrerySetupScreen`, `NotOnHere`), `ui/screens/AssistantScreen.kt` (`AssistantSetupPrompt`)
- Test: `desktopTest/ui/NeedsSetupTest.kt`, `desktopTest/ui/OrreryScreenTest.kt`, `desktopTest/ui/AssistantScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `Button`, `NavIcon`, `ErrorCard`.
- Produces: `@Composable fun NeedsSetup(title: String, whatItDoes: String, buttonLabel: String?, onButton: (() -> Unit)?, problem: Problem? = null, modifier: Modifier = Modifier)`: a centred page with the title, one sentence of what the thing does for the owner, one filled button, and an optional error card above the button. No second button and no link beside it.
- Words, each one sentence of what it does and one button:
  - Orrery switched off: "Orrery keeps track of what you owe and what is coming up, across your chats, mail and calendar." Button `Turn on Orrery` (opens Settings on the Orrery page).
  - Orrery missing on the node: same sentence. Button `Install Orrery` (opens Apps settings).
  - Orrery signed out: same sentence, "Sign in to your node to use it." Button `Open settings`.
  - Not set up on this device (`NotOnHere`): same sentence and "This device needs its own key." Button `Set up this device`, with the error card on failure (`readProblem`).
  - Assistant off: "The Assistant answers questions about your chats, mail and calendar, and does small jobs for you." Button `Turn on Assistant`.
  - Assistant has no model: same sentence. Button `Choose a model`. The model's reason (`modelProblem`) is the card, not a sentence in the body.

- [ ] **Step 1: Write the failing tests.**
  - `NeedsSetupTest`: each state has exactly one clickable button (count nodes with click action and a button role, excluding the nav icon) and its label is the one above; with `buttonLabel = null` there is none; with a `problem` the card shows above the button and Details works; at 320dp and 1.5 text scale the button is reachable by scrolling.
  - `OrreryScreenTest`: `Orrery switched off asks nothing of the ship` (existing intent) now asserts the `Turn on Orrery` label and zero requests to `/apps/orrery`; click calls `onOpenSettings` once. The missing and signed-out cases likewise. `not set up on this device, it says so and offers to try again` and `setting up that fails says why` use the new labels and the card.
  - `AssistantScreenTest`: `an assistant turned off offers one button that opens settings`, and `no model says why in the card, with Choose a model`.
  - `AppShellTest`, `with Orrery off the app asks the ship nothing of it` (existing) and a new `Turn on Orrery lands on the Orrery page of Settings, and back returns`: click the button, see the Settings page for Orrery, press back, and see the setup screen again.
- [ ] **Step 2: Run them.** Expected: do not compile (`NeedsSetup`).
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: say what a screen does and give it one set-up button`

**Testing standard:** 1 end to end (Step 1's `AppShellTest`), 2 every screen that shows it (Orrery and the Assistant, the Home page's orrery card is part C), 4 failure (set-up that fails), 5 n/a (the set-up request is `orreryRepo.ensureEnabled`, which already runs on the repo scope: keep the existing test), 6 wire n/a, 8 mutation n/a (no new logic). Points 3 and 7 do not apply.

---

## Proposal 12: Calls and first sign-in

### Task 12.1: People as tiles, the speaker outlined

**Files:**
- Modify: `ui/CallVideoTiles.kt` (a `PeopleTiles` composable, the speaker outline), `ui/PartyLineFullScreen.kt`, `ui/PartyLineBar.kt` (the opened bar's body)
- Test: `commonTest/ui/PeopleTilesShapeTest.kt`, `desktopTest/ui/PartyLineScreensTest.kt`, `desktopTest/ui/CallSpeakerTest.kt`, `desktopTest/ui/SelectedLookTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `galleryShape`, `VideoTile`, `CallPersonRow`, `selectedOutline`, `Avatar`, `PartyMember`.
- Produces:
  - `@Composable internal fun PeopleTiles(members, selfShip, nameFor, ops: Boolean, onMessage, onRevokeSpeaking, onRestoreSpeaking, modifier)`: every member as a tile that fills the space, in `galleryShape(count, width, height, gap)` columns and rows, the avatar large and centred, the name at the bottom, a muted mark (see 12.2). The speaker's tile has a 2dp outline in `accentInk` and nothing else about it moves (the outline is drawn over, not as a border that shifts the tile). Each tile sits in `CallPersonRow`, so a tap messages them and a long press or right click offers Mute for everyone, as the roster does. Self is first. Listeners by link are not tiles: they stay the line "N listening by link".
  - `fun peopleTileOrder(members: List<PartyMember>, selfShip: String): List<PartyMember>`: self first, then who is speaking, then the rest in the roster's order. Stable, so tiles do not jump on every pause in speech: "who is speaking" uses the member's `speaking` flag at the time of the call and the full screen debounces it with the same `lastSpeaker` hold the video grid has.
  - In `PartyLineFullScreen`, when `partyVideoSupported` and no member's camera is on, and not `directCall`, the body is `PeopleTiles` in place of the roster list (Ruling 9). When any camera is on, the present layout is unchanged. The count line says "3 talking, 4 listening" as the mock does, from `members` and `state.listeners`: `fun headcountLine(talking: Int, listening: Int): String`.

- [ ] **Step 1: Write the failing tests.**
  - `PeopleTilesShapeTest` (common): `peopleTileOrder` puts self first, a speaker second, and keeps others in order; with no speaker the order is self then roster order; one member gives that member. `headcountLine(1, 0)` is `"1 person on the line"`, `(3, 4)` is `"3 on the line, 4 listening"`, `(2, 1)` is `"2 on the line, 1 listening"`. (Use the same words as the existing header so the only change is joined wording: the existing line `"N people on the line · K listening"` stays and this test pins it.)
  - `PartyLineScreensTest`, `with nobody on camera the people fill the screen as tiles`: four members; four nodes with tag `person-tile`, none of them in a list (no lazy column's item semantics), each with the name text. The previous assertions of `the line shows who is on, who is speaking and who is muted` and `a listener has no mic to switch, and is told they are listening` keep their words.
  - `PartyLineScreensTest`, `the speaker's tile is outlined, and only that one`: speaking = one member; that tile has the `speaking` semantic state and the outline node (tag `speaker-outline`); the others have none. When the speaker changes, the outline moves, and a tile's size does not change (compare bounds before and after).
  - `PartyLineScreensTest`, `a tap on a tile messages them and a long press lets an admin mute for everyone`: update `a tap on someone messages them, and an admin mutes them with a right-click or a long press` to tiles; `without an admin's rights, someone is only messaged, and we are not` keeps its assertions.
  - `PartyLineScreensTest`, `a camera on brings back the grid and the roster`: add a member to `videoOnShips`; the people tiles go and the speaker view with the roster under it is there, as the existing gallery test asserts.
  - `PartyLineScreensTest`, `a guest is marked, and has no ship to message` keeps passing on a tile.
  - `PartyLineScreensTest`, `at 1.5 text scale and on a phone, no name is cut and no tile is under 96dp`.
  - `SelectedLookTest`: the call's speaker outline is the accent ink and says it in words for a screen reader ("Speaking"), like other chosen things.
  - `CallSpeakerTest`: unchanged (the speaker output button).
  - `AppShellTest`, `a party line on a phone shows its people as tiles and leaving it works`: the existing call fixtures (`videoCall` helpers) with video off, assert the tiles, then click Leave and assert the engine's `leave` was called once and the screen went away. Never change call signalling: the test asserts the engine saw only the calls it saw before.
- [ ] **Step 2: Run them.** Expected: do not compile (`PeopleTiles`, `peopleTileOrder`).
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Mutation.** PIT over `peopleTileOrder` and `headcountLine`.
- [ ] **Step 6: Commit** `feat: show the people on a call as tiles with the speaker outlined`

**Testing standard:** 1 end to end (Step 1's `AppShellTest`), 2 every screen that shows it (the full-screen view, the meeting view and the opened bar all take `PeopleTiles`, each asserted), 3 n/a, 4 failure (a line that failed to join keeps saying why: existing tests), 5 leaving midway (the existing `full screen fills the window, and leaving the call gives it back`), 6 wire n/a (nothing sent changes, asserted by the engine fake), 7 platform gate (`isPartyVideoSupported` is true on every platform, so the tile view shows on all three; its flag is unchanged), 8 mutation (Step 5).

---

### Task 12.2: Leave is solid red and apart, and mute is on the tile

**Files:**
- Modify: `ui/PartyLineFullScreen.kt` (`ControlButton`, the controls block), `ui/CallVideoTiles.kt` (`VideoTile` and `PeopleTiles` mute mark), `ui/CallOverlay.kt` if it draws its own hang up
- Test: `desktopTest/ui/PartyLineScreensTest.kt`, `desktopTest/ui/CallOverlayTest.kt`, `desktopTest/ui/AccentTextGuardTest.kt`

**Interfaces:**
- Consumes: `ControlButton`, `colorScheme.error`, `colorScheme.onError`, `TalonIcons.MicOff`.
- Produces:
  - A `ControlButton` variant with `containerColor = colorScheme.error` and `contentColor = colorScheme.onError`, used only by Leave and Hang up. The controls block is two rows: Mute, Speaker, Camera, Share and More in the `FlowRow` as now, and Leave alone beneath it with at least 24dp above it, centred, at the same 58dp circle with its word beneath. Leave is never in the `FlowRow`, so it cannot wrap beside Mute.
  - A muted tile carries the mic-off icon in a small disc at the top right as well as beside the name, with the description "Muted" or "Muted by an admin", and the admin-muted one in the error colour. `fun muteLabel(member: PartyMember): String?` returns those, or null.

- [ ] **Step 1: Write the failing tests.**
  - `PartyLineScreensTest`, `Leave is solid red and sits apart from Mute`: the Leave node's background is `colorScheme.error` and its icon `onError` (read through a test tag exposing the colours), its top is at least 24dp below the bottom of the row holding Mute, and no other control is in its row. At a 320dp width and at 1.5 text scale it is still alone in its row and displayed.
  - `PartyLineScreensTest`, `mute, leave and minimize each ask the line` (existing): unchanged assertions, each called once. Add `leave is asked once however many times the tile row recomposes` by toggling the speaker while Leave is held.
  - `PartyLineScreensTest`, `a muted person shows it on their tile, an admin-muted one in red`: three members, one muted, one admin-muted, one not. The first two tiles have a `Muted` and a `Muted by an admin` node respectively; the third has none. `muteLabel` has a `commonTest` case in `PeopleTilesShapeTest`.
  - `PartyLineScreensTest`, `a listener has no mic to switch, and is told they are listening` (existing) keeps passing: the listener's slot is unchanged.
  - `CallOverlayTest`, `an answered call connects, shows its time once live, and hangs up`: `Hang up` is the red one; the existing assertions on `controller.hangup()` stay.
  - `AccentTextGuardTest`: the red on a tile and the button read at 4.5:1 (text) and 3:1 (icon) in light and dark.
- [ ] **Step 2: Run them.** Expected: they fail on colour and position.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: make Leave solid red and apart, and show a muted person on their tile`

**Testing standard:** 1 end to end (extend the `AppShellTest` test from 12.1 with the Leave colour and position, and with a muted member), 2 every screen that shows it (full screen, meeting and 1:1 overlay), 4 failure n/a, 5 leaving midway (Leave while a share is starting still leaves: one test), 6 wire (the leave request is unchanged: asserted by the engine fake and the `TrunkCallE2ETest` which is rerun), 7 n/a, 8 mutation (`muteLabel` is covered by 12.1's PIT run, extended). Point 3 does not apply.

---

### Task 12.3: Sign-in leads with scanning on phones, and explains the access code

**Files:**
- Modify: `ui/screens/LoginScreen.kt`
- Test: `commonTest/ui/LoginLayoutTest.kt`, `desktopTest/ui/LoginScreenTest.kt`, `desktopTest/ui/AppShellTest.kt`

**Interfaces:**
- Consumes: `qrScanIntegration`, `isQrScanSupported` (the flag already exists: A and iOS true, desktop false), `ErrorCard`, `LoginDraft`.
- Produces:
  - `enum class LoginPart { Scan, Or, Fields, Connect }` and `fun loginLayout(canScan: Boolean): List<LoginPart>`: with a scanner `[Scan, Or, Fields, Connect]`, without `[Fields, Connect]`. The screen draws in that order and nothing else decides it. `canScan` is `triggerScan != null`, which the shells already set from `isQrScanSupported` (`App.kt` passes the integration only `if (isQrScanSupported)`, and Android always passes one).
  - With a scanner: a filled `Scan a sign-in code` button on top (the QR icon), then "or", then the two fields, then `Connect` as an outlined button. Without one: the fields, then `Connect` filled, as now.
  - The access-code field is labelled `Access code`, with a standing line beneath it, not a tooltip: "The code that signs you in to your node. Find it at the node's own page, or type +code in its terminal." The node field keeps `Node address`.
  - A failed sign-in shows as an `ErrorCard` (done in 10.5), keeping `friendlyError`'s words. A notice about why we are back keeps its place.

- [ ] **Step 1: Write the failing tests.**
  - `LoginLayoutTest` (common): `loginLayout(true) == [Scan, Or, Fields, Connect]`, `loginLayout(false) == [Fields, Connect]`.
  - `LoginScreenTest`, `with a scanner the sign-in leads with scanning`: with `qrScanIntegration` set, the Scan button's top is above the node field's top, and the `or` text is between them; `Connect` is outlined (not the filled style). Update `a scanned QR fills the form, and Connect uses it`: click `Scan a sign-in code`, the form fills and the message says to tap Connect, as now.
  - `LoginScreenTest`, `with no scanner the fields come first and there is no scan button` (rename of `no scanner, no Scan button, and no local ship, no offer to run one`, same assertions plus the order): the node field is above `Connect` and there is no node with text `Scan`.
  - `LoginScreenTest`, `the access code says what it is and where it comes from`: the node with text starting "The code that signs you in" is displayed without any click, and mentions `+code`. The old label `Access code (+code)` is not shown; `Access code` is. Update the tests that find the field by the old label (`Enter in the code signs in`, `a right code signs in...`) to the new one.
  - `LoginScreenTest`, `backing out of the scanner keeps what was typed` (existing) stays and is rerun with the new button label.
  - `LoginScreenTest`, `a short window scrolls the form to Connect` stays: with the scan block added, `Connect` is still reachable by scrolling at the existing short height.
  - `LoginScreenTest`, `at 1.5 text scale on 320dp nothing is cut`.
  - `AppShellTest`, `first sign-in on a phone leads with scanning, and a scan signs in`: start `app` signed out with a scan integration that returns a payload for the fake ship, click the scan button, click Connect, and see the home list. Assert the login request the fake ship saw is the same one the typed path sends (same path and body shape as `a right code signs in as the ship the cookie names, and keeps the session`), so auth is unchanged. A second test on the desktop shell (no integration) asserts the fields first.
- [ ] **Step 2: Run them.** Expected: do not compile (`loginLayout`), the rest fail on the order.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Mutation.** PIT over `loginLayout`.
- [ ] **Step 6: Commit** `feat: lead sign-in with scanning on phones and explain the access code`

**Testing standard:** 1 end to end (Step 1's `AppShellTest`), 2 every screen that shows it (the first sign-in and "Add ship" and the lapsed-login form are the same composable: one test each asserts the order), 3 n/a, 4 failure (a refused code: the existing tests, now as an error card), 5 n/a, 6 wire (the login request is asserted unchanged), 7 platform gate: `loginLayout(canScan)` is a common function with a test in `commonTest`. The Android ZXing launcher and the iOS AVFoundation scanner stay untested here, and the gap report says so. 8 mutation (Step 5).

---

## Gap report (to fill in when the part is done)

Covered: every bullet in the spec map has a task with a test that asserts it and, where the app can be driven, an `AppShellTest` against `FakeShip`.

Not covered, and said so now:
- Reports are not read or shown (Ruling 1).
- The Android and iOS share sheets, the iOS contacts importer, the Android ZXing launcher, the iOS scanner, the Android and iOS recorders and the real camera on a call are device wiring that the desktop tests reach only through fakes.
- Composer behaviour that the shared pill does not carry (Enter and Shift+Enter, paste) is tested for the Assistant and the chat separately, not as one thing (Ruling 6).
- Inline red text in files outside this part is pinned by `ErrorCardGuardTest` and left for the parts that own those screens (Ruling 12).
- Sent invites are not synced between devices (Ruling 3).
- Pixel layout in a real window on a real phone: screenshots are the lead's to check against the approved mockups.
