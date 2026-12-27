package io.nisfeb.talon.urbit

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A copy of the active ship's login, and no other's, kept where a locked
 * phone can read it: a call answered behind the lock screen has to sign
 * in, and the saved sessions cannot be read there.
 */
class CallLogin(
    private val read: () -> String?,
    /** Null takes the copy away. */
    private val write: (String?) -> Unit,
) {
    /** Make the copy match [active], the login the sessions file has now. */
    fun keep(active: SavedSession?) {
        val want = active?.let { json.encodeToString(it) }
        if (read() != want) write(want)
    }

    fun login(): SavedSession? = read()?.let { runCatching { json.decodeFromString<SavedSession>(it) }.getOrNull() }

    private companion object {
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** The one [login], for a session with no saved sessions to read. It saves nothing. */
class OneLogin(private val login: SavedSession) : SessionStore {
    override fun all() = listOf(login)
    override fun active() = login
    override fun activeShip() = login.ship
    override fun save(entry: SavedSession, makeActive: Boolean) {}
    override fun setActive(ship: String) {}
    override fun remove(ship: String) {}
    override fun clearAll() {}
}
