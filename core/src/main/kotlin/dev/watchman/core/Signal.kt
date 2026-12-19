package dev.watchman.core

import java.time.Instant

enum class SignalType {
    BATTERY,
    CONNECTIVITY,
    CUSTOM_INTENT,
}

object SignalTags {
    const val SYNTHETIC = "synthetic"
    const val MANUAL = "manual"
    const val RECONNECT_SYNC = "reconnect_sync"
    const val DEBUG_INJECTOR = "debug_injector"
}

enum class ChargeSource {
    NONE,
    USB,
    AC,
    WIRELESS,
    UNKNOWN,
}

sealed interface SignalPayload {
    data class Battery(
        val percent: Int,
        val isCharging: Boolean,
        val isPowerSave: Boolean = false,
        val temperatureCelsius: Double? = null,
        val health: String? = null,
        val chargeSource: ChargeSource = ChargeSource.NONE,
    ) : SignalPayload {
        init {
            require(percent in 0..100) { "Battery percent must be in 0..100, got $percent" }
        }
    }

    data class Connectivity(
        val isConnected: Boolean,
        val transport: String? = null,
    ) : SignalPayload

    data class CustomIntent(
        val action: String,
        val extras: Map<String, String> = emptyMap(),
    ) : SignalPayload
}

data class SignalSample(
    val id: String,
    val sourceNodeId: String,
    val type: SignalType,
    val observedAt: Instant,
    val payload: SignalPayload,
    val tags: Set<String> = emptySet(),
) {
    fun numericMetric(name: String): Double? = when (val p = payload) {
        is SignalPayload.Battery -> when (name) {
            "battery.percent" -> p.percent.toDouble()
            "battery.temperatureCelsius" -> p.temperatureCelsius
            else -> null
        }
        is SignalPayload.Connectivity -> when (name) {
            "connectivity.isConnected" -> if (p.isConnected) 1.0 else 0.0
            else -> null
        }
        is SignalPayload.CustomIntent -> p.extras[name]?.toDoubleOrNull()
    }

    fun attribute(name: String): String? = when (val p = payload) {
        is SignalPayload.Battery -> when (name) {
            "isCharging" -> p.isCharging.toString()
            "isPowerSave" -> p.isPowerSave.toString()
            "chargeSource" -> p.chargeSource.name
            "health" -> p.health
            "percent" -> p.percent.toString()
            else -> null
        }
        is SignalPayload.Connectivity -> when (name) {
            "isConnected" -> p.isConnected.toString()
            "transport" -> p.transport
            else -> null
        }
        is SignalPayload.CustomIntent -> when (name) {
            "action" -> p.action
            else -> p.extras[name]
        }
    }
}
