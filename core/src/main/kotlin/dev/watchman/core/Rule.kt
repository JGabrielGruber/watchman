package dev.watchman.core

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

enum class ComparisonOp {
    LT,
    LTE,
    GT,
    GTE,
    EQ,
    NEQ;

    fun evaluate(left: Double, right: Double, epsilon: Double = 1e-6): Boolean = when (this) {
        LT -> left < right
        LTE -> left <= right
        GT -> left > right
        GTE -> left >= right
        EQ -> abs(left - right) <= epsilon
        NEQ -> abs(left - right) > epsilon
    }

    fun symbol(): String = when (this) {
        LT -> "<"
        LTE -> "<="
        GT -> ">"
        GTE -> ">="
        EQ -> "=="
        NEQ -> "!="
    }
}

sealed interface Condition {
    data class Threshold(
        val metric: String,
        val operator: ComparisonOp,
        val value: Double,
        val where: Map<String, String> = emptyMap(),
    ) : Condition

    data class RateOfChange(
        val metric: String,
        val window: Duration,
        val operator: ComparisonOp,
        val unitsPerHour: Double,
    ) : Condition {
        init {
            require(!window.isZero && !window.isNegative) { "RateOfChange window must be positive" }
        }
    }

    data class DurationInState(
        val condition: Condition,
        val minDuration: Duration,
    ) : Condition {
        init {
            require(!minDuration.isNegative) { "DurationInState minDuration cannot be negative" }
        }
    }

    data class AllOf(val conditions: List<Condition>) : Condition
    data class AnyOf(val conditions: List<Condition>) : Condition
    data class Not(val condition: Condition) : Condition
}

enum class AlarmLevel {
    LOG_ONLY,
    SILENT,
    GENTLE,
    ATTENTION,
    URGENT,
    CRITICAL,
}

data class Rule(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val signalType: SignalType,
    val condition: Condition,
    val resetCondition: Condition? = null,
    val level: AlarmLevel,
    val cooldown: Duration = Duration.ZERO,
    val requiredTags: Set<String> = emptySet(),
    val excludedTags: Set<String> = emptySet(),
)

enum class RuleLifecycleState {
    ARMED,
    TRIGGERED,
}

data class RuleState(
    val ruleId: String,
    val lifecycleState: RuleLifecycleState = RuleLifecycleState.ARMED,
    val conditionMetSince: Instant? = null,
    val lastEvaluatedAt: Instant? = null,
    val lastTriggeredAt: Instant? = null,
)

data class RuleTrigger(
    val rule: Rule,
    val sample: SignalSample,
    val triggeredAt: Instant,
    val reason: String,
    val level: AlarmLevel,
)

data class AlertEvent(
    val id: String,
    val ruleId: String,
    val ruleName: String,
    val level: AlarmLevel,
    val message: String,
    val sourceNodeId: String,
    val sampleId: String,
    val triggeredAt: Instant,
    val acknowledgedAt: Instant? = null,
    val tags: Set<String> = emptySet(),
)
