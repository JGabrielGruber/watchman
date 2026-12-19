package dev.watchman.wear

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import dev.watchman.core.ChargeSource
import dev.watchman.core.SignalPayload
import dev.watchman.core.SignalSample
import dev.watchman.core.SignalType
import java.time.Instant
import java.util.UUID

class BatterySignalCollector(
    private val context: Context,
    private val nodeIdProvider: () -> String = { Build.MODEL.ifBlank { "wear-device" } },
) {
    fun readCurrentSample(tags: Set<String> = emptySet()): SignalSample? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null

        val percent = ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val chargeSource = when {
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> ChargeSource.WIRELESS
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> ChargeSource.AC
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> ChargeSource.USB
            plugged == 0 -> ChargeSource.NONE
            else -> ChargeSource.UNKNOWN
        }

        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val temperatureCelsius = if (tempTenths != Int.MIN_VALUE) tempTenths / 10.0 else null

        val health = when (intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "GOOD"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "OVERHEAT"
            BatteryManager.BATTERY_HEALTH_DEAD -> "DEAD"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "OVER_VOLTAGE"
            BatteryManager.BATTERY_HEALTH_COLD -> "COLD"
            else -> "UNKNOWN"
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isPowerSave = powerManager?.isPowerSaveMode ?: false

        return SignalSample(
            id = UUID.randomUUID().toString(),
            sourceNodeId = nodeIdProvider(),
            type = SignalType.BATTERY,
            observedAt = Instant.now(),
            payload = SignalPayload.Battery(
                percent = percent,
                isCharging = isCharging,
                isPowerSave = isPowerSave,
                temperatureCelsius = temperatureCelsius,
                health = health,
                chargeSource = chargeSource,
            ),
            tags = tags,
        )
    }
}
