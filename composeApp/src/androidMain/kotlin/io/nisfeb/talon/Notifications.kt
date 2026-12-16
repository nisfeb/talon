package io.nisfeb.talon

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import io.nisfeb.talon.util.Log

/**
 * Thin wrapper around NotificationManager for new-message alerts.
 *
 * We key notifications on `whom` so multiple messages from the same
 * conversation collapse into one row rather than stacking up. Tapping
 * a notification opens MainActivity with the `whom` as an extra so
 * TalonApp can route straight into that conversation.
 */
object Notifications {

    const val CHANNEL_MESSAGES = "messages"
    const val CHANNEL_MAIL = "mail"
    const val CHANNEL_ORRERY = "orrery"
    /** Orrery's nag about a late high-priority action (orrery 110): heads-up with sound, apart from proposals and nudges. */
    const val CHANNEL_LATE = "orrery_late"
    const val CHANNEL_SYNC = "sync"
    const val CHANNEL_LOOPS = "loops"
    /** The ship's own pushes (grubbery web push): calendar reminders and the like. */
    const val CHANNEL_SHIP = "ship"
    /** Orrery's daily reminder to do the evening review (orrery 130): its own, to mute apart. */
    const val CHANNEL_EVENING = "orrery_evening"
    /** Time to leave: the ship's leave push, and the alarm kept in case it does not come. */
    const val CHANNEL_LEAVE = "leave"
    /** A trip under way: silent, ongoing, while the phone tells the ship where it is each minute. */
    const val CHANNEL_TRIP = "trip"
    /** A dictation being heard and acted on: silent, ongoing, for the minute it takes. */
    const val CHANNEL_DICTATING = "dictating"
    /** What a dictation did, or why it did not. */
    const val CHANNEL_DICTATION = "dictation"
    /** A dictated message or action waiting for the owner's OK: heads-up, so it is one glance away in a car. */
    const val CHANNEL_DICTATION_ASK = "dictation_ask"
    // v2: the Ringer owns sound and vibration now, so the channel must
    // do neither. A channel's alerting cannot be changed after it is
    // created, so changing it means a new id.
    const val CHANNEL_CALLS = "calls_v2"

    /**
     * The "on a call" notification a live call's foreground service
     * posts, separate from [CHANNEL_CALLS] because importance is a
     * channel property. Incoming calls are HIGH so they take over the
     * screen; an ongoing call must not, or connecting a call pops a
     * heads-up banner over the call UI you are already looking at.
     */
    const val CHANNEL_CALL_ONGOING = "call_ongoing"

    const val EXTRA_ANSWER_FROM = io.nisfeb.talon.call.RingIntents.ANSWER_FROM
    const val EXTRA_ANSWER_CALL_ID = io.nisfeb.talon.call.RingIntents.ANSWER_CALL_ID
    /** A ring to show, from the full-screen intent or a tap on the body: it never answers. */
    const val EXTRA_RINGING_FROM = io.nisfeb.talon.call.RingIntents.RINGING_FROM
    /** A ship to call back, from a missed-call notification. */
    const val EXTRA_CALL_BACK = io.nisfeb.talon.call.RingIntents.CALL_BACK

    /** One notification id for calls: only one can ring at a time. */
    private const val CALL_NOTIFICATION_ID = 0x0CA11
    private const val MISSED_CALL_NOTIFICATION_ID = 0x0CA12
    /**
     * Which of the user's ships this notification belongs to.
     *
     * Without it a tap opened the conversation under whichever ship
     * happened to be signed in, where that whom is either somebody
     * else's conversation or nothing at all. The relay has always sent
     * the ship; it was only ever used as the notification's title.
     */
    const val EXTRA_FOR_SHIP = io.nisfeb.talon.call.RingIntents.FOR_SHIP
    const val EXTRA_OPEN_WHOM = io.nisfeb.talon.call.RingIntents.OPEN_WHOM
    const val EXTRA_SCROLL_TO_MESSAGE = "scroll_to_message"
    /** When the notification is for a reply, the parent post id —
     *  TalonApp uses it to route into ThreadScreen rather than the
     *  main chat list. */
    const val EXTRA_OPEN_THREAD = "open_thread"
    /** When EXTRA_OPEN_THREAD is set, the specific reply id to anchor
     *  the thread's initial scroll on. */
    const val EXTRA_THREAD_ANCHOR = "thread_anchor"
    /** Tap on a mail notification: open Mail. The thread is not named
     *  because the listing is re-read on the way in anyway. */
    const val EXTRA_OPEN_MAIL = "open_mail"
    /** Set by a tapped orrery notification: the app opens Actions. */
    const val EXTRA_OPEN_ACTIONS = "open_actions"
    /** The evening review, from the ship's reminder. */
    const val EXTRA_OPEN_EVENING = "open_evening"
    /** A leave alert's thing ("activity/slug"): the tap opens Orrery on it. */
    const val EXTRA_OPEN_ORRERY = "open_orrery"
    /** A calendar reminder's push tag: TalonApp opens the Calendar on its occurrence. */
    const val EXTRA_OPEN_CALENDAR = "open_calendar"
    /** A tapped signed-out notice: the login form for this ship. */
    const val EXTRA_SIGN_IN = "sign_in"

    /**
     * MainActivity, through the alias whose call extras count
     * ([io.nisfeb.talon.call.RingIntents.TAP_ALIAS]). Every notification
     * opens Talon with this.
     */
    fun tapIntent(context: Context): Intent =
        Intent().setClassName(context, io.nisfeb.talon.call.RingIntents.TAP_ALIAS)

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_MESSAGES) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_MESSAGES,
                    "Messages",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "New chat and channel messages"
                    enableLights(true)
                    enableVibration(true)
                }
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_CALLS) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_CALLS,
                    "Calls",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Incoming calls"
                    // Silent by design. A channel plays its sound and
                    // its vibration pattern exactly once — which is the
                    // bug this replaces: the ringtone blipped and the
                    // pattern buzzed twice, and there is no flag to
                    // make either repeat. Ringer loops both for the
                    // life of the ring and stops with the call.
                    setSound(null, null)
                    enableLights(true)
                    enableVibration(false)
                }
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_CALL_ONGOING) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_CALL_ONGOING,
                    "Ongoing calls",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Shown while a call or party line is live"
                    setShowBadge(false)
                }
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_SYNC) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SYNC,
                    "Background sync",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = "Keeps Groundwire connected so new messages arrive instantly"
                    setShowBadge(false)
                }
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_MAIL) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_MAIL,
                    "Mail",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = "New signed mail" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_ORRERY) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ORRERY,
                    "Orrery actions",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = "Proposals waiting for your answer" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_LATE) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_LATE, "Late", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "A high-priority action past its due, every 15 minutes until it is done or snoozed" },
            )
        }
        // Watchwords were taken out; their channel would stay in the
        // phone's settings with nothing ever posted to it. The same for
        // the first calls channel (now calls_v2) and the daily digest.
        mgr.deleteNotificationChannel("watchwords")
        mgr.deleteNotificationChannel("calls")
        mgr.deleteNotificationChannel("daily-digest")
        if (mgr.getNotificationChannel(CHANNEL_LOOPS) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_LOOPS,
                    "Loops",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Results from your scheduled loops"
                    enableLights(true)
                }
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_EVENING) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_EVENING, "Evening review", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Your Groundwire node's reminder to organize the day's tasks" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_SHIP) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_SHIP, "From your node", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Reminders and other pushes your Groundwire node sends" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_LEAVE) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_LEAVE, "Time to leave", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "When to leave for an appointment, with traffic, and when you are running late" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_TRIP) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_TRIP, "On the way", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Shown while your Groundwire node hears where you are each minute on the way to an appointment" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_DICTATING) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_DICTATING, "Dictating", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Shown while Groundwire listens to a dictation and acts on it" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_DICTATION_ASK) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_DICTATION_ASK, "Dictations to approve", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "A dictated message or action waiting for your OK" },
            )
        }
        if (mgr.getNotificationChannel(CHANNEL_DICTATION) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL_DICTATION, "Dictations", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "What a dictation did, or why it could not" },
            )
        }
    }

    /**
     * A push from the owner's ship. Tagged with its own tag, so a second
     * push with the same tag replaces the first, and a leave push and the
     * alarm kept for it share one slot.
     */
    fun showShipPush(context: Context, push: io.nisfeb.talon.notify.ShipPushMessage) {
        // An orrery action: under the app's own slot for it, so the pushed
        // copy and the app's replace each other, and an answer anywhere
        // takes back both ([clearAction]).
        // A late one's nag (orrery 110) shares that slot, so each replaces
        // the last, on its own loud channel with Done and Snooze 1 h.
        io.nisfeb.talon.orrery.actionIdOfTag(push.tag)?.let {
            return showAction(context, it, push.title, push.body, late = io.nisfeb.talon.orrery.isOverdueTag(push.tag))
        }
        // The evening reminder: its own channel, and the tap opens the review.
        if (push.tag == io.nisfeb.talon.orrery.EVENING_TAG) {
            return post(context, push.tag, CHANNEL_EVENING, push.title, push.body, alarm = false, openEvening = true)
        }
        // A leave push or a running-late one: the alert channel, and the tap opens its appointment.
        val item = io.nisfeb.talon.orrery.alertItemOf(push.tag)
        post(context, push.tag ?: "ship:${push.title.hashCode()}", if (item != null) CHANNEL_LEAVE else CHANNEL_SHIP, push.title, push.body, item != null,
            openItem = item,
            // A calendar reminder: the tap opens its event.
            openCalendar = push.tag?.takeIf { it.startsWith(io.nisfeb.talon.calendar.CALENDAR_PUSH_PREFIX) })
    }

    /** The alarm: the ship's leave push did not come. */
    fun showLeave(context: Context, plan: io.nisfeb.talon.orrery.LeavePlan, title: String, body: String) {
        val tag = io.nisfeb.talon.orrery.LEAVE_TAG_PREFIX + plan.key
        post(context, tag, CHANNEL_LEAVE, title, body, alarm = true, openItem = io.nisfeb.talon.orrery.alertItemOf(tag))
    }

    private fun post(
        context: Context, tag: String, channel: String, title: String, body: String, alarm: Boolean,
        whenMs: Long = System.currentTimeMillis(),
        openItem: String? = null,
        openCalendar: String? = null,
        openEvening: Boolean = false,
    ) {
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java) ?: return
        val tap = PendingIntent.getActivity(
            context, tag.hashCode(),
            tapIntent(context).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (openItem != null) putExtra(EXTRA_OPEN_ORRERY, openItem)
                if (openCalendar != null) putExtra(EXTRA_OPEN_CALENDAR, openCalendar)
                if (openEvening) putExtra(EXTRA_OPEN_EVENING, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_talon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setPriority(if (alarm) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (alarm) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setWhen(whenMs)
            .setShowWhen(true)
            .build()
        mgr.notify(tag, NOTIFICATION_ID, n)
    }

    /**
     * Someone is ringing this ship.
     *
     * A full-screen intent so it takes over a locked screen the way a
     * phone call does, and CallStyle where the platform has it (31+)
     * so it renders as a call rather than a chat notification.
     *
     * Answering opens the app carrying EXTRA_ANSWER_FROM, and TalonApp
     * accepts as soon as the controller is up and ringing for that
     * peer — the media negotiation lives in CallController and needs a
     * running app and a live channel, so it can't happen here. Only the
     * Answer action carries it: the full-screen intent and a tap on the
     * body carry EXTRA_RINGING_FROM and show the ring (RingIntents). It has
     * to be handled on arrival, though: without that the action just
     * showed the in-app ring and the user had to press Answer twice.
     * Declining works from here alone, being one poke and no media.
     */
    fun showIncomingCall(
        context: Context, from: String, callId: String, name: String = from,
        /** The ship rung. Answer and Show go to it first: only its controller hears the ring. */
        forShip: String? = null,
    ) {
        ensureChannel(context)
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return

        // A foregrounded app is already ringing this call itself —
        // CallController loops its own incoming tone under the in-app
        // answer UI — so ringing here too plays both at once. Post
        // silently instead of skipping: if the user backgrounds
        // mid-ring, answer and decline are still one notification away.
        // Visibility alone isn't enough: on the login screen there is
        // no controller and nothing else will ring, so the check also
        // requires one to be alive. ponytail: a live controller whose
        // SSE channel is mid-backoff still reads as "will ring" — the
        // user gets a visible-but-silent notification in that window;
        // publish real ring state from the controller if it ever bites.
        // inAppRinging is the real thing rather than a proxy for it: a
        // home-pressed app still has a live controller and still rings
        // through the SSE path, but is not STARTED — so both ringers
        // sounded for up to 45s. Visibility stays as the optimistic
        // case (we are about to ring), because silence is the worse
        // failure the STARTED clause was avoiding.
        val inAppRingExpected = callControllerLive &&
            (
                inAppRinging ||
                    ProcessLifecycleOwner.get()
                        .lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                )

        fun open(tap: io.nisfeb.talon.call.RingIntents.Tap) = PendingIntent.getActivity(
            context, io.nisfeb.talon.call.RingIntents.requestCode(tap, callId),
            tapIntent(context).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                io.nisfeb.talon.call.RingIntents.extras(tap, from, callId).forEach { (k, v) -> putExtra(k, v) }
                if (forShip != null) putExtra(EXTRA_FOR_SHIP, forShip)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val answer = open(io.nisfeb.talon.call.RingIntents.Tap.Answer)
        // Android fires the full-screen intent by itself over a locked or
        // dark screen. As the Answer, it answered a phone in a pocket and
        // went live with the mic on; a tap on the body answered too.
        val show = open(io.nisfeb.talon.call.RingIntents.Tap.Show)
        val decline = PendingIntent.getBroadcast(
            context, callId.hashCode() + 1,
            Intent(context, CallActionReceiver::class.java).apply {
                action = CallActionReceiver.ACTION_DECLINE
                putExtra(EXTRA_ANSWER_FROM, from)
                putExtra(EXTRA_ANSWER_CALL_ID, callId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(name)
            .setContentText("Incoming call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setAutoCancel(false)
            // Without this a missed call is permanent: the notification
            // is ongoing (so it can't be swiped away) and the only
            // things that cancel it are the Decline action and a
            // running app. A caller who gives up while the phone sleeps
            // would leave "Incoming call" on screen forever.
            .setTimeoutAfter(io.nisfeb.talon.call.CallController.DEFAULT_RING_TIMEOUT_MS)
            .setContentIntent(show)

        // The full-screen intent stays on in BOTH branches: Android 12+
        // refuses a CallStyle notification without one — build() throws
        // IllegalArgumentException — and the system only launches an
        // FSI over a locked or dark screen, never over the app the
        // user is currently looking at.
        builder.setFullScreenIntent(show, true)
        if (inAppRingExpected) builder.setSilent(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    Person.Builder().setName(name).setImportant(true).build(),
                    decline,
                    answer,
                ),
            )
        } else {
            builder
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Decline", decline)
                .addAction(android.R.drawable.sym_action_call, "Answer", answer)
        }
        mgr.notify(CALL_NOTIFICATION_ID, builder.build())
        shownCallId = callId
        shownCallFrom = from
        shownCallName = name
        shownCallForShip = forShip
        when {
            inAppRingExpected -> Unit // the in-app ring is already sounding
            // Notifications denied means notify() above was dropped on
            // the floor — 45 seconds of ringing with no surface to
            // answer or decline from is worse than staying quiet.
            !NotificationManagerCompat.from(context).areNotificationsEnabled() ->
                Log.i(TAG, "notifications disabled; skipping the ring for call $callId")
            // Same hole one level down: blocking just the calls
            // channel (long-press the notification → turn off) drops
            // notify() while areNotificationsEnabled stays true.
            mgr.getNotificationChannel(CHANNEL_CALLS)?.importance ==
                NotificationManager.IMPORTANCE_NONE ->
                Log.i(TAG, "calls channel blocked; skipping the ring for call $callId")
            else -> io.nisfeb.talon.notify.Ringer.start(
                context,
                io.nisfeb.talon.call.CallController.DEFAULT_RING_TIMEOUT_MS,
            )
        }
    }

    /** The call the current ring surface belongs to. Lets a late
     *  ring-cancel push for an earlier call leave a newer ring alone —
     *  there is only one call notification id, so without this the
     *  cancel for caller A would silence caller B's ring. */
    @Volatile
    private var shownCallId: String? = null
    /** Who rang, for the missed-call notice a cancel may become. */
    @Volatile
    private var shownCallFrom: String? = null
    @Volatile
    private var shownCallName: String? = null
    @Volatile
    private var shownCallForShip: String? = null

    /** True while TalonApp has a live CallController composed — the
     *  thing that actually plays the in-app ring. Set by TalonApp; the
     *  push path reads it to decide whether ringing here would double
     *  up or be the only ring this call gets. */
    @Volatile
    var callControllerLive: Boolean = false

    /** The ring this device is showing, if any. */
    val shownCall: String? get() = shownCallId

    /** The call the app is in, if any. Set by TalonApp while a controller
     *  lives; a push ending a call checks it is this one. */
    @Volatile
    var liveCallId: () -> String? = { null }

    /** True while the in-app ringer is actually sounding. Set by
     *  AndroidCallSoundPlayer, not inferred from window state. */
    @Volatile
    var inAppRinging: Boolean = false

    /** Stop ringing — answered, declined, or the caller gave up. */
    /**
     * A ring that ended unanswered on our side. A self-managed telecom
     * call never reaches the system call log (that needs the dialer
     * role), so this is where a missed call lives on Android: a notice
     * with Call back and Message, which is how every non-dialer app
     * behaves. Silent: the ring already made its noise. Its body opens
     * the DM, as Message does (RingIntents.missedExtras). It used to
     * dial at once.
     */
    fun showMissedCall(
        context: Context, from: String, name: String,
        /** The ship rung. Each tap goes to it first. */
        forShip: String?,
    ) {
        ensureChannel(context)
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        val callBack = PendingIntent.getActivity(
            context, from.hashCode(),
            tapIntent(context).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                io.nisfeb.talon.call.RingIntents.missedExtras(io.nisfeb.talon.call.RingIntents.Missed.CallBack, from, forShip)
                    .forEach { (k, v) -> putExtra(k, v) }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val message = PendingIntent.getActivity(
            context, from.hashCode() + 1,
            tapIntent(context).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                io.nisfeb.talon.call.RingIntents.missedExtras(io.nisfeb.talon.call.RingIntents.Missed.Open, from, forShip)
                    .forEach { (k, v) -> putExtra(k, v) }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(android.R.drawable.sym_call_missed)
            .setContentTitle("Missed call")
            .setContentText(name)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(message)
            .addAction(android.R.drawable.sym_action_call, "Call back", callBack)
            .addAction(android.R.drawable.sym_action_chat, "Message", message)
            .build()
        mgr.notify(MISSED_CALL_NOTIFICATION_ID, n)
    }

    /**
     * The ship refused the saved login with Talon not in front (B3-16):
     * nothing comes from it until the owner signs in again. A tap opens
     * the login form for [ship]. When to post it is LapseNotices'.
     */
    fun showSignedOut(context: Context, ship: String) {
        ensureChannel(context)
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        val (title, body) = io.nisfeb.talon.ui.screens.signedOutNotice(ship)
        val tap = PendingIntent.getActivity(
            context, (SIGNED_OUT_TAG + ship).hashCode(),
            tapIntent(context).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_SIGN_IN, ship)
                putExtra(EXTRA_FOR_SHIP, ship)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_talon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        mgr.notify(SIGNED_OUT_TAG + ship, NOTIFICATION_ID, n)
    }

    /** [ship] took a login again: its signed-out notice goes. */
    fun clearSignedOut(context: Context, ship: String) {
        ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?.cancel(SIGNED_OUT_TAG + ship, NOTIFICATION_ID)
    }

    private const val SIGNED_OUT_TAG = "signed-out:"

    /**
     * Nothing from [ship] for thirty minutes (watchShipSilence says when).
     * Silent: a ship that restarts at night is no reason to wake anyone.
     * A tap opens the app on it, where the red line says the rest.
     */
    fun showUnreachable(context: Context, ship: String, title: String, body: String) {
        ensureChannel(context)
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java) ?: return
        val tap = PendingIntent.getActivity(
            context, (UNREACHABLE_TAG + ship).hashCode(),
            tapIntent(context).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_FOR_SHIP, ship)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_talon)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        mgr.notify(UNREACHABLE_TAG + ship, NOTIFICATION_ID, n)
    }

    /** [ship] was heard from again, or is no longer watched: its notice goes. */
    fun clearUnreachable(context: Context, ship: String) {
        ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?.cancel(UNREACHABLE_TAG + ship, NOTIFICATION_ID)
    }

    private const val UNREACHABLE_TAG = "unreachable:"

    fun cancelIncomingCall(context: Context) {
        // Stop the noise first: the notification going away while the
        // phone keeps buzzing is worse than either alone.
        io.nisfeb.talon.notify.Ringer.stop()
        shownCallId = null
        ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?.cancel(CALL_NOTIFICATION_ID)
    }

    /** Cancel only if the ring surface still belongs to [callId] —
     *  the relay's ring-cancel push races the next incoming ring. */
    fun cancelIncomingCall(context: Context, callId: String) {
        if (shownCallId == callId) cancelIncomingCall(context)
    }

    /**
     * The relay's ring-cancel. A ring still showing when it lands is
     * a missed call — unless [reason] says another of the user's
     * devices answered, or the app is alive, in which case the call
     * controller sees the end itself and TalonApp posts the notice.
     * This is the dead-process path: pushes woke us, nothing else.
     */
    fun ringCancelled(context: Context, callId: String, reason: String?) {
        if (shownCallId != callId) return
        val from = shownCallFrom
        val name = shownCallName ?: from
        val forShip = shownCallForShip
        cancelIncomingCall(context)
        if (reason == "answered" || callControllerLive || from == null || name == null) return
        showMissedCall(context, from, name, forShip)
    }

    fun showMessage(
        context: Context,
        whom: String,
        postId: String?,
        /** The ship this arrived for. A tap switches to it first. */
        forShip: String? = null,
        /** Non-null when this notification is for a reply — the
         *  parent's id. Tap routes into ThreadScreen anchored on
         *  [postId] (the reply itself). */
        parentId: String? = null,
        title: String,
        body: String,
        sentMs: Long,
        /** A relay's hint, which says only that something arrived. */
        hint: Boolean = false,
        /** Sender display name and @p for MessagingStyle rich sender header. */
        senderName: String? = null,
        senderKey: String? = null,
        /** Circular sender profile avatar, if available. */
        senderAvatar: Bitmap? = null,
    ) {
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        // Tag = ship + whom, so new messages from the same conversation
        // replace the previous notification rather than stacking, and
        // the same whom on two ships keeps two rows, matching the
        // request code below.
        val tag = forShip.orEmpty() + whom
        // The hint and the app's own notification for one message both
        // alerted. What is showing under the tag decides (chatAlert).
        val shown = runCatching { mgr.activeNotifications.firstOrNull { it.tag == tag && it.id == NOTIFICATION_ID } }.getOrNull()
        val alert = io.nisfeb.talon.notify.chatAlert(
            hint = hint,
            shownAgoMs = shown?.let { System.currentTimeMillis() - it.postTime },
            shownIsHint = shown?.notification?.extras?.getBoolean(EXTRA_HINT) == true,
            samePost = io.nisfeb.talon.notify.samePostShown(whom, shown?.notification?.extras?.getString(EXTRA_POST), postId),
        )
        if (alert == io.nisfeb.talon.notify.ChatAlert.Skip) return

        val tapIntent = tapIntent(context).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_WHOM, whom)
            if (forShip != null) putExtra(EXTRA_FOR_SHIP, forShip)
            if (parentId != null) {
                putExtra(EXTRA_OPEN_THREAD, parentId)
                if (postId != null) putExtra(EXTRA_THREAD_ANCHOR, postId)
            } else if (postId != null) {
                putExtra(EXTRA_SCROLL_TO_MESSAGE, postId)
            }
        }
        val pending = PendingIntent.getActivity(
            context,
            // The ship is part of the identity: the same whom on two
            // ships is two conversations, and one request code would
            // let the second notification overwrite the first's target.
            (forShip.orEmpty() + whom).hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_talon)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setWhen(sentMs)
            .setShowWhen(true)
            .addExtras(android.os.Bundle().apply { putBoolean(EXTRA_HINT, hint); putString(EXTRA_POST, postId) })
            .setOnlyAlertOnce(alert == io.nisfeb.talon.notify.ChatAlert.Quiet)

        if (senderAvatar != null) {
            builder.setLargeIcon(senderAvatar)
        }

        if (!hint && !senderName.isNullOrBlank()) {
            val me = Person.Builder().setName("You").build()
            val sender = Person.Builder()
                .setName(senderName)
                .apply {
                    if (!senderKey.isNullOrBlank()) setKey(senderKey)
                    if (senderAvatar != null) setIcon(IconCompat.createWithBitmap(senderAvatar))
                }
                .build()
            val isGroup = !whom.startsWith("~")
            val style = NotificationCompat.MessagingStyle(me)
                .setGroupConversation(isGroup)
                .also { if (isGroup) it.setConversationTitle(title) }
                .addMessage(body, sentMs, sender)
            builder.setStyle(style)
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
        }

        val notification = builder.build()

        mgr.notify(tag, NOTIFICATION_ID, notification)
    }

    /** Set on a chat notification that is a relay's hint. */
    private const val EXTRA_HINT = "talon.hint"
    /** The post a chat notification is for. */
    private const val EXTRA_POST = "talon.post"

    /**
     * New mail. Its own channel because mail is considered
     * correspondence and a person may reasonably want it quieter than
     * chat, or louder, without touching the other.
     *
     * Tag is the thread, so a thread that somehow announces twice
     * replaces rather than stacks. The summary row ("and N more") has no
     * thread and gets its own tag.
     */
    fun showMail(context: Context, threadId: String, title: String, body: String) {
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        ensureChannel(context)
        val tapIntent = tapIntent(context).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_MAIL, true)
        }
        val pending = PendingIntent.getActivity(
            context,
            ("mail:" + threadId).hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_MAIL)
            .setSmallIcon(R.drawable.ic_stat_talon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .build()
        mgr.notify("mail:" + threadId.ifBlank { "more" }, NOTIFICATION_ID, notification)
    }


    /**
     * An orrery proposal waiting for an answer. Tagged by the action, so
     * one answered anywhere can be taken back with [clearAction]; a tap
     * opens Actions. A [late] one's nag goes on [CHANNEL_LATE] with the
     * Late card's buttons, which [OrreryLateReceiver] carries out; posted
     * again over itself with what failed, it is [quiet].
     */
    fun showAction(context: Context, actionId: String, title: String, body: String, late: Boolean = false, quiet: Boolean = false) {
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        ensureChannel(context)
        val tag = "action:" + actionId.ifBlank { "more" }
        val tapIntent = tapIntent(context).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_ACTIONS, true)
        }
        val pending = PendingIntent.getActivity(
            context,
            tag.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, if (late) CHANNEL_LATE else CHANNEL_ORRERY)
            .setSmallIcon(R.drawable.ic_stat_talon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
        if (late) {
            builder.setPriority(NotificationCompat.PRIORITY_HIGH).setOnlyAlertOnce(quiet)
            io.nisfeb.talon.orrery.LateMove.entries.forEach { move ->
                builder.addAction(0, move.label, OrreryLateReceiver.intent(context, actionId, title, move))
            }
        }
        mgr.notify(tag, NOTIFICATION_ID, builder.build())
    }

    /** Take back the notification for an action answered here or anywhere. */
    fun clearAction(context: Context, actionId: String) {
        ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?.cancel("action:" + actionId.ifBlank { "more" }, NOTIFICATION_ID)
    }

    /**
     * Loop-result notification. One channel for all loops; tag =
     * "loop:<loopId>" (the stable row id, NOT the display name) so
     * re-running a loop replaces its own row while distinct loops keep
     * separate rows even if they share a name (Android dedupes per
     * (tag, id)). Tap just opens the app — there's no per-loop deep link yet.
     *
     * Recorded in the Activity feed too, as on desktop: a loop runs
     * headless from its alarm, and this is the one place every result
     * passes on Android.
     */
    fun showLoop(context: Context, loopId: Long, title: String, body: String, whenMs: Long) {
        post(context, "loop:$loopId", CHANNEL_LOOPS, title, body, alarm = false, whenMs = whenMs)
        runCatching {
            (context.applicationContext as? TalonApplication)?.notices()?.record(
                "loop:$loopId", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_ASSISTANT,
                "loop-result", title, body, "loop:$loopId",
            )
        }
    }

    fun clear(context: Context, whom: String) {
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        mgr.cancel(whom, NOTIFICATION_ID)
    }

    /** Cancel all notifications associated with a chat — called when the
     *  user opens the conversation.
     *
     *  Rows are tagged with the ship they were posted for, and
     *  [forShip] is the ship the open conversation belongs to. The
     *  bare tags are cancelled too: mail rows carry no ship, and a row
     *  posted before the tags grew one can still be up after an
     *  upgrade. Cancelling a tag nothing posted is a no-op. */
    fun cancelAllForChat(context: Context, whom: String, forShip: String? = null) {
        val mgr = ContextCompat.getSystemService(context, NotificationManager::class.java)
            ?: return
        val tagged = forShip.orEmpty() + whom
        mgr.cancel(tagged, NOTIFICATION_ID)
        if (forShip != null) mgr.cancel(whom, NOTIFICATION_ID)
    }

    private const val NOTIFICATION_ID = 1001
    private const val TAG = "Notifications"
}
