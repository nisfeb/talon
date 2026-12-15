package io.nisfeb.talon.ui

import com.ionspin.kotlin.bignum.integer.BigInteger
import io.nisfeb.talon.comet.MNEMONYM_WORDS
import io.nisfeb.talon.comet.PATP_PREFIXES
import io.nisfeb.talon.comet.PATP_SUFFIXES
import io.nisfeb.talon.comet.cometPatp
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import okio.ByteString.Companion.toByteString

/**
 * Mnemonym ship names for comets, per gwbtc/mnemonyms.
 *
 * A comet's @p is not scrambled the way a planet's or a moon's is: the
 * syllables spell its 128-bit key fingerprint directly. That is the
 * whole reason the scheme can name one. The nym is the fingerprint
 * plus a four-bit SHA-256 checksum, cut into 11-bit indices into a
 * 2048-word list, leading zero-index words dropped, joined with dots
 * and prefixed `..` -- two dots for untweaked, the scheme's mark for a
 * value nobody had to unscramble.
 *
 * Only comets. Planets and moons have an ob-scrambled @p that spells
 * no key at all, so a nym built from it would look like the real thing
 * and mean nothing; naming one properly means fetching its public key
 * and fingerprinting that (`cometize` in the reference), which needs
 * the network and is not something a name lookup can do. Galaxies and
 * stars are already short. Everything but a comet returns null and the
 * caller shows the plain @p.
 */
object Mnemonym {

    /** Full nym for [ship], or null when the ship isn't a comet or
     *  doesn't parse. Verified against the reference
     *  implementation's test vectors. Memoized — displayName and the
     *  mention matcher run per row/keystroke, and the answer never
     *  changes. */
    fun forShip(ship: String): String? = synchronized(nymLock) { nymLocked(ship) }

    /** [forShip], under [nymLock]. */
    private fun nymLocked(ship: String): String? = nymCache.getOrPut(ship) {
        val bytes = patpBytes(ship) ?: return@getOrPut ""
        encode(bytes, tweaked = ship in groundwire)
    }.takeIf { it.isNotEmpty() }

    /**
     * Comets known to be on Groundwire ([CometDomes]). Their name is the
     * scheme's tweaked form: the same words, one dot where a comet no one
     * has attested has two. Every comet read as untweaked, Groundwire's
     * own included, so the signed-in comet and the one it looked at both
     * wore `..`.
     */
    private val groundwire = HashSet<String>()

    /**
     * Asked the first time a comet's name is drawn under the current ship,
     * to find out whether it is on Groundwire ([CometDomes.check]); null
     * asks nothing. Replacing the hook resets [checked] so comets drawn
     * before a ship attached (e.g. on LoginScreen) or under a prior ship
     * are still checked by the new ship's Jael.
     */
    var onComet: ((String) -> Unit)?
        get() = synchronized(nymLock) { onCometHook }
        set(value) {
            synchronized(nymLock) {
                onCometHook = value
                checked.clear()
            }
        }

    /** Detach [expected] only if it is still the active hook (safe across ship switches). */
    fun clearOnComet(expected: (String) -> Unit) {
        synchronized(nymLock) {
            if (onCometHook === expected) {
                onCometHook = null
                checked.clear()
            }
        }
    }

    /**
     * Forget Groundwire dome state from the previous ship (on ship switch
     * or sign-out). Mirrors [AzimuthNames.reset] and [LastContactMap.forget].
     */
    fun resetGroundwire() {
        val hadAny = synchronized(nymLock) {
            val had = groundwire.isNotEmpty()
            groundwire.clear()
            nymCache.clear()
            abridgedCache.clear()
            checked.clear()
            had
        }
        if (hadAny) AzimuthNames.generation.value = AzimuthNames.generation.value + 1
    }

    /** [ship] is a Groundwire comet: its name is the single-dot form from now on, everywhere it shows. */
    fun markGroundwire(ship: String) {
        val added = synchronized(nymLock) {
            groundwire.add(ship).also { if (it) { nymCache.remove(ship); abridgedCache.remove(ship) } }
        }
        // Names are rendered from the ContactMap, rebuilt on this.
        if (added) AzimuthNames.generation.value = AzimuthNames.generation.value + 1
    }

    /** [ship]'s Jael says no again ([CometDomes.recheck]): back to the two-dot form. */
    fun unmarkGroundwire(ship: String) {
        val removed = synchronized(nymLock) {
            groundwire.remove(ship).also { if (it) { nymCache.remove(ship); abridgedCache.remove(ship) } }
        }
        if (removed) AzimuthNames.generation.value = AzimuthNames.generation.value + 1
    }

    /** Display form: the scheme's own abridgement, `..first...last`,
     *  which is two words however long the nym is -- the same shape as
     *  the truncated comet @p people already read. Short nyms (a value
     *  with enough leading zeros to lose most of its words) are already
     *  that short and are left alone. */
    fun display(ship: String): String? {
        // Abridged beside the full name, so a row's name is a map read
        // and not three allocations per recomposition. One section for
        // both: a markGroundwire between two cleared both caches, and the
        // two-dot name read before it was cached abridged for good.
        var ask: ((String) -> Unit)? = null
        val shown = synchronized(nymLock) {
            val full = nymLocked(ship) ?: return null
            val hook = onCometHook
            if (hook != null && checked.add(ship)) ask = hook
            abridgedCache.getOrPut(ship) { abridge(full) }
        }
        // The first time it is drawn under this ship: is it on Groundwire? Asked outside the lock.
        ask?.invoke(ship)
        return shown
    }

    /**
     * Display form for a fingerprint that was fetched rather than read
     * out of a name -- a planet's or a moon's, looked up from its
     * Azimuth keys.
     *
     * [fingerprint] is an atom's bytes, least significant first, which
     * is the order Urbit hands one over in. The encoder reads a value
     * the other way round, most significant first, like the syllables
     * of a @p. Getting this seam backwards produces a name that looks
     * entirely real, so it is spelled out rather than left to a cast.
     */
    fun displayFingerprint(fingerprint: ByteArray): String? =
        encodeFingerprint(fingerprint)?.let(::abridge)

    /** The unabridged nym for a fetched fingerprint. */
    fun encodeFingerprint(fingerprint: ByteArray): String? {
        if (fingerprint.size != 16) return null
        return encode(fingerprint.reversedArray(), tweaked = false)
    }

    /** The scheme's own abridgement: two words, however many there
     *  were. A nym already that short is left alone. */
    private fun abridge(nym: String): String {
        val dots = if (nym.startsWith("..")) ".." else "."
        val words = nym.removePrefix(dots).split('.')
        return if (words.size <= 2) nym else "$dots${words.first()}...${words.last()}"
    }

    private val nymLock = SynchronizedObject()
    private var onCometHook: ((String) -> Unit)? = null
    private val checked = HashSet<String>()
    private val nymCache = HashMap<String, String>()
    private val abridgedCache = HashMap<String, String>()

    /** Big-endian bytes of the value the @p syllables encode, or null
     *  for galaxies/stars/malformed input. */
    internal fun patpBytes(ship: String): ByteArray? {
        if (!ship.startsWith("~")) return null
        val s = ship.drop(1).replace("-", "")
        // 16 syllables, and only 16: that is a comet, whose @p spells
        // its key fingerprint. Everything shorter is a scrambled or
        // already-short name the scheme has nothing to say about.
        if (s.length != 48) return null
        val bytes = ByteArray(s.length / 3)
        for (i in bytes.indices) {
            val syllable = s.substring(i * 3, i * 3 + 3)
            val idx = if (i % 2 == 0) prefixIndex[syllable] else suffixIndex[syllable]
            bytes[i] = (idx ?: return null).toByte()
        }
        return bytes
    }

    /** Core encoding. [tweaked] only selects the prefix (`.` vs `..`);
     *  internal so tests can pin the untweaked official vectors too. */
    internal fun encode(bytes: ByteArray, tweaked: Boolean): String {
        val width = bytes.size * 8
        val csLen = width / 32
        val sha = bytes.toByteString().sha256().toByteArray()
        val checksum = (sha[0].toInt() and 0xff) ushr (8 - csLen)
        // Positive big-endian integer from the point bytes.
        val value = bytes.fold(BigInteger.ZERO) { acc, b ->
            acc.shl(8).or(BigInteger.fromInt(b.toInt() and 0xff))
        }
        var combined = value.shl(csLen).or(BigInteger.fromLong(checksum.toLong()))
        val total = (width + csLen) / 11
        val indices = IntArray(total)
        for (k in total - 1 downTo 0) {
            indices[k] = combined.and(MASK_11).intValue(exactRequired = false)
            combined = combined.shr(11)
        }
        val words = indices.asList().dropWhile { it == 0 }.map { MNEMONYM_WORDS[it] }
        return (if (tweaked) "." else "..") + words.joinToString(".")
    }

    /**
     * The comet a full nym names, or null if it names none.
     *
     * The unabridged form is the 128-bit fingerprint plus its
     * checksum, so it decodes: this is [encode] run backwards, and the
     * checksum is what makes a typo fail rather than resolve to some
     * other comet. The abridged `..first...last` cannot come back this
     * way -- ten of its twelve words are gone -- so a short name has to
     * be matched against ships already known instead.
     */
    fun shipForNym(nym: String): String? {
        val trimmed = nym.trim()
        val bare = trimmed.removePrefix("..").removePrefix(".")
        if (bare.isEmpty()) return null
        val words = bare.split('.')
        // A four-bit checksum passes one word in sixteen, so 128 of
        // the list's 2048 words decode alone to some near-zero comet.
        // A real full name is twelve words, or a few with the ..
        // prefix when the value's top words were zero and dropped.
        // Without the prefix, insist on enough words that a typed
        // nickname cannot land here by accident.
        if (!trimmed.startsWith("..") && words.size < 3) return null
        // 128 bits and a 4-bit checksum is twelve 11-bit words. Fewer
        // means leading zero-index words were dropped; more is not a
        // comet's nym at all.
        if (words.size > COMET_WORDS) return null
        var combined = BigInteger.ZERO
        for (w in words) {
            val idx = wordIndex[w] ?: return null
            combined = combined.shl(11).or(BigInteger.fromInt(idx))
        }
        // The dropped words were zeroes, so the value is already
        // right-aligned; nothing to pad.
        val checksum = combined.and(MASK_CS).intValue(exactRequired = false)
        val value = combined.shr(CS_BITS)
        val bytes = ByteArray(16)
        var v = value
        for (i in 15 downTo 0) {
            bytes[i] = v.and(MASK_BYTE).intValue(exactRequired = false).toByte()
            v = v.shr(8)
        }
        if (!v.isZero()) return null
        val sha = bytes.toByteString().sha256().toByteArray()
        if ((sha[0].toInt() and 0xff) ushr (8 - CS_BITS) != checksum) return null
        return patpOf(bytes)
    }

    /** The @p whose sixteen syllables spell [bytes]. */
    internal fun patpOf(bytes: ByteArray): String = cometPatp(bytes)

    private const val COMET_WORDS = 12
    private const val CS_BITS = 4
    private val MASK_CS = BigInteger.fromInt((1 shl CS_BITS) - 1)
    private val MASK_BYTE = BigInteger.fromInt(0xFF)
    private val wordIndex: Map<String, Int> =
        MNEMONYM_WORDS.withIndex().associate { (i, w) -> w to i }

    private val MASK_11 = BigInteger.fromInt(0x7FF)
    private val prefixIndex: Map<String, Int> =
        PATP_PREFIXES.withIndex().associate { (i, s) -> s to i }
    private val suffixIndex: Map<String, Int> =
        PATP_SUFFIXES.withIndex().associate { (i, s) -> s to i }
}

/**
 * Reader-side naming policy, in one place.
 *
 * Every surface that shows a ship — a row title, a mention inside a
 * message, a quoted post's author — asks this what the *reader* wants
 * to see, so one person's nickname for someone never leaks into
 * another person's view. Precedence:
 *
 *   1. [alwaysPatp] on  -> a comet's mnemonym, else the raw @p
 *   2. a nickname the reader has for that ship
 *   3. the mnemonym, for a comet
 *   4. the raw @p
 */
object ShipNames {
    /** Ignore nicknames and planets' word names; show the @p, or a comet's mnemonym. */
    val alwaysPatp = MutableStateFlow(false)

    /** Wired by the platform UiSettings at startup. */
    var persist: (Boolean) -> Unit = {}

    fun setAlwaysPatp(value: Boolean) {
        alwaysPatp.value = value
        runCatching { persist(value) }
    }

    /**
     * Resolve a ship to the reader's preferred name. Set from the live
     * ContactMap, so it sees nicknames; defaults to the @p for code
     * that runs before any contact data exists.
     */
    @Volatile
    var resolve: (String) -> String = { it }
        private set

    /**
     * Bumped whenever [resolve] would start giving different answers.
     * Caches that store *rendered* output (StoryCache) key on this, so
     * a nickname edit or a settings flip re-renders instead of serving
     * a stale name.
     */
    val generation = MutableStateFlow(0)

    fun setResolver(version: Int, resolver: (String) -> String) {
        if (generation.value == version) return
        resolve = resolver
        generation.value = version
    }
}
