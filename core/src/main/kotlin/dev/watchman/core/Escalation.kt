package dev.watchman.core

import java.time.Clock
import java.time.Duration
import java.time.Instant

data class EscalationPolicy(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val sourceRuleId: String? = null,
    val afterUnacknowledged: Duration,
    val escalateTo: AlarmLevel,
    val maxEscalations: Int = 1,
) {
    init {
        require(!afterUnacknowledged.isZero && !afterUnacknowledged.isNegative) {
            "afterUnacknowledged must be positive"
        }
        require(maxEscalations >= 1) { "maxEscalations must be >= 1" }
    }
}

data class EscalationState(
    val alertId: String,
    val escalationCount: Int = 0,
    val lastEscalatedAt: Instant? = null,
)

data class EscalationTrigger(
    val policy: EscalationPolicy,
    val alert: AlertEvent,
    val escalatedAt: Instant,
    val nextLevel: AlarmLevel,
    val escalationCount: Int,
    val reason: String,
)

data class EscalationEvaluationBatch(
    val triggers: List<EscalationTrigger>,
    val updatedStates: Map<String, EscalationState>,
)

/**
 * Pure, deterministic evaluator that escalates unacknowledged alerts after a grace period.
 */
class EscalationEngine(
    private val clock: Clock = Clock.systemUTC(),
) {
    fun evaluate(
        alerts: List<AlertEvent>,
        policies: List<EscalationPolicy>,
        currentStates: Map<String, EscalationState>,
    ): EscalationEvaluationBatch {
        val now = clock.instant()
        val triggers = mutableListOf<EscalationTrigger>()
        val updatedStates = currentStates.toMutableMap()

        for (alert in alerts) {
            if (alert.acknowledgedAt != null) continue

            val prev = currentStates[alert.id] ?: EscalationState(alertId = alert.id)
            for (policy in policies) {
                if (!policy.enabled) continue
                if (policy.sourceRuleId != null && alert.ruleId != policy.sourceRuleId) continue
                if (alert.level.ordinal >= policy.escalateTo.ordinal) continue
                if (prev.escalationCount >= policy.maxEscalations) continue

                val baseTime = prev.lastEscalatedAt ?: alert.triggeredAt
                val unackedFor = Duration.between(baseTime, now)
                if (unackedFor.minus(policy.afterUnacknowledged).isNegative) continue

                val nextCount = prev.escalationCount + 1
                triggers += EscalationTrigger(
                    policy = policy,
                    alert = alert,
                    escalatedAt = now,
                    nextLevel = policy.escalateTo,
                    escalationCount = nextCount,
                    reason = "Unacknowledged for ${unackedFor.toMinutes()}m (escalated from ${alert.level.name} to ${policy.escalateTo.name})",
                )
                updatedStates[alert.id] = prev.copy(
                    escalationCount = nextCount,
                    lastEscalatedAt = now,
                )
                break
            }
        }

        return EscalationEvaluationBatch(
            triggers = triggers,
            updatedStates = updatedStates,
        )
    }
}

object EscalationDefaults {
    const val LOW_BATTERY_ESCALATION_ID = "default.escalation.watch.battery.low"

    fun lowBatteryEscalation(): EscalationPolicy = EscalationPolicy(
        id = LOW_BATTERY_ESCALATION_ID,
        name = "Unacknowledged low battery escalation",
        sourceRuleId = WatchmanDefaults.LOW_BATTERY_RULE_ID,
        afterUnacknowledged = Duration.ofMinutes(15),
        escalateTo = AlarmLevel.URGENT,
        maxEscalations = 1,
    )

    fun initialPolicies(): List<EscalationPolicy> = listOf(lowBatteryEscalation())
}
