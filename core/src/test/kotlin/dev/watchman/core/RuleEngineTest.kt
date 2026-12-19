package dev.watchman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class RuleEngineTest {

    private val t0: Instant = Instant.parse("2026-12-19T12:00:00Z")

    private class MutableClock(var current: Instant) : Clock() {
        override fun getZone(): ZoneOffset = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId): Clock = this
        override fun instant(): Instant = current
        fun advance(duration: Duration) {
            current = current.plus(duration)
        }
    }

    private fun batterySample(
        id: String,
        percent: Int,
        isCharging: Boolean = false,
        at: Instant,
        tags: Set<String> = emptySet(),
    ) = SignalSample(
        id = id,
        sourceNodeId = "watch-7",
        type = SignalType.BATTERY,
        observedAt = at,
        payload = SignalPayload.Battery(percent = percent, isCharging = isCharging),
        tags = tags,
    )

    @Test
    fun `low battery rule fires when discharging at or below 20 percent`() {
        val clock = MutableClock(t0)
        val engine = RuleEngine(clock)
        val rule = WatchmanDefaults.lowBatteryRule()

        val batch = engine.evaluate(
            sample = batterySample("s1", percent = 20, isCharging = false, at = t0),
            rules = listOf(rule),
            currentStates = emptyMap(),
        )

        assertEquals(1, batch.triggers.size)
        assertEquals(AlarmLevel.ATTENTION, batch.triggers.first().level)
        assertEquals(RuleLifecycleState.TRIGGERED, batch.updatedStates[rule.id]?.lifecycleState)
    }

    @Test
    fun `low battery rule does not fire when charging`() {
        val clock = MutableClock(t0)
        val engine = RuleEngine(clock)
        val rule = WatchmanDefaults.lowBatteryRule()

        val batch = engine.evaluate(
            sample = batterySample("s1", percent = 18, isCharging = true, at = t0),
            rules = listOf(rule),
            currentStates = emptyMap(),
        )

        assertTrue(batch.triggers.isEmpty())
    }

    @Test
    fun `hysteresis prevents alert oscillation until reset condition is met`() {
        val clock = MutableClock(t0)
        val engine = RuleEngine(clock)
        val rules = listOf(WatchmanDefaults.lowBatteryRule())

        // Trigger at 20%
        val b1 = engine.evaluate(batterySample("s1", 20, at = clock.instant()), rules, emptyMap())
        assertEquals(1, b1.triggers.size)

        // Bounce to 22% (below reset 25%) and back to 19% after cooldown
        clock.advance(Duration.ofMinutes(40))
        val b2 = engine.evaluate(batterySample("s2", 22, at = clock.instant()), rules, b1.updatedStates)
        assertTrue(b2.triggers.isEmpty())

        clock.advance(Duration.ofMinutes(5))
        val b3 = engine.evaluate(batterySample("s3", 19, at = clock.instant()), rules, b2.updatedStates)
        assertTrue("Should stay suppressed by hysteresis", b3.triggers.isEmpty())

        // Hit reset threshold (25%)
        clock.advance(Duration.ofMinutes(5))
        val b4 = engine.evaluate(batterySample("s4", 25, at = clock.instant()), rules, b3.updatedStates)
        assertEquals(RuleLifecycleState.ARMED, b4.updatedStates[WatchmanDefaults.LOW_BATTERY_RULE_ID]?.lifecycleState)

        // Drop back to 20% -> fires again
        clock.advance(Duration.ofMinutes(5))
        val b5 = engine.evaluate(batterySample("s5", 20, at = clock.instant()), rules, b4.updatedStates)
        assertEquals(1, b5.triggers.size)
    }

    @Test
    fun `cooldown suppresses repeat trigger even after reset`() {
        val clock = MutableClock(t0)
        val engine = RuleEngine(clock)
        val rules = listOf(WatchmanDefaults.lowBatteryRule()) // 30m cooldown

        val b1 = engine.evaluate(batterySample("s1", 19, at = clock.instant()), rules, emptyMap())
        assertEquals(1, b1.triggers.size)

        // Plug in -> resets rule to ARMED
        clock.advance(Duration.ofMinutes(5))
        val b2 = engine.evaluate(batterySample("s2", 26, isCharging = true, at = clock.instant()), rules, b1.updatedStates)
        assertEquals(RuleLifecycleState.ARMED, b2.updatedStates[WatchmanDefaults.LOW_BATTERY_RULE_ID]?.lifecycleState)

        // Unplug and drop to 19% within cooldown window -> suppressed
        clock.advance(Duration.ofMinutes(5))
        val b3 = engine.evaluate(batterySample("s3", 19, isCharging = false, at = clock.instant()), rules, b2.updatedStates)
        assertTrue(b3.triggers.isEmpty())
    }

    @Test
    fun `rate of change triggers on fast drain and ignores slow drain`() {
        val clock = MutableClock(t0)
        val engine = RuleEngine(clock)
        val rules = listOf(WatchmanDefaults.fastDrainRule()) // < -12%/hr over 30m

        val baseline = batterySample("b1", percent = 80, at = t0.minus(Duration.ofMinutes(30)))

        // Slow drain: 80% -> 78% in 30m = -4%/hr
        val slow = engine.evaluate(
            sample = batterySample("s1", percent = 78, at = t0),
            rules = rules,
            currentStates = emptyMap(),
            history = listOf(baseline),
        )
        assertTrue(slow.triggers.isEmpty())

        // Fast drain: 80% -> 72% in 30m = -16%/hr
        val fast = engine.evaluate(
            sample = batterySample("s2", percent = 72, at = t0),
            rules = rules,
            currentStates = emptyMap(),
            history = listOf(baseline),
        )
        assertEquals(1, fast.triggers.size)
        assertEquals(AlarmLevel.GENTLE, fast.triggers.first().level)
    }

    @Test
    fun `duration condition fires only after holding continuously`() {
        val clock = MutableClock(t0)
        val engine = RuleEngine(clock)
        val rule = Rule(
            id = "sustained-low",
            name = "Sustained low battery",
            signalType = SignalType.BATTERY,
            condition = Condition.DurationInState(
                condition = Condition.Threshold("battery.percent", ComparisonOp.LTE, 30.0),
                minDuration = Duration.ofMinutes(10),
            ),
            level = AlarmLevel.GENTLE,
        )

        val b1 = engine.evaluate(batterySample("s1", 28, at = clock.instant()), listOf(rule), emptyMap())
        assertTrue(b1.triggers.isEmpty())

        clock.advance(Duration.ofMinutes(5))
        val b2 = engine.evaluate(batterySample("s2", 27, at = clock.instant()), listOf(rule), b1.updatedStates)
        assertTrue(b2.triggers.isEmpty())

        // Interrupting resets onset
        clock.advance(Duration.ofMinutes(1))
        val b3 = engine.evaluate(batterySample("s3", 35, at = clock.instant()), listOf(rule), b2.updatedStates)
        assertEquals(null, b3.updatedStates[rule.id]?.conditionMetSince)

        // Start again and hold for full 10m
        clock.advance(Duration.ofMinutes(1))
        val b4 = engine.evaluate(batterySample("s4", 29, at = clock.instant()), listOf(rule), b3.updatedStates)
        assertTrue(b4.triggers.isEmpty())

        clock.advance(Duration.ofMinutes(10))
        val b5 = engine.evaluate(batterySample("s5", 26, at = clock.instant()), listOf(rule), b4.updatedStates)
        assertEquals(1, b5.triggers.size)
    }

    @Test
    fun `tag exclusion skips synthetic samples`() {
        val clock = MutableClock(t0)
        val engine = RuleEngine(clock)
        val rule = WatchmanDefaults.lowBatteryRule().copy(excludedTags = setOf(SignalTags.SYNTHETIC))

        val synthetic = batterySample("syn1", 15, at = t0, tags = setOf(SignalTags.SYNTHETIC))
        val batch = engine.evaluate(synthetic, listOf(rule), emptyMap())

        assertTrue(batch.triggers.isEmpty())
    }
}
