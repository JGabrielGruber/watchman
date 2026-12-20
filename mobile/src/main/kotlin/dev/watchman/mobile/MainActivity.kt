package dev.watchman.mobile

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.watchman.core.AlertEvent
import dev.watchman.core.Rule
import dev.watchman.core.RuleLifecycleState
import dev.watchman.core.RuleState
import dev.watchman.core.SignalPayload
import dev.watchman.core.SignalSample
import dev.watchman.core.SignalTags
import dev.watchman.core.SignalType
import dev.watchman.protocol.SignalWireCodec
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer

    private val requestNotifications = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* User choice respected gracefully. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = AppContainer.get(applicationContext)
        dev.watchman.mobile.workers.WatchmanMaintenanceScheduler.schedule(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            WatchmanDashboard(container)
        }
    }
}

@Composable
private fun WatchmanDashboard(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val samples by container.signalRepository.observeAll().collectAsState(initial = emptyList())
    val rules by container.ruleRepository.observeRules().collectAsState(initial = emptyList())
    val states by container.ruleStateRepository.observeAll().collectAsState(initial = emptyMap())
    val alerts by container.alertLogRepository.observeAlerts().collectAsState(initial = emptyList())

    val latest = samples.lastOrNull()
    val latestBattery = latest?.payload as? SignalPayload.Battery

    suspend fun inject(percent: Int, isCharging: Boolean, at: Instant = Instant.now()) {
        val sample = SignalSample(
            id = UUID.randomUUID().toString(),
            sourceNodeId = "galaxy-watch-7",
            type = SignalType.BATTERY,
            observedAt = at,
            payload = SignalPayload.Battery(percent = percent, isCharging = isCharging),
            tags = setOf(SignalTags.SYNTHETIC, SignalTags.DEBUG_INJECTOR),
        )
        // Route through wire codec so synthetic events test the exact live path.
        val encoded = SignalWireCodec.encode(sample)
        container.ingestionPipeline.ingestEncoded(encoded)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0C1117))
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BasicText(
            text = "Watchman",
            style = TextStyle(color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold),
        )

        StatusCard(latest, latestBattery)

        SectionTitle("Debug Signal Injector")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionChip("80%") { scope.launch { inject(80, false) } }
            ActionChip("26%") { scope.launch { inject(26, false) } }
            ActionChip("20%") { scope.launch { inject(20, false) } }
            ActionChip("18%") { scope.launch { inject(18, false) } }
            ActionChip("9%") { scope.launch { inject(9, false) } }
            ActionChip("Plug In 30%") { scope.launch { inject(30, true) } }
            ActionChip("Fast Drain") {
                scope.launch {
                    val now = Instant.now()
                    inject(80, false, now.minus(Duration.ofMinutes(30)))
                    inject(70, false, now)
                }
            }
            ActionChip("Stale 50m") {
                scope.launch {
                    val stale = SignalSample(
                        id = UUID.randomUUID().toString(),
                        sourceNodeId = "galaxy-watch-7",
                        type = SignalType.BATTERY,
                        observedAt = Instant.now().minus(Duration.ofMinutes(50)),
                        payload = SignalPayload.Battery(percent = 26, isCharging = false),
                        tags = setOf(SignalTags.SYNTHETIC, SignalTags.DEBUG_INJECTOR),
                    )
                    container.checkWatchdogs(overrideLatestSamples = listOf(stale))
                }
            }
            ActionChip("Escalate +15m") {
                scope.launch {
                    container.checkEscalations(nowOverride = Instant.now().plus(Duration.ofMinutes(16)))
                }
            }
        }

        SectionTitle("Active Rules")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rules.forEach { rule -> RuleRow(rule, states[rule.id]) }
        }

        SectionTitle("Alerts (${alerts.size})")
        if (alerts.isEmpty()) {
            BasicText(
                text = "No alerts fired yet. Use the injector above to test thresholds or drain rate.",
                style = TextStyle(color = Color(0xFF8B949E), fontSize = 13.sp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                alerts.forEach { alert ->
                    AlertRow(alert) {
                        scope.launch { container.alertLogRepository.acknowledge(alert.id, Instant.now()) }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(latest: SignalSample?, battery: SignalPayload.Battery?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF161B22))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(
            text = latest?.sourceNodeId ?: "Galaxy Watch 7 (awaiting signal)",
            style = TextStyle(color = Color(0xFF58A6FF), fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
        BasicText(
            text = battery?.let { "${it.percent}% · ${if (it.isCharging) "Charging" else "Discharging"}" } ?: "--%",
            style = TextStyle(color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
        )
        if (latest != null && latest.tags.isNotEmpty()) {
            BasicText(
                text = "tags: ${latest.tags.joinToString(", ")}",
                style = TextStyle(color = Color(0xFF8B949E), fontSize = 12.sp),
            )
        }
    }
}

@Composable
private fun RuleRow(rule: Rule, state: RuleState?) {
    val lifecycle = state?.lifecycleState ?: RuleLifecycleState.ARMED
    val badgeColor = if (lifecycle == RuleLifecycleState.TRIGGERED) Color(0xFFD29922) else Color(0xFF2EA043)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF161B22))
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = rule.name,
                style = TextStyle(color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium),
            )
            BasicText(
                text = "level: ${rule.level.name} · cooldown: ${rule.cooldown.toMinutes()}m",
                style = TextStyle(color = Color(0xFF8B949E), fontSize = 12.sp),
            )
        }
        Spacer(modifier = Modifier.padding(4.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(badgeColor.copy(alpha = 0.2f))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            BasicText(
                text = lifecycle.name,
                style = TextStyle(color = badgeColor, fontSize = 11.sp, fontWeight = FontWeight.Bold),
            )
        }
    }
}

@Composable
private fun AlertRow(alert: AlertEvent, onAcknowledge: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1E1B18))
            .clickable(enabled = alert.acknowledgedAt == null) { onAcknowledge() }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        BasicText(
            text = "[${alert.level.name}] ${alert.ruleName}",
            style = TextStyle(color = Color(0xFFF85149), fontSize = 13.sp, fontWeight = FontWeight.Bold),
        )
        BasicText(
            text = alert.message,
            style = TextStyle(color = Color.White, fontSize = 13.sp),
        )
        BasicText(
            text = if (alert.acknowledgedAt != null) "Acknowledged" else "Tap to acknowledge",
            style = TextStyle(color = Color(0xFF8B949E), fontSize = 11.sp),
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    BasicText(
        text = text,
        style = TextStyle(color = Color(0xFFC9D1D9), fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    )
}

@Composable
private fun ActionChip(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF21262D))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        BasicText(
            text = label,
            style = TextStyle(color = Color(0xFF58A6FF), fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
    }
}
