# Talon Assistant

Talon Assistant is a private, multimodal, MCP-capable personal agent grounded in your local Urbit message store, mail, calendar, Orrery, Lattice memory, and any connected MCP servers.

---

## Architecture Overview

### 1. Model Backend & Per-Conversation Model Picker
- **Armillary backend**: Inference is bought through your Groundwire node via Armillary (`AiProfile` / `ArmillaryRepo`).
- **Per-conversation model switcher**: Pick any chat model offered by your Armillary vendor directly from the Assistant header (`AssistantConversationEntity.modelId`), falling back to the vendor's default Assistant model when unset.
- **Usage & spend visibility**: Live per-turn token counts and cost display in the header (`TurnUsage` / `AiSpend`).

### 2. Streaming Agent Brain (`AgentClient.kt` + `AgentLoop.kt`)
- **End-to-end SSE streaming**: `AgentClient.streamWithTools` streams both Anthropic (`content_block_delta`) and OpenAI/Armillary (`choices[0].delta`) responses incrementally, with transparent fallback to JSON for non-streaming servers.
- **Parallel read-tool execution**: Within a single model turn, contiguous batches of read-only tools execute concurrently (`coroutineScope { async { ... }.awaitAll() }`), while write tools act as sequential confirmation barriers.
- **50-step loop cap & wrap-up**: `AgentLoop.MAX_STEPS = 50`. Reaching the cap runs one tool-free wrap-up call (omitting `"tools"` when empty) so the user always gets a clear summary.
- **Malformed argument recovery**: Invalid tool-call JSON feeds an actionable parse error back to the model instead of silently invoking tools with `{}`.
- **Prompt caching**: Ephemeral `cache_control` breakpoints are placed on the static system prompt + Lattice index, tool catalog, and latest tool-result turn on Anthropic (and OpenRouter/Armillary Claude models).
- **Thinking / reasoning blocks**: Parses Anthropic `thinking` blocks (preserving `signature` across multi-step tool turns) and OpenAI `reasoning_content` / `reasoning` fields, surfaced in a collapsible **Thought process** drawer.
- **Intra-loop context compaction**: Oversized single tool outputs are head+tail truncated (`MAX_TOOL_RESULT_CHARS = 24_000`), and older `ToolResults` are compacted when cumulative history approaches `MAX_HISTORY_CHARS = 160_000`, keeping the two newest tool turns intact.

### 3. Multimodal Input & Ray-Ban Meta Glasses
- **Picture attachments (`AgentImage`)**: Attach images from the gallery/file picker on Android, Desktop, and iOS, encoded as base64 image blocks for both Anthropic and OpenAI/Armillary dialects.
- **Ray-Ban Meta glasses (`Glasses.kt` / `MetaGlasses.kt`)**: Capture photos directly from paired Meta glasses via the Meta Wearables Device Access Toolkit (`mwdat` 1.1.0, Android `minSdk = 29`), both from the Assistant composer and hands-free in Voice mode (`"look"`, `"what am I looking at?"`).

### 4. Speech, Offline STT/TTS & Hands-Free Voice (`Speech.kt`, `VoiceText.kt`, `VoiceLoop.kt`)
- **Bundled offline Piper TTS (`BuiltInVoice`)**: Bundles `vits-piper-en_US-hfc_male-medium` + merged Urbit/Talon pronunciation lexicon (`voice/lexicon-extra.txt`) on Android and Desktop; uses `AVSpeechSynthesizer` (respecting VoIP call state) on iOS.
- **Hardened offline Kroko STT (`BuiltInSpeech`)**: 4-second audio buffer, dedicated reader thread, `warm()`, `SpeechEnd.handsFree` silence detection, and offline fallback independent of cloud speech models.
- **Streaming Voice TTS**: `AssistantVoiceLoop` uses `SentenceBuffer` to feed completed sentences to `Speech.enqueue()` as tokens stream in, with headset button control (`HeadsetButton` on Android, MPRIS D-Bus on Linux), `VoiceFocus` audio focus grace period, spoken commands (`again`, `more`, `slower`, `faster`, `stop`, `allow`/`deny`), and night/DND quiet mode.

### 5. Supercharged MCP Ecosystem (`McpClient.kt`, `McpStdioClient.kt`, `McpRegistry.kt`, `McpTools.kt`, `McpUi.kt`)
- **Streamable HTTP (`2025-11-25`)**: Full `Mcp-Session-Id` lifecycle + `DELETE` teardown, `application/json` & `text/event-stream` SSE parsing (`notifications/tools/list_changed`), `nextCursor` pagination, Grubbery `/mcp/api/tools` registry expansion, external HTTPS endpoints with Bearer/custom headers, `resources/list` + `resources/read`, and `prompts/list` + `prompts/get`.
- **Desktop local `stdio` MCP**: Behind `isLocalMcpSupported` (`true` Desktop, `false` Android/iOS), spawns local child processes speaking newline-delimited JSON-RPC over stdin/stdout.
- **Annotations, trust & injection defense**:
  - `annotations.readOnlyHint == true` runs automatically; `annotations.destructiveHint == true` always prompts and is blocked from `Allow all` and unattended Loops.
  - `eval*` and `install*` tools remain permanently hidden regardless of annotations.
  - External and `openWorldHint = true` outputs are wrapped in `LatticeMemory.quoted` (`<quoted from="mcp:...">`).
  - `list_mcp_resources` and `read_mcp_resource` are exposed when servers advertise resources; MCP prompts surface as `/slash` commands in the composer and inside the Tools Inspector.
- **Multi-server registry & sticky opt-in**: Configured per device in Settings → AI (`UiSettings.mcpServers`, kept local so bearer tokens and stdio paths never leak to sync). Enabling a server for **Loops** or **Voice** requires a one-time confirmation that sticks across toggles; all Voice MCP tools require phone unlock on the lock screen.

### 6. Built-In Urbit & Personal Tools (`ToolCatalog.kt`, `AssistantActions.kt`)
- **Chat (read)**: `search_history` (hybrid semantic + keyword), `read_conversation`, `read_thread`, `list_unread`, `get_activity`.
- **Chat (write, confirmed)**: `send_message`, `reply_in_thread`, `react`, `unreact`, `edit_message`, `delete_message` *(destructive)*, `pin_message`, `mark_read`.
- **Contacts**: `find_person`, `add_contact`, `update_contact`.
- **Group Admin (admin-gated, confirmed)**: `invite_to_group`, `kick_member` *(destructive)*, `ban_member` *(destructive)*, `unban_member`.
- **Mail**: `list_mail`, `search_mail`, `read_mail`, `send_mail`, `mark_mail_read`, `archive_mail`, `delete_mail` *(destructive)*.
- **Calendar & Tasks**: `list_calendars`, `list_events`, `create_event`, `update_event`, `delete_event`, `list_tasks`, `create_task`, `complete_task`, `share_calendar`, `sync_calendars`.
- **Web, Places & Device**: `web_search`, `find_places`, `fetch_url`, `open_directions`, `call_place`.
- **Memory & Orrery**: Lattice memory tools (`memory_*`, `wiki_*`), `read_brief`, `brief_action`, and Orrery tools when Orrery is enabled.

### 7. Assistant UI (`AssistantScreen.kt` + `AssistantUi.kt`)
- **Bottom-anchored `LazyColumn` chat layout**: Chronological feed (oldest at top, newest at bottom, auto-scrolling) with a bottom pill composer supporting `@mentions`, `/prompts`, picture & Meta glasses attach, inline dictation, hands-free **Voice**, and **Brief me**.
- **Transparent tool timeline & thinking drawer**: Collapsible per-turn tool timeline (showing name, duration, args, and output preview) and persisted `log` + structured `cardJson` (`DictationCard`) restored across app restarts.
- **Everyday ergonomics**: Per-message **Copy**, **Read aloud**, **Regenerate**, and **Edit & resend**; per-conversation **Rename**, **Delete**, and **Search**; header **Model switcher**, **Usage badge**, **MCP Tools Inspector**, and **Embedding index progress**.

### 8. Scheduled Loops (`LoopRunner.kt`, `Loops.kt`)
- Runs saved prompts on a schedule via `AlarmManager` on Android and an in-app ticker on Desktop/iOS.
- Writes are opt-in per loop and coordinated across devices via `LoopWriteCoordinator`.
- Loops receive built-in tools, Lattice memory, and Loops-opted MCP servers, while strictly excluding all `destructive = true` tools.
