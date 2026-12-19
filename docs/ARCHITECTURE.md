# Watchman — Architecture Blueprint

> **Goal:** Extend Wear OS observability and proactive management by turning watch intents, state changes, and drain patterns into configurable, rate-aware rules with graduated phone alarms.
>
> **Primary Hardware Target:** Galaxy Watch 7 (Wear OS) + Galaxy S23 (Android companion).

---

## 1. Design Principles

1. **Thin Watch, Smart Phone.** Keep `:wear` minimal to protect watch battery. It captures signals and relays them; `:mobile` owns persistence, rule evaluation, pattern analysis, and high-attention alerts.
2. **Framework Shape, Pragmatic Slice.** Define clean, honest abstractions in `:core` (`Signal`, `Condition`, `Rule`, `AlarmLevel`, `AlertSink`) so new intents and analyzers plug in naturally, while shipping a lean end-to-end battery slice first.
3. **Pure & Deterministic Core.** `:core` is pure Kotlin/JVM with zero Android dependencies and an injected `Clock`. Thresholds, drain rates, hysteresis, and cooldowns can be unit-tested in milliseconds without draining real hardware.
4. **Standard Android Stack.** Kotlin, Jetpack Compose (Material 3 + Wear Compose), Coroutines & Flow, Room, `kotlinx.serialization`, and the Wearable Data Layer API. Start with lightweight manual DI (`AppContainer`) rather than heavy codegen until complexity justifies it.
5. **Graceful Under Disconnects & Doze.** Assume the watch and phone lose Bluetooth connectivity and Android restricts background execution. Design around eventual delivery, deduplication, and staleness detection from day one.

---

## 2. Module Topology

A four-module Gradle build keeps domain logic, wire contracts, and platform code cleanly separated:

```mermaid
flowchart LR
    wear[":wear (Wear OS App)"] --> protocol[":protocol (Pure Kotlin)"]
    wear --> core[":core (Pure Kotlin)"]
    mobile[":mobile (Phone App)"] --> protocol
    mobile --> core
    protocol --> core
```

| Module | Type | Responsibility |
| :--- | :--- | :--- |
| `:core` | Kotlin/JVM | Domain models (`Signal`, `SignalSample`, `Rule`, `Condition`, `AlarmLevel`), `RuleEngine`, hysteresis/cooldown state, repository & `AlertSink` interfaces. |
| `:protocol` | Kotlin/JVM | Shared Wearable Data Layer contract: URI paths, `schemaVersion`, versioned wire envelopes, `kotlinx.serialization` JSON codecs. |
| `:wear` | Android App (Wear OS) | Signal collectors (`BatterySignalCollector`, future `IntentSignalCollector`), connectivity-aware publisher (`DataClient` + `MessageClient`), minimal status UI, and debug signal trigger. |
| `:mobile` | Android App (Phone) | `WearableListenerService` receiver, deduplication, Room time-series storage, `RuleEngine` runner, graduated `AlarmDispatcher`, Compose UI (status, rules, history, debug injector). |

> **Important Wear OS Constraint:** For the Wearable Data Layer API to deliver messages between `:wear` and `:mobile`, both apps **must share the same `applicationId` and signing key** in matching build types (debug/release).

---

## 3. End-to-End Data Flow

```mermaid
sequenceDiagram
    participant OS as Wear OS / Intents
    participant W as :wear Collector
    participant DL as Wearable Data Layer
    participant M as :mobile Listener
    participant DB as Room (Time-Series)
    participant RE as :core RuleEngine
    participant AS as AlertDispatcher

    OS->>W: Intent / Manager read
    W->>W: Map to SignalSample + seq
    W->>DL: MessageClient (fast) + DataClient (latest snapshot)
    DL->>M: onMessageReceived / onDataChanged
    M->>M: Decode (:protocol) & deduplicate
    M->>DB: Persist SignalSample
    M->>RE: Evaluate active rules (sample + window + rule state)
    RE-->>M: List<RuleTrigger> (respecting cooldown & hysteresis)
    M->>DB: Record AlertEvent & updated RuleState
    M->>AS: Dispatch by AlarmLevel
    AS-->>M: Notification / Sound / Vibration / Full-Screen Intent
```

### Transport Strategy (`MessageClient` vs. `DataClient`)
- **`MessageClient`** — Low-latency push for live events when watch and phone are actively connected.
- **`DataClient`** — Durable synced state item (e.g., `/watchman/v1/state/battery`) so if the watch drops below 20% while disconnected from the phone, the latest state reconciles as soon as connectivity returns.
- **Deduplication** — Every envelope carries `(nodeId, signalType, sampleId, observedAtEpochMs)`. `:mobile` ignores duplicates cleanly.
- **Schema Versioning** — Every payload carries `schemaVersion`. Unknown future fields are ignored (`ignoreUnknownKeys = true`) so phone and watch updates never brick each other.

---

## 4. Core Domain Model (Conceptual)

Exact names may be refined during implementation, but the core contracts stay small and composable:

```kotlin
// 1. Signals — unified wrapper for battery today, arbitrary intents tomorrow
enum class SignalType {
    BATTERY,
    CONNECTIVITY,
    CUSTOM_INTENT,
}

data class SignalSample(
    val id: String,
    val sourceNodeId: String,
    val type: SignalType,
    val observedAt: Instant,
    val payload: SignalPayload, // sealed: BatteryPayload, CustomIntentPayload, ...
    val tags: Set<String> = emptySet(), // e.g., "synthetic", "manual", "reconnect_sync"
)

// 2. Conditions — threshold, rate, duration, and boolean composition
sealed interface Condition {
    data class Threshold(
        val metric: String,           // e.g., "battery.percent"
        val operator: ComparisonOp,   // LT, LTE, GT, GTE, EQ
        val value: Double,
        val where: Map<String, String> = emptyMap(), // e.g., "isCharging" to "false"
    ) : Condition

    data class RateOfChange(
        val metric: String,
        val window: Duration,         // e.g., 30 minutes
        val operator: ComparisonOp,
        val unitsPerHour: Double,     // e.g., -8.0 %/hr (fast drain)
    ) : Condition

    data class DurationInState(
        val condition: Condition,
        val minDuration: Duration,    // must hold true continuously
    ) : Condition

    data class AllOf(val conditions: List<Condition>) : Condition
    data class AnyOf(val conditions: List<Condition>) : Condition
}

// 3. Alarm Levels — decoupled from Android notification APIs
enum class AlarmLevel {
    LOG_ONLY,   // record only, no user interruption
    SILENT,     // silent status notification
    GENTLE,     // standard notification
    ATTENTION,  // high-priority notification with distinct sound/vibration
    URGENT,     // insistent / alarm-stream alert
    CRITICAL,   // alarm + full-screen intent (where permitted)
}

// 4. Rule — includes anti-spam controls from the start
data class Rule(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val signalType: SignalType,
    val condition: Condition,
    val resetCondition: Condition?, // hysteresis (e.g., reset when >= 25% or charging)
    val level: AlarmLevel,
    val cooldown: Duration,
)
```

### Why Hysteresis & Cooldown Matter
Without them, a watch oscillating between 20% and 19% (or reporting frequent `ACTION_BATTERY_CHANGED` broadcasts) will spam alerts. Tracking per-rule state (`ARMED`, `TRIGGERED`, `lastTriggeredAt`) in `:core` prevents alert fatigue while still re-arming automatically once the watch is charged above the reset threshold.

---

## 5. Platform Realities & Watch/Phone Gotchas

Designing explicitly for Wear OS 5 (Galaxy Watch 7) and One UI (Galaxy S23):

1. **`ACTION_BATTERY_CHANGED` is sticky and dynamic-only.** It cannot be declared in `AndroidManifest.xml`.
   - Strategy: Combine manifest-friendly power events (`ACTION_POWER_CONNECTED`, `ACTION_POWER_DISCONNECTED`, `ACTION_BATTERY_LOW`, `ACTION_BATTERY_OKAY`) where supported, periodic `WorkManager` reads via `BatteryManager` (battery-friendly floor), and an optional lightweight listener mode when active monitoring is enabled.
2. **Doze & One UI App Sleeping.**
   - Phone: Guide the user through granting notification permission (`POST_NOTIFICATIONS`), exact alarm/full-screen permission if `CRITICAL` is enabled, and excluding Watchman from aggressive battery optimization on S23.
   - Watch: Keep collection work minimal and batch non-urgent telemetry.
3. **Stale Data Is Itself a Signal.**
   - If the watch stops reporting while at 26%, the rule engine should eventually be able to alert *"No update from Watch 7 for 45 min (last seen at 26%)"*. The timestamped `SignalSample` model supports this cleanly.
4. **Testing Without Real Drain.**
   - Include a **Debug Signal Injector** in `:mobile` (debug builds) to feed synthetic `BatteryPayload` sequences (e.g., steady 2%/hr drain, sudden 15%/10min drop, drop to 19% while discharging, plug-in recovery) directly into the exact same pipeline used by live watch data.

---

## 6. Storage Design (`:mobile` Room Database)

Minimal schema designed to support future pattern analysis without migrations that break history:

- `signal_samples` — Append-only time-series log (`id`, `sourceNodeId`, `type`, `observedAtEpochMs`, `receivedAtEpochMs`, `payloadJson`, `tagsJson`). Indexed on `(sourceNodeId, type, observedAtEpochMs)`.
  - Lightweight `tags` cleanly separate origin and context (e.g., `synthetic` from the Debug Signal Injector vs. real Watch 7 data, `manual`, `reconnect_sync`, or future user-defined tags) so Phase 4 analytics can filter accurately.
  - Pair append-only writes with a simple retention policy later (e.g., keep raw samples for 90 days once hourly/session rollups exist) to bound storage growth.
- `rules` — Rule definitions (`id`, `enabled`, `configJson`, `updatedAtEpochMs`).
- `rule_states` — Current FSM state per rule (`ruleId`, `state`, `lastEvaluatedAtEpochMs`, `lastTriggeredAtEpochMs`).
- `alert_events` — Audit log of fired alerts (`id`, `ruleId`, `level`, `message`, `triggeredAtEpochMs`, `acknowledgedAtEpochMs`).

Future charging/discharging pattern analyzers simply query `signal_samples` (e.g., session segmentation between `isCharging` transitions, rolling drain slope, predicted time-to-20% ETA).

---

## 7. Build & Environment Baseline

- **Language / Tooling:** Kotlin, Gradle Kotlin DSL, Version Catalog (`gradle/libs.versions.toml`), JVM 17 bytecode target.
- **SDK Targets:**
  - `:mobile`: `minSdk = 26`, `compileSdk = 37`, `targetSdk = 36`
  - `:wear`: `minSdk = 30` (Wear OS 3+), `compileSdk = 37`, `targetSdk = 36`
  - `:core` / `:protocol`: JVM 17 bytecode target
- **Local Testing:** Start with paired phone + Wear OS AVDs, then pair Galaxy S23 and Galaxy Watch 7 over ADB (wireless debugging) for real-world battery & One UI behavior validation.

---

## 8. Phased Roadmap

### Phase 1 — Vertical Slice (First Working Build)
- Gradle multi-module scaffold (`:core`, `:protocol`, `:wear`, `:mobile`) + version catalog.
- `:core` models + `RuleEngine` supporting `Threshold` + `AllOf`/`AnyOf` + cooldown & hysteresis + unit tests.
- `:protocol` versioned battery envelope + Wearable Data Layer paths.
- `:wear` battery collector publishing state via `MessageClient` & `DataClient` + minimal status screen with manual "Send Now" button.
- `:mobile` `WearableListenerService`, Room persistence, default rule (*Watch battery ≤ 20% while discharging → `ATTENTION` alarm, reset when ≥ 25% or charging*), Compose dashboard + Debug Signal Injector.

### Phase 2 — Rates & Reliability
- `RateOfChange` condition (e.g., drain > 10%/hr over 30 min).
- `DurationInState` condition (debouncing transient spikes).
- Watch reconnect reconciliation & "signal stale" watchdog rule.
- Graduated notification channels (`SILENT` → `CRITICAL`) and in-app alert history / acknowledge actions.

### Phase 3 — Extensible Intent Framework
- Generic `IntentSignalCollector` registry on `:wear` configured from `:mobile` via `DataClient`.
- Rule editor UI on `:mobile` for creating custom threshold, rate, and intent rules without code changes.
- Multi-device / multi-node support cleanly keyed by `sourceNodeId`.

### Phase 4 — Proactive Pattern Intelligence
- Automatic charge/discharge session segmentation from `signal_samples`.
- Baseline drain-rate modeling (idle vs. active, time-of-day).
- Time-to-threshold ETA alerts (*"At your current drain rate, Watch 7 will hit 20% in ~1h 20m — good window to charge before heading out"*).
