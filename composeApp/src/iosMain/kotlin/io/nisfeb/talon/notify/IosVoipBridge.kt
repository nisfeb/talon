package io.nisfeb.talon.notify

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The seam between CallPush.swift and the Kotlin call stack.
 *
 * Swift owns CallKit and PushKit and calls in with the token and the
 * user's actions on the system call UI; Kotlin owns the calls and
 * reports their lifecycle out through [callKit], so a call we place or
 * a line we join is a phone call to iOS — car, watch, headset button,
 * hold for a cellular call — the same as one we receive.
 */
object IosVoipBridge {
    val voipToken = MutableStateFlow<String?>(null)

    fun setVoipToken(hex: String) {
        voipToken.value = hex
    }

    /**
     * True while a 1:1 call or a party line is up. TalonRtc.swift owns
     * the shared AVAudioSession for that span (it configures playAndRecord
     * when a call starts and restores ambient when the last one ends), so
     * nothing else — the voice-note recorder, dictation — may reconfigure
     * or deactivate it underneath: doing so stomps the call's audio.
     * Written by the call/party trackers in NativeCallActions.
     */
    val callLive = MutableStateFlow(false)

    /** The APNs device token for user-visible alerts; null until iOS
     *  hands one over, empty forever if notifications were refused. */
    val alertToken = MutableStateFlow<String?>(null)

    /** The owner's answer to iOS's notification prompt, asked at every
     *  launch (answered at once after the first): null until it comes. */
    val alertPermission = MutableStateFlow<Boolean?>(null)

    fun setAlertPermission(granted: Boolean) {
        alertPermission.value = granted
    }

    /**
     * The user's microphone processing choice as libwebrtc audio-source
     * constraints, read by TalonRtc.swift when it creates the mic.
     */
    fun micConstraints(): Map<String, String> {
        val mine = io.nisfeb.talon.call.MicProcessingSettings.current
        return mapOf(
            "googNoiseSuppression" to mine.noiseSuppression.toString(),
            "googEchoCancellation" to mine.echoCancellation.toString(),
            "googAutoGainControl" to mine.autoGainControl.toString(),
        )
    }

    /** Called by the AppDelegate's NWPathMonitor when the default network changes. */
    fun networkChanged() {
        io.nisfeb.talon.util.NetworkChanges.bump()
    }

    fun setAlertToken(hex: String) {
        alertToken.value = hex
    }

    /** iOS asks before showing a foreground alert: not for the chat
     *  the user is already reading. */
    fun shouldPresentAlert(whom: String): Boolean = NotificationFocus.openWhom != whom

    /** The ship's test push arrived (CallPush.swift): its notifications
     *  reach this phone, so the move to them can finish. */
    fun pushTestReceived(nonce: String) = PushTestNonces.received(nonce)

    /** A tapped notice from another app on the ship: open what it is about. */
    fun openNotice(tag: String) = OpenNoticeRequests.request(tag)

    /**
     * Done or Snooze 1 h tapped on orrery's nag about a late action
     * (CallPush.swift): [move] is DONE or SNOOZE, [ship] the ship the nag
     * came from. [finished] gets what failed, or null when it went
     * through, on the main queue, so Swift can take the nag back or say.
     */
    fun lateMove(tag: String, move: String, ship: String?, finished: (String?) -> Unit) {
        lateScope.launch {
            val failed = runCatching { io.nisfeb.talon.orrery.IosLateMoves.run(tag, move, ship) }
                .getOrElse { "That did not go through. Open Groundwire to try it again." }
            platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) { finished(failed) }
        }
    }

    private val lateScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default + io.nisfeb.talon.util.backgroundExceptionHandler,
    )

    /** A tapped alert: open its chat, on the ship it was for. */
    fun openChat(whom: String, postId: String?, forShip: String?) =
        OpenChatRequests.request(whom, postId, forShip)

    /** Set by the Kotlin side (NativeCallActions.ios.kt). */
    var actions: IosCallActions? = null

    /** Set by CallPush.swift at launch. */
    var callKit: IosCallKit? = null

    /** Set by CallPush.swift at launch: a call can be answered before there is a window. */
    var rtc: io.nisfeb.talon.call.NativeRtcFactory? = null

    /**
     * Answered on the system's call UI. The push that rang it can be ahead
     * of the ring on the event stream, and of the app itself when it
     * started us, so the answer waits for the ring. One that never comes
     * ends the system's call, which would sit there connected to nothing.
     */
    fun answer(callId: String) {
        // Here on the main queue, where the app builds its own controller.
        val early = io.nisfeb.talon.call.IosCallBeforeApp.begin()
        lateScope.launch {
            if (!io.nisfeb.talon.call.CallController.answerSoon(callId)) {
                platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
                    callKit?.note("answer $callId: no ring to take it, or the call ended")
                    callKit?.reportEnded(callId, remote = true)
                }
            }
            early?.let { io.nisfeb.talon.call.IosCallBeforeApp.finish(it) }
        }
    }

    fun end(callId: String) {
        actions?.onEnd(callId) ?: io.nisfeb.talon.call.CallController.endEarly(callId)
    }

    /** CallKit threw its calls away: an answer still waiting goes too. */
    fun dropAnswer(callId: String) = io.nisfeb.talon.call.CallController.dropAnswer(callId)

    fun setMuted(callId: String, muted: Boolean) {
        actions?.onSetMuted(callId, muted)
    }

    fun setHeld(callId: String, held: Boolean) {
        actions?.onSetHeld(callId, held)
    }

    /** A tap on a Recents entry: the handle we reported, a ship. */
    fun callBack(handle: String) {
        actions?.onCallBack(handle)
    }
}

/** What the system call UI asks of us. Ids are %trunk call ids, or
 *  [IosCallKit.PARTY] for the party line. */
interface IosCallActions {
    fun onEnd(callId: String)
    fun onSetMuted(callId: String, muted: Boolean)
    fun onSetHeld(callId: String, held: Boolean)
    fun onCallBack(handle: String)
}

/** What we tell the system call UI. Implemented in Swift. */
interface IosCallKit {
    /** A call we placed, or a line we are joining. [handle] is what a
     *  Recents tap hands back — the ship — and [name] what it shows. */
    fun reportOutgoing(id: String, handle: String, name: String)
    /** An incoming call answered in our own UI rather than CallKit's. */
    fun reportAnswered(id: String)
    fun reportConnected(id: String)
    fun reportEnded(id: String, remote: Boolean)
    fun reportMuted(id: String, muted: Boolean)
    /** A line for the call trace from the Kotlin side. */
    fun note(msg: String)

    companion object {
        const val PARTY = "party"
    }
}

class IosPushTokenProvider : PushTokenProvider {
    // One registration carries both APNs tokens as "<voip>|<alert>":
    // the relay rings through PushKit and alerts through the app
    // topic. The alert half may be empty (permission refused); calls
    // still ring then.
    override val platform: String = "ios"

    override suspend fun token(): String? {
        val voip = withTimeoutOrNull(TOKEN_WAIT_MS) {
            IosVoipBridge.voipToken.first { it != null }
        } ?: return null
        // Alerts take the owner's yes to iOS's prompt, then APNs's token.
        // Five seconds was not enough for either, and a registration
        // without the alert half had every message to it dropped.
        val allowed = withTimeoutOrNull(PERMISSION_WAIT_MS) {
            IosVoipBridge.alertPermission.first { it != null }
        } == true
        val alert = if (!allowed) "" else withTimeoutOrNull(ALERT_WAIT_MS) {
            IosVoipBridge.alertToken.first { it != null }
        }.orEmpty()
        return "$voip|$alert"
    }

    override suspend fun missingTokenReason(): String =
        "Apple has not given Groundwire a push token yet. Check this ${io.nisfeb.talon.ui.iosDeviceName} is online, open Groundwire again, and try once more."

    override fun alertsIn(endpoint: String): Boolean = endpoint.substringAfter('|', "").isNotBlank()

    override val changes: kotlinx.coroutines.flow.Flow<Unit> =
        kotlinx.coroutines.flow.combine(IosVoipBridge.voipToken, IosVoipBridge.alertToken) { _, _ -> }

    private companion object {
        private const val TOKEN_WAIT_MS = 5_000L
        /** The prompt waits on the owner, on a first launch. */
        private const val PERMISSION_WAIT_MS = 60_000L
        private const val ALERT_WAIT_MS = 20_000L
    }
}
