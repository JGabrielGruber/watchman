# AGENTS.md — Watchman Handoff Notes

## Architecture & Principles
- **Thin watch, smart phone:** `:wear` collects and publishes signals; `:mobile` persists, evaluates, and alerts.
- **Pure `:core` engines:** `RuleEngine`, `WatchdogEngine`, and `EscalationEngine` are pure Kotlin/JVM with injected `java.time.Clock` and zero Android dependencies. Keep new logic here with unit tests.
- **Shared wire contract in `:protocol`:** All Watch ↔ Phone payloads use `SignalWireCodec` (versioned JSON, ignores unknown keys, preserves `tags: Set<String>`).
- **Same pipeline for live & debug:** `AppContainer.ingestionPipeline.ingestEncoded(...)` handles both `WatchmanWearableListenerService` and the Debug Signal Injector (`tags = {synthetic, debug_injector}`).
- **Repository ports:** `SqliteWatchmanStores.kt` uses Android's `SQLiteOpenHelper` (`watchman.db`) behind `:core` interfaces so Room can be swapped in later without changing domain or pipeline code.

## Build & Environment Quirks
- `compileSdk = 37`, `targetSdk = 36`, `:mobile minSdk = 26`, `:wear minSdk = 30`.
- `:core` and `:protocol` target **JVM 17 bytecode** (`JvmTarget.JVM_17`), NOT `jvmToolchain(17)` (machine has OpenJDK 27 installed).
- Gradle `9.6.0` wrapper (`./gradlew`), AGP `9.4.1`, Kotlin `2.3.0`, `play-services-wearable:19.0.0`, `work-runtime-ktx:2.10.0`.
- `:wear` and `:mobile` **must** share `applicationId = "dev.watchman.app"` and matching signing keys for Wearable Data Layer delivery.
- `AppContainer.get(context)` is a singleton so `MainActivity`, `WatchmanWearableListenerService`, and `WatchmanMaintenanceWorker` share state.

## Key Files
- Blueprint: `docs/ARCHITECTURE.md`
- Engines: `core/src/main/kotlin/dev/watchman/core/{RuleEngine,Watchdog,Escalation,DefaultRules,Signal,Rule,Ports}.kt`
- Wire codec: `protocol/src/main/kotlin/dev/watchman/protocol/{WatchmanPaths,SignalWireCodec}.kt`
- Wear app: `wear/src/main/kotlin/dev/watchman/wear/{BatterySignalCollector,WearSignalPublisher,BatteryReportWorker,MainActivity}.kt`
- Mobile app: `mobile/src/main/kotlin/dev/watchman/mobile/{AppContainer,MainActivity}.kt`
- Mobile services/workers/DB: `mobile/src/main/kotlin/dev/watchman/mobile/{wearable,workers,data,alerts,pipeline}/`

## Suggested Next Steps
1. Pair & test on real Galaxy S23 + Galaxy Watch 7 over wireless ADB.
2. Persist `watchdogStates`, `escalationStates`, and custom `rules` in `watchman.db`.
3. Phase 3: Generic `IntentSignalCollector` registry + rule editor UI.
4. Phase 4: Charge/discharge session segmentation & time-to-20% ETA alerts (filtering out `SignalTags.SYNTHETIC`).
