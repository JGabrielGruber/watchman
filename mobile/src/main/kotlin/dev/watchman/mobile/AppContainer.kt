package dev.watchman.mobile

import android.content.Context
import dev.watchman.core.AlertEvent
import dev.watchman.core.RuleEngine
import dev.watchman.core.SignalSample
import dev.watchman.core.WatchdogDefaults
import dev.watchman.core.WatchdogEngine
import dev.watchman.core.WatchdogState
import dev.watchman.mobile.alerts.AndroidNotificationAlertSink
import dev.watchman.mobile.data.InMemoryRuleRepository
import dev.watchman.mobile.data.SqliteAlertLogRepository
import dev.watchman.mobile.data.SqliteRuleStateRepository
import dev.watchman.mobile.data.SqliteSignalRepository
import dev.watchman.mobile.data.WatchmanDatabaseHelper
import dev.watchman.mobile.pipeline.SignalIngestionPipeline
import kotlinx.coroutines.flow.first
import java.util.UUID

class AppContainer(context: Context) {
    private val dbHelper = WatchmanDatabaseHelper(context.applicationContext)

    val signalRepository = SqliteSignalRepository(dbHelper)
    val ruleRepository = InMemoryRuleRepository()
    val ruleStateRepository = SqliteRuleStateRepository(dbHelper)
    val alertLogRepository = SqliteAlertLogRepository(dbHelper)
    val ruleEngine = RuleEngine()
    val watchdogEngine = WatchdogEngine()
    val watchdogRules = WatchdogDefaults.initialWatchdogs()
    private var watchdogStates: Map<String, WatchdogState> = emptyMap()
    val alertSink = AndroidNotificationAlertSink(context.applicationContext)

    val ingestionPipeline = SignalIngestionPipeline(
        signalRepository = signalRepository,
        ruleRepository = ruleRepository,
        ruleStateRepository = ruleStateRepository,
        alertLogRepository = alertLogRepository,
        ruleEngine = ruleEngine,
        alertSink = alertSink,
    )

    suspend fun checkWatchdogs(overrideLatestSamples: List<SignalSample>? = null): List<AlertEvent> {
        val latestSamples = overrideLatestSamples
            ?: signalRepository.observeAll().first().groupBy { it.sourceNodeId to it.type }
                .values.mapNotNull { list -> list.maxByOrNull { it.observedAt } }

        val batch = watchdogEngine.evaluate(
            latestSamples = latestSamples,
            rules = watchdogRules,
            currentStates = watchdogStates,
        )
        watchdogStates = batch.updatedStates

        val emitted = batch.triggers.map { trigger ->
            AlertEvent(
                id = UUID.randomUUID().toString(),
                ruleId = trigger.rule.id,
                ruleName = trigger.rule.name,
                level = trigger.level,
                message = "${trigger.sourceNodeId}: ${trigger.reason}",
                sourceNodeId = trigger.sourceNodeId,
                sampleId = trigger.lastSample.id,
                triggeredAt = trigger.triggeredAt,
                tags = trigger.lastSample.tags,
            )
        }
        for (event in emitted) {
            alertLogRepository.record(event)
            alertSink.dispatch(event)
        }
        return emitted
    }

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}
