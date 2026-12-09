# Sticker Support for Talon

Design proposal — 2026-12-08. Not yet built.

## Goals

Add first-class sticker support to Talon across Android, Desktop, and iOS with five requirements:

1. **Telegram sticker pack support** — import public Telegram packs (`t.me/addstickers/<name>`) cleanly, including static, animated, and video packs.
2. **Custom sticker pack upload** — let users create, edit, and publish their own sticker packs from images or archives using their existing storage.
3. **Peer pack installation** — tap any sticker someone sends (or a shared pack link) to preview the whole pack and install or update it in one tap, synced across all of the user's devices.
4. **Full Tlon compatibility** — Tlon web, iOS, and Android render every sticker as a normal inline image with zero broken blocks, zero extra fallback text, and zero Urbit/Hoon backend changes.
5. **Upload deduplication (upload once, reuse everywhere)** — never re-upload the same sticker (or image) to S3/Memex when used across multiple groups, DMs, threads, custom packs, or devices.

---

## 1. Wire Format & Tlon Compatibility

Tlon's `%channels` and `%chat` agents strictly parse `block.image` with exactly four fields (`src`, `width`, `height`, `alt`). Any custom block tag is NACKed, and any extra keys inside `image` are silently dropped by Hoon's `ot` decoder.

Therefore, every sticker is sent on the wire as a standard Tlon `block.image` verse:

```json
[
  {
    "block": {
      "image": {
        "src": "https://cdn.example.com/9f8e7d6c.webp",
        "width": 512,
        "height": 512,
        "alt": "😂 [sticker|1|https://cdn.example.com/packs/550e8400.json|Grumpy Cats|s04]"
      }
    }
  }
]
```

### `alt` Tag Grammar

Mirrors Talon's existing `[tz|…]` / `[cal|…]` / `[poll|…]` / `[loc|…]` tag convention (`PollFormat.kt`, `TzParse.kt`):

```
[<emoji> ][sticker|1|<packRef>|<packTitle>|<stickerId>]
```

- `emoji` *(optional)*: primary emoji associated with the sticker (e.g. `😂`), omitted when untagged.
- `1`: schema version.
- `packRef`: `https://…` URL to the pack's `pack.json` manifest. Because Telegram packs are eagerly uploaded to the user's storage on import, **every** installed pack — custom, `.zip`, Telegram, or peer-installed — shares the exact same `https://…/pack.json` wire representation.
- `packTitle`: human-readable pack name (escaped: `|` → `%7C`, `]` → `%5D`).
- `stickerId`: stable sticker identifier within the pack (escaped identically).

### Canonical Image Formats on the Wire

To guarantee rendering in **Tlon Web, Tlon iOS, Tlon Android, and Talon (Android, Desktop, iOS)**:

- **Static stickers**: `.webp` or `.png` (up to `512×512`, alpha transparency preserved).
- **Animated stickers**: **animated `.webp`** (preferred — full 8-bit alpha, small size, supported natively by browsers, React Native, Android 9+ `AnimatedImageDecoder`, and Skia `Codec`) or `.gif`.
- **Never on the wire**: `.tgs` (gzipped Lottie JSON) or `.webm` (VP9+alpha). Tlon's `block.image` cannot render `.tgs` and routes `.webm` as video/broken image. Telegram `.tgs`/`.webm` stickers are converted to animated `.webp` (or static `.webp` fallback) before upload (see §3).

### Degradation & Surface Behaviour

| Surface | Behaviour |
|---|---|
| **Tlon Web / Mobile** | Renders `block.image` as a normal inline image (`src` loads directly over HTTPS; `alt` stays invisible unless image fails or read by a screen reader). |
| **Talon `Story.parse()`** | Detects `STICKER_ALT_RE` in `renderBlock(block["image"])` and emits `StoryPart.Sticker(src, width, height, emoji, packRef, packTitle, stickerId)`. Rejects untrusted `packRef` schemes (only `https://`). |
| **Talon `Story.plainText()`** | Renders `"😂 Sticker"` (or `"Sticker"` if no emoji) for conversation list previews, citations, and search — never leaks the raw tag. |
| **Push Notifications (`relay/ActivityPreview.kt`)** | Detects `[sticker|1|` in `image.alt` and formats `"😂 Sticker"` instead of `"[image]"`. |
| **Media Gallery (`MediaClassifier.kt`)** | `StoryPart.Sticker` does not emit a `MessageMediaEntity` row, so stickers never clutter a chat's Photos tab. |
| **DM Requests (`LocalGuardedContent`)** | Renders `"Sticker hidden until you accept"` and fetches nothing until accepted. |
| **Quoted Replies (`sendImageQuote`)** | Works identically to quoted images: cite block precedes the sticker image block. |
| **Edits (`ChatStory.kt`)** | `isPreservedBlock` already preserves `block.image` untouched. |

---

## 2. Pack Manifest Schema & Hosting

Custom sticker packs need **zero central Talon server** and **zero new Urbit desk/agent**: they reuse the user's existing image storage (`TlonChatRepo` → Tlon Memex or `%storage` S3).

### `pack.json` Schema (v1)

```json
{
  "schema": 1,
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "version": 1,
  "title": "Office Memes",
  "author": "~sampel-palnet",
  "source": "telegram:Animals",
  "coverId": "s01",
  "createdAt": 1796745600000,
  "updatedAt": 1796745600000,
  "stickers": [
    {
      "id": "s01",
      "src": "https://cdn.example.com/a1b2c3d4.webp",
      "width": 512,
      "height": 420,
      "mime": "image/webp",
      "animated": false,
      "emojis": ["😂", "🤣"]
    }
  ]
}
```
*(Optional `source` records provenance such as `"telegram:<shortName>"` for display/deduping re-imports; omitted for hand-created packs.)*

### Limits & Validation

- Max stickers per pack: **120** (matches Telegram; keeps manifest JSON ~15–25 KB).
- Max manifest fetch size: **256 KB** (hard cap on remote fetches, 10 s HTTP timeout).
- Max sticker dimensions: **512×512 px** (aspect-preserving scale-down on upload; never upscale).
- Per-sticker file size target: **≤ 512 KB** static, **≤ 1 MB** animated.
- Allowed remote URLs: `https://` only (reject `http://`, `file://`, loopback/link-local hosts).

### Immutability & Pack Updates

Because Memex (and UUID-named S3 keys) cannot overwrite objects in place, every published revision of a custom pack is an **immutable `pack.json`** at a new URL, sharing the same stable `id` UUID and an incrementing `version`:

- When `~author` edits their pack (adds/removes/reorders stickers), Talon uploads **only the newly added sticker files** plus a fresh `pack.json` with `version + 1` → new `manifestUrl`.
- Existing stickers reuse their original `src` URLs.
- `%settings` sync pushes the updated pack entry to `~author`'s other devices.
- When `~peer` (who installed v1) later taps any v2 sticker from `~author`, `StickerPackSheet` compares `(id, version)` and offers a one-tap **"Update pack"** button.

---

## 3. Telegram Sticker Pack Support

Telegram's `getStickerSet` Bot API requires a bot token, and Telegram's temporary `api.telegram.org/file/bot<TOKEN>/…` URLs contain the token and expire after ~1 hour. Telegram URLs must therefore **never** be placed directly in chat messages.

### Three-Tier Import Architecture

1. **Default — Opt-In Relay Read-Only Proxy (zero user setup when enabled)**
   - Reuse Talon's existing Ktor server (`relay/`), gated by an optional `TELEGRAM_BOT_TOKEN` env var (same pattern as `APNS_*` in `relay/Main.kt` — returns `503` when unset).
   - Protected by **both** a hard global rate ceiling (e.g. 5 req/sec, 300 req/hour server-wide) and per-IP rate limits (5 packs/hour/IP), plus aggressive caching (24 h set metadata cache + LRU disk cache by `file_unique_id`).
   - Two stateless, cached endpoints:
     - `GET /stickers/telegram/{setName}` — validates `^[A-Za-z][A-Za-z0-9_]{0,63}$`, calls Telegram `getStickerSet`, caches JSON for 24 hours, strips any bot token, returns `{ name, title, stickers: [{ fileId, fileUniqueId, thumbFileId, emoji, width, height, kind }] }` where `kind` is `"static" | "animated" | "video"`.
     - `GET /stickers/telegram/file/{fileId}?transcode=1` — resolves via `getFile`, enforces a 2 MB download cap, caches bytes on disk, and streams the sticker image.
   - **Animated (`.tgs`) & Video (`.webm`) handling**:
     - When the relay host/container has `lottie_to_webp` (or `rlottie`/python `lottie`) and `ffmpeg` (`libwebp_anim`), `?transcode=1` converts `.tgs` and VP9+alpha `.webm` into **animated `.webp`** (≤ 512×512, looping, alpha preserved, ≤ 512 KB) and returns `Content-Type: image/webp`.
     - If transcoding is unavailable (or fails), falls back cleanly to Telegram's built-in static `.webp` `thumbFileId` and surfaces an honest notice (*"Animated stickers in this pack were imported as still images"*).
2. **Self-Hosted / Privacy Mode — BYO Bot Token**
   - Optional setting in **Settings → Stickers**: user enters their own Telegram Bot Token (stored device-local only, never synced to `%settings`). When set, Talon calls `api.telegram.org` directly without contacting the relay.
3. **Offline / Manual Fallback — Archive Import**
   - Support importing `.zip` and `.wastickers` archives (containing `.webp`/`.png`/`.gif`) directly in the custom pack creator, so exported Telegram/WhatsApp packs work even without Telegram API access.

### Eager Upload on Import (Unified Pack Model)

- **On import**: Talon downloads the stickers from the relay (or `api.telegram.org` via BYO token), strips metadata (preserving alpha & animation), deduplicates against `upload_cache` / S3 `HEAD`, and eagerly uploads the stickers + `pack.json` to **the user's own `%storage` S3 or Tlon Memex** (concurrency 4, progress indicator, running on `StickerRepo`'s scope so leaving mid-import finishes cleanly).
- **Unified representation**: Once imported, a Telegram pack **is** a standard hosted `pack.json` pack (with `"source": "telegram:<shortName>"`).
  - **All of the user's devices** immediately receive the pack via `BUCKET_STICKER_PACKS` (`manifestUrl`) and load straight from S3/Memex — zero Telegram/relay hits.
  - **Every send is instant** (0 ms upload delay).
  - **Peers installing the pack** tap a sticker and install straight from `pack.json` — zero Telegram/relay dependency even if the relay goes down or Telegram deletes the original pack.

---

## 4. Custom Pack Upload & Editing

### Creation Flow (`commonMain` — Android, Desktop, iOS)

1. Open **Sticker Picker → Manage (`⚙`) → Create pack** (or **Settings → Stickers → Create pack**).
2. Enter pack **Title** (1–64 chars).
3. Add stickers via:
   - Multi-image picker (`filekit-dialogs`, already in `libs.versions.toml`),
   - Desktop drag-and-drop (files or folder),
   - `.zip` / `.wastickers` archive import.
4. For each sticker: preview with alpha checkerboard, assign optional emoji tag(s) (used for emoji-to-sticker search & `alt` text), reorder via drag handle (`reorderable`, already in `libs.versions.toml`), pick cover sticker, or remove.
5. Tap **Create & Upload**:
   - Runs on `StickerRepo`'s own coroutine scope (not the screen's `rememberCoroutineScope`) so leaving the screen midway finishes cleanly (CLAUDE.md Testing Standard #5).
   - Preprocessing pipeline per sticker:
     - Static PNG/JPEG/WebP: resize to fit `512×512` preserving alpha, strip EXIF/XMP/GPS metadata.
     - Animated GIF/WebP: strip metadata preserving all frames, delays, and looping; warn if > 1 MB.
   - Uploads stickers concurrently (bounded concurrency = 4) via `TlonChatRepo.uploadBytes(...)`, showing progress (`"Uploading 12 / 24…"`).
   - Builds and uploads `pack.json` (`Content-Type: application/json`) → `manifestUrl`.
   - Inserts pack + stickers into Room and pushes pack entry to `%settings`.
   - On partial failure: retains already-uploaded URLs in the draft state so retrying skips succeeded stickers instead of re-uploading from scratch.

---

## 5. Installing Packs from Other Users & Discovery

### Four Discovery / Install Paths

1. **Tap any sticker in a chat or thread** → opens `StickerPackSheet`:
   - Fetches the pack manifest **only on explicit tap** (never auto-fetched while scrolling — prevents passive tracking/IP leaks).
   - Shows pack title, author (`~patp` / display name for custom packs, `Telegram` badge for Telegram packs), sticker count, and full sticker grid.
   - Primary CTA (`io.nisfeb.talon.ui.Button`):
     - Not installed → **Install pack**
     - Installed (current) → **Installed** + **Remove**
     - Installed (older `version` of same custom pack `id`) → **Update pack**
     - Owned by `ourPatp` → **Edit pack** + **Share** + **Remove**
   - Message action menu (tap on mobile / right-click on desktop) also includes **View sticker pack** and **Save image**.
2. **Share pack to a chat**:
   - Opens `PickConversationDialog` and posts the pack's cover sticker as a standard sticker message. Tlon users see the sticker image; Talon users tap it to install the pack.
3. **Pack link (`talon://sticker?manifest=<encodedUrl>`)**:
   - Extend `TalonLink.kt` with `TalonLink.StickerPack(manifestUrl: String)`.
   - Tapping a `talon://sticker?manifest=…` link (or pasting it into **Sticker Manager → Add from link**) opens `StickerPackSheet`.
4. **Telegram pack links (`t.me/addstickers/<name>` / `tg://addstickers?set=<name>`)**:
   - Pasting into **Sticker Manager → Import from Telegram** (or tapping a `t.me/addstickers/…` link in chat if opted in / via action) opens `StickerPackSheet` directly.

### Sending from an Installed Peer Pack

- Stickers from an installed custom pack already carry public HTTPS `src` URLs in `pack.json`, so sending them is **instant** (zero upload, works even if the sender has no S3 bucket configured).
- Pack details includes an optional **Mirror to my storage** action to re-host a peer's pack onto the user's own S3/Memex for permanence.

---

## 6. Local Storage, Upload Deduplication & Cross-Device Sync

### 6.1 Upload Deduplication (Never Re-Upload the Same Image)

Tlon clients currently re-upload an image every time it is shared (posting the same image in two groups creates two S3 objects). Talon avoids duplicate uploads across **both stickers and normal images/files** via a three-layer dedup design:

1. **Content-addressed Room cache (`upload_cache`)**:
   - Wired directly into `TlonChatRepo.uploadBytes` / `uploadImage`, keyed by `(sha256, storageFingerprint)`, where `sha256` is the hex SHA-256 of the normalized (resized + metadata-stripped) bytes, and `storageFingerprint` is a short hash of the active storage destination (`"memex"` or `"s3|<endpoint>|<bucket>|<publicUrlBase>"`).
   - Why include `storageFingerprint`? If the user switches S3 buckets or providers in `%storage`, old-bucket URLs automatically miss and upload cleanly to the new bucket instead of posting dead links.
   - Covers:
     - Sending the same sticker across multiple groups, DMs, and threads → **0 re-uploads**.
     - Sharing the same normal photo, screenshot, meme, or file across multiple groups, DMs, and threads → **0 re-uploads**.
     - Reusing the same image in two custom packs, editing a pack, or retrying an interrupted pack upload → **0 re-uploads**.
   - Self-healing: if a cached `hostedUrl` ever returns HTTP `404`/`403` when loaded or checked, evict that `(sha256, storageFingerprint)` row so the next send re-uploads cleanly.
2. **Deterministic keyed S3 keys + presigned `HEAD` check on self-hosted `%storage` (cross-device dedup for stickers AND normal images)**:
   - Regular uploads today use random UUID keys (`StorageUpload.kt`) so filenames and timestamps are never guessable. Replace the random key on self-hosted `%storage` S3 with `<hmacSha256(shipUploadSalt, sha256)>.<ext>` (and `stickers/<hmac>.<ext>` for stickers), where `shipUploadSalt` is a single 128-bit random hex value generated once per ship and synced in `%settings` (`ui-prefs` / `ENTRY_UPLOAD_SALT`, deterministic merge: lexicographically smallest salt wins if two devices race on first boot).
   - Keys remain completely unguessable to outsiders without the salt (preserving the privacy fix in `StorageUpload.kt`).
   - Before issuing `S3Uploader.put`, `S3Uploader.exists` issues a SigV4 presigned `HEAD` on that exact key (5 s timeout):
     - **`HTTP 200`** → object already exists in the bucket (e.g. uploaded earlier by another of your devices): **skip `PUT`**, cache the public URL in `upload_cache`, and send immediately (**0 bytes re-uploaded, 0 `%settings` bloat**).
     - **`HTTP 404` / `403` / error** → proceed with `S3Uploader.put` to the same deterministic key. Treating `403` as a miss ensures write-only IAM policies (`s3:PutObject` without `s3:GetObject`) never break, while still converging on a single S3 object if two devices race offline.
   - Note: on mobile pickers where the OS re-transcodes an HEIC camera photo to JPEG on the fly, bytes can differ across separate picks unless original bytes are read; downloaded images, screenshots, PNGs, WebPs, GIFs, and files always hash identically.
3. **Peer custom packs & eager-hosted Telegram packs**:
   - Every installed pack carries canonical public HTTPS `src` URLs in `pack.json`, so sending any sticker across any number of groups or devices performs **0 uploads** (and also lets Coil and Tlon clients hit their HTTP disk caches across every chat!).

### 6.2 Room Database (Migration v59 → v60)

Add four entities in `AppDatabase.kt` (registered in `SHARED_MIGRATIONS` and Android migrations):

- `UploadCacheEntity` (`upload_cache`):
  - Composite PK `(sha256, storageFingerprint)`
  - `hostedUrl: String`, `mimeType: String`, `width: Int`, `height: Int`, `sizeBytes: Long`, `uploadedAtMs: Long`
- `StickerPackEntity` (`sticker_packs`):
  - `packId: String` (PK — pack UUID)
  - `title: String`, `author: String?`, `source: String?` (e.g. `"telegram:<shortName>"`), `manifestUrl: String`
  - `version: Int`, `sortOrder: Int`, `coverUrl: String?`
  - `installedAtMs: Long`, `updatedAtMs: Long`
- `StickerEntity` (`stickers`):
  - Composite PK `(packId, stickerId)`, indexed on `packId`
  - `position: Int`, `emojis: String` (space-separated), `width: Int`, `height: Int`
  - `mimeType: String`, `animated: Boolean`
  - `sha256: String?` (links to `upload_cache` for dedup across packs/devices)
  - `hostedUrl: String` (always populated from `pack.json`)
- `StickerUsageEntity` (`sticker_usage`, device-local like `ReactionUsageEntity`):
  - Composite PK `(packId, stickerId)`
  - `useCount: Int`, `lastUsedMs: Long`, `isFavorite: Boolean`

### 6.3 `%settings` Cross-Device Sync (`SettingsSyncImpl.kt`)

- One new Room-backed bucket under desk `"talon"`:
  - `BUCKET_STICKER_PACKS = "sticker-packs"` (added to `ROOM_BACKED_BUCKETS` with `ENTRY_EMPTIED` tombstone, outbox retry via `SettingsOutboxEntity`, bootstrap, and per-bucket recovery).
- Entry key: `packId`. Entry value (small JSON cord, ~220 bytes):
  ```json
  {
    "manifestUrl": "https://cdn.example.com/packs/550e8400.json",
    "title": "Office Memes",
    "author": "~sampel-palnet",
    "source": "telegram:Animals",
    "version": 1,
    "sortOrder": 0,
    "coverUrl": "https://cdn.example.com/a1b2c3d4.webp",
    "installedAt": 1796745600000
  }
  ```
- When another device receives a new/updated pack entry from `%settings`, `StickerRepo` fetches `manifestUrl` in the background and populates `stickers` locally.
- `shipUploadSalt` (128-bit hex, generated once per ship) syncs in `ui-prefs` (`ENTRY_UPLOAD_SALT`, deterministic tie-breaker: lexicographically smallest salt wins if two devices race on first boot) for deterministic S3 keys across both stickers and normal images.

---

## 7. UI / UX Design

Follows `DESIGN.md` (`surface` popups with no `tonalElevation`, `TalonShapes`, `io.nisfeb.talon.ui.Button`, no hardcoded colors/sizes) and `CLAUDE.md` (strict chat/thread parity).

### Message Rendering (`StoryRenderer.kt`, `DmChatScreen.kt`, `ThreadList.kt`)

- **`StoryPart.Sticker` renderer** (shared in `StoryRenderer.kt`):
  - Transparent background (no `surfaceVariant` rectangle, no `RoundedCornerShape(12.dp)` crop).
  - Bounded size: max `168.dp × 168.dp`, preserving aspect ratio from `(width, height)`.
  - `FilterQuality.High`.
  - Tap invokes `LocalStickerTap.current(part)` → opens `StickerPackSheet`.
- **Chromeless bubbles**:
  - Shared `isStickerOnly(parts)` helper used by **both** `DmChatScreen.MessageRow` and `ThreadList.ThreadMessage` (satisfies `ThreadParityGuardTest`).
  - When bubble mode is on and `isStickerOnly(parts)` is true, omit the coloured `MessageBubble` background; show author name above (in channels/clubs) and timestamp + pending tick in a subtle translucent pill underneath.

### Composer & Sticker Picker (`ChatComposer.kt`)

Because `ChatComposer` is shared between main chats and threads, adding stickers here lights up both surfaces in lockstep:

- **Entry**: Sticker icon button beside the attach controls (hidden when `hideComposerButtons` is on; `/sticker` slash command always available).
- **Picker panel** (docked sheet above/below composer on mobile; anchored `surface` popover on desktop):
  - Search bar filtering installed stickers by emoji, `:shortcode`, or pack title.
  - Horizontal pack tab bar: **Recents**, **Favorites**, each installed pack's cover thumbnail, and **`+`** (opens Add/Import/Create sheet).
  - 4-column grid (mobile) / 5-column grid (desktop).
  - **One-tap send**: sends immediately using `strategy.sendImage` / `strategy.sendImageQuote` (respecting `state.pendingQuote` without disturbing any half-typed `state.draft`).
  - **Long-press / right-click on a sticker in picker**: larger preview + *Add/Remove Favorite* + *View pack*.
- **Emoji-to-sticker strip (optional polish)**: when the composer contains a single emoji matching installed stickers' emoji tags, show a compact horizontal strip of matching stickers above the composer.

---

## 8. Crucial Codebase Fixes Found During Design

Inspecting the existing codebase revealed four load-bearing prerequisites:

1. **WebP metadata stripping (`ImageMetadata.kt`)**: `stripImageMetadata` currently handles JPEG, PNG, and GIF byte-level, and falls back to `reencodeStrippingMetadata` (**re-encoding to JPEG**) for WebP — which destroys both alpha transparency and animation! Must add a ~40-line RIFF chunk filter `stripWebp(bytes)` that drops `EXIF`/`XMP ` chunks, clears their `VP8X` flag bits (`0x08` / `0x04`), updates the RIFF size header, and preserves `VP8 `, `VP8L`, `ALPH`, `ANIM`, `ANMF`, `ICCP`.
2. **Animated WebP playback on Desktop & iOS (`AnimatedImages.skiko.kt`)**: Android 9+ already plays animated WebP via `AnimatedImageDecoder`, but `SkiaGifDecoder.Factory` in `skikoMain` currently only matches `GIF87a`/`GIF89a`. Extend it to `SkiaAnimatedImageDecoder` matching animated WebP (`RIFF....WEBPVP8X` with animation bit `0x02`) as well — Skia's `Codec` already decodes animated WebP frames and durations identically to GIF.
3. **Non-image storage upload & S3 `HEAD` check (`TlonChatRepo.kt`, `S3Uploader.kt`)**: `uploadImage` unconditionally runs `stripImageMetadata(bytes)`. Extract `uploadBytes(bytes, contentType, fileName, stripMetadata = false)` so `pack.json` (`application/json`) uploads cleanly via both Memex and `%storage` S3, wire `upload_cache` into it, and add `S3Uploader.exists(...)` (SigV4 presigned `HEAD`, falling back to `PUT` on 404/403/error) for cross-device S3 dedup.
4. **Icons (`TalonIcons.kt`)**: Generate the sticker icon through `TalonIconSources.kt` + `GenerateTalonIcons` rather than importing `material-icons-extended` in `commonMain`.

All features work natively across **Android, Desktop, and iOS** — no platform capability gating (`expect val isStickersSupported`) is needed.

---

## 9. Implementation Sequence (single shippable release)

- **Stage 1 — Storage, Dedup & Image Infrastructure**:
  - `stripWebp` in `ImageMetadata.kt`, `SkiaAnimatedImageDecoder` in `AnimatedImages.skiko.kt`, `S3Uploader.exists` + `uploadBytes` + `upload_cache` + `shipUploadSalt` in `TlonChatRepo.kt` / `SettingsSyncImpl.kt`.
- **Stage 2 — Wire Format, Rendering & Relay**:
  - `StoryPart.Sticker` parsing/plainText, `MediaClassifier` exclusion, `relay/ActivityPreview` label, `TalonLink.StickerPack`.
  - Chromeless sticker rendering in `StoryRenderer`, `DmChatScreen`, `ThreadList`.
  - Opt-in cached & rate-limited Telegram proxy routes in `relay/` (`/stickers/telegram/{setName}`, `/stickers/telegram/file/{fileId}`) with optional `.tgs`/`.webm` → animated `.webp` transcoding and static thumbnail fallback.
- **Stage 3 — Pack Storage, Sync & Importers**:
  - Room v60 tables (`upload_cache`, `sticker_packs`, `stickers`, `sticker_usage`) + `SettingsSyncImpl` `BUCKET_STICKER_PACKS` + `StickerRepo`.
  - Custom pack creator/editor (multi-image + `.zip`/`.wastickers`), peer pack installer/updater, and eager Telegram importer (relay + BYO Bot Token).
- **Stage 4 — UI Surfaces & Full Verification**:
  - Sticker Picker in `ChatComposer` (with `/sticker` & emoji-to-sticker strip), `StickerPackSheet`, `StickerPackCreatorSheet`, `SettingsScreen` Stickers section, both shells (`App.kt`, `TalonApp.kt`).
  - Full unit, sync, UI (`AppShellTest`), guard, and relay test suites.

---

## 10. Verification Plan (per `CLAUDE.md` Testing Standard)

- **Common unit tests (`commonTest`)**:
  - `StickerTagTest`: round-trip encode/decode of `alt` tags, escaping (`|`, `]`), untrusted scheme rejection (`file://`, `http://`, malformed `tg:`), `Story.plainText` output, `MediaClassifier` exclusion.
  - `WebpStripTest`: strips `EXIF`/`XMP ` chunks while keeping `VP8L`/alpha and `ANIM`/`ANMF` animated WebP intact.
  - `StickerPackManifestTest`: manifest JSON validation, size/count caps, version upgrade detection.
  - `UploadDedupTest`: same bytes sent across two groups/packs (both stickers and normal images) hits `upload_cache` (0 second PUT), changing `storageFingerprint` invalidates cache, deterministic HMAC S3 key matches across devices with lexicographical salt tie-break, `S3Uploader.exists` returning 200 skips `PUT`, `403`/`404` falls back cleanly to `PUT`, and 404 eviction triggers re-upload.
- **Wire & Sync tests (`desktopTest`)**:
  - Exact `block.image` JSON pinned against `%channels`/`%chat` 4-field shape (`src`, `width`, `height`, `alt`).
  - `SettingsSync` round-trip for `BUCKET_STICKER_PACKS` and `BUCKET_STICKER_URLS` (push, apply on second device → 0 re-upload on Device B, delete + `ENTRY_EMPTIED` tombstone, offline outbox retry).
  - Leaving the pack-creator screen mid-upload still completes on `StickerRepo`'s scope (real time).
  - Failure cases: no storage configured, S3 403, malformed remote manifest, unreachable relay/Telegram.
- **End-to-end UI & guard tests (`desktopTest`)**:
  - `AppShellTest` against `FakeShip`: send sticker in chat and thread, tap received sticker → preview & install pack → send from installed pack.
  - `ThreadParityGuardTest`, `MaterialButtonsGuardTest`, `TalonIconsFidelityTest`.
- **Relay tests (`relay/src/test`)**:
  - `ActivityPreview` formatting for sticker `image.alt`.
  - Telegram proxy routes: valid setName, invalid setName rejection (400), token never leaked in responses/errors, caching & rate-limit behaviour.
