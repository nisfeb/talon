package io.nisfeb.talon.ui.screens

// Autofill content-type hints arrive via the Composable slot lambdas
// below. The slots take the field's onValueChange-equivalent setter
// and return a Modifier — Android wires Compose's older
// AutofillType+AutofillNode path (Autofill Framework, public-but-
// experimental in CMP 1.7) so password managers (Bitwarden, 1Password,
// Google Password Manager) can suggest the saved credential. Desktop
// passes the default `{ Modifier }` and the field is keyboard-only.

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.login.TalonLoginUri
import io.nisfeb.talon.ui.UpdateBanner
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.update.UpdateState
import io.nisfeb.talon.update.UpdateStatus
import io.nisfeb.talon.urbit.UrbitSession
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import io.nisfeb.talon.ui.icons.TalonIcons

private const val GETTING_STARTED_URL = "https://urbit.org/overview/running-urbit"

/** The parts of the sign-in form, in the order they are drawn. */
enum class LoginPart { Scan, Or, Fields, Connect }

/**
 * Scanning leads where there is a scanner (a phone), as the easy way in.
 * Without one the fields lead and there is no scan button.
 */
fun loginLayout(canScan: Boolean): List<LoginPart> =
    if (canScan) listOf(LoginPart.Scan, LoginPart.Or, LoginPart.Fields, LoginPart.Connect)
    else listOf(LoginPart.Fields, LoginPart.Connect)

/**
 * What the form holds, kept while the form is off screen: the login-QR
 * screen and the scanner both take its place, and coming back from
 * either without a sign-in must not mean typing it all again. Emptied
 * by a sign-in that works.
 */
internal object LoginDraft {
    val url = mutableStateOf("")
    val code = mutableStateOf("")
    fun clear() { url.value = ""; code.value = "" }
}

/**
 * Ships whose sign-in lapsed: the ship refuses their saved cookie, so
 * nothing reaches it until the owner signs in again, and the chat only
 * retried. Held until a shell takes it ([take]) and opens the login form
 * saying so; held, not sent, so a screen that comes up later still sees
 * it. Fed from TlonChatRepo's signed-out flow by the shells.
 */
object LoginLapses {
    private val held = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    val ships: kotlinx.coroutines.flow.StateFlow<Set<String>> = held

    fun lapsed(ship: String) = held.update { it + ship }

    /** True once for a lapse of [ship]: the shell that takes it shows the form. */
    fun take(ship: String): Boolean {
        var had = false
        held.update { had = ship in it; it - ship }
        return had
    }
}

/** What to do with the signed-out notice ([LapseNotices]). */
enum class LapseStep { Post, Clear, None }

/**
 * When Android's signed-out notice posts and goes (B3-16). Without it a
 * lapsed login left "Listening for new messages" up and said nothing. A
 * lapse is heard again from each new repo of the ship, so the notice
 * posts once a lapse, and only with Talon not in front, where the form
 * opens. It goes when the ship takes a login again.
 */
class LapseNotices {
    private val posted = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())

    /**
     * A repo of [ship] says [now] (signed out or not), after [before], what
     * the same repo said last (null: nothing yet). [inFront]: Talon is on
     * screen.
     */
    fun heard(ship: String, before: Boolean?, now: Boolean, inFront: Boolean): LapseStep = when {
        now && inFront -> LapseStep.None
        now -> {
            var first = false
            posted.update { first = ship !in it; it + ship }
            if (first) LapseStep.Post else LapseStep.None
        }
        // Refused, then a channel taken: signed in again.
        before == true -> { signedIn(ship); LapseStep.Clear }
        else -> LapseStep.None
    }

    /** [ship] took a login again: the next lapse posts its notice. */
    fun signedIn(ship: String) = posted.update { it - ship }
}

/** The signed-out notice's title and body. */
fun signedOutNotice(ship: String): Pair<String, String> =
    "Signed out of ${io.nisfeb.talon.ui.shipHandle(ship)}" to "Sign in again to keep getting its messages."

/** The sync service's line: what the stream it keeps hears, or [signedOutOf]'s lapse. */
fun syncNoticeLine(signedOutOf: String?): String =
    if (signedOutOf == null) "Listening for new messages" else "Signed out of ${io.nisfeb.talon.ui.shipHandle(signedOutOf)}"

/** What the login form says when a ship run here booted but did not sign
 *  in: the sign-in's own plain words, not the exception's text. */
fun bootedLoginNotice(err: Throwable): String = "Your Groundwire node booted. " + friendlyError(err)

/** What the login form says to a ship whose sign-in lapsed. */
fun lapsedLoginNotice(ship: String): String =
    "You were signed out of ${io.nisfeb.talon.ui.shipHandle(ship)}. Sign in again to keep getting its messages."

@Composable
fun LoginScreen(
    session: UrbitSession,
    onLoggedIn: (ship: String) -> Unit,
    notice: String? = null,
    /** The ship and the +code a sign-in succeeded with, just before
     *  [onLoggedIn]: a device that needs the relay offers to register
     *  with it. Kept in memory only, until the owner answers. */
    onLoginCode: (ship: String, code: String) -> Unit = { _, _ -> },
    /** Optional Composable slot that wires Android's Autofill Framework
     *  to the ship-URL field. Receives the `(String) -> Unit` setter
     *  the user's typing would normally invoke and returns a Modifier
     *  that registers the field with the framework. Desktop passes
     *  the default `{ Modifier }`. */
    usernameAutofill: @Composable ((onFill: (String) -> Unit) -> Modifier) =
        { Modifier },
    /** Same pattern as [usernameAutofill] for the +code (password)
     *  field. */
    passwordAutofill: @Composable ((onFill: (String) -> Unit) -> Modifier) =
        { Modifier },
    /** Optional QR-scan integration. The composable is invoked with
     *  an `onResult` callback that LoginScreen wires to its own
     *  shipUrl/code state. The composable should set up its own
     *  Activity-result launcher (e.g. via
     *  `rememberLauncherForActivityResult`) and return a `() -> Unit`
     *  trigger — non-null when the platform supports scanning, null
     *  otherwise. LoginScreen renders the "Scan a sign-in code" button when the
     *  trigger is non-null.
     *
     *  Android wires this to ZXing-android-embedded's ScanContract
     *  (FOSS, no Google Play Services required — works on GrapheneOS).
     *  Desktop passes null. */
    qrScanIntegration: (@Composable (onResult: (TalonLoginUri.Payload?) -> Unit) -> (() -> Unit)?)? = null,
    /** Desktop only: boot a comet on this computer instead of signing
     *  in to a hosted ship. Null hides the action. */
    onRunLocalShip: (() -> Unit)? = null,
    /** Optional callback to open the login QR screen. When non-null,
     *  LoginScreen shows a link below the main form for making a QR
     *  of your own login, which your other devices scan to sign in
     *  quickly. Both targets support generation (ZXing core is
     *  JVM-only and works under both Compose Desktop and Compose
     *  Android). */
    onOpenShareQr: (() -> Unit)? = null,
    /** Optional update-status hook. When non-null, the global
     *  [UpdateBanner] renders above the login form so users see
     *  pending updates on cold launch — the check fires at app
     *  process start, but the banner only had a render path inside
     *  the post-login home list before this. Android passes the
     *  real instance; desktop passes null (no checker wired). */
    updateState: UpdateState? = null,
    /** Back to the ship this was opened from, when "Add ship" opened it.
     *  Null on a first sign-in, which has nowhere to go back to. */
    onCancel: (() -> Unit)? = null,
) {
    var shipUrl by LoginDraft.url
    var code by LoginDraft.code
    var status by remember { mutableStateOf<String?>(null) }
    // Failures render in error red; info/progress text stays neutral.
    var statusIsError by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var codeVisible by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    io.nisfeb.talon.ui.PlatformBackHandler(enabled = onCancel != null && !connecting) { onCancel?.invoke() }

    // Outer Column holds the update banner above the centered form.
    // Without it, the banner would sit inside the form column and
    // squeeze its width; placing it full-bleed at the top mirrors
    // where the home list already shows the banner once logged in.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        if (updateState != null) {
            val updateStatus by updateState.status.collectAsState()
            UpdateBanner(
                status = updateStatus,
                onTap = {
                    when (val s = updateStatus) {
                        is UpdateStatus.Available ->
                            updateState.startDownload(s.manifest)
                        is UpdateStatus.Ready ->
                            updateState.launchInstaller(s.apkPath)
                        is UpdateStatus.Failed -> {
                            val m = s.manifest ?: return@UpdateBanner
                            updateState.startDownload(m)
                        }
                        else -> Unit
                    }
                },
                onDismiss = { updateState.dismiss() },
            )
        }
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
        // Scrolls, so the keyboard or a landscape phone cannot hide
        // Connect and the error under it.
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Brand mark — soft circular badge so the login screen
            // doesn't look like a generic form. Same logo asset the
            // home screen and the system Dock/launcher icon use, so
            // there's a continuous visual identity across surfaces.
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(96.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    io.nisfeb.talon.ui.TalonLogo(contentDescription = null, modifier = Modifier.size(72.dp))
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "Groundwire",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Native chat for Urbit",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(28.dp))

            // Recovery notice from App-level state — surfaces when
            // tryRestore failed for a saved ship so the user knows why
            // they're back at login. Self-clears once they sign in.
            notice?.let { io.nisfeb.talon.ui.ErrorCard(io.nisfeb.talon.util.Problem(it), Modifier.padding(bottom = 12.dp)) }

            // Form card — keeps the inputs visually grouped against
            // the surrounding empty space, and gives the screen a
            // clear "this is the action area" affordance vs the
            // brand block above it.
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val usernameAutofillModifier = usernameAutofill { shipUrl = it }
                    val passwordAutofillModifier = passwordAutofill { code = it }
                    // Connect, from its button or Enter in the code: the code
                    // was typed and then the mouse fetched to click.
                    val connect: () -> Unit = connect@{
                        if (connecting) return@connect
                        status = "Connecting…"
                        statusIsError = false
                        connecting = true
                        // Read before the draft is cleared, which empties
                        // `code`: the notifications offer enrolled with "".
                        // As login() sends it: trimmed, no leading +.
                        val typedCode = code.trim().removePrefix("+")
                        scope.launch {
                            session.login(shipUrl, code)
                                .onSuccess { ship ->
                                    // login() keeps the leading ~ on the
                                    // ship name — don't prepend another.
                                    status = "Connected as ${io.nisfeb.talon.ui.shipHandle(ship)}"
                                    LoginDraft.clear()
                                    onLoginCode(ship, typedCode)
                                    onLoggedIn(ship)
                                }
                                .onFailure { err ->
                                    status = friendlyError(err)
                                    statusIsError = true
                                }
                            connecting = false
                        }
                    }
                    // The scanner trigger is composable-scoped (it
                    // registers an ActivityResult launcher via the
                    // Android slot) — invoke it OUTSIDE the OutlinedButton
                    // lambda so the launcher remembers itself across
                    // recompositions, and call it from onClick.
                    val triggerScan = qrScanIntegration?.invoke { payload ->
                        if (payload != null) {
                            shipUrl = payload.url
                            code = payload.code
                            status = "QR scanned — tap Connect to sign in."
                            statusIsError = false
                        } else {
                            // null = backed out of the scanner, or the QR
                            // wasn't a talon:// login. The form keeps what
                            // was typed: a scanner opened by mistake must
                            // not cost typing it all again.
                        }
                    }
                    val parts = loginLayout(triggerScan != null)
                    if (LoginPart.Scan in parts) {
                        Button(
                            onClick = {
                                status = null
                                triggerScan?.invoke()
                            },
                            enabled = !connecting,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = TalonIcons.QrCodeScanner,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(8.dp))
                            Text("Scan a sign-in code")
                        }
                    }
                    if (LoginPart.Or in parts) {
                        Text(
                            "or",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    OutlinedTextField(
                        value = shipUrl,
                        onValueChange = { shipUrl = it },
                        label = { Text("Node address") },
                        placeholder = { Text("https://your-node.example.com") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = androidx.compose.ui.text.input.ImeAction.Next),
                        enabled = !connecting,
                        singleLine = true,
                        modifier = usernameAutofillModifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("Access code") },
                        supportingText = { Text("The code that signs you in to your node. Find it at the node's own page, or type +code in its terminal.") },
                        visualTransformation = if (codeVisible) VisualTransformation.None
                            else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = androidx.compose.ui.text.input.ImeAction.Go),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { connect() }),
                        enabled = !connecting,
                        singleLine = true,
                        trailingIcon = {
                            io.nisfeb.talon.ui.IconButton(tip = if (codeVisible) "Hide code" else "Show code", onClick = { codeVisible = !codeVisible }) {
                                Icon(
                                    imageVector = if (codeVisible) TalonIcons.VisibilityOff
                                        else TalonIcons.Visibility,
                                    contentDescription = if (codeVisible) "Hide code" else "Show code",
                                )
                            }
                        },
                        modifier = passwordAutofillModifier.fillMaxWidth(),
                    )
                    val connectLabel: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                        if (connecting) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = if (LoginPart.Scan in parts) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.size(8.dp))
                            Text("Connecting…")
                        } else {
                            Text("Connect")
                        }
                    }
                    // With scanning first, Connect is the quieter button.
                    if (LoginPart.Scan in parts) {
                        OutlinedButton(
                            onClick = connect,
                            enabled = !connecting,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                            content = connectLabel,
                        )
                    } else {
                        Button(
                            onClick = connect,
                            enabled = !connecting,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = ButtonDefaults.ContentPadding,
                            modifier = Modifier.fillMaxWidth(),
                            content = connectLabel,
                        )
                    }
                    onCancel?.let { cancel ->
                        TextButton(onClick = cancel, enabled = !connecting, modifier = Modifier.fillMaxWidth()) {
                            Text("Cancel")
                        }
                    }
                    status?.let {
                        if (statusIsError) io.nisfeb.talon.ui.ErrorCard(io.nisfeb.talon.util.Problem(it))
                        else Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            onOpenShareQr?.let { openShare ->
                // Signing in on another device: opens the QR generator
                // screen. Sits just below the form card, with the other
                // ways in, so the card holds only this sign-in. Available
                // on both targets since QR generation is JVM-only and
                // ZXing core is wired into both leaves.
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Signing in on another device? Make a Login QR →",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.accentInk,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !connecting) { openShare() },
                )
            }
            onRunLocalShip?.let { run ->
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = run, enabled = !connecting) {
                    Text("No node? Run one on this computer (beta)")
                }
            }

            Spacer(Modifier.height(24.dp))

            // Don't-have-an-Urbit-yet hand-off. Single text node with
            // a styled-link span so it reads as one sentence rather
            // than a button. Tapping anywhere on the link span opens
            // the urbit.org getting-started page via the platform's
            // URI handler (Android Intent.ACTION_VIEW, desktop's
            // Desktop.browse).
            val linkText = remember {
                buildAnnotatedString {
                    append("Don't have an Urbit yet? ")
                    pushStringAnnotation(tag = "URL", annotation = GETTING_STARTED_URL)
                    withStyle(
                        SpanStyle(
                            color = Color.Unspecified,
                            fontWeight = FontWeight.Medium,
                        ),
                    ) {
                        append("Get one →")
                    }
                    pop()
                }
            }
            ClickableLinkText(
                text = linkText,
                primaryColor = MaterialTheme.accentInk,
                baseColor = MaterialTheme.colorScheme.onSurfaceVariant,
                onLinkTap = { url -> runCatching { uriHandler.openUri(url) } },
            )
        }
        }
    }
}

/**
 * Minimal styled-link text. The link span's color is re-stamped from
 * the call site (where MaterialTheme is accessible). Links are
 * LinkAnnotations, so a mouse over one shows the hand.
 */
@Composable
private fun ClickableLinkText(
    text: AnnotatedString,
    primaryColor: Color,
    baseColor: Color,
    onLinkTap: (String) -> Unit,
) {
    // Re-build the AnnotatedString so the URL-tagged span gets the
    // theme's primary color. Avoids hard-coding a brand hex into the
    // composable that built the AnnotatedString upstream.
    val tap by rememberUpdatedState(onLinkTap)
    val themed = remember(text, primaryColor, baseColor) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = baseColor)) {
                append(text.text)
            }
            text.getStringAnnotations("URL", 0, text.length).forEach { ann ->
                addLink(
                    LinkAnnotation.Clickable(
                        tag = ann.item,
                        styles = TextLinkStyles(SpanStyle(color = primaryColor, fontWeight = FontWeight.Medium)),
                    ) { tap(ann.item) },
                    start = ann.start,
                    end = ann.end,
                )
            }
        }
    }
    Text(
        text = themed,
        style = MaterialTheme.typography.bodyMedium.copy(textAlign = TextAlign.Center),
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Map common login failures to plain-English text. Falls through to
 * the underlying message for anything we don't recognise — which is
 * still better than `IllegalStateException: login HTTP 401`.
 */
internal fun friendlyError(err: Throwable): String {
    val msg = err.message.orEmpty()
    return when {
        // Eyre answers a wrong +code with 400.
        "HTTP 400" in msg || "HTTP 401" in msg || "HTTP 403" in msg -> "Wrong access code. Try again."
        "UnknownHostException" in err::class.simpleName.orEmpty() ||
            "host" in msg.lowercase() && "resolve" in msg.lowercase() ->
            "Can't reach that node address — check it and your connection"
        "SSL" in err::class.simpleName.orEmpty() ||
            "certificate" in msg.lowercase() ->
            "TLS error connecting — the node's certificate was rejected"
        // OkHttp's UnknownServiceException for a cleartext-blocked HTTP
        // call. The Android manifest sets usesCleartextTraffic="true",
        // so this should be unreachable on stock builds — but custom
        // distros (GrapheneOS, hardened OEM forks) and any future Play
        // flavor with a stricter network_security_config would surface
        // it here. Naming the cause keeps the next report actionable.
        "CLEARTEXT" in msg ->
            "This build blocks plain HTTP — use https:// or rebuild with cleartext allowed"
        "Expected URL scheme" in msg ->
            "Add http:// or https:// to the node address"
        "no urbauth cookie" in msg ->
            "That address answered, but no node signed you in there. Check the URL."
        "ConnectException" in err::class.simpleName.orEmpty() ->
            "Connection refused — is the node running?"
        // A timeout or a dropped connection: the network or a busy ship,
        // not the code. It read as "Couldn't sign in: Request timeout has
        // expired [url=…]".
        io.nisfeb.talon.util.isTransientNetworkError(err) ->
            "Your Groundwire node didn't answer in time. Check your connection and try again."
        else -> "Couldn't sign in: " + (io.nisfeb.talon.util.readableReason(msg) ?: "something went wrong.")
    }
}
