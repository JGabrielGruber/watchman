package dev.watchman.mobile.data

import dev.watchman.core.AlertEvent
import dev.watchman.core.AlertLogRepository
import dev.watchman.core.Rule
import dev.watchman.core.RuleRepository
import dev.watchman.core.RuleState
import dev.watchman.core.RuleStateRepository
import dev.watchman.core.SignalRepository
import dev.watchman.core.SignalSample
import dev.watchman.core.SignalType
import dev.watchman.core.WatchmanDefaults
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Instant

/**
 * In-memory repositories backing Phase 1 vertical slice.
 * Swap with Room-backed implementations in Phase 2 without changing :core or the pipeline.
 */
class InMemorySignalRepository : SignalRepository {
    private val samples = MutableStateFlow<List<SignalSample>>(emptyList())

    override suspend fun record(sample: SignalSample): Boolean {
        var inserted = false
        samples.update { current ->
            if (current.any { it.id == sample.id }) {
                current
            } else {
                inserted = true
                (current + sample).sortedBy { it.observedAt }
            }
        }
        return inserted
    }

    override suspend fun recent(
        sourceNodeId: String,
        type: SignalType,
        since: Instant,
        includeTags: Set<String>,
        excludeTags: Set<String>,
    ): List<SignalSample> = samples.value.filter { sample ->
        sample.sourceNodeId == sourceNodeId &&
            sample.type == type &&
            !sample.observedAt.isBefore(since) &&
            (includeTags.isEmpty() || sample.tags.containsAll(includeTags)) &&
            (excludeTags.isEmpty() || sample.tags.none { it in excludeTags })
    }

    override fun observeLatest(sourceNodeId: String, type: SignalType): Flow<SignalSample?> =
        samples.map { list ->
            list.lastOrNull { it.sourceNodeId == sourceNodeId && it.type == type }
        }

    fun observeAll(): Flow<List<SignalSample>> = samples.asStateFlow()
}

class InMemoryRuleRepository(
    initialRules: List<Rule> = WatchmanDefaults.initialRules(),
) : RuleRepository {
    private val rules = MutableStateFlow(initialRules)

    override fun observeRules(): Flow<List<Rule>> = rules.asStateFlow()

    override suspend fun getRules(): List<Rule> = rules.value

    override suspend fun upsert(rule: Rule) {
        rules.update { current ->
            val idx = current.indexOfFirst { it.id == rule.id }
            if (idx >= 0) current.toMutableList().apply { set(idx, rule) } else current + rule
        }
    }
}

class InMemoryRuleStateRepository : RuleStateRepository {
    private val states = MutableStateFlow<Map<String, RuleState>>(emptyMap())

    override suspend fun getAll(): Map<String, RuleState> = states.value

    override suspend fun saveAll(states: Map<String, RuleState>) {
        this.states.value = states
    }

    fun observeAll(): Flow<Map<String, RuleState>> = states.asStateFlow()
}

class InMemoryAlertLogRepository : AlertLogRepository {
    private val alerts = MutableStateFlow<List<AlertEvent>>(emptyList())

    override fun observeAlerts(): Flow<List<AlertEvent>> = alerts.asStateFlow()

    override suspend fun record(event: AlertEvent) {
        alerts.update { listOf(event) + it }
    }

    override suspend fun acknowledge(alertId: String, at: Instant) {
        alerts.update { current ->
            current.map { alert ->
                if (alert.id == alertId) alert.copy(acknowledgedAt = at) else alert
            }
        }
    }
}
