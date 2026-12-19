package dev.watchman.core

import java.time.Duration

object WatchmanDefaults {
    const val LOW_BATTERY_RULE_ID = "default.watch.battery.low"
    const val CRITICAL_BATTERY_RULE_ID = "default.watch.battery.critical"
    const val FAST_DRAIN_RULE_ID = "default.watch.battery.fast_drain"

    fun lowBatteryRule(): Rule = Rule(
        id = LOW_BATTERY_RULE_ID,
        name = "Watch battery low (≤ 20%)",
        signalType = SignalType.BATTERY,
        condition = Condition.Threshold(
            metric = "battery.percent",
            operator = ComparisonOp.LTE,
            value = 20.0,
            where = mapOf("isCharging" to "false"),
        ),
        resetCondition = Condition.AnyOf(
            listOf(
                Condition.Threshold("battery.percent", ComparisonOp.GTE, 25.0),
                Condition.Threshold("battery.percent", ComparisonOp.GTE, 0.0, where = mapOf("isCharging" to "true")),
            ),
        ),
        level = AlarmLevel.ATTENTION,
        cooldown = Duration.ofMinutes(30),
    )

    fun criticalBatteryRule(): Rule = Rule(
        id = CRITICAL_BATTERY_RULE_ID,
        name = "Watch battery critical (≤ 10%)",
        signalType = SignalType.BATTERY,
        condition = Condition.Threshold(
            metric = "battery.percent",
            operator = ComparisonOp.LTE,
            value = 10.0,
            where = mapOf("isCharging" to "false"),
        ),
        resetCondition = Condition.AnyOf(
            listOf(
                Condition.Threshold("battery.percent", ComparisonOp.GTE, 15.0),
                Condition.Threshold("battery.percent", ComparisonOp.GTE, 0.0, where = mapOf("isCharging" to "true")),
            ),
        ),
        level = AlarmLevel.URGENT,
        cooldown = Duration.ofMinutes(15),
    )

    fun fastDrainRule(): Rule = Rule(
        id = FAST_DRAIN_RULE_ID,
        name = "Watch draining fast (> 12%/hr)",
        signalType = SignalType.BATTERY,
        condition = Condition.RateOfChange(
            metric = "battery.percent",
            window = Duration.ofMinutes(30),
            operator = ComparisonOp.LT,
            unitsPerHour = -12.0,
        ),
        level = AlarmLevel.GENTLE,
        cooldown = Duration.ofHours(1),
    )

    fun initialRules(): List<Rule> = listOf(
        lowBatteryRule(),
        criticalBatteryRule(),
        fastDrainRule(),
    )
}
