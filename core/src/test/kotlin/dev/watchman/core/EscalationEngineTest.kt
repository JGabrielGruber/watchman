package dev.watchman.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class EscalationEngineTest {

    private val t0: Instant = Instant.parse("2026-12-20T12:00:00Z")

    private class MutableClock(var current: Instant) : Clock() {
        override fun getZone(): ZoneOffset = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = current
    }

    private fun lowBatteryAlert(id: String, acknowledgedAt: Instant? = null) = AlertEvent(
        id = id,
        ruleId = WatchmanDefaults.LOW_BATTERY_RULE_ID,
        ruleName = "Watch battery low (≤ 20%)",
        level = AlarmLevel.ATTENTION,
        message = "watch-7: battery.percent=19 <= 20",
        sourceNodeId = "watch-7",
        sampleId = "s1",
        triggeredAt = t0,
        acknowledgedAt = acknowledgedAt,
    )

    @Test
    fun `does not escalate before grace period elapses`() {
        val engine = EscalationEngine(MutableClock(t0.plus(Duration.ofMinutes(10))))
        val batch = engine.evaluate(
            alerts = listOf(lowBatteryAlert("a1")),
            policies = EscalationDefaults.initialPolicies(),
            currentStates = emptyMap(),
        )
        assertTrue(batch.triggers.isEmpty())
    }

    @Test
    fun `escalates unacknowledged alert to urgent after 15 minutes`() {
        val engine = EscalationEngine(MutableClock(t0.plus(Duration.ofMinutes(16))))
        val batch = engine.evaluate(
            alerts = listOf(lowBatteryAlert("a1")),
            policies = EscalationDefaults.initialPolicies(),
            currentStates = emptyMap(),
        )
        assertEquals(1, batch.triggers.size)
        assertEquals(AlarmLevel.URGENT, batch.triggers.first().nextLevel)
        assertEquals(1, batch.updatedStates["a1"]?.escalationCount)
    }

    @Test
    fun `ignores acknowledged alerts`() {
        val engine = EscalationEngine(MutableClock(t0.plus(Duration.ofMinutes(30))))
        val batch = engine.evaluate(
            alerts = listOf(lowBatteryAlert("a1", acknowledgedAt = t0.plus(Duration.ofMinutes(5)))),
            policies = EscalationDefaults.initialPolicies(),
            currentStates = emptyMap(),
        )
        assertTrue(batch.triggers.isEmpty())
    }

    @Test
    fun `respects maxEscalations cap`() {
        val engine = EscalationEngine(MutableClock(t0.plus(Duration.ofMinutes(40))))
        val alert = lowBatteryAlert("a1")
        val policies = EscalationDefaults.initialPolicies() // maxEscalations = 1

        val b1 = engine.evaluate(listOf(alert), policies, emptyMap())
        assertEquals(1, b1.triggers.size)

        val b2 = engine.evaluate(listOf(alert), policies, b1.updatedStates)
        assertTrue(b2.triggers.isEmpty())
    }
}
