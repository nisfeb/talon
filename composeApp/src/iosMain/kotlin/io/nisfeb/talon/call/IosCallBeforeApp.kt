package io.nisfeb.talon.call

import io.nisfeb.talon.notify.IosVoipBridge
import io.nisfeb.talon.urbit.OneLogin
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.urbit.callLogin
import io.nisfeb.talon.urbit.createSessionStore
import io.nisfeb.talon.util.createAppHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [CallBeforeApp] with the login this phone kept, read even while it is locked. */
internal object IosCallBeforeApp {
    // One for the process: the app may go on using a controller built on it.
    private val http by lazy { createAppHttpClient() }

    /** On the main queue. Null when a controller is running, or nobody is signed in. */
    fun begin(): CallController? {
        val rtc = IosVoipBridge.rtc ?: return null
        if (CallController.anyStarted()) return null
        // The saved sessions first: reading them also brings the copy up to date.
        val login = createSessionStore().active() ?: callLogin.login() ?: return null
        val session = UrbitSession(http, OneLogin(login))
        val ship = session.tryRestore() ?: return null
        return CallBeforeApp.begin(ship) {
            CallController(session, IosCallEngineProvider(rtc), sounds = IosCallSoundPlayer(), defaults = buildCallDefaults)
        }?.also {
            IosVoipBridge.callKit?.note("answer before the app: a controller for the call alone")
            bindNativeCallActions(it, null, nameFor = { ship -> ship }, shipFor = { null })
        }
    }

    suspend fun finish(c: CallController) {
        if (CallBeforeApp.finish(c)) withContext(Dispatchers.Main) { IosCallKitCalls.unbind(c) }
    }
}
