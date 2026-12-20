# Watchman

Companion Wear OS + Android app that extends watch observability and battery management with configurable rules, stale-signal watchdogs, and graduated phone alarms.

**Primary target:** Galaxy Watch 7 (Wear OS) + Galaxy S23 (Android).

## Modules

| Module | Type | Responsibility |
| :--- | :--- | :--- |
| `:core` | Kotlin/JVM | Pure domain models (`SignalSample`, `Rule`, `Condition`, `AlarmLevel`), `RuleEngine`, `WatchdogEngine`, `EscalationEngine`, repository & sink ports, unit tests. |
| `:protocol` | Kotlin/JVM | Versioned Wearable Data Layer paths (`WatchmanPaths`) and dependency-free JSON codec (`SignalWireCodec`). |
| `:wear` | Android (Wear OS) | Battery collector, `WearableDataLayerPublisher` (`MessageClient` + `DataClient`), 15m `WorkManager` reporter, minimal status UI. |
| `:mobile` | Android (Phone) | `WatchmanWearableListenerService`, SQLite time-series & state stores (`watchman.db`), graduated notification channels, 15m maintenance worker, dashboard + Debug Signal Injector. |

> Both `:wear` and `:mobile` use `applicationId = "dev.watchman.app"` (required by the Wearable Data Layer API).

## Quick Commands

```bash
# Run pure-Kotlin unit tests
./gradlew :core:test :protocol:test

# Build debug APKs
./gradlew :wear:assembleDebug :mobile:assembleDebug

# Install & launch on connected AVDs / devices
adb -s <phone-id> install -r mobile/build/outputs/apk/debug/mobile-debug.apk
adb -s <phone-id> shell am start -n dev.watchman.app/dev.watchman.mobile.MainActivity

adb -s <watch-id> install -r wear/build/outputs/apk/debug/wear-debug.apk
adb -s <watch-id> shell am start -n dev.watchman.app/dev.watchman.wear.MainActivity
```

## Status

- **Phase 1 (Complete):** Multi-module scaffold, `:core` rule engine + tests, `:protocol` wire codec + tests, Wearable Data Layer transport, graduated notification channels, Debug Signal Injector, persistent SQLite storage (`signal_samples`, `rule_states`, `alert_events`).
- **Phase 2 (Complete):** `WatchdogEngine` (stale signal > 45m), `EscalationEngine` (unacknowledged low-battery → `URGENT` after 15m), periodic 15m `WorkManager` scheduling on both `:wear` and `:mobile`.
- **Next:**
  - Real-device validation on Galaxy S23 + Galaxy Watch 7 (wireless ADB + One UI battery optimization exclusion).
  - **Phase 3:** Generic `IntentSignalCollector` registry + rule editor UI.
  - **Phase 4:** Charge/discharge session segmentation and time-to-20% ETA predictions from `signal_samples`.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the full design blueprint.
