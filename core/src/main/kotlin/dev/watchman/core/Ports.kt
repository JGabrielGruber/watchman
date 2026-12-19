package dev.watchman.core

import kotlinx.coroutines.flow.Flow
import java.time.Instant

interface SignalRepository {
    suspend fun record(sample: SignalSample): Boolean
    suspend fun recent(
        sourceNodeId: String,
        type: SignalType,
        since: Instant,
        includeTags: Set<String> = emptySet(),
        excludeTags: Set<String> = emptySet(),
    ): List<SignalSample>

    fun observeLatest(sourceNodeId: String, type: SignalType): Flow<SignalSample?>
}

interface RuleRepository {
    fun observeRules(): Flow<List<Rule>>
    suspend fun getRules(): List<Rule>
    suspend fun upsert(rule: Rule)
}

interface RuleStateRepository {
    suspend fun getAll(): Map<String, RuleState>
    suspend fun saveAll(states: Map<String, RuleState>)
}

interface AlertLogRepository {
    fun observeAlerts(): Flow<List<AlertEvent>>
    suspend fun record(event: AlertEvent)
    suspend fun acknowledge(alertId: String, at: Instant)
}

interface AlertSink {
    suspend fun dispatch(event: AlertEvent)
}

interface SignalPublisher {
    suspend fun publish(sample: SignalSample): Result<Unit>
}
