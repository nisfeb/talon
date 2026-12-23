# Talon — agent guidance

Talon is a Compose Multiplatform Urbit chat client targeting Android +
JVM Desktop (Linux/macOS/Windows). Source layout:

- `composeApp/src/commonMain` — most features (~26k lines, 139 files)
- `composeApp/src/androidMain` — Android-only deps + background services
  (BootReceiver, LoopAlarmReceiver, TalonSyncService, ShortcutsPublisher)
  that have no desktop concept
- `composeApp/src/desktopMain` — leaf impls only
- `composeApp/src/desktopTest` — most automated tests run here

Common is the default. Reach for a leaf source set only when the work
genuinely can't live in common.

## Cross-platform feature discipline

These principles are load-bearing — apply them when adding features,
debugging, or reviewing PRs. Drift here causes silent platform gaps.

### 1. Capability-flag at the boundary, not in the leaf

Every user-visible feature that one platform doesn't support needs an
`expect val isFooSupported: Boolean` in `composeApp/src/commonMain/.../ui/Capabilities.kt`.
The gating UI lives in `commonMain` as `if (isFooSupported) { … }`.
The non-supporting platform returns `false`.

Existing flags include `isQuickDictationSupported`, `isVoiceMessagesSupported`,
`isOnDeviceAiSupported`, `isOnDeviceAiFeatureSupported(...)`; the
registry at the top of `Capabilities.kt` lists them all.

When you add a feature only one platform can do, the capability flag
is part of the same change — not a follow-up.

### 2. Same-shape interface in common, impl per leaf — with a Noop default

When the *API* is the same but the *backend* differs, write
`interface Foo` in `commonMain` with platform impls in
`androidMain` / `desktopMain`. Always include a `NoopFoo` companion
right next to the interface so a leaf that hasn't implemented it can
wire the no-op and the app still compiles + runs.

Examples: `Notifier` / `NoopNotifier`, `SessionStore`, `UiSettings`,
`AiSettingsRepository`, `SearchEmbedderClient`.

This is the preferred pattern. Use `expect`/`actual` only when every
platform *must* implement (image pickers, `AppDatabaseConstructor`,
`Log`, `Modifier.onSecondaryClick`).

### 3. Don't fake a feature; gate it

If desktop can't do quick dictation because it has no widget, tile or
assistant role, the desktop UI should *not show* its setup buttons.
Don't grey it out; don't show "coming soon"; don't ship a stub that
emits a Toast. Faking creates expectation; gating creates clarity. The
capability flag plus the `if` block in the screen handles this.

### 4. Document new capability flags in `Capabilities.kt`

Every `expect val is*Supported` lives in or near `Capabilities.kt`.
The file's top comment is the registry — add a row when you add a
flag: name, which platforms are true, why the off-platform doesn't
support it. Five lines per flag, max. Grep `expect val is` to find
the inventory.

### 5. Audit by greppability

`grep "expect val is" composeApp/src/commonMain` is the inventory.
After significant work or before a release, scan it: is each flag
still correct? Has the missing capability landed? When DJL ONNX
shipped on desktop, `isOnDeviceAiSupported` flipped from `false` to
`true` — that flag was the *only* place to make the change.

### 6. Android-only code needs a deliberate decision

The compiler won't catch new code in `androidMain` that has no
`commonMain` reference (e.g., a new background service, intent
receiver, or Android-system integration). The mitigation is
convention: when you add Android-only code, decide explicitly
whether it has a desktop analog.

- Yes → add a tracking note in the file's top comment ("desktop
  port pending — needs equivalent for X") so it's discoverable.
- No → say so in the top comment ("Android-only: no desktop analog
  — depends on AlarmManager / BootReceiver / etc.") so the next
  reader doesn't burn time looking for a missing impl.

The 8× imbalance in code volume between `androidMain` and
`desktopMain` is real and growing. New Android-only additions
should be infrequent and intentional.

### 7. A new section is declared with `sections.flag()`, in both shells

This bug shipped with nearly every new menu section: open it, and back
does nothing and picking another section from the menu does nothing.
Each section used to be its own boolean that had to be written into
hand-kept reset lists and given a back handler; the render is a `when`
that shows the first true flag, so one missing from the reset list can
never be left.

Declare every full-screen section as
`var fooOpen by remember { sections.flag() }` in **both** shells
(`androidMain/ui/TalonApp.kt` and `commonMain/compose/App.kt`).
`io.nisfeb.talon.ui.Sections` then resets it and backs out of it without
anyone listing it anywhere. `SectionFlagsGuardTest` fails the build for a
section flag made with `mutableStateOf(false)`. Before calling a new
section done, check that back leaves it and that the menu can switch
away from it, not only that it opens.

Give it a line in `val place = when` in both shells too, in the order of
the `when` that draws it: that is what the menu marks, and what says
whether a phone keeps its bottom bar. `NavPlaceGuardTest` fails the build
without it.

## A message in a thread does what a message in the chat does

A message is drawn by two composables: `MessageRow` in `DmChatScreen.kt` for the chat, and `ThreadMessage` in `ThreadList.kt` for a thread's parent and replies. Features added to the chat's row kept missing from the thread's. The names on a reaction's hover were missing because the thread had its own copy of the chip.

- Share the piece, never copy it. A chip, card or affordance on a message is one composable that both rows call (`MessageAvatar`, `MessageLinkCards`, `MessageActionsDots`, `ReactionChip`, `StoryRenderer`).
- A change to one row is made to the other in the same change. Where the thread truly differs (a reply has no thread of its own), say so in the guard's list.
- Test both. A message behaviour tested in the chat gets the same test in `ThreadListTest`.

`ThreadParityGuardTest` fails the build when the chat's row calls a composable the thread's row does not. Its `chatOnly` list names each exception with why. The guard sees only the composables the two rows call. It does not see the action menus, the composer or what a tap does, so those stay on the reviewer.

## Test coverage caveat

`desktopTest` (~7k lines) carries most of the automated coverage.
`commonTest` only has 3 files. Pure-logic tests should land in
`commonTest` so both targets exercise them, not in `desktopTest`.
Bugs that only manifest under the Room Android driver, MediaPipe
text task, or Android activity-lifecycle won't be caught by CI —
that's the gap to be aware of when shipping Android-specific changes.

## Testing standard

A feature or fix is not done until its tests cover each of these that
applies. Do them unasked, as part of the change.

1. **The promise, end to end.** Test what the user was promised through
   the whole app (`AppShellTest`'s `app {}` against `FakeShip`), not only
   the unit. "Off means off" is `FakeShip.requests` holding no request to
   that app.
2. **Every screen that shows it.** After a write, check each screen that
   shows the data, not just the one it was written from: the home page's
   today, not only the calendar. Optimistic state belongs in the repo,
   where every screen reads it.
3. **Sync.** A setting that travels is pushed from one device and applied
   on another, and an older entry cannot undo it.
4. **Failure.** The ship refuses, does not answer, or lacks the app. No
   answer is not empty. Say what failed, and keep what must be retried.
5. **Leaving midway.** Leave the screen during a write and the write
   still finishes. Ship writes run on a repo scope (`CalendarRepo.carry`),
   never a screen's `rememberCoroutineScope`. Test on real time: the
   virtual clock in `runComposeUiTest` hides waits.
6. **Wire.** Check request bodies against the ship app's own parser
   source, and pin the exact bodies in a test.
7. **Platform gates.** Android- or iOS-only paths call a common function
   that has a test in `commonTest`. Say which device wiring stays untested.
8. **Mutation.** Run PIT over the new logic, sandboxed (a read-only
   worktree, its own `user.home`, classes copied outside it; never the
   real tree). Kill the survivors that matter, or say why not.
9. **Gap report.** Before calling it done, list what is covered and what
   is not.

## Build artifacts

- Android release APKs: `androidApp/build/outputs/apk/release/`
  (the Android application is its own module; `:composeApp` is a
  KMP library holding the shared code, desktop app and iOS framework)
  (per-ABI splits + universal — see ABI splits in build.gradle.kts)
- Desktop AppImage: `dist/Talon-x86_64.AppImage` via
  `scripts/build-appimage.sh` (depends on `slimReleaseDistributable`
  Gradle task, which strips non-host native libs)
- Icons: material-icons-core plus `ui/icons/TalonIcons.kt`, a generated
  copy of the few extended icons the app uses. The extended library is
  a desktop test dependency only (it made the iOS link run out of
  memory on the free CI runner). To add or change one: edit
  `desktopTest/.../icons/TalonIconSources.kt`, then
  `TALON_GENERATE_ICONS=1 ./gradlew :composeApp:desktopTest --tests '*GenerateTalonIcons'`;
  `TalonIconsFidelityTest` proves the copies equal the originals.

## Releasing — let CI ship, don't `gh release create`

The full ship workflow is bump version → commit → tag → push tag.
That triggers `.github/workflows/release.yml`, which signs APKs with
the real release keystore, builds the desktop matrix, generates
`latest.json`, and publishes the GitHub Release. Local builds are
debug-signed because `RELEASE_KEYSTORE_PROPS` isn't set in dev envs;
uploading them via `gh release create` puts mismatched-cert artifacts
on the same release and breaks the in-app upgrade path with a generic
"App not installed" error. rc27/28/29 all shipped this way before the
mistake was caught — see RELEASE.md "CI publishes the release" for
the post-mortem.

Local `assembleRelease` / `build-appimage.sh` are for smoke testing
the build still works before pushing the tag. Do not upload their
output.

## Notification path (desktop)

`SystemNotifier` (desktopMain) shells out to `notify-send`, then
`gdbus`, on Linux; a backend that fails is demoted for the session,
and the AWT tray is the final fallback. macOS and Windows use the AWT
`TrayIcon` from the start: on macOS it is attributed to Talon.app
(`osascript` showed Script Editor's icon), and on Windows it is a
native toast. The inline
`trayState.sendNotification(...)` lambda was replaced because AWT
balloons on Linux don't go through libnotify and look out of place.
Manual smoke: `./gradlew :composeApp:notifierSmoke`.

## Party Manager (bridge/)

The `bridge/` module is a JVM-only, Linux-audio-only headless party
line member with a desktop window. It has its own guidance in
`bridge/CLAUDE.md` (read it before touching `bridge/`) and a user
guide in `docs/party-manager.md`. The cross-platform rules above do
not apply there: it is deliberately desktop.
