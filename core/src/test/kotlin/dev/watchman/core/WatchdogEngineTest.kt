package dev.watchman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class WatchdogEngineTest {

    private val t0: Instant = Instant.parse("2026-12-20T12:00:00Z")

    private class MutableClock(var current: Instant) : Clock() {
        override fun getZone(): ZoneOffset = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = current
        fun advance(duration: Duration) {
            current = current.plus(duration)
        }
    }

    private fun battery(id: String, percent: Int, at: Instant) = SignalSample(
        id = id,
        sourceNodeId = "watch-7",
        type = SignalType.BATTERY,
        observedAt = at,
        payload = SignalPayload.Battery(percent = percent, isCharging = false),
    )

    @Test
    fun `does not trigger when signal is fresh`() {
        val clock = MutableClock(t0.plus(Duration.ofMinutes(10)))
        val engine = WatchdogEngine(clock)
        val rules = WatchdogDefaults.initialWatchdogs()

        val batch = engine.evaluate(listOf(battery("s1", 50, t0)), rules, emptyMap())
        assertTrue(batch.triggers.isEmpty())
    }

    @Test
    fun `triggers when signal is stale and includes last battery level`() {
        val clock = MutableClock(t0.plus(Duration.ofMinutes(50)))
        val engine = WatchdogEngine(clock)
        val rules = WatchdogDefaults.initialWatchdogs()

        val batch = engine.evaluate(listOf(battery("s1", 26, t0)), rules, emptyMap())
        assertEquals(1, batch.triggers.size)
        assertTrue(batch.triggers.first().reason.contains("50m"))
        assertTrue(batch.triggers.first().reason.contains("26%"))
        assertEquals(
            RuleLifecycleState.TRIGGERED,
            batch.updatedStates[WatchdogDefaults.STALE_BATTERY_WATCHDOG_ID]?.lifecycleState,
        )
    }

    @Test
    fun `rearms automatically when a fresh signal arrives`() {
        val clock = MutableClock(t0.plus(Duration.ofMinutes(50)))
        val engine = WatchdogEngine(clock)
        val rules = WatchdogDefaults.initialWatchdogs()

        val b1 = engine.evaluate(listOf(battery("s1", 26, t0)), rules, emptyMap())
        assertEquals(1, b1.triggers.size)

        val freshSample = battery("s2", 24, clock.instant())
        val b2 = engine.evaluate(listOf(freshSample), rules, b1.updatedStates)
        assertTrue(b2.triggers.isEmpty())
        assertEquals(
            RuleLifecycleState.ARMED,
            b2.updatedStates[WatchdogDefaults.STALE_BATTERY_WATCHDOG_ID]?.lifecycleState,
        )
    }

    @Test
    fun `cooldown prevents repeat alert spam`() {
        val clock = MutableClock(t0.plus(Duration.ofMinutes(50)))
        val engine = WatchdogEngine(clock)
        val rules = WatchdogDefaults.initialWatchdogs() // 30m cooldown

        val b1 = engine.evaluate(listOf(battery("s1", 26, t0)), rules, emptyMap())
        assertEquals(1, b1.triggers.size)

        // Fresh signal re-arms, then immediately check stale sample 10m later (still in 30m cooldown)
        val b2 = engine.evaluate(listOf(battery("s2", 25, clock.instant())), rules, b1.updatedStates)
        clock.advance(Duration.ofMinutes(10))
        val b3 = engine.evaluate(listOf(battery("s1", 26, t0)), rules, b2.updatedStates)
        assertTrue(b3.triggers.isEmpty())
    }
}
