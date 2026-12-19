package dev.watchman.mobile

import android.content.Context
import dev.watchman.core.RuleEngine
import dev.watchman.mobile.alerts.AndroidNotificationAlertSink
import dev.watchman.mobile.data.InMemoryRuleRepository
import dev.watchman.mobile.data.SqliteAlertLogRepository
import dev.watchman.mobile.data.SqliteRuleStateRepository
import dev.watchman.mobile.data.SqliteSignalRepository
import dev.watchman.mobile.data.WatchmanDatabaseHelper
import dev.watchman.mobile.pipeline.SignalIngestionPipeline

class AppContainer(context: Context) {
    private val dbHelper = WatchmanDatabaseHelper(context.applicationContext)

    val signalRepository = SqliteSignalRepository(dbHelper)
    val ruleRepository = InMemoryRuleRepository()
    val ruleStateRepository = SqliteRuleStateRepository(dbHelper)
    val alertLogRepository = SqliteAlertLogRepository(dbHelper)
    val ruleEngine = RuleEngine()
    val alertSink = AndroidNotificationAlertSink(context.applicationContext)

    val ingestionPipeline = SignalIngestionPipeline(
        signalRepository = signalRepository,
        ruleRepository = ruleRepository,
        ruleStateRepository = ruleStateRepository,
        alertLogRepository = alertLogRepository,
        ruleEngine = ruleEngine,
        alertSink = alertSink,
    )

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}
