package io.nisfeb.talon.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

// The camera on a pair of Meta glasses (Android, through Meta AI's
// Wearables Device Access Toolkit): a picture taken on the glasses goes
// into an assistant turn like any other image. The composer's glasses
// button attaches one, and hands-free voice mode takes one when asked to look.

/** The glasses' camera, where this device has one. */
interface GlassesCamera {
    /** Whether Meta AI, which the glasses are reached through, is installed on this device. */
    val available: Boolean

    /**
     * Take a picture on the glasses: encoded JPEG bytes, or a failure
     * whose message can be shown or said. When [interactive], the first
     * use connects Groundwire to Meta AI and asks for the camera, which
     * takes the user to Meta AI and back; otherwise setup is refused.
     */
    suspend fun capture(interactive: Boolean): Result<ByteArray>
}

val LocalGlassesCamera = staticCompositionLocalOf<GlassesCamera?> { null }

/** What a bare request to look sends with its picture. */
const val LOOK_DEFAULT = "What am I looking at?"

private val LOOK_PICTURE = Regex("""^(?:take|snap|grab) (?:a |another )?(?:picture|photo|pic|shot)\b(.*)$""")
private val LOOK_HEAD = Regex(
    """^(?:take a look|have a look|look at this|look at that|look here|look|what am i looking at|what's in front of me|what is in front of me)\b(.*)$""",
)

// What may follow a bare "look" straight away: a question about what is seen.
private val LOOK_ASK = setOf(
    "what", "what's", "whats", "who", "who's", "which", "where", "how",
    "is", "are", "does", "do", "can", "could", "tell", "read",
    "describe", "identify", "translate", "summarize", "explain",
)

/**
 * The text to send with a picture from the glasses when [heard] asks for
 * one, or null when it is an ordinary message. "Look", "take a picture"
 * and "what am I looking at" send [LOOK_DEFAULT]; a question after them
 * ("look, what plant is this", "take a picture and read the sign") sends
 * what was said. "Look into the bug" and "look at this function" are
 * ordinary messages: after a look, only "and", "then", or a question word counts.
 */
fun lookVoiceTurn(heard: String): String? {
    val s = heard.lowercase()
        .replace(Regex("[^a-z0-9' ]"), " ")
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .removePrefix("please ")
        .removePrefix("hey ")
        .removeSuffix(" please")
    val pic = LOOK_PICTURE.matchEntire(s)
    val rest = (pic ?: LOOK_HEAD.matchEntire(s) ?: return null).groupValues[1].trim()
    if (rest.isEmpty()) return LOOK_DEFAULT
    val ask = rest.removePrefix("and then ").removePrefix("and ").removePrefix("then ")
    if (pic == null && ask == rest && rest.substringBefore(' ') !in LOOK_ASK) return null
    if (ask.isBlank()) return LOOK_DEFAULT
    return heard.trim()
}

/** Eyeglasses glyph for attaching a picture from Meta glasses. */
val GlassesGlyph: ImageVector by lazy {
    ImageVector.Builder("Glasses", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            PathParser().parsePathString(
                "M17.5,10.5c-1.6,0 -2.99,0.86 -3.71,2.14c-0.5,-0.42 -1.13,-0.64 -1.79,-0.64s-1.29,0.22 -1.79,0.64" +
                    "C9.49,11.36 8.1,10.5 6.5,10.5C4.01,10.5 2,12.51 2,15s2.01,4.5 4.5,4.5c2.37,0 4.29,-1.83 4.47,-4.15" +
                    "c0.3,-0.22 0.66,-0.35 1.03,-0.35s0.73,0.13 1.03,0.35c0.18,2.32 2.1,4.15 4.47,4.15" +
                    "c2.49,0 4.5,-2.01 4.5,-4.5S19.99,10.5 17.5,10.5zM6.5,18C4.84,18 3.5,16.66 3.5,15s1.34,-3 3,-3s3,1.34 3,3S8.16,18 6.5,18z" +
                    "M17.5,18c-1.66,0 -3,-1.34 -3,-3s1.34,-3 3,-3s3,1.34 3,3S19.16,18 17.5,18z" +
                    "M22,6.5L20.5,5l-3,3h-11l-3,-3L2,6.5l3.5,3.5h13L22,6.5z",
            ).toNodes(),
            fill = SolidColor(Color.Black),
        )
        .build()
}
