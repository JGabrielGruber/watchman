package dev.watchman.mobile.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.watchman.core.AlarmLevel
import dev.watchman.core.AlertEvent
import dev.watchman.core.AlertLogRepository
import dev.watchman.core.RuleLifecycleState
import dev.watchman.core.RuleState
import dev.watchman.core.RuleStateRepository
import dev.watchman.core.SignalRepository
import dev.watchman.core.SignalSample
import dev.watchman.core.SignalType
import dev.watchman.protocol.SignalWireCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import java.nio.charset.StandardCharsets
import java.time.Instant

/**
 * Persistent SQLite database matching the schema in docs/ARCHITECTURE.md.
 * Zero codegen/KSP overhead for Phase 1; sits behind :core repository ports so Room can swap in later.
 */
class WatchmanDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE signal_samples (
                id TEXT PRIMARY KEY,
                source_node_id TEXT NOT NULL,
                type TEXT NOT NULL,
                observed_at_ms INTEGER NOT NULL,
                received_at_ms INTEGER NOT NULL,
                payload_json TEXT NOT NULL,
                tags_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX idx_signal_node_type_time
            ON signal_samples(source_node_id, type, observed_at_ms)
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE rule_states (
                rule_id TEXT PRIMARY KEY,
                lifecycle_state TEXT NOT NULL,
                condition_met_since_ms INTEGER,
                last_evaluated_at_ms INTEGER,
                last_triggered_at_ms INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE alert_events (
                id TEXT PRIMARY KEY,
                rule_id TEXT NOT NULL,
                rule_name TEXT NOT NULL,
                level TEXT NOT NULL,
                message TEXT NOT NULL,
                source_node_id TEXT NOT NULL,
                sample_id TEXT NOT NULL,
                triggered_at_ms INTEGER NOT NULL,
                acknowledged_at_ms INTEGER,
                tags_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE INDEX idx_alert_triggered_at
            ON alert_events(triggered_at_ms DESC)
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    companion object {
        const val DB_NAME = "watchman.db"
        const val DB_VERSION = 1
    }
}

private object TagEncoding {
    private const val SEP = "\u001F"
    fun encode(tags: Set<String>): String = tags.sorted().joinToString(SEP)
    fun decode(raw: String): Set<String> =
        if (raw.isEmpty()) emptySet() else raw.split(SEP).filter { it.isNotEmpty() }.toSet()
}

class SqliteSignalRepository(
    private val dbHelper: WatchmanDatabaseHelper,
) : SignalRepository {
    private val samplesFlow = MutableStateFlow(loadRecentForUi())

    override suspend fun record(sample: SignalSample): Boolean {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("id", sample.id)
            put("source_node_id", sample.sourceNodeId)
            put("type", sample.type.name)
            put("observed_at_ms", sample.observedAt.toEpochMilli())
            put("received_at_ms", System.currentTimeMillis())
            put("payload_json", String(SignalWireCodec.encode(sample), StandardCharsets.UTF_8))
            put("tags_json", TagEncoding.encode(sample.tags))
        }
        val rowId = db.insertWithOnConflict("signal_samples", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        val inserted = rowId != -1L
        if (inserted) {
            samplesFlow.value = (samplesFlow.value + sample)
                .sortedBy { it.observedAt }
                .takeLast(UI_CACHE_LIMIT)
        }
        return inserted
    }

    override suspend fun recent(
        sourceNodeId: String,
        type: SignalType,
        since: Instant,
        includeTags: Set<String>,
        excludeTags: Set<String>,
    ): List<SignalSample> {
        val db = dbHelper.readableDatabase
        val cursor = db.query(
            "signal_samples",
            arrayOf("payload_json"),
            "source_node_id = ? AND type = ? AND observed_at_ms >= ?",
            arrayOf(sourceNodeId, type.name, since.toEpochMilli().toString()),
            null,
            null,
            "observed_at_ms ASC",
        )
        val result = mutableListOf<SignalSample>()
        cursor.use {
            while (it.moveToNext()) {
                val json = it.getString(0)
                val sample = SignalWireCodec.decode(json.toByteArray(StandardCharsets.UTF_8)).getOrNull()
                    ?: continue
                val matchesInclude = includeTags.isEmpty() || sample.tags.containsAll(includeTags)
                val matchesExclude = excludeTags.isEmpty() || sample.tags.none { tag -> tag in excludeTags }
                if (matchesInclude && matchesExclude) {
                    result += sample
                }
            }
        }
        return result
    }

    override fun observeLatest(sourceNodeId: String, type: SignalType): Flow<SignalSample?> =
        samplesFlow.map { list ->
            list.lastOrNull { it.sourceNodeId == sourceNodeId && it.type == type }
        }

    fun observeAll(): Flow<List<SignalSample>> = samplesFlow.asStateFlow()

    private fun loadRecentForUi(): List<SignalSample> {
        val db = dbHelper.readableDatabase
        val cursor = db.query(
            "signal_samples",
            arrayOf("payload_json"),
            null,
            null,
            null,
            null,
            "observed_at_ms DESC",
            UI_CACHE_LIMIT.toString(),
        )
        val list = mutableListOf<SignalSample>()
        cursor.use {
            while (it.moveToNext()) {
                val json = it.getString(0)
                SignalWireCodec.decode(json.toByteArray(StandardCharsets.UTF_8)).getOrNull()?.let { s ->
                    list += s
                }
            }
        }
        return list.sortedBy { it.observedAt }
    }

    private companion object {
        const val UI_CACHE_LIMIT = 500
    }
}

class SqliteRuleStateRepository(
    private val dbHelper: WatchmanDatabaseHelper,
) : RuleStateRepository {
    private val statesFlow = MutableStateFlow(loadAll())

    override suspend fun getAll(): Map<String, RuleState> = statesFlow.value

    override suspend fun saveAll(states: Map<String, RuleState>) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for ((ruleId, state) in states) {
                val values = ContentValues().apply {
                    put("rule_id", ruleId)
                    put("lifecycle_state", state.lifecycleState.name)
                    put("condition_met_since_ms", state.conditionMetSince?.toEpochMilli())
                    put("last_evaluated_at_ms", state.lastEvaluatedAt?.toEpochMilli())
                    put("last_triggered_at_ms", state.lastTriggeredAt?.toEpochMilli())
                }
                db.insertWithOnConflict("rule_states", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        statesFlow.value = states
    }

    fun observeAll(): Flow<Map<String, RuleState>> = statesFlow.asStateFlow()

    private fun loadAll(): Map<String, RuleState> {
        val db = dbHelper.readableDatabase
        val cursor = db.query("rule_states", null, null, null, null, null, null)
        val map = linkedMapOf<String, RuleState>()
        cursor.use {
            val idIdx = it.getColumnIndexOrThrow("rule_id")
            val lifeIdx = it.getColumnIndexOrThrow("lifecycle_state")
            val metIdx = it.getColumnIndexOrThrow("condition_met_since_ms")
            val evalIdx = it.getColumnIndexOrThrow("last_evaluated_at_ms")
            val trigIdx = it.getColumnIndexOrThrow("last_triggered_at_ms")
            while (it.moveToNext()) {
                val ruleId = it.getString(idIdx)
                map[ruleId] = RuleState(
                    ruleId = ruleId,
                    lifecycleState = runCatching { RuleLifecycleState.valueOf(it.getString(lifeIdx)) }
                        .getOrDefault(RuleLifecycleState.ARMED),
                    conditionMetSince = if (it.isNull(metIdx)) null else Instant.ofEpochMilli(it.getLong(metIdx)),
                    lastEvaluatedAt = if (it.isNull(evalIdx)) null else Instant.ofEpochMilli(it.getLong(evalIdx)),
                    lastTriggeredAt = if (it.isNull(trigIdx)) null else Instant.ofEpochMilli(it.getLong(trigIdx)),
                )
            }
        }
        return map
    }
}

class SqliteAlertLogRepository(
    private val dbHelper: WatchmanDatabaseHelper,
) : AlertLogRepository {
    private val alertsFlow = MutableStateFlow(loadAll())

    override fun observeAlerts(): Flow<List<AlertEvent>> = alertsFlow.asStateFlow()

    override suspend fun record(event: AlertEvent) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("id", event.id)
            put("rule_id", event.ruleId)
            put("rule_name", event.ruleName)
            put("level", event.level.name)
            put("message", event.message)
            put("source_node_id", event.sourceNodeId)
            put("sample_id", event.sampleId)
            put("triggered_at_ms", event.triggeredAt.toEpochMilli())
            put("acknowledged_at_ms", event.acknowledgedAt?.toEpochMilli())
            put("tags_json", TagEncoding.encode(event.tags))
        }
        db.insertWithOnConflict("alert_events", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        alertsFlow.value = listOf(event) + alertsFlow.value
    }

    override suspend fun acknowledge(alertId: String, at: Instant) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("acknowledged_at_ms", at.toEpochMilli())
        }
        db.update("alert_events", values, "id = ?", arrayOf(alertId))
        alertsFlow.value = alertsFlow.value.map { alert ->
            if (alert.id == alertId) alert.copy(acknowledgedAt = at) else alert
        }
    }

    private fun loadAll(): List<AlertEvent> {
        val db = dbHelper.readableDatabase
        val cursor = db.query("alert_events", null, null, null, null, null, "triggered_at_ms DESC", "200")
        val list = mutableListOf<AlertEvent>()
        cursor.use {
            val idIdx = it.getColumnIndexOrThrow("id")
            val ruleIdIdx = it.getColumnIndexOrThrow("rule_id")
            val ruleNameIdx = it.getColumnIndexOrThrow("rule_name")
            val levelIdx = it.getColumnIndexOrThrow("level")
            val msgIdx = it.getColumnIndexOrThrow("message")
            val nodeIdx = it.getColumnIndexOrThrow("source_node_id")
            val sampleIdx = it.getColumnIndexOrThrow("sample_id")
            val trigIdx = it.getColumnIndexOrThrow("triggered_at_ms")
            val ackIdx = it.getColumnIndexOrThrow("acknowledged_at_ms")
            val tagsIdx = it.getColumnIndexOrThrow("tags_json")
            while (it.moveToNext()) {
                list += AlertEvent(
                    id = it.getString(idIdx),
                    ruleId = it.getString(ruleIdIdx),
                    ruleName = it.getString(ruleNameIdx),
                    level = runCatching { AlarmLevel.valueOf(it.getString(levelIdx)) }
                        .getOrDefault(AlarmLevel.GENTLE),
                    message = it.getString(msgIdx),
                    sourceNodeId = it.getString(nodeIdx),
                    sampleId = it.getString(sampleIdx),
                    triggeredAt = Instant.ofEpochMilli(it.getLong(trigIdx)),
                    acknowledgedAt = if (it.isNull(ackIdx)) null else Instant.ofEpochMilli(it.getLong(ackIdx)),
                    tags = TagEncoding.decode(it.getString(tagsIdx)),
                )
            }
        }
        return list
    }
}
