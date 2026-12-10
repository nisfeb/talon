package io.nisfeb.talon.ai

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoopScheduleTest {

    private val min = 60_000L
    private val hour = 3_600_000L
    private val day = 86_400_000L
    // Epoch 0 is Thursday 1970-01-01 00:00 UTC — anchor the weekly math.
    private val utc = TimeZone.UTC

    @Test
    fun `interval floor is enforced`() {
        // 5 min is below the floor → treated as the 15-min minimum.
        assertEquals(15 * min, LoopSchedule.nextFireMs(lastRunMs = 0, intervalMinutes = 5))
    }

    @Test
    fun `isDue flips exactly at the next fire time`() {
        assertFalse(LoopSchedule.isDue(now = 29 * min, lastRunMs = 0, intervalMinutes = 30))
        assertTrue(LoopSchedule.isDue(now = 30 * min, lastRunMs = 0, intervalMinutes = 30))
        assertTrue(LoopSchedule.isDue(now = 31 * min, lastRunMs = 0, intervalMinutes = 30))
    }

    @Test
    fun `weekly picks the next matching weekday at the set time`() {
        // "6am on Sunday", starting from Thu 1970-01-01 00:00 UTC.
        // First Sunday is Jan 4 (3 days on), at 06:00.
        val sundayBit = LoopSchedule.dayBit(DayOfWeek.SUNDAY)
        assertEquals(
            3 * day + 6 * hour,
            LoopSchedule.nextWeeklyFireMs(0, atMinuteOfDay = 360, daysMask = sundayBit, zone = utc),
        )
    }

    @Test
    fun `empty day mask fires every day, same day if time is still ahead`() {
        // Thu 00:00, 06:00 daily → same day 06:00.
        assertEquals(6 * hour, LoopSchedule.nextWeeklyFireMs(0, 360, 0, utc))
        // Thu 07:00 (past today's 06:00) → next day 06:00.
        assertEquals(day + 6 * hour, LoopSchedule.nextWeeklyFireMs(7 * hour, 360, 0, utc))
    }

    @Test
    fun `a saved loop is due by its own kind of schedule, and not before`() {
        fun loop(kind: String, lastRun: Long) = io.nisfeb.talon.data.LoopEntity(
            name = "l", prompt = "p", intervalMinutes = 30, createdAt = 0, updatedAt = 0, lastRunAt = lastRun,
            scheduleKind = kind, atMinuteOfDay = 360, daysMask = 0,
        )
        val every = loop(LoopSchedule.KIND_INTERVAL, lastRun = 0)
        assertEquals(30 * min, LoopSchedule.nextFireMs(every, utc))
        assertFalse(LoopSchedule.isDue(29 * min, every, utc))
        assertTrue(LoopSchedule.isDue(30 * min, every, utc))
        // Weekly at 06:00, every day: run at 07:00 on day 0, next is 06:00 on day 1.
        val weekly = loop(LoopSchedule.KIND_WEEKLY, lastRun = 7 * hour)
        assertEquals(day + 6 * hour, LoopSchedule.nextFireMs(weekly, utc))
        assertFalse(LoopSchedule.isDue(day + 6 * hour - 1, weekly, utc), "not a moment early")
        assertTrue(LoopSchedule.isDue(day + 6 * hour, weekly, utc))
    }

    @Test
    fun `earliestNextFireMs returns null when disabled, empty, or loops cannot run`() {
        val disabled = io.nisfeb.talon.data.LoopEntity(
            name = "off", prompt = "p", intervalMinutes = 30, enabled = false,
            createdAt = 0, updatedAt = 0, lastRunAt = 0,
        )
        val enabled = disabled.copy(name = "on", enabled = true)
        assertEquals(null, LoopSchedule.earliestNextFireMs(emptyList(), utc))
        assertEquals(null, LoopSchedule.earliestNextFireMs(listOf(disabled), utc))
        assertEquals(null, LoopSchedule.earliestNextFireMs(listOf(enabled), utc, loopsCanRun = false))
    }

    @Test
    fun `earliestNextFireMs picks earliest enabled fire and clamps overdue dates for BGTaskScheduler`() {
        fun intervalLoop(name: String, lastRun: Long, minutes: Int, enabled: Boolean = true) =
            io.nisfeb.talon.data.LoopEntity(
                name = name, prompt = "p", intervalMinutes = minutes, enabled = enabled,
                createdAt = 0, updatedAt = 0, lastRunAt = lastRun,
                scheduleKind = LoopSchedule.KIND_INTERVAL,
            )

        val now = 10 * hour
        // Disabled loop would be earlier, must be ignored.
        val disabledEarly = intervalLoop("off", lastRun = 0, minutes = 15, enabled = false)
        // Future loops at 12:00 and 10:30.
        val later = intervalLoop("later", lastRun = now, minutes = 120)
        val sooner = intervalLoop("sooner", lastRun = now, minutes = 30)
        // Weekly loop at 11:00 today (day 0).
        val weekly = io.nisfeb.talon.data.LoopEntity(
            name = "weekly", prompt = "p", intervalMinutes = 60, enabled = true,
            createdAt = 0, updatedAt = 0, lastRunAt = now,
            scheduleKind = LoopSchedule.KIND_WEEKLY, atMinuteOfDay = 11 * 60, daysMask = 0,
        )

        assertEquals(
            now + 30 * min,
            LoopSchedule.earliestNextFireMs(
                listOf(disabledEarly, later, weekly, sooner),
                utc,
                nowMs = now,
                minDelayFromNowMs = min,
            ),
        )

        // Never-run / overdue loop (lastRunAt = 0 -> raw nextFireMs = 15m in 1970)
        // clamps to now + minDelayFromNowMs instead of scheduling a past NSDate.
        val overdue = intervalLoop("fresh", lastRun = 0, minutes = 15)
        assertEquals(
            now + min,
            LoopSchedule.earliestNextFireMs(
                listOf(later, overdue),
                utc,
                nowMs = now,
                minDelayFromNowMs = min,
            ),
        )
    }

    @Test
    fun `planBackgroundRearm cancels when logged out even if empty sessions file exists`() {
        val now = 10 * hour
        // Regression test: clearAll() writes an empty readable sessions.json.
        // That is logged-out, NOT device-locked, and must Cancel (never retry every 15 min).
        assertEquals(
            BackgroundRearmPlan.Cancel,
            LoopSchedule.planBackgroundRearm(
                activeShip = null,
                sessionsFileExists = true,
                sessionsFileReadable = true,
                loopsCanRun = true,
                aiSettingsFileExists = true,
                aiSettingsFileReadable = true,
                enabledLoops = emptyList(),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )
        // Fresh install with no sessions.json at all also cancels.
        assertEquals(
            BackgroundRearmPlan.Cancel,
            LoopSchedule.planBackgroundRearm(
                activeShip = null,
                sessionsFileExists = false,
                sessionsFileReadable = false,
                loopsCanRun = false,
                aiSettingsFileExists = false,
                aiSettingsFileReadable = false,
                enabledLoops = emptyList(),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )
    }

    @Test
    fun `planBackgroundRearm arms locked retry only when credential files exist and are unreadable`() {
        val now = 10 * hour
        // Device locked: sessions.json exists but NSFileProtectionComplete makes read return null.
        assertEquals(
            BackgroundRearmPlan.Submit(fireAtMs = now + 15 * min, isLockedRetry = true),
            LoopSchedule.planBackgroundRearm(
                activeShip = null,
                sessionsFileExists = true,
                sessionsFileReadable = false,
                loopsCanRun = false,
                aiSettingsFileExists = true,
                aiSettingsFileReadable = false,
                enabledLoops = emptyList(),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )
        // Ship readable, but ai_settings.json exists and is unreadable (locked).
        assertEquals(
            BackgroundRearmPlan.Submit(fireAtMs = now + 15 * min, isLockedRetry = true),
            LoopSchedule.planBackgroundRearm(
                activeShip = "~zod",
                sessionsFileExists = true,
                sessionsFileReadable = true,
                loopsCanRun = false,
                aiSettingsFileExists = true,
                aiSettingsFileReadable = false,
                enabledLoops = emptyList(),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )
        // Ship readable, ai_settings.json readable but assistant/key off -> Cancel (not locked).
        assertEquals(
            BackgroundRearmPlan.Cancel,
            LoopSchedule.planBackgroundRearm(
                activeShip = "~zod",
                sessionsFileExists = true,
                sessionsFileReadable = true,
                loopsCanRun = false,
                aiSettingsFileExists = true,
                aiSettingsFileReadable = true,
                enabledLoops = emptyList(),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )
    }

    @Test
    fun `planBackgroundRearm cancels with no enabled loops and submits earliest valid fire`() {
        val now = 10 * hour
        val disabled = io.nisfeb.talon.data.LoopEntity(
            name = "off", prompt = "p", intervalMinutes = 30, enabled = false,
            createdAt = 0, updatedAt = 0, lastRunAt = now,
        )
        assertEquals(
            BackgroundRearmPlan.Cancel,
            LoopSchedule.planBackgroundRearm(
                activeShip = "~zod",
                sessionsFileExists = true,
                sessionsFileReadable = true,
                loopsCanRun = true,
                aiSettingsFileExists = true,
                aiSettingsFileReadable = true,
                enabledLoops = listOf(disabled),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )

        val enabled = disabled.copy(name = "digest", enabled = true, intervalMinutes = 30, lastRunAt = now)
        assertEquals(
            BackgroundRearmPlan.Submit(fireAtMs = now + 30 * min, isLockedRetry = false),
            LoopSchedule.planBackgroundRearm(
                activeShip = "~zod",
                sessionsFileExists = true,
                sessionsFileReadable = true,
                loopsCanRun = true,
                aiSettingsFileExists = true,
                aiSettingsFileReadable = true,
                enabledLoops = listOf(disabled, enabled),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )

        val overdue = enabled.copy(name = "overdue", lastRunAt = 0)
        assertEquals(
            BackgroundRearmPlan.Submit(fireAtMs = now + min, isLockedRetry = false),
            LoopSchedule.planBackgroundRearm(
                activeShip = "~zod",
                sessionsFileExists = true,
                sessionsFileReadable = true,
                loopsCanRun = true,
                aiSettingsFileExists = true,
                aiSettingsFileReadable = true,
                enabledLoops = listOf(enabled, overdue),
                zone = utc,
                nowMs = now,
                minDelayFromNowMs = min,
                lockedRetryDelayMs = 15 * min,
            ),
        )
    }
}
