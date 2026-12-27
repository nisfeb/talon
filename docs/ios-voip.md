# iOS background calls (CallKit + PushKit VoIP)

How incoming 1:1 calls ring an iPhone like a normal phone call, even
when Talon is backgrounded or killed. This is the runbook to finish
and turn it on; the code lives on branch `feat/ios-voip-calls`.

## How it works

1. The callee's iPhone registers a **PushKit VoIP token** and hands it
   to the relay (Settings → relay panel) with platform `ios-voip`.
2. A caller pokes `%ring`; the callee's ship gives it on `%trunk`
   `/calls`. The **relay** hears that (it subscribes to `/calls`) and,
   for an `ios-voip` device, sends an **APNs VoIP push** instead of a
   UnifiedPush POST.
3. iOS wakes the app (even if killed) and delivers the push to
   `CallPush.swift`, which **must** report the call to CallKit
   immediately — the phone rings on the lock screen.
4. Answering routes through `IosVoipBridge` → `CallController`.

Everything downstream of a delivered ring already existed; this branch
added the relay APNs leg and the iOS native front half.

## What's built (branch `feat/ios-voip-calls`)

- **Relay**: `Apns.kt` (ES256 `.p8` JWT, `apns-push-type: voip`),
  routed by device platform. Tested (`ApnsTest`). Off until the
  `APNS_*` env vars are set.
- **iOS**: `CallPush.swift` (PushKit + CallKit), `Talon.entitlements`
  (`aps-environment`), `voip` background mode, `IosVoipBridge` +
  `IosPushTokenProvider`, and the `bindNativeCallActions` seam into
  `CallController`.
- **CallKit both ways** (2026-09-06): incoming calls were already
  reported from the push; now every outgoing call and party line is
  reported too (`IosCallKitCalls` in `NativeCallActions.ios.kt` →
  `IosVoipBridge.callKit` → `CallPush.swift` as `IosCallKit`), an
  in-app answer or hang-up updates CallKit, and the system's
  mute/hold actions land on the call or line (hold ⇄ mute, since
  `%trunk` has no hold). The iOS half of Android's `TelecomCalls`.
  Device checks: outgoing 1:1 shows in the system UI and on a watch;
  a party line does; a cellular call arriving mid-call mutes us and
  resume unmutes; the CallKit mute button and ours stay in step.
- **Recents**: every call is in the Phone app's Recents (CallKit's
  default). A ring nobody answered ends as `.unanswered`, which
  Recents files as Missed. The reported handle is the ship and the
  shown name the nickname, so a tap on an entry comes back as an
  `INStartCallIntent` (declared in Info.plist, handled in
  `iOSApp.swift` → `AppDelegate.callBack`) and places the call.

## What remains — in order

### 1. Apple Developer portal (you)
- Enable **Push Notifications** on App ID `io.nisfeb.talon`.
- Create an **APNs auth key** (Keys → +): download the `.p8` once,
  record the **Key ID** and your **Team ID**. The same key signs VoIP,
  so no separate VoIP Services certificate is needed.

### 2. Prove the signed build (you + a build)
- Cut a signed release build of the branch. This is also the test of
  whether nomac's managed signing accepts the push entitlement — the
  one gating unknown. If it signs, the capability is supported.

### 3. Relay (asimov)
- Put the `.p8` on the host and set `APNS_TEAM_ID`, `APNS_KEY_ID`,
  `APNS_P8_FILE`, `APNS_BUNDLE_ID`, `APNS_PRODUCTION=true`, then
  redeploy. See `relay/README.md` → "APNs VoIP".
- Startup logs `APNs VoIP enabled …` when it's picked up.

### 4. Device test
- Install the build, open **Settings → relay panel**, register (sends
  the VoIP token as `ios-voip`).
- From another ship, call the iPhone. Confirm it rings backgrounded,
  then killed. Confirm answering connects.

## An answer before the ring

The push rings the phone, but the call itself comes on `/calls`. The answer can be first: the event stream sleeps while the app is suspended, and a killed app has no `CallController` at all when the push starts it.

- `IosVoipBridge.answer` hands the answer to `CallController.answerSoon`, which needs no controller. It is held by call id for 45 s, the time a caller rings.
- The first controller to hear that ring answers it. A ship on wire 21 or later gives an unanswered ring and its offer, for a minute, to a client that has just opened `/calls`.
- An answer that waits also hurries the stream: a quiet one is ended and resumed, and a long reconnect pause is cut short.
- When no ring comes, or the caller hangs up, or another device answers, the CallKit call is ended. It does not sit there connected to nothing.
- An end from CallKit before the ring (`endEarly`) drops the answer, so a late ring cannot open the microphone. The caller gets the reject when the ring comes.

### Still open: a locked phone, app killed

The saved login (`sessions.json`) is `NSFileProtectionComplete`, so it cannot be read while the phone is locked. A killed app that is answered behind the lock screen cannot sign in until the phone is unlocked and the app is opened. `App` reads the login again then. If that is within the 45 s the call joins, and if not the CallKit call ends.

Joining with the phone still locked needs two more things: a login that can be read after the first unlock, and a controller that does not wait for the window, if iOS makes no window for a push start.

### Device checks

None of this has run on a device. `call-trace.txt` in the Files app has the times.

1. App killed, phone unlocked: answer from the banner. It connects.
2. App in the background for ten minutes, phone locked: answer. It connects.
3. App killed, phone locked: answer, then unlock and open the app within 45 s. It connects, and the login screen does not show.
4. App killed, phone locked: answer and leave it. CallKit ends the call after 45 s.
5. Answer, then end at once. The caller stops ringing when the app is next connected, and the microphone never opens.

## APNs environment

`APNS_PRODUCTION=true` for TestFlight and the App Store (they use the
production APNs host and a production `aps-environment`). A development
build signed with a development profile uses sandbox — set it `false`
and match the entitlement.
