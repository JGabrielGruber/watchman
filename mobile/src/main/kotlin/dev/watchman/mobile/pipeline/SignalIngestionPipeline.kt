package dev.watchman.mobile.pipeline

import dev.watchman.core.AlertEvent
import dev.watchman.core.AlertLogRepository
import dev.watchman.core.AlertSink
import dev.watchman.core.RuleEngine
import dev.watchman.core.RuleRepository
import dev.watchman.core.RuleStateRepository
import dev.watchman.core.SignalRepository
import dev.watchman.core.SignalSample
import dev.watchman.protocol.SignalWireCodec
import java.time.Duration
import java.util.UUID

class SignalIngestionPipeline(
    private val signalRepository: SignalRepository,
    private val ruleRepository: RuleRepository,
    private val ruleStateRepository: RuleStateRepository,
    private val alertLogRepository: AlertLogRepository,
    private val ruleEngine: RuleEngine,
    private val alertSink: AlertSink,
) {
    suspend fun ingestEncoded(bytes: ByteArray): Result<List<AlertEvent>> = runCatching {
        val sample = SignalWireCodec.decode(bytes).getOrThrow()
        ingest(sample)
    }

    suspend fun ingest(sample: SignalSample): List<AlertEvent> {
        val inserted = signalRepository.record(sample)
        if (!inserted) return emptyList()

        val historyWindowStart = sample.observedAt.minus(Duration.ofHours(2))
        val history = signalRepository.recent(
            sourceNodeId = sample.sourceNodeId,
            type = sample.type,
            since = historyWindowStart,
        )
        val rules = ruleRepository.getRules()
        val states = ruleStateRepository.getAll()

        val batch = ruleEngine.evaluate(
            sample = sample,
            rules = rules,
            currentStates = states,
            history = history,
        )

        ruleStateRepository.saveAll(batch.updatedStates)

        val emitted = batch.triggers.map { trigger ->
            AlertEvent(
                id = UUID.randomUUID().toString(),
                ruleId = trigger.rule.id,
                ruleName = trigger.rule.name,
                level = trigger.level,
                message = "${sample.sourceNodeId}: ${trigger.reason}",
                sourceNodeId = sample.sourceNodeId,
                sampleId = sample.id,
                triggeredAt = trigger.triggeredAt,
                tags = sample.tags,
            )
        }

        for (event in emitted) {
            alertLogRepository.record(event)
            alertSink.dispatch(event)
        }
        return emitted
    }
}
