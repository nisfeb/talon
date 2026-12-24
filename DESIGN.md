# Talon — Design System

This document is the canonical reference for Talon's visual identity. When
building new features, pull from `MaterialTheme.colorScheme` and
`MaterialTheme.typography`; do not hardcode hex values or font sizes in
composables. If something here stops matching the Play Store art, the
store art wins — update this doc and the theme to track it.

## Brand

**Talon** is a native Urbit chat client for Android, Linux, macOS, and
Windows. The visual identity is: sharp, modern, slightly brutalist —
"a tool, not a toy." The icon is a stylized raptor talon curling
around a negative-space chat bubble. Two dominant colors: amber on
deep indigo.

## Palette

### Brand anchors

| Role          | Hex        | Meaning                                         |
|---------------|------------|-------------------------------------------------|
| Amber 500     | `#F59E0B`  | Primary. Talon mark, call-to-action.            |
| Amber 400     | `#FBBF24`  | Primary on dark backgrounds.                    |
| Amber 700     | `#B45309`  | Amber as text and icons on light backgrounds.   |
| Indigo 950    | `#1E1B4B`  | Store-art background, deep secondary container. |
| Indigo 700    | `#4338CA`  | Secondary. Mentions, quotes, links.             |
| Emerald 600   | `#059669`  | Tertiary. Success, delivered, online.           |
| Red 600       | `#DC2626`  | Destructive. Delete, send failures.             |

### Neutrals (stone ramp)

Warm neutrals, not pure grays — they sit better next to amber.

| Stone | Hex        | Light-mode use               | Dark-mode use           |
|-------|------------|------------------------------|-------------------------|
| 50    | `#FAFAF9`  | background                   | onBackground / onSurface|
| 100   | `#F5F5F4`  | surfaceVariant               | —                       |
| 200   | `#E7E5E4`  | outlineVariant               | —                       |
| 400   | `#A8A29E`  | outline                      | onSurfaceVariant        |
| 600   | `#57534E`  | onSurfaceVariant             | —                       |
| 900   | `#1C1917`  | onBackground, onPrimary      | onPrimary               |

### Material3 mapping

See `composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/theme/Theme.kt`
for the full `lightColorScheme` / `darkColorScheme` wiring (shared
across Android and desktop). Role assignments:

- `primary` — a fill, never words. The solid accent is the screen's one
  main action. It is also unread badges, switches, progress, the focus
  ring and the send button.
- accent ink (`MaterialTheme.accentInk`) — the accent as text, an icon or
  an outline: links to more, text buttons, headings, what is selected. It
  is the accent itself where that is 4.5:1, else the nearest shade that
  is, so it holds for a profile colour and a custom theme too.
- selected (`Modifier.selectedLook`, `selectedOutline()`) — an accent tint
  with an outline and words in the ink. Everything selected looks like
  this: chips, tabs, rows, days, the rail, preset cards.
- a coloured band or card (`InkedSurface`, or `AccentInkOn(ground)` where
  it is not a Surface) — the accent words on it take an ink that reads
  there. `AccentTextGuardTest` fails the build for the misses it can see.
- `secondary` — mention tokens, link color, quote accent bar, citation chips.
- `tertiary` — sync-confirmed checkmarks, voice-message accent, delivery ticks.
- `surface` — message list background.
- `surfaceVariant` — incoming message bubble, quote preview row, inline code bg.
- `error` — delete button, send failures, form validation.

### Dynamic color is off (Android)

Android's Material You dynamic theming is explicitly disabled. Brand
consistency with the store listing takes priority over per-device wallpaper
integration. If we later want user-facing customization, expose it as an
opt-in setting, not the default. (Desktop has no equivalent.)

## Typography

Type families (downloadable fonts, to be wired in `res/font/`):

- **Space Grotesk** — display / titles. Matches the Talon wordmark in the
  feature graphic. Weights: 500, 700.
- **Inter** — body, labels, all UI text. Weights: 400, 500, 600.
- **JetBrains Mono** — patps, ship IDs, inline code, code blocks.

Until fonts are wired, `FontFamily.Default` is used — layout/spacing is
already final in `Typography.kt` so switching families is a one-line swap.

### Scale (Material3 roles)

| Token          | Family  | Weight    | Size | Line | Use                               |
|----------------|---------|-----------|------|------|-----------------------------------|
| displayLarge   | Display | Bold      | 40   | 48   | Splash screens, empty states.     |
| headlineMedium | Display | SemiBold  | 24   | 30   | Settings sections.                |
| titleLarge     | Display | SemiBold  | 20   | 26   | Screen titles.                    |
| titleMedium    | Body    | SemiBold  | 16   | 22   | Row titles, sheet headers.        |
| titleSmall     | Body    | SemiBold  | 14   | 20   | Subsection labels.                |
| bodyLarge      | Body    | Regular   | 16   | 22   | Message body (primary reading).   |
| bodyMedium     | Body    | Regular   | 14   | 20   | Composer, most body text.         |
| bodySmall      | Body    | Regular   | 12   | 16   | Timestamps, hint text.            |
| labelLarge     | Body    | Medium    | 14   | 18   | Buttons, toggles.                 |
| labelMedium    | Body    | Medium    | 12   | 16   | Counters, small pills.            |
| labelSmall     | Body    | Medium    | 11   | 14   | Badges, tiny metadata.            |

## Shapes

Corners come from `TalonShapes` in `Theme.kt`, never from a literal:
`extraSmall` 6dp (fields, menus), `small` 8dp (chips, buttons, tabs),
`medium` 10dp and `large` 12dp (cards), `extraLarge` 12dp (dialogs and
sheets). Nothing in Talon is a pill but a badge, a dot or an avatar.

Material draws its buttons as pills whatever the theme says, so the app
uses `io.nisfeb.talon.ui.Button`, `OutlinedButton` and `TextButton`
(`TalonButtons.kt`): the same parameters, with `small` corners.
`MaterialButtonsGuardTest` fails the build for app code importing
Material's.

## Popups

Every popup is drawn in `surface`: dialogs, menus, sheets and Talon's
own overlays. The theme sets `surfaceContainerLow`, `surfaceContainer`
and `surfaceContainerHigh` to the surface colour for this, in both
palettes and in a custom theme, since Material gives each kind of popup
a shade of its own. `surfaceContainerHighest` still steps, for switch
tracks and filled fields. No `tonalElevation` on a popup: it tints the
surface grey.

## Icon & store assets

Masters live in `branding/` at the repo root. Don't regenerate from
scratch — work from these if refining.

- `branding/ic_launcher_full_1024.png` — full composite with indigo background.
- `branding/ic_launcher_foreground_1024.png` — talon only, transparent bg.
- `branding/ic_launcher_monochrome_1024.png` — silhouette for themed icons.
- `branding/play_store_icon_512.png` — exact file to upload to Play Console.

Installed into the APK at `composeApp/src/androidMain/res/`:

- `mipmap-<density>/ic_launcher.png` + `ic_launcher_round.png` — legacy
  launcher icons (48/72/96/144/192 dp).
- `mipmap-<density>/ic_launcher_foreground.png` — adaptive foreground
  (108/162/216/324/432 px).
- `mipmap-<density>/ic_launcher_monochrome.png` — Android 13+ themed icon.
- `mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_round.xml` — adaptive
  icon definitions wiring background color + foreground + monochrome.
- `values/colors.xml` — `ic_launcher_background` = `#1E1B4B`.

For desktop, the launcher / window / taskbar icon comes from
`composeApp/src/desktopMain/resources/icon.png` (linux + window icon)
and `icon.ico` (windows installer). Same brand artwork; export from
`branding/` if refreshing.

**Feature graphic** — 1024×500, icon left ~40%, wordmark right ~60%,
radial indigo-to-black gradient background with scattered amber accent
shapes. Not yet generated.

**Screenshots** — live device captures via `adb exec-out screencap -p`,
2–8 per Play listing. Never AI-generated (Play Store policy + authenticity).

If refreshing the icon, regenerate all density variants from the 1024 masters
using ImageMagick `-filter Lanczos` and the density ratios above.

## Calendar colours

A calendar with no colour of its own (blank, or anything but `#rrggbb`) takes `primary`, `secondary` and `tertiary` from the theme in turn, in the order the ship lists its colourless calendars, then goes round again. A calendar that has a colour keeps it and uses no slot. An entry's own colour wins over its calendar's. The colour is only drawn, never written to the ship, so it follows the theme. See `rememberCalendarColours`.

### The month

Cells 96dp wide or more name the day's events (one line each, a 3dp bar in the entry's colour, as many as the cell's height allows up to four, the rest counted as "+N"). Narrower cells draw one 5dp dot for each event, up to six. Today is a filled number (`primary` circle, `onPrimary` digits, said as "Today" to a screen reader), never a filled cell, and the selected day takes `selectedLook`. Month and Week are a `ViewSwitch`: both always on screen, the chosen one drawn as everything selected is, on its own line under the filter chips on a phone and in the bar beside Today on a desktop. See `MonthCell.kt`.

## Settings rhythm

A Settings page has one heading, `SettingsHeading` (titleSmall, SemiBold, not the accent: a heading is not a link), and one caption under it, `SettingsHint`. Blocks are spaced by `SettingsGap` (16dp), which the page's column applies between its children, so a page does not set a `Spacer` of its own. The column reads no wider than `SettingsMaxWidth` (640dp). `SettingsRhythmGuardTest` fails the build for a hand-styled heading or a literal spacer in Settings code. The page that was "Urbit" is "Your node".

## Dialogs

Every dialog is a `TalonDialog`, never a direct `AlertDialog(`. Its buttons run, left to right: a red `danger` action at the start, a gap of at least 24dp, `secondary` choices as text, `Cancel` as text, then the one filled main button. A destructive confirm (delete, kick) is the `danger` action with no main button, so the filled button is never red. A row too narrow for its buttons moves a whole button down and never cuts a label. `DialogOrderGuardTest` fails the build for a direct `AlertDialog(` outside its short list of files that wait for their own redesign.

## Forms

A form's fields are never wider than `FORM_MAX_WIDTH` (640dp) and share one column, so they are equal within a form. A form's scroll area fills the window, so its scrollbar stays at the window's edge, and `FormColumn` centres the 640dp column in it.

A timed event is asked for by `Starts` and `Ends`, not by a length in minutes. Moving Starts moves Ends with it and keeps the length. Only Ends changes the length, so an event edited by name alone is sent with the length it had. An end before the start means the next day. Time zone, reminders, guests and a video call sit in one `MoreRow` that is folded for a new event and open for one that has any of them. See `EventTimes.kt`.

## How to extend

1. **Needing a new semantic color?** Add it to both `LightColors` and
   `DarkColors` (or reuse an existing role if it fits). Document the new
   role assignment in the Material3 mapping table above.
2. **Needing a new font style?** Add to `TalonTypography`; don't build
   one-off `TextStyle`s inline. Update the scale table.
3. **Tempted to hardcode a hex?** Stop. If there genuinely isn't a role
   that fits, add one — don't drift from the palette.
4. **Shipping a feature that touches color/type?** Update this doc in the
   same PR. Treat `DESIGN.md` as non-optional documentation, not a nice-to-have.
