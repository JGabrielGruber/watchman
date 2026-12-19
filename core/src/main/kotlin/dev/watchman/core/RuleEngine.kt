package dev.watchman.core

import java.time.Clock
import java.time.Duration
import java.time.Instant

data class EvaluationBatch(
    val triggers: List<RuleTrigger>,
    val updatedStates: Map<String, RuleState>,
)

private data class ConditionResult(
    val matched: Boolean,
    val reason: String,
)

class RuleEngine(
    private val clock: Clock = Clock.systemUTC(),
) {
    fun evaluate(
        sample: SignalSample,
        rules: List<Rule>,
        currentStates: Map<String, RuleState>,
        history: List<SignalSample> = emptyList(),
    ): EvaluationBatch {
        val evaluatedAt = clock.instant()
        val triggers = mutableListOf<RuleTrigger>()
        val updatedStates = currentStates.toMutableMap()

        for (rule in rules) {
            if (!rule.enabled || rule.signalType != sample.type) continue
            if (!matchesTags(sample.tags, rule.requiredTags, rule.excludedTags)) continue

            val prev = currentStates[rule.id] ?: RuleState(ruleId = rule.id)
            val context = EvalContext(
                sample = sample,
                history = history,
                previousConditionMetSince = prev.conditionMetSince,
                referenceTime = sample.observedAt,
            )

            val match = evaluateCondition(rule.condition, context)
            val newConditionMetSince = when (val cond = rule.condition) {
                is Condition.DurationInState -> {
                    val innerMatch = evaluateCondition(cond.condition, context)
                    if (innerMatch.matched) prev.conditionMetSince ?: sample.observedAt else null
                }
                else -> if (match.matched) prev.conditionMetSince ?: sample.observedAt else null
            }

            // Re-evaluate duration-gated condition using the updated onset time.
            val finalMatch = if (rule.condition is Condition.DurationInState) {
                evaluateCondition(
                    rule.condition,
                    context.copy(previousConditionMetSince = newConditionMetSince),
                )
            } else {
                match
            }

            val shouldReset = when (prev.lifecycleState) {
                RuleLifecycleState.ARMED -> false
                RuleLifecycleState.TRIGGERED -> when (val reset = rule.resetCondition) {
                    null -> !finalMatch.matched
                    else -> evaluateCondition(
                        reset,
                        context.copy(previousConditionMetSince = null),
                    ).matched
                }
            }

            var lifecycle = if (shouldReset) RuleLifecycleState.ARMED else prev.lifecycleState
            var lastTriggeredAt = prev.lastTriggeredAt

            val cooldownElapsed = lastTriggeredAt == null ||
                !Duration.between(lastTriggeredAt, evaluatedAt).minus(rule.cooldown).isNegative

            if (lifecycle == RuleLifecycleState.ARMED && finalMatch.matched && cooldownElapsed) {
                lifecycle = RuleLifecycleState.TRIGGERED
                lastTriggeredAt = evaluatedAt
                triggers += RuleTrigger(
                    rule = rule,
                    sample = sample,
                    triggeredAt = evaluatedAt,
                    reason = finalMatch.reason,
                    level = rule.level,
                )
            }

            updatedStates[rule.id] = prev.copy(
                lifecycleState = lifecycle,
                conditionMetSince = newConditionMetSince,
                lastEvaluatedAt = evaluatedAt,
                lastTriggeredAt = lastTriggeredAt,
            )
        }

        return EvaluationBatch(
            triggers = triggers,
            updatedStates = updatedStates,
        )
    }

    private fun matchesTags(
        sampleTags: Set<String>,
        requiredTags: Set<String>,
        excludedTags: Set<String>,
    ): Boolean {
        if (requiredTags.isNotEmpty() && !sampleTags.containsAll(requiredTags)) return false
        if (excludedTags.isNotEmpty() && sampleTags.any { it in excludedTags }) return false
        return true
    }

    private data class EvalContext(
        val sample: SignalSample,
        val history: List<SignalSample>,
        val previousConditionMetSince: Instant?,
        val referenceTime: Instant,
    )

    private fun evaluateCondition(condition: Condition, ctx: EvalContext): ConditionResult =
        when (condition) {
            is Condition.Threshold -> evalThreshold(condition, ctx.sample)
            is Condition.RateOfChange -> evalRate(condition, ctx.sample, ctx.history)
            is Condition.DurationInState -> evalDuration(condition, ctx)
            is Condition.AllOf -> {
                val results = condition.conditions.map { evaluateCondition(it, ctx) }
                if (results.all { it.matched }) {
                    ConditionResult(true, results.joinToString(" AND ") { it.reason })
                } else {
                    ConditionResult(false, "AllOf not met")
                }
            }
            is Condition.AnyOf -> {
                val matched = condition.conditions.asSequence()
                    .map { evaluateCondition(it, ctx) }
                    .firstOrNull { it.matched }
                matched ?: ConditionResult(false, "AnyOf not met")
            }
            is Condition.Not -> {
                val inner = evaluateCondition(condition.condition, ctx)
                ConditionResult(!inner.matched, "NOT (${inner.reason})")
            }
        }

    private fun evalThreshold(c: Condition.Threshold, sample: SignalSample): ConditionResult {
        for ((key, expected) in c.where) {
            val actual = sample.attribute(key)
            if (actual != expected) {
                return ConditionResult(false, "Attribute $key=$actual != $expected")
            }
        }
        val metricValue = sample.numericMetric(c.metric)
            ?: return ConditionResult(false, "Missing metric ${c.metric}")
        val matched = c.operator.evaluate(metricValue, c.value)
        return ConditionResult(
            matched = matched,
            reason = "${c.metric}=${formatNumber(metricValue)} ${c.operator.symbol()} ${formatNumber(c.value)}",
        )
    }

    private fun evalRate(
        c: Condition.RateOfChange,
        sample: SignalSample,
        history: List<SignalSample>,
    ): ConditionResult {
        val current = sample.numericMetric(c.metric)
            ?: return ConditionResult(false, "Missing metric ${c.metric}")
        val windowStart = sample.observedAt.minus(c.window)

        val baseline = history
            .asSequence()
            .filter {
                it.sourceNodeId == sample.sourceNodeId &&
                    it.type == sample.type &&
                    it.id != sample.id &&
                    !it.observedAt.isBefore(windowStart) &&
                    it.observedAt.isBefore(sample.observedAt)
            }
            .minByOrNull { it.observedAt }
            ?: return ConditionResult(false, "Insufficient history for ${c.metric} rate")

        val baseValue = baseline.numericMetric(c.metric)
            ?: return ConditionResult(false, "Baseline missing metric ${c.metric}")

        val elapsedSeconds = Duration.between(baseline.observedAt, sample.observedAt).seconds
        if (elapsedSeconds <= 0L) {
            return ConditionResult(false, "Elapsed time must be positive")
        }

        val ratePerHour = (current - baseValue) / (elapsedSeconds / 3600.0)
        val matched = c.operator.evaluate(ratePerHour, c.unitsPerHour)
        return ConditionResult(
            matched = matched,
            reason = "${c.metric} rate=${formatNumber(ratePerHour)}/h ${c.operator.symbol()} ${formatNumber(c.unitsPerHour)}/h",
        )
    }

    private fun evalDuration(c: Condition.DurationInState, ctx: EvalContext): ConditionResult {
        val inner = evaluateCondition(c.condition, ctx)
        if (!inner.matched) return inner

        val since = ctx.previousConditionMetSince ?: ctx.referenceTime
        val heldFor = Duration.between(since, ctx.referenceTime)
        val metDuration = !heldFor.minus(c.minDuration).isNegative
        return if (metDuration) {
            ConditionResult(true, "${inner.reason} for ${heldFor.toMinutes()}m")
        } else {
            ConditionResult(false, "Held for ${heldFor.toMinutes()}m < ${c.minDuration.toMinutes()}m")
        }
    }

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format("%.1f", value)
}
