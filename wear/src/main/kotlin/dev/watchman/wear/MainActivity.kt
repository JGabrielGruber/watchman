package dev.watchman.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.watchman.core.SignalPayload
import dev.watchman.core.SignalTags
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val collector = BatterySignalCollector(this)
        val publisher = WearableDataLayerPublisher(this)
        BatteryReportScheduler.schedule(this)

        setContent {
            WearStatusScreen(
                readSample = { collector.readCurrentSample(tags = setOf(SignalTags.MANUAL)) },
                publish = { sample -> publisher.publish(sample) },
            )
        }
    }
}

@Composable
private fun WearStatusScreen(
    readSample: () -> dev.watchman.core.SignalSample?,
    publish: suspend (dev.watchman.core.SignalSample) -> Result<Unit>,
) {
    val scope = rememberCoroutineScope()
    var lastPercent by remember { mutableStateOf<Int?>(null) }
    var lastCharging by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Ready") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0F14))
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BasicText(
                text = "WATCHMAN",
                style = TextStyle(
                    color = Color(0xFF66B2FF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                ),
            )
            Spacer(modifier = Modifier.height(6.dp))
            BasicText(
                text = lastPercent?.let { "$it%" } ?: "--%",
                style = TextStyle(
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            BasicText(
                text = if (lastPercent == null) status else if (lastCharging) "Charging · $status" else "Discharging · $status",
                style = TextStyle(
                    color = Color(0xFFB0BEC5),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                ),
            )
            Spacer(modifier = Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF1E88E5))
                    .clickable {
                        val sample = readSample()
                        if (sample == null) {
                            status = "No battery read"
                            return@clickable
                        }
                        val payload = sample.payload as? SignalPayload.Battery
                        lastPercent = payload?.percent
                        lastCharging = payload?.isCharging ?: false
                        scope.launch {
                            status = if (publish(sample).isSuccess) "Sent" else "Failed"
                        }
                    }
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                BasicText(
                    text = "Send Now",
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }
        }
    }
}
