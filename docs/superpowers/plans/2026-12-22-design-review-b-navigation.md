# Design Review, Part B: Navigation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Put navigation in one place that never leaves: a bottom bar on phones and a labelled sidebar on desktop, both with real counts.

**Architecture:** One frame, `AppFrame`, wraps everything a shell draws. It holds the sidebar where the window is wide and the bottom bar where it is not, so a section no longer hides them. Both shells feed it the same list of items, the same counts and the same current item.

**Tech Stack:** Kotlin, Compose Multiplatform, Material 3, kotlin.test, Compose UI tests on desktop.

**Spec:** lattice wiki `specs/2026-12-22-talon-design-review`, proposals 2 and 3 (approved 2026-12-22, no changes). Part A (proposal 1) is PR #157, which this branch is stacked on.

## Global Constraints

- The bar holds four sections and More. The four are the first four of the owner's menu order that are visible and that the ship can open. Settings and My profile are skipped, because More always holds them.
- The bar is hidden inside an open chat. It is also hidden while the keyboard is up.
- Bar: 64dp high, a 1dp line on top, 22dp icon, 12sp label, the count over the icon's top right. The current tab is bold and in the accent ink.
- Sidebar: 184dp wide, icon, label and count, corner radius 8. The current row takes `selectedLook`. Labels show at 1100dp and wider. From 840dp to 1100dp it is icons only.
- The sidebar's collapse is remembered on the device. It is not synced.
- Settings and the profile sit at the bottom of the sidebar whatever the owner's order says.
- Hidden items stay hidden, and stay reachable from a wide window's overflow menu.
- No new colour, no new synced setting, no change to any item's default visibility.
- Every section is still declared with `sections.flag()` in both shells, and leaving one still goes through `sections.leave`.
- Do not edit `gradle.properties`. Run Gradle with `--no-daemon`.
- Commits use the nisfeb identity, local only, no AI attribution, no scope, subject at most 72 characters, hook never bypassed. Pushing needs the owner's go.

## Review Focus

1. A ship without Mail or Orrery: the next item moves up into the bar, with no gap and no dead tab. (Task 1)
2. An owner who hid nearly everything: the bar shows fewer than four and More still reaches Settings and the profile. (Task 1)
3. Unsaved profile edits, then a tap on a tab: the question is asked and nothing is lost. (Task 4)
4. A count that is not known, because the ship has not answered: no number, never a zero that reads as "nothing". (Task 2)
5. A window dragged from wide to narrow with a section open: the section stays open and the bar replaces the sidebar. (Task 4)

Paths below are under `composeApp/src/commonMain/kotlin/io/nisfeb/talon/` unless they name a source set. Tests are under `composeApp/src/<set>/kotlin/io/nisfeb/talon/`.

---

### Task 1: What goes where

**Files:**
- Modify: `ui/RailItem.kt`, `ui/MenuBadges.kt`
- Test: `commonTest/ui/NavItemsTest.kt`, `commonTest/ui/MenuBadgesTest.kt`

**Interfaces:**
- Consumes: `Map<RailItem, Boolean>.isVisible(item)`.
- Produces:
  - `fun barItems(order: List<RailItem>, visibility: Map<RailItem, Boolean>, canOpen: (RailItem) -> Boolean = { true }): List<RailItem>`
  - `fun moreItems(order, visibility, canOpen): List<RailItem>`: the other visible ones, always with Administration, never Settings or Profile.
  - `fun sidebarItems(order, visibility, canOpen): List<RailItem>`: every visible one except Settings and Profile.
  - `data class NavBadge(val count: Int? = null, val more: Boolean = false)` with `val label: String?`. A null count is a dot. `more` adds a plus.
  - `MenuBadges.badge(item: RailItem): NavBadge?` and `MenuBadges.combined(items: List<RailItem>): NavBadge?`.

- [ ] **Step 1: Write the failing tests**

`NavItemsTest`: default order with everything visible gives `Home, Chats, Mail, Calendar`. Without Mail it gives `Home, Chats, Calendar, Tasks`. With Settings and Profile first in the order it gives the same four. With only Chats visible, the bar is `[Chats]` and More is `[Administration]`. Bar and More share nothing, and together they hold every visible item except Settings and Profile. `sidebarItems` keeps the owner's order and drops those two.

`MenuBadgesTest`: 0 shows nothing, 7 shows "7", 120 shows "99+", a first page of 50 with more behind it shows "50+", fresh statuses show a dot. Counts of 2 and 3 combine to "5". A count and a dot combine to the count. Only dots combine to a dot. Nothing combines to null.

- [ ] **Step 2: Run them.** Expected: they do not compile, the functions are missing.
- [ ] **Step 3: Implement.** `MenuBadges` gains `chats`, `mail`, `mailMore`, `invites`, `calendarOffers`, `actions` and `notices` as numbers. Statuses and Assistant stay as Booleans, because they have no number to show.
- [ ] **Step 4: Run them.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: work out the bar, the sidebar and their counts`

### Task 2: The same counts in both shells

**Files:**
- Create: `ui/NavBadges.kt`
- Modify: `compose/App.kt`, `androidMain/ui/TalonApp.kt`, `ui/screens/DmListScreen.kt` (share the unread sum)
- Test: `desktopTest/ui/NavBadgesTest.kt`

**Interfaces:**
- Consumes: `MenuBadges` from Task 1.
- Produces: `@Composable fun rememberMenuBadges(...): MenuBadges`, taking the repositories both shells already hold. `internal fun chatsUnread(...)`, the sum the chat list and the badge both use.

- [ ] **Step 1: Write the failing tests** against an in-memory database: two chats with 3 and 4 unread give 7. A chat of a group since left does not count. A muted chat counts as it does in the list. A mailbox that has not answered gives no badge. Two offered calendars give 2. Reading the chat takes the number away.
- [ ] **Step 2: Run them.** Expected: they do not compile.
- [ ] **Step 3: Implement**, moving each shell's own collection into the one function. Android gains the dots it was missing for statuses, invites and calendar offers.
- [ ] **Step 4: Run them.** Expected: PASS, with `HomeListTest` and `AppShellTest` still green.
- [ ] **Step 5: Commit** `feat: count what waits in every section, on every platform`

### Task 3: The bar, the sheet and the sidebar

**Files:**
- Create: `ui/BottomBar.kt`, `ui/MoreSheet.kt`, `ui/Sidebar.kt`
- Modify: `ui/UiSettings.kt`, `ui/FileUiSettings.kt` and Android's settings (`sidebarCollapsed`)
- Test: `desktopTest/ui/BottomBarTest.kt`, `desktopTest/ui/MoreSheetTest.kt`, `desktopTest/ui/SidebarTest.kt`

**Interfaces:**
- Consumes: `NavBadge`, `railIcon`, `railLabel`, `Modifier.selectedLook`, `MaterialTheme.accentInk`, `ModalBottomSheet` from `TalonSheets.kt`.
- Produces:
  - `BottomBar(items, current: RailItem?, badges: MenuBadges, more: NavBadge?, onItem: (RailItem) -> Unit, onMore: () -> Unit)`
  - `MoreSheet(items, badges, profile: NavProfile, onItem, onContacts, onLocations: (() -> Unit)?, onEditMenu, onInviteFriend: (() -> Unit)?, onDismiss)`
  - `Sidebar(items, current, badges, profile: NavProfile, labelled: Boolean, onItem, onToggle: (() -> Unit)?, onHide: (RailItem) -> Unit, onEditMenu, onSwitchShip: (() -> Unit)?)`
  - `data class NavProfile(val ship: String, val name: String?, val avatar: String?, val colorHex: String?)`
  - `UiSettings.sidebarCollapsed: StateFlow<Boolean>` and `setSidebarCollapsed(value: Boolean)`

- [ ] **Step 1: Write the failing tests.** The bar is 64dp high with a tap target of at least 48dp per tab. Its current tab is selected to a screen reader, and "Chats, 7 unread" is what one hears. At 1.5 times text size no label is cut. The sheet lists what is not in the bar, then Contacts, Edit menu and Settings, and closes when something is chosen. A labelled sidebar is 184dp and shows "Chats" and "7". Collapsed it is 64dp and keeps the labels as descriptions. Settings and the profile are the last things in it. Collapsing survives a new `FileUiSettings` on the same file.
- [ ] **Step 2: Run them.** Expected: they do not compile.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run them.** Expected: PASS, in light and dark.
- [ ] **Step 5: Commit** `feat: draw the bottom bar, the More sheet and the sidebar`

### Task 4: The frame, in the shared shell

**Files:**
- Create: `ui/AppFrame.kt`
- Modify: `compose/App.kt`, `ui/DesktopShell.kt` (panes only), `ui/ChatPaneScaffold.kt`, `ui/NavIcon` where it is declared, `ui/screens/ProfileEditScreen.kt`, `ui/screens/DmListScreen.kt` (no ⋮ in a narrow window)
- Test: `desktopTest/ui/AppFrameTest.kt`, `desktopTest/ui/AppShellTest.kt`, `desktopTest/ui/DesktopShellTest.kt`, `commonTest/ui/NarrowLayoutTest.kt`

**Interfaces:**
- Consumes: Tasks 1 to 3.
- Produces: `AppFrame(wide: Boolean, bar: Boolean, sidebar: @Composable () -> Unit, bottomBar: @Composable () -> Unit, content: @Composable () -> Unit)`. `LocalNavRoot: ProvidableCompositionLocal<Boolean>`, true while the screen is one the bar or sidebar holds. `NavIcon` then draws no back arrow.

- [ ] **Step 1: Write the failing end-to-end tests** in `AppShellTest`:
  - Wide: every section keeps the sidebar on screen, marks its own row and shows no back arrow. Escape still returns to the list.
  - Narrow: Chats, Mail and Calendar switch from the bar. The bar goes away inside a chat and comes back on leaving it. More opens Orrery, and back leaves it.
  - Unsaved profile edits ask before a tab leaves them.
  - Wide to narrow with Settings open leaves Settings open.
  - Screens outside the menu (Contacts, a group's page) keep their back arrow.
- [ ] **Step 2: Run them.** Expected: FAIL, because a section takes the whole window today.
- [ ] **Step 3: Implement.** Move the items, counts and `onRailItemClicked` out of the final `else` of the render `when` to above it. Leave the branches as they are and wrap them all, except sign-in, the QR screen and the image viewer. The frame takes the side and bottom insets once. Pane widths are measured beside the sidebar, not across the window.
- [ ] **Step 4: Change the tests that pin the old behaviour**, each with its reason: "every full-screen section opens from the rail and its Back returns to the list" asserted that a section covers the rail, which proposal 3 reverses.
- [ ] **Step 5: Run them.** Expected: PASS.
- [ ] **Step 6: Commit** `feat: keep the sidebar and the bottom bar on every section`

### Task 5: The frame on Android, and the drawer goes

**Files:**
- Modify: `androidMain/ui/TalonApp.kt`, `ui/Capabilities.kt` and its three leaves (`isDrawerNavigation` goes)
- Delete: `ui/TalonDrawer.kt`, `ui/SectionsDrawer.kt` and their tests, once nothing calls them
- Test: `commonTest/ui/NavCurrentTest.kt`, `desktopTest/ui/BackStackGuardTest.kt`

**Interfaces:**
- Consumes: Tasks 1 to 4.
- Produces: `fun barShown(sectionOpen: Boolean, chatOpen: Boolean, fullWindow: Boolean, keyboard: Boolean): Boolean` in `ui/AppFrame.kt`, which both shells call.

- [ ] **Step 1: Write the failing test** for `barShown`: shown on the list and on a section, hidden in a chat, shown for a section opened over a chat, hidden for a full window and for the keyboard.
- [ ] **Step 2: Run it.** Expected: it does not compile.
- [ ] **Step 3: Implement.** The ship picker's drawer stays. A tap on Chats with a chat under the section lands on the list.
- [ ] **Step 4: Run the full suite and `:androidApp:assembleDebug`.** Expected: PASS and BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** `feat: give Android the bottom bar in place of the drawer`

### Task 6: Moderation in the group, and the words

**Files:**
- Modify: `ui/screens/GroupInfoPane.kt`, `ui/screens/SidebarSettingsScreen.kt`, `ui/screens/SettingsScreen.kt`, `DESIGN.md`, `CLAUDE.md` (principle 7's "drawer")
- Test: `desktopTest/ui/GroupInfoPaneTest.kt`, `desktopTest/ui/SidebarSettingsScreenTest.kt`

- [ ] **Step 1: Write the failing tests.** An admin's group page has "Moderation", which opens that group's admin screen. A member's has none. The menu page is called "Edit menu" everywhere, shows Chats, Settings and My profile as always on, and says the first four are the phone's bar.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run the full suite, mutation testing on Tasks 1 and 5's pure functions, and screenshots at 390, 1000 and 1280dp in light and dark.** Expected: PASS, and each picture agrees with its mockup.
- [ ] **Step 5: Commit** `feat: moderate a group from its own page`

## Known limit, for the owner

A new user's bar holds Chats, Calendar and Invites, because Home and Mail are off by default. Turning them on is a synced default, so it needs its own schema version and its own decision.
