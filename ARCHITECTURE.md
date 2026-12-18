# ShieldKiosk Architecture

ShieldKiosk (`com.aistudio.shieldkiosk.mrxkpq`) is an **offline-first Android Enterprise POS / kiosk launcher and device-management application** built with Kotlin, Jetpack Compose (Material 3), and Room SQLite (API 24–36 / Android 7.0–16).

It is designed for company-issued field smartphones and handheld POS terminals (from compact legacy devices such as Phonemax M10 and Orange Model X1 to modern devices such as Samsung Galaxy A23/S24, including dual-SIM fleets across Zimbabwean carriers Econet `648-04`, NetOne `648-01`, and Telecel `648-03`).

---

## 1. Architectural Principles

1. **Offline-First & Self-Contained**: Authentication, policy enforcement, tamper-evident audit logging, telemetry, and PDF/CSV diagnostic reporting operate locally without requiring a cloud MDM server.
2. **Honest Android OS Boundary Disclosures**: Where Android restricts access (e.g., Android 10+ ICCID/hardware serial restrictions, missing SIM MSISDN, per-device hotspot client attribution, or third-party app private cache sandboxing), ShieldKiosk explicitly reports the OS limitation instead of fabricating values or using fragile private APIs.
3. **No Single-Point Lockout / Anti-Bricking Safety**:
   - Independent 3-layer POS Shield (LockTask defaults **OFF**).
   - Direct-Boot-safe crash-loop circuit breaker (3 uncaught crashes in 60s automatically pauses lock enforcement).
   - Rotating one-time 12-character offline recovery key and Maintenance Mode exit path.
4. **Process-Wide Singleton Coordination**: All UI, lifecycle hooks, background monitors, and OS `BroadcastReceiver` callbacks share a single `KioskServiceLocator` instance so coroutine mutexes (`AuditLogManager`, `SimStatusManager`, `DeviceBaselineAndClockManager`) and in-memory shutdown state remain consistent across the process.

---

## 2. High-Level System Architecture

```mermaid
flowchart TD
    subgraph UI["Jetpack Compose UI Layer (Material 3)"]
        MA["MainActivity & ShieldKioskRootApp"]
        Dash["KioskDashboardScreen"]
        Admin["AdminConsoleScreen (9 Tabs)"]
        HoldUI["SecurityHoldScreen"]
        CommUI["CommunicationsHubScreen"]
        DocsUI["SupportAndMediaScreens & PdfReportPreviewScreen"]
    end

    VM["KioskViewModel (StateFlow Orchestration)"]
    SL["KioskServiceLocator (Application-Scoped DI Singleton)"]

    subgraph OS["Android OS Entry Points"]
        BootRx["SystemEventBroadcastReceiver\n(Direct-Boot Aware)"]
        AdminRx["KioskDeviceAdminReceiver\n(DPC / Device Owner)"]
        SimMon["SimRealtimeMonitor\n(Subscriptions / Broadcasts / TelephonyCallback)"]
    end

    subgraph Core["Domain & Platform Managers"]
        Policy["KioskPolicyManager\n(3-Layer POS Shield)"]
        Auth["AdminAuthenticationManager\n(PBKDF2 + Keystore AES-GCM)"]
        Hold["SecurityHoldManager"]
        Crash["CrashRecoveryManager\n(Device-Protected Storage)"]
        Audit["AuditLogManager\n(SHA-256 Hash Chain)"]
        Sim["SimStatusManager"]
        Clock["DeviceBaselineAndClockManager"]
        Cache["AppCacheMaintenanceManager"]
        Data["DataUsageManager & AppDataUsageManager"]
        Comm["CommunicationAuditManager & CallAudioRouteManager"]
        Reports["PdfReportGenerator, CsvReportGenerator & NetworkPrintController"]
        Media["KioskMediaManager & OfflineSyncEngine"]
    end

    subgraph Storage["Local Persistence"]
        Room["KioskDatabase (Room SQLite v9 — 15 Tables)"]
        Keystore["Android Keystore (AES-256-GCM Master Key)"]
        Prefs["CE & Device-Protected SharedPreferences"]
        Files["Private filesDir / cacheDir + FileProvider"]
    end

    MA --> VM
    Dash & Admin & HoldUI & CommUI & DocsUI --> MA
    VM --> SL
    BootRx --> SL
    SimMon --> Sim
    SimMon --> Clock

    SL --> Policy & Auth & Hold & Crash & Audit & Sim & Clock & Cache & Data & Comm & Reports & Media

    Policy --> AdminRx
    Audit & Hold & Sim & Clock & Cache & Data & Comm --> Room
    Auth --> Keystore
    Auth & Crash & Sim & Clock & SimMon --> Prefs
    Reports & Media --> Files
```

---

## 3. Package & Source Layout

All production code lives under `app/src/main/java/com/example/`:

| Package | Primary Classes | Responsibility |
| :--- | :--- | :--- |
| `(root)` | `MainActivity`, `KioskServiceLocator` | Single-Activity Compose host, `ON_RESUME` / `onUserLeaveHint` lifecycle guards, and manual dependency graph using `applicationContext`. |
| `audit` | `AuditLogManager` | Mutex-serialized append-only SHA-256 hash-chained audit ledger, paginated integrity verification, and `<100 MB` low-storage circuit breaker. |
| `data` | `KioskDatabase`, `KioskDao`, `KioskEntities` | Room SQLite Schema v9 (15 entities), non-destructive migrations (`MIGRATION_1_2` through `MIGRATION_8_9`), and reactive `Flow` / paginated DAO queries. |
| `policy` | `KioskPolicyManager`, `KioskDeviceAdminReceiver` | 3-layer POS Shield controller, Home alias management, Device Admin/Owner restrictions, 10-step LockTask preflight + rollback, Maintenance Mode, Permanent Retirement, and app allowlist launcher. |
| `security` | `AdminAuthenticationManager`, `SecurityHoldManager`, `CrashRecoveryManager` | Passphrase & recovery-key vault (PBKDF2-HMAC-SHA256 + Keystore AES-256-GCM + exponential lockout), opt-in persistent Security Holds, and Direct-Boot crash-loop circuit breaker. |
| `telemetry` | `SimStatusManager`, `SimRealtimeMonitor`, `DeviceBaselineAndClockManager`, `SystemEventBroadcastReceiver`, `AppCacheMaintenanceManager`, `DataUsageManager`, `AppDataUsageManager`, `CommunicationAuditManager`, `DeviceStatusManager` | Multi-slot SIM state machine, reboot/clock/timezone reconciliation, OS broadcast handling, timestamped cache optimization, reboot-safe data usage & per-app `NetworkStatsManager` attribution, call/SMS auditing, and hardware telemetry. |
| `telephony` | `CallAudioRouteManager` | Bidirectional call audio diagnostics, microphone unmute enforcement, earpiece/speakerphone/Bluetooth SCO routing, and wired headset detection. |
| `reporting` | `PdfReportGenerator`, `CsvReportGenerator`, `NetworkPrintController`, `ReportCategoryPalette` | Offline color-coded diagnostic PDF & CSV report bundles, Device & SIM inventory reports, 6-group event color classification, SAF/FileProvider sharing, and Android `PrintManager` Wi-Fi printing. |
| `media` | `KioskMediaManager` | Private document camera capture (`FileProvider`), workspace document listing, and cleanup during permanent device retirement. |
| `sync` | `OfflineSyncEngine` | Connectivity observer (`ConnectivityManager` transport status) and local unsynced audit queue counter. |
| `viewmodel` | `KioskViewModel` | Exposes `StateFlow` UI state, coordinates user/admin workflows, manages external approved-app launch windows, and reconciles pending cache-clear sessions on resume. |
| `ui` / `ui.components` / `ui.theme` | `KioskDashboardScreen`, `AdminConsoleScreen`, 7 Admin tab files, `CommunicationsHubScreen`, `SecurityHoldScreen`, `EnrollmentAndTermsScreens`, `KioskBuiltInUtilities`, `KioskCommunicationPadDialog`, `PdfReportPreviewScreen`, `SupportAndMediaScreens`, `KioskDesignSystem`, `Color`, `Theme`, `Type` | Role-based Material 3 UI, responsive adaptive layout tokens, and accessible touch targets (`>= 48dp`). |

---

## 4. Core Subsystems

### 4.1 Three-Layer Independent POS Shield (`KioskPolicyManager`)

ShieldKiosk decouples kiosk protection into three independently toggleable layers stored in `PolicyConfigEntity`:

| Layer | Flag | Default | Mechanism |
| :--- | :--- | :--- | :--- |
| **Layer 1: Default Home** | `posLayer1DefaultHomeEnabled` | `true` | Enables `.KioskHomeLauncherAlias` (`CATEGORY_HOME`) and sets persistent preferred Home activity when Device Owner. Survives Home presses and reboots. |
| **Layer 2: Admin Guard** | `posLayer2AdminGuardEnabled` | `true` | Applies Device Admin / Device Owner policies (`DISALLOW_UNINSTALL_APPS`, uninstall block on ShieldKiosk, optional notification shade / mobile network / Bluetooth restrictions). Leaves `DISALLOW_APPS_CONTROL` **disabled** so operators can clear cache in App Info. |
| **Layer 3: Enterprise LockTask** | `posLayer3LockTaskEnabled` | `false` | Optional full `DevicePolicyManager.setLockTaskPackages()` + `startLockTask()`. Requires passing a 10-step prerequisite check (Device Owner, enrolled admin + recovery key, crash breaker clear, Layer 1 active, compatible allowlist) with automatic rollback on failure. `MainActivity` declares `android:lockTaskMode="normal"` so Android never traps the app unexpectedly. |

- **Maintenance Mode**: Temporarily pauses Home alias & LockTask so IT can service the device without clearing policies or audit history; restoring kiosk mode re-enables only the previously configured layers.
- **Permanent Device Retirement**: Clears captured workspace media, releases LockTask/restrictions, disables the Home launcher alias, and records an audited `DEVICE_RETIRED` event.

### 4.2 Security Vault, Audit Chain & Crash Recovery

- **Admin Vault (`AdminAuthenticationManager`)**:
  - Derives secrets with `PBKDF2WithHmacSHA256` (120,000 iterations, random 16-byte salt) and encrypts vault metadata using an Android Keystore `AES-256-GCM` key (with transparent software fallback only in headless/test environments lacking hardware Keystore).
  - Generates a one-time **12-character** offline recovery key (`XXXX-XXXX-XXXX`) at enrollment and rotates it on every recovery reset.
  - Enforces exponential cooldown lockout after 3 consecutive failed attempts.
- **Tamper-Evident Audit Chain (`AuditLogManager`)**:
  - Serializes writes via a `Mutex`. Each `AuditEventEntity` hashes `previousEventHash | sequenceNumber | eventUuid | deviceId | eventType | wallClockTimestampMs | utcOffsetMinutes | monotonicElapsedRealtimeMs | summary | adminIdentity | eventResult` with SHA-256 (`GENESIS` anchor for record `#1`).
  - `verifyChainIntegrity()` walks the table in 250-row pages on `Dispatchers.IO` to detect any out-of-band SQLite modification or deletion.
  - Checks free internal storage via `StatFs`; below `100 MB` it raises a `LOW_STORAGE_WARNING` alert and pauses non-critical telemetry while still logging critical security events.
- **Crash-Loop Circuit Breaker (`CrashRecoveryManager`)**:
  - Uses Device-Protected storage (`createDeviceProtectedStorageContext()` on API 24+) so crash records survive Direct Boot.
  - Trips after 3 uncaught crashes within 60 seconds, pausing boot auto-launch and LockTask until the window expires or an admin resets the breaker.
- **Persistent Security Holds (`SecurityHoldManager`)**:
  - All auto-hold triggers (`holdOnSimRemoval`, `holdOnSimReplacement`, `holdOnDataThreshold`, `holdOnUnapprovedApp`, `holdOnOtherSecurityEvents`) default to **OFF**.
  - When enabled and triggered, writes an active `SecurityHoldEntity` to SQLite that survives restarts and gates `ShieldKioskRootApp` until an IT Admin reviews and releases it with passphrase or recovery key (choosing either normal kiosk restoration or restricted mode).

### 4.3 Boot Reconciliation, Multi-Slot SIM & Clock/Timezone Monitoring

Device restarts trigger overlapping OS events (`ACTION_SHUTDOWN`, `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, `SIM_STATE_CHANGED`, `TIME_SET`, `TIMEZONE_CHANGED`, `DATE_CHANGED`) across locked Direct-Boot and unlocked states. ShieldKiosk coordinates them through three cooperating components:

1. **Direct-Boot & Singleton Broadcast Handling (`SystemEventBroadcastReceiver`)**:
   - On `LOCKED_BOOT_COMPLETED` / `BOOT_COMPLETED`, synchronously writes Direct-Boot-safe boot markers into Device-Protected `SharedPreferences` for both `SimStatusManager` and `DeviceBaselineAndClockManager` before checking `UserManager.isUserUnlocked`.
   - On `ACTION_SHUTDOWN` / `QUICKBOOT_POWEROFF`, synchronously marks shutdown state on the shared `KioskServiceLocator.simStatusManager` before launching `goAsync()` so live `SimRealtimeMonitor` ignores radio teardown broadcasts.
   - Reuses `KioskServiceLocator.getInstance(appContext)` for all unlocked broadcasts.
2. **Multi-Slot SIM State Machine (`SimStatusManager`, `SimRealtimeMonitor`)**:
   - Dynamically discovers all physical slots (`activeModemCount` / `supportedModemCount` / `activeSubscriptionInfoCountMax`, up to 4) and classifies each slot into 7 explicit states: `PRESENT`, `EMPTY`, `LOCKED`, `NOT_READY`, `TEMPORARILY_UNAVAILABLE`, `UNKNOWN`, `UNSUPPORTED`.
   - `isSimPhysicallyPresentState()` requires either an active `SubscriptionInfo` or a physically present state (`READY`, `PIN_REQUIRED`, `PUK_REQUIRED`, `NETWORK_LOCKED`), ensuring transient boot `SIM_STATE_NOT_READY` readings never falsely register empty slots as occupied or overwrite known SIM snapshots.
   - `hasSubscriptionChanged()` short-circuits on matching ICCID or matching `Sub#` (subscription IDs persist in `telephony.db` across reboots), normalizes MSISDN digits, ignores transient RIL placeholders (`No service`, `Emergency calls only`, `Searching`, `CARD 1`, `SIM 1`), and recognizes equivalent names within the same regional provider (`Econet`, `NetOne`, `Telecel`).
   - Boot grace (`180s`, bound to `Settings.Global.BOOT_COUNT`) suppresses transient early-boot `ABSENT` broadcasts; real-hardware startup waits up to 15s (`readSlotsWithBoundedReadinessWait`) for slow modems; any per-slot `SIM_STATE_UNKNOWN_OFFLINE` alerts are deduplicated and all matching open offline alerts auto-resolve when the original SIM finishes initializing.
3. **Device Baseline & Clock/Timezone Reconciliation (`DeviceBaselineAndClockManager`)**:
   - Establishes an initial `DeviceBaselineEntity` (hardware, timezone, `AUTO_TIME`, `AUTO_TIME_ZONE`, boot count, SIM slots) before emitting change alerts.
   - Anchors the `180s` post-boot settling grace window (bound to `BOOT_COUNT`) whenever a reboot is detected (via Direct-Boot signal, `BOOT_COMPLETED`, shutdown flag, `BOOT_COUNT` increment, or monotonic `elapsedRealtime` reset) so multiple sequential boot-time broadcasts (`TIME_SET` followed by delayed NITZ `TIMEZONE_CHANGED`) stay protected.
   - Treats `ACTION_TIMEZONE_CHANGED` as `INFORMATIONAL` during boot settling (including `UTC`/`GMT` → `baselineTimezoneId` settling strictly inside the boot-settling window), when `AUTO_TIME_ZONE` is ON, or when old and new timezones have identical UTC offset, raw offset, and DST rules (`areTimezonesEquivalent`, e.g., `Africa/Harare` ↔ `Africa/Maputo` ↔ `GMT+02:00`). Genuine mid-session manual changes to a different offset with `AUTO_TIME_ZONE = OFF` (including `UTC` → baseline outside the settling window) are flagged as `CLOCK_CHANGE_SOURCE_UNKNOWN` (`SECURITY_REVIEW`), and significant manual clock shifts (`>= 120s` or backward with `AUTO_TIME = OFF`) raise `MANUAL_TIME_CHANGE_CONFIRMED`.

### 4.4 Timestamped Application Cache Optimization (`AppCacheMaintenanceManager`)

- **Authorized Third-Party Apps**: Validates kiosk policy via `KioskPolicyManager.prepareApprovedAppInfoIntent`, persists the `APP_CACHE_CLEAR_INITIATED` SHA-256 audit row and Room `PENDING_USER_ACTION` row **before** launching Android's per-app App Info screen (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`), and marks the row `FAILED` if the Activity launch fails.
- **Process-Death-Safe Before/After Measurement & Truthful UI Labeling**:
  - Captures `initiatedAtMs`, `utcOffsetMinutes`, and pre-clear `StorageStatsManager.cacheBytes` (API 26+ when `PACKAGE_USAGE_STATS` is granted; `-1L` otherwise).
  - When the operator returns to ShieldKiosk (`MainActivity` `ON_RESUME` → `KioskViewModel.onKioskActivityResumed()`), `completePendingCacheClearIfAny()` reconciles either the in-memory pending session or persisted `PENDING_USER_ACTION` Room rows after process death, records `completedAtMs`, measures post-clear `cacheBytes`, calculates `bytesFreed`, and writes `APP_CACHE_CLEAR_COMPLETED`.
  - Both `KioskDashboardScreen` and `AdminConsoleScreen` use `AppCacheMaintenanceManager.formatCacheMaintenanceStatusLabel`, labeling only verified completed clears as `"Last cache clear"` and labeling pending/failed/cancelled/no-reduction/unverified rows truthfully as maintenance attempts.
- **Self-Cache & OS Storage Cache**: Supports direct cleanup of ShieldKiosk's own non-essential `cacheDir`/`externalCacheDir` temp files (`SELF_CACHE_CLEARED`) while preserving `cacheDir/audit_reports/` (`PdfReportGenerator.AUDIT_REPORTS_CACHE_DIR`), and supports Android 11+ `StorageManager.ACTION_CLEAR_APP_CACHE` (declared with `MANAGE_EXTERNAL_STORAGE` and selected only when `Environment.isExternalStorageManager()` is granted, launching via `ActivityResult` to capture `SYSTEM_CACHE_CONFIRMED` vs `CANCELLED_BY_USER`, otherwise falling back to `Settings.ACTION_INTERNAL_STORAGE_SETTINGS` with pending-until-return lifecycle). All events export in PDF/CSV **Section F** (both native `PdfDocument` and multi-page PDF 1.4 fallback).

### 4.5 Data Usage, Managed Communications & Offline Reporting

- **Mobile & Per-App Data Usage (`DataUsageManager`, `AppDataUsageManager`)**: Tracks cumulative monthly mobile data using decimal GB (`1 GB = 1,000,000,000 B`) with reboot-safe `TrafficStats` delta accounting and `NetworkStatsManager` per-UID breakdowns (when Usage Access is granted), evaluating Warning (80%), Critical (95%), and Exceeded (100%) thresholds alongside explicit hotspot attribution disclosures.
- **Managed Communications Hub (`CommunicationAuditManager`, `CallAudioRouteManager`)**:
  - Classifies destinations (`EMERGENCY`, `DOMESTIC`, `INTERNATIONAL`), enforces IT policies (`allowPhoneCalls`, `allowSmsMessaging`, `allowInternationalCalls`, `allowManualDestinationNumbers`), and logs every outbound attempt in `communication_logs` before launching `ACTION_CALL`/`ACTION_DIAL` or `SmsManager`/`ACTION_SENDTO`.
  - Tracks call lifecycle (`RINGING` / `OFFHOOK` → `CONNECTED`, subsequent `IDLE` → `ENDED` with duration while ignoring Android's initial sticky `CALL_STATE_IDLE`) with per-call max-duration timeouts, bounded 45s pre-dial timeouts, and immediate unstarted-dial cleanup on kiosk return (`cancelUnstartedDialTrackersOnReturn()`), and uses `goAsync()` for SMS Sent/Delivery `BroadcastReceiver` callbacks.
  - Maintains an IT-managed active contact directory (`company_contacts`, filtering `isActive = 1` on lookup) and IT-registered SIM inventory + replacement history (`it_registered_sims`, `sim_replacement_history`).
- **Offline Diagnostic Reports (`PdfReportGenerator`, `CsvReportGenerator`, `NetworkPrintController`, `ReportCategoryPalette`)**:
  - Classifies events into 6 color-coded visual groups (`SECURITY_AND_TAMPER`, `SIM_EVENTS`, `CLOCK_AND_TIMESTAMPS`, `DATA_AND_HOTSPOT`, `DEVICE_AND_BASELINE`, `COMMS_AND_OPERATIONS`).
  - Generates SHA-256-digested multi-page PDF reports (with pure PDF 1.4 fallback if Android's native `PdfDocument` fails) plus companion RFC-4180 CSV reports inside private `cacheDir/audit_reports/` containing Sections A–F (Device/Baseline, SIM Slots, SIM Incidents, Data & App Attribution, Holds/Alerts/Audit Ledger, and Cache Optimization Log), plus dedicated 2-page Device & SIM Inventory reports.
  - Supports SAF file export, `FileProvider` share intents, and Android `PrintManager` Wi-Fi/Mopria printing.

---

## 5. Persistence Layer (`KioskDatabase` — Room Schema v9)

Database file: `shield_kiosk_audit.db` (`allowBackup="false"` in `AndroidManifest.xml` to block unencrypted ADB extraction). All schema upgrades use non-destructive SQL migrations (`MIGRATION_1_2` through `MIGRATION_8_9`).

| # | Table Name | Entity Class | Purpose |
| :--- | :--- | :--- | :--- |
| 1 | `audit_events` | `AuditEventEntity` | Append-only SHA-256 hash-chained audit ledger (`eventUuid` unique). |
| 2 | `policy_config` | `PolicyConfigEntity` | Singleton (`id = 1`) kiosk, POS Shield 3-layer, data threshold, communication, hold, theme, and manual hardware override configuration. |
| 3 | `terms_acknowledgements` | `TermsAcknowledgementEntity` | Timestamped employee consent records per notice version. |
| 4 | `data_usage_snapshots` | `DataUsageSnapshotEntity` | Monthly mobile data samples with boot-session tracking. |
| 5 | `sim_state_snapshots` | `SimStateSnapshotEntity` | Per-slot SIM observations and 7-state classifications. |
| 6 | `security_alerts` | `SecurityAlertEntity` | Active and IT-resolved security/SIM/data/clock alerts linked to audit sequences. |
| 7 | `communication_logs` | `CommunicationAuditEntity` | Non-overwriting outbound call & SMS metadata ledger. |
| 8 | `sim_event_history` | `SimEventHistoryEntity` | Append-only SIM lifecycle & incident history (removals, insertions, replacements, gaps). |
| 9 | `security_holds` | `SecurityHoldEntity` | Persistent IT Security Hold records and release audit decisions. |
| 10 | `data_usage_events` | `DataUsageEventEntity` | Threshold crossings and network/hotspot transition events. |
| 11 | `company_contacts` | `CompanyContactEntity` | IT-managed directory with soft-deactivation (`isActive`). |
| 12 | `it_registered_sims` | `ItSimRegistrationEntity` | IT-verified official company SIM numbers, ICCIDs, carriers, and statuses per slot. |
| 13 | `sim_replacement_history` | `SimReplacementRecordEntity` | Historical record of IT-authorized SIM swaps (old/new numbers, ICCIDs, old status, reason, admin). |
| 14 | `device_baseline` | `DeviceBaselineEntity` | Singleton (`id = 1`) device hardware, clock, timezone, boot count, and SIM baseline. |
| 15 | `app_cache_clear_events` | `AppCacheClearEventEntity` | Timestamped cache-optimization ledger (before/after bytes, bytes freed, method, actor, verification status). |

### SharedPreferences Storage Boundaries
- **Device-Protected Storage (`createDeviceProtectedStorageContext()`, Direct-Boot safe)**:
  - `CrashRecoveryManager` crash timestamps & StrictMode flag.
  - `shield_kiosk_dp_sim_boot` & `shield_baseline_dp_clock_boot` Direct-Boot boot signals (absorbed into CE state after user unlock).
- **Credential-Encrypted Storage (unlocked user)**:
  - `shield_kiosk_admin_vault` (PBKDF2 hashes + Keystore-encrypted metadata & lockout state).
  - `shield_kiosk_shutdown_state`, `shield_baseline_clock_prefs`, `shield_sim_monitor_heartbeat`, `shield_kiosk_persistent_state` (fast terms-version cache).

---

## 6. UI Navigation & Design System

`ShieldKioskRootApp` (`MainActivity.kt`) enforces a deterministic 5-gate screen state machine:

1. **Gate 1 — First-Time Enrollment** (`!isAdminEnrolled`): Enrolls initial IT Admin passphrase and displays the one-time 12-character recovery key.
2. **Gate 2 — Authenticated IT Admin Console** (`isAdminAuthenticated`): 9-tab console (`POS Shield`, `Policy`, `Device & SIM`, `Apps`, `Comms Audit`, `Alerts & SIM`, `Data Usage`, `Reports & Diag`, `Security & Exit`) plus `PdfReportPreviewScreen`.
3. **Gate 2.5 — Active Security Hold** (`currentHold != null && !isDeviceRetired && !isMaintenanceMode`): Full-screen hold gate persisting across restarts until IT releases.
4. **Gate 3 — Mandatory Terms & Privacy Notice** (`!hasAcceptedCurrentTerms`): Uses fast cached terms version + Room confirmation to avoid startup flicker.
5. **Gate 4 — Employee Kiosk Workspace**: `KioskDashboardScreen` (default), `CommunicationsHubScreen`, `SupportDiagnosticsScreen`, and `DocumentCameraAndAudioScreen`.

Visual hierarchy (`ui/theme` + `KioskDesignSystem.kt`) separates actions into three semantic color families with icons and badges:
- **Emerald Green**: Daily utilities (Calls, Messages, Calculator, Calendar, Alarm).
- **Cobalt Blue**: Device functions (Wi-Fi, Mobile Data, Bluetooth, Camera/Docs, Photo Viewer, Mic/Speaker, Airplane Mode, Hotspot).
- **Amber Gold**: IT Admin & POS Shield controls.

---

## 7. Build Stack & Test Suite

- **Toolchain**: Gradle `9.3.1`, Android Gradle Plugin `9.1.1`, Kotlin `2.2.10` (Compose compiler plugin), KSP `2.3.5`, Room `2.7.0`, Compose BOM `2024.09.00`, Robolectric `4.16.1`, `compileSdk = 36.1`, `minSdk = 24`, `targetSdk = 36`, Java 11 bytecode target.
- **Automated Unit & Robolectric/Compose Tests** (`app/src/test/java/com/example/`, 10 test classes / 78 tests):
  - `ExampleUnitTest`: Basic JVM sanity check.
  - `ExampleRobolectricTest`: Auth vault, lockout & key rotation, SHA-256 chain tamper detection, low-storage breaker, reboot-safe data cap, SIM changes, international call guard, crash-loop breaker, PDF export, maintenance & retirement lifecycle.
  - `CoreStabilityAndSimReconciliationTest`: 5-state launcher evaluation, fast terms cache, shutdown snapshot & reboot SIM reconciliation, offline vs powered-on removal.
  - `PosShieldThreeLayerTest`: Independent Layer 1/2/3 combinations, Maintenance Mode preservation, approved app compatibility under LockTask, preflight blocking & audit logging.
  - `SimHoldDataReportStressTest`: 150-alert / 150-SIM-event / 40-snapshot pagination stress test, dual-SIM carrier classification, per-app data attribution & thresholds, Security Hold lifecycle, PDF/CSV bundle generation.
  - `ManagedCommunicationsAndContactsTest`: Contact CRUD, manual-number blocking, sequential multi-entry call/SMS logging, SIM identity vs dialed destination separation, SIM replacement history, audio route unmuting, Communications Hub Compose UI.
  - `DeviceBaselineClockAndPdfTest`: Empty/single/dual-SIM baseline & reboot cycles, clock/timezone classifications, `MIGRATION_7_8`, color palette & PDF/CSV exports, post-reboot `BOOT_COUNT == 0` settling, transient boot SIM recovery, and press-and-hold App Info cache clearing.
  - `ResponsiveLayoutUiTest`: Compact legacy (`Phonemax M10`, `Orange Model X1`) and modern (`Galaxy A23/S24`) breakpoints, touch-target compliance, and long-value stacking invariants.
  - `BootReconciliationCacheAndBugFixesTest`: `SIM_STATE_NOT_READY` empty-slot protection, ICCID/SubID/carrier fluctuation resilience, Case 3 timestamp & duplicate offline alert auto-resolution, Direct-Boot signal absorption, equivalent-offset timezone handling, timestamped before/after cache optimization + `MIGRATION_8_9` + dashboard Clear Cache UI, SIM registration `oldSimStatus`, sticky `CALL_STATE_IDLE` guard, deactivated contact enforcement, and honest PDF/CSV hardware serial reporting.
  - `PrReviewAndV214AuditRegressionTest`: PDF 1.4 fallback Section F & pagination, Room-backed process-death cache-session recovery, persist-before-launch App Info & failure rollback, `audit_reports` preservation, `MANAGE_EXTERNAL_STORAGE` declaration & runtime gate, system storage cache pending/cancel/confirm lifecycle, aborted `ACTION_DIAL` tracker cleanup (return + bounded pre-dial timeout), bounded `settledBackToBaseline` boot-settling window, transient `NOT_READY` → `ABSENT` removal detection, dynamic SIM-slot chip registration lookup, truthful cache maintenance labels & non-silent callbacks on Dashboard/Admin Console, blank `deviceId` hash normalization, fail-closed `MIGRATION_6_7`, `CallAudioRouteManager` exception handling, and `SystemEventBroadcastReceiver` post-`goAsync()` deferral.
