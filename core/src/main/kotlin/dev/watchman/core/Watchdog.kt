package dev.watchman.core

import java.time.Clock
import java.time.Duration
import java.time.Instant

data class WatchdogRule(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val signalType: SignalType,
    val sourceNodeId: String? = null,
    val maxAge: Duration,
    val level: AlarmLevel = AlarmLevel.ATTENTION,
    val cooldown: Duration = Duration.ofMinutes(30),
) {
    init {
        require(!maxAge.isZero && !maxAge.isNegative) { "Watchdog maxAge must be positive" }
    }
}

data class WatchdogState(
    val ruleId: String,
    val lifecycleState: RuleLifecycleState = RuleLifecycleState.ARMED,
    val lastEvaluatedAt: Instant? = null,
    val lastTriggeredAt: Instant? = null,
)

data class WatchdogTrigger(
    val rule: WatchdogRule,
    val sourceNodeId: String,
    val lastSample: SignalSample,
    val age: Duration,
    val triggeredAt: Instant,
    val reason: String,
    val level: AlarmLevel,
)

data class WatchdogEvaluationBatch(
    val triggers: List<WatchdogTrigger>,
    val updatedStates: Map<String, WatchdogState>,
)

/**
 * Pure, deterministic evaluator that detects stale signals (e.g., Watch 7 hasn't reported in 45m).
 * Uses the same ARMED/TRIGGERED + cooldown lifecycle as [RuleEngine].
 */
class WatchdogEngine(
    private val clock: Clock = Clock.systemUTC(),
) {
    fun evaluate(
        latestSamples: List<SignalSample>,
        rules: List<WatchdogRule>,
        currentStates: Map<String, WatchdogState>,
    ): WatchdogEvaluationBatch {
        val now = clock.instant()
        val triggers = mutableListOf<WatchdogTrigger>()
        val updatedStates = currentStates.toMutableMap()

        for (rule in rules) {
            if (!rule.enabled) continue

            val candidate = latestSamples
                .asSequence()
                .filter { it.type == rule.signalType }
                .filter { rule.sourceNodeId == null || it.sourceNodeId == rule.sourceNodeId }
                .maxByOrNull { it.observedAt }
                ?: continue

            val prev = currentStates[rule.id] ?: WatchdogState(ruleId = rule.id)
            val age = Duration.between(candidate.observedAt, now)
            val isStale = !age.minus(rule.maxAge).isNegative

            var lifecycle = if (!isStale) RuleLifecycleState.ARMED else prev.lifecycleState
            var lastTriggeredAt = prev.lastTriggeredAt

            val cooldownElapsed = lastTriggeredAt == null ||
                !Duration.between(lastTriggeredAt, now).minus(rule.cooldown).isNegative

            if (isStale && lifecycle == RuleLifecycleState.ARMED && cooldownElapsed) {
                lifecycle = RuleLifecycleState.TRIGGERED
                lastTriggeredAt = now
                val lastDetail = when (val p = candidate.payload) {
                    is SignalPayload.Battery -> " (last seen at ${p.percent}%, ${if (p.isCharging) "charging" else "discharging"})"
                    else -> ""
                }
                triggers += WatchdogTrigger(
                    rule = rule,
                    sourceNodeId = candidate.sourceNodeId,
                    lastSample = candidate,
                    age = age,
                    triggeredAt = now,
                    reason = "No ${rule.signalType.name.lowercase()} update for ${age.toMinutes()}m$lastDetail",
                    level = rule.level,
                )
            }

            updatedStates[rule.id] = prev.copy(
                lifecycleState = lifecycle,
                lastEvaluatedAt = now,
                lastTriggeredAt = lastTriggeredAt,
            )
        }

        return WatchdogEvaluationBatch(
            triggers = triggers,
            updatedStates = updatedStates,
        )
    }
}

object WatchdogDefaults {
    const val STALE_BATTERY_WATCHDOG_ID = "default.watch.battery.stale"

    fun staleBatteryWatchdog(): WatchdogRule = WatchdogRule(
        id = STALE_BATTERY_WATCHDOG_ID,
        name = "Watch signal stale (> 45m)",
        signalType = SignalType.BATTERY,
        maxAge = Duration.ofMinutes(45),
        level = AlarmLevel.ATTENTION,
        cooldown = Duration.ofMinutes(30),
    )

    fun initialWatchdogs(): List<WatchdogRule> = listOf(staleBatteryWatchdog())
}
