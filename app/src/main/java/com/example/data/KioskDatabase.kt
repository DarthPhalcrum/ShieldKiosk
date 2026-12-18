package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * WHAT THIS CLASS DOES (EXPLAINED FOR A BEGINNER):
 * Creates and manages the single SQLite database (`shield_kiosk_audit.db`) shared by the entire
 * app, and safely upgrades older databases (`MIGRATION_1_2` through `MIGRATION_4_5`) without
 * erasing a single historical audit record!
 */
@Database(
    entities = [
        AuditEventEntity::class,
        PolicyConfigEntity::class,
        TermsAcknowledgementEntity::class,
        DataUsageSnapshotEntity::class,
        SimStateSnapshotEntity::class,
        SecurityAlertEntity::class,
        CommunicationAuditEntity::class,
        SimEventHistoryEntity::class,
        SecurityHoldEntity::class,
        DataUsageEventEntity::class,
        CompanyContactEntity::class,
        ItSimRegistrationEntity::class,
        SimReplacementRecordEntity::class,
        DeviceBaselineEntity::class,
        AppCacheClearEventEntity::class
    ],
    version = KioskDatabase.CURRENT_SCHEMA_VERSION,
    exportSchema = false
)
abstract class KioskDatabase : RoomDatabase() {

    abstract fun kioskDao(): KioskDao

    companion object {
        const val CURRENT_SCHEMA_VERSION = 9
        private const val DATABASE_NAME = "shield_kiosk_audit.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE policy_config ADD COLUMN allowCalculator INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN allowCalendar INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN allowAlarm INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN useDarkTheme INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN isKioskLockActive INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE audit_events ADD COLUMN adminIdentity TEXT NOT NULL DEFAULT 'LEGACY_V2'"
                )
                db.execSQL(
                    "ALTER TABLE audit_events ADD COLUMN eventResult TEXT NOT NULL DEFAULT 'SUCCESS'"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN themeMode TEXT NOT NULL DEFAULT 'DARK'"
                )
                db.execSQL(
                    "UPDATE policy_config SET themeMode = CASE WHEN useDarkTheme = 1 THEN 'DARK' ELSE 'LIGHT' END"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN mobileDataPolicyMode TEXT NOT NULL DEFAULT 'ENABLED'"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN allowMobileDataSettings INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN allowNotificationShade INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN allowInternationalCalls INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN homeCountryDialCode TEXT NOT NULL DEFAULT '+1'"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN isMaintenanceMode INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN isDeviceRetired INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `communication_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `eventUuid` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `simSlot` TEXT NOT NULL,
                        `associatedLineNumber` TEXT NOT NULL,
                        `destinationNumber` TEXT NOT NULL,
                        `communicationType` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `classification` TEXT NOT NULL,
                        `initiatedAtMs` INTEGER NOT NULL,
                        `terminatedAtMs` INTEGER,
                        `durationSeconds` INTEGER NOT NULL,
                        `carrierName` TEXT NOT NULL,
                        `policyOutcome` TEXT NOT NULL,
                        `syncStatus` TEXT NOT NULL,
                        `linkedAuditSequence` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_communication_logs_eventUuid` ON `communication_logs` (`eventUuid`)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN posLayer1DefaultHomeEnabled INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN posLayer2AdminGuardEnabled INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN posLayer3LockTaskEnabled INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN kioskOperatingState TEXT NOT NULL DEFAULT 'NORMAL_KIOSK_MODE'"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN lastPolicyAppliedAtMs INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE policy_config ADD COLUMN lastKnownGoodLayersCsv TEXT NOT NULL DEFAULT '1,1,0'"
                )
                db.execSQL(
                    """
                    UPDATE policy_config SET
                        posLayer1DefaultHomeEnabled = CASE WHEN isDeviceRetired = 1 THEN 0 ELSE isKioskLockActive END,
                        posLayer2AdminGuardEnabled = CASE WHEN isDeviceRetired = 1 THEN 0 ELSE 1 END,
                        posLayer3LockTaskEnabled = 0,
                        kioskOperatingState = CASE
                            WHEN isDeviceRetired = 1 THEN 'DEVICE_RETIREMENT_MODE'
                            WHEN isMaintenanceMode = 1 THEN 'MAINTENANCE_MODE'
                            ELSE 'NORMAL_KIOSK_MODE'
                        END
                    """.trimIndent()
                )
            }
        }

        /**
         * Non-destructive upgrade from v4 to v5:
         * Adds SIM hardware diagnostics columns, configurable Security Hold & Critical Data policy
         * switches (all holds OFF by default), `sim_event_history`, `security_holds`, and
         * `data_usage_events` while preserving 100% of existing audit, policy, and app records.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. PolicyConfigEntity columns
                db.execSQL("ALTER TABLE policy_config ADD COLUMN criticalDataPercent INTEGER NOT NULL DEFAULT 95")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN alertOnDataThreshold INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN holdOnSimRemoval INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN holdOnSimReplacement INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN holdOnDataThreshold INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN holdOnUnapprovedApp INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN holdOnOtherSecurityEvents INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN itSupportContactLabel TEXT NOT NULL DEFAULT 'Contact Corporate IT Desk'")

                // 2. SimStateSnapshotEntity columns
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN slotAvailability TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN telecomProviderCategory TEXT NOT NULL DEFAULT 'Unknown'")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN networkOperatorName TEXT NOT NULL DEFAULT 'Unavailable'")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN operatorMccMnc TEXT NOT NULL DEFAULT 'Unavailable'")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN networkRegistrationState TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN statusSeverity TEXT NOT NULL DEFAULT 'GREY'")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN retrievedFieldsCsv TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN unavailableFieldsCsv TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sim_state_snapshots ADD COLUMN lastStateChangeAtMs INTEGER NOT NULL DEFAULT 0")

                // 3. SimEventHistoryEntity
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sim_event_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `eventUuid` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `slotIndex` INTEGER NOT NULL,
                        `slotLabel` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `previousSimIdentity` TEXT NOT NULL,
                        `newSimIdentity` TEXT NOT NULL,
                        `previousProvider` TEXT NOT NULL,
                        `newProvider` TEXT NOT NULL,
                        `previousPhoneNumber` TEXT NOT NULL,
                        `newPhoneNumber` TEXT NOT NULL,
                        `occurredAtMs` INTEGER NOT NULL,
                        `detectionMethod` TEXT NOT NULL,
                        `confidenceLevel` TEXT NOT NULL,
                        `summaryDetails` TEXT NOT NULL,
                        `isReviewedByIt` INTEGER NOT NULL,
                        `reviewedByAdmin` TEXT,
                        `reviewedAtMs` INTEGER,
                        `reviewNotes` TEXT,
                        `linkedAuditSequence` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_sim_event_history_eventUuid` ON `sim_event_history` (`eventUuid`)"
                )

                // 4. SecurityHoldEntity
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `security_holds` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `holdUuid` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `triggerEventType` TEXT NOT NULL,
                        `publicReasonHeadline` TEXT NOT NULL,
                        `simSlotLabel` TEXT NOT NULL,
                        `internalIncidentDetails` TEXT NOT NULL,
                        `triggeredAtMs` INTEGER NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `sourceAuditSequence` INTEGER NOT NULL,
                        `releasedAtMs` INTEGER,
                        `releasedByAdmin` TEXT,
                        `releaseDecision` TEXT,
                        `releaseComments` TEXT,
                        `releaseAuditSequence` INTEGER
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_security_holds_holdUuid` ON `security_holds` (`holdUuid`)"
                )

                // 5. DataUsageEventEntity
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `data_usage_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `eventUuid` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `packageNameOrBucket` TEXT NOT NULL,
                        `appDisplayName` TEXT NOT NULL,
                        `mobileRxBytes` INTEGER NOT NULL,
                        `mobileTxBytes` INTEGER NOT NULL,
                        `wifiTotalBytes` INTEGER NOT NULL,
                        `simSlotOrScope` TEXT NOT NULL,
                        `networkTypeLabel` TEXT NOT NULL,
                        `recordedAtMs` INTEGER NOT NULL,
                        `summary` TEXT NOT NULL,
                        `linkedAuditSequence` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_data_usage_events_eventUuid` ON `data_usage_events` (`eventUuid`)"
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Expand communication_logs with rich audit fields
                db.execSQL("ALTER TABLE communication_logs ADD COLUMN contactName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE communication_logs ADD COLUMN initiationResult TEXT NOT NULL DEFAULT 'INITIATED'")
                db.execSQL("ALTER TABLE communication_logs ADD COLUMN callOutcome TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE communication_logs ADD COLUMN submissionResult TEXT NOT NULL DEFAULT 'SUBMITTED'")
                db.execSQL("ALTER TABLE communication_logs ADD COLUMN deliveryResult TEXT NOT NULL DEFAULT 'DELIVERY_UNAVAILABLE'")
                db.execSQL("ALTER TABLE communication_logs ADD COLUMN failureReason TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE communication_logs ADD COLUMN confirmationAtMs INTEGER")

                db.execSQL("CREATE INDEX IF NOT EXISTS `index_communication_logs_initiatedAtMs` ON `communication_logs` (`initiatedAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_communication_logs_destinationNumber` ON `communication_logs` (`destinationNumber`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_communication_logs_communicationType` ON `communication_logs` (`communicationType`)")

                // 2. Create company_contacts table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `company_contacts` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `contactUuid` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `primaryNumber` TEXT NOT NULL,
                        `secondaryNumber` TEXT NOT NULL DEFAULT '',
                        `category` TEXT NOT NULL DEFAULT 'General',
                        `departmentOrRole` TEXT NOT NULL DEFAULT '',
                        `notes` TEXT NOT NULL DEFAULT '',
                        `isActive` INTEGER NOT NULL DEFAULT 1,
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        `createdByAdmin` TEXT NOT NULL DEFAULT 'IT_ADMIN',
                        `updatedByAdmin` TEXT NOT NULL DEFAULT 'IT_ADMIN'
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_company_contacts_contactUuid` ON `company_contacts` (`contactUuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_company_contacts_primaryNumber` ON `company_contacts` (`primaryNumber`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_company_contacts_displayName` ON `company_contacts` (`displayName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_company_contacts_category` ON `company_contacts` (`category`)")

                // 3. Create it_registered_sims table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `it_registered_sims` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `slotIndex` INTEGER NOT NULL,
                        `slotLabel` TEXT NOT NULL,
                        `registeredNumber` TEXT NOT NULL,
                        `registeredByAdmin` TEXT NOT NULL,
                        `registeredAtMs` INTEGER NOT NULL,
                        `verificationStatus` TEXT NOT NULL DEFAULT 'VERIFIED_BY_IT',
                        `lastVerifiedAtMs` INTEGER NOT NULL,
                        `notes` TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_it_registered_sims_slotIndex` ON `it_registered_sims` (`slotIndex`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Add manual destination policy & manual device serial/asset overrides to policy_config
                // Fail-closed (0 = false) on v6->v7 upgrades so existing kiosks do not silently open freeform dialing
                db.execSQL("ALTER TABLE policy_config ADD COLUMN allowManualDestinationNumbers INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN manualDeviceSerial TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE policy_config ADD COLUMN manualAssetTag TEXT NOT NULL DEFAULT ''")

                // 2. Expand it_registered_sims with iccid, carrier and status
                db.execSQL("ALTER TABLE it_registered_sims ADD COLUMN iccid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE it_registered_sims ADD COLUMN carrier TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE it_registered_sims ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'")

                // 3. Create sim_replacement_history table
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sim_replacement_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `replacementUuid` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `slotIndex` INTEGER NOT NULL,
                        `slotLabel` TEXT NOT NULL,
                        `oldPhoneNumber` TEXT NOT NULL,
                        `oldIccid` TEXT NOT NULL,
                        `oldCarrier` TEXT NOT NULL,
                        `oldSimStatus` TEXT NOT NULL,
                        `newPhoneNumber` TEXT NOT NULL,
                        `newIccid` TEXT NOT NULL,
                        `newCarrier` TEXT NOT NULL,
                        `reason` TEXT NOT NULL,
                        `adminIdentity` TEXT NOT NULL,
                        `replacedAtMs` INTEGER NOT NULL,
                        `notes` TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sim_replacement_history_replacementUuid` ON `sim_replacement_history` (`replacementUuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sim_replacement_history_slotIndex` ON `sim_replacement_history` (`slotIndex`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sim_replacement_history_replacedAtMs` ON `sim_replacement_history` (`replacedAtMs`)")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE audit_events ADD COLUMN eventCategory TEXT NOT NULL DEFAULT 'OPERATIONAL'"
                )
                db.execSQL(
                    "ALTER TABLE audit_events ADD COLUMN previousState TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE audit_events ADD COLUMN currentState TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE audit_events ADD COLUMN lastKnownValidAtMs INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE audit_events ADD COLUMN confidenceStatus TEXT NOT NULL DEFAULT 'CONFIRMED'"
                )
                db.execSQL(
                    "ALTER TABLE sim_state_snapshots ADD COLUMN slotStateClassification TEXT NOT NULL DEFAULT 'UNKNOWN'"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `device_baseline` (
                        `id` INTEGER NOT NULL,
                        `baselineStatus` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `manufacturer` TEXT NOT NULL,
                        `model` TEXT NOT NULL,
                        `androidVersion` TEXT NOT NULL,
                        `sdkInt` INTEGER NOT NULL,
                        `baselineCreatedAtMs` INTEGER NOT NULL,
                        `baselineWallTimeMs` INTEGER NOT NULL,
                        `baselineElapsedRealtimeMs` INTEGER NOT NULL,
                        `baselineTimezoneId` TEXT NOT NULL,
                        `baselineAutoTimeEnabled` INTEGER NOT NULL,
                        `baselineAutoTimeZoneEnabled` INTEGER NOT NULL,
                        `expectedSimSlotCount` INTEGER NOT NULL,
                        `simSlotsBaselineSummary` TEXT NOT NULL,
                        `lastBootCount` INTEGER NOT NULL,
                        `lastBootAtMs` INTEGER NOT NULL,
                        `lastShutdownAtMs` INTEGER NOT NULL,
                        `lastReconciledAtMs` INTEGER NOT NULL,
                        `lastReconciledElapsedMs` INTEGER NOT NULL,
                        `lastReconciledTimezoneId` TEXT NOT NULL,
                        `lastClockStatus` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_cache_clear_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `eventUuid` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `appDisplayName` TEXT NOT NULL,
                        `initiatedAtMs` INTEGER NOT NULL,
                        `completedAtMs` INTEGER NOT NULL DEFAULT 0,
                        `utcOffsetMinutes` INTEGER NOT NULL DEFAULT 0,
                        `method` TEXT NOT NULL,
                        `actorIdentity` TEXT NOT NULL DEFAULT 'EMPLOYEE_USER',
                        `cacheBytesBefore` INTEGER NOT NULL DEFAULT -1,
                        `cacheBytesAfter` INTEGER NOT NULL DEFAULT -1,
                        `bytesFreed` INTEGER NOT NULL DEFAULT 0,
                        `verificationStatus` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `linkedAuditSequence` INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_app_cache_clear_events_eventUuid` ON `app_cache_clear_events` (`eventUuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_app_cache_clear_events_packageName` ON `app_cache_clear_events` (`packageName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_app_cache_clear_events_initiatedAtMs` ON `app_cache_clear_events` (`initiatedAtMs`)")
            }
        }

        @Volatile
        private var INSTANCE: KioskDatabase? = null

        fun getInstance(context: Context): KioskDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KioskDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
