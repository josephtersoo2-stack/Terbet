package com.terbet.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyProperties
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.database.TerBetDatabaseSeeder
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.security.AuthSessionSnapshot
import com.terbet.core.security.BiometricAvailability
import com.terbet.core.security.DataStorePinStorage
import com.terbet.core.security.DatabasePassphraseProvider
import com.terbet.core.security.KeystoreCryptoManager
import com.terbet.core.security.LockState
import com.terbet.core.security.PinSecurityManager
import com.terbet.core.security.TokenVault
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppLaunchAndMigrationTest {

    companion object {
        private val keystoreKeys = ConcurrentHashMap<String, Key>()

        @JvmStatic
        @BeforeClass
        fun registerTestAndroidKeyStore() {
            TerBetApplication.useInMemoryDatabaseForTest = true
            if (Security.getProvider("AndroidKeyStore") == null) {
                Security.insertProviderAt(TestAndroidKeyStoreProvider(), 1)
            }
        }

        @JvmStatic
        @AfterClass
        fun resetTestFlags() {
            TerBetApplication.useInMemoryDatabaseForTest = false
            keystoreKeys.clear()
        }

        private class TestAndroidKeyStoreProvider :
            Provider("AndroidKeyStore", 1.0, "Test-only Robolectric AndroidKeyStore") {
            init {
                put("KeyStore.AndroidKeyStore", TestKeyStoreSpi::class.java.name)
                put("KeyGenerator.AES", TestAesKeyGeneratorSpi::class.java.name)
            }
        }

        class TestKeyStoreSpi : KeyStoreSpi() {
            override fun engineGetKey(alias: String, password: CharArray?): Key? = keystoreKeys[alias]
            override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
            override fun engineGetCertificate(alias: String): Certificate? = null
            override fun engineGetCreationDate(alias: String): Date? = Date()
            override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) {
                keystoreKeys[alias] = key
            }
            override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) {
                keystoreKeys[alias] = SecretKeySpec(key, "AES")
            }
            override fun engineSetCertificateEntry(alias: String, cert: Certificate) = Unit
            override fun engineDeleteEntry(alias: String) { keystoreKeys.remove(alias) }
            override fun engineAliases(): Enumeration<String> = Collections.enumeration(keystoreKeys.keys.toList())
            override fun engineContainsAlias(alias: String): Boolean = keystoreKeys.containsKey(alias)
            override fun engineSize(): Int = keystoreKeys.size
            override fun engineIsKeyEntry(alias: String): Boolean = keystoreKeys.containsKey(alias)
            override fun engineIsCertificateEntry(alias: String): Boolean = false
            override fun engineGetCertificateAlias(cert: Certificate): String? = null
            override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
            override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        }

        class TestAesKeyGeneratorSpi : KeyGeneratorSpi() {
            private var alias: String = KeystoreCryptoManager.DB_MASTER_KEY_ALIAS
            override fun engineInit(random: java.security.SecureRandom?) = Unit
            override fun engineInit(params: AlgorithmParameterSpec?, random: java.security.SecureRandom?) {
                if (params is android.security.keystore.KeyGenParameterSpec) {
                    alias = params.keystoreAlias
                }
            }
            override fun engineInit(keysize: Int, random: java.security.SecureRandom?) = Unit
            override fun engineGenerateKey(): SecretKey {
                val raw = ByteArray(32) { idx -> (idx + 17).toByte() }
                val key = SecretKeySpec(raw, KeyProperties.KEY_ALGORITHM_AES)
                keystoreKeys[alias] = key
                return key
            }
        }
    }

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as? TerBetApplication
        app?.shutdownForTest()
    }

    @Test(timeout = 15_000L)
    fun coldStartMainActivityWithRealApplicationDoesNotCrash() {
        // Use create().start().resume() without visible() so Compose infinite marquee/shimmer transitions
        // don't spin Robolectric's paused Choreographer loop forever.
        val controller = Robolectric.buildActivity(MainActivity::class.java)
            .create()
            .start()
            .postCreate(null)
            .resume()
        val activity = controller.get()
        assertNotNull(activity)
        controller.pause().stop().destroy()
    }

    @Test(timeout = 15_000L)
    fun coldStartAuthenticatedWithSavedTabsAndPinLockDoesNotCrash() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as TerBetApplication
        val prefsRepo = app.container.preferencesRepository
        app.container.tokenVault.saveLoginSession(
            accessToken = "test_access_token",
            refreshToken = "test_refresh_token",
            offlineEntitlementToken = "",
            session = AuthSessionSnapshot(
                userId = 42L,
                username = "terbet_tester",
                userEmail = "tester@terbet.app",
                planName = "Pro",
                subscriptionStatus = "ACTIVE",
                isEntitled = true
            )
        )
        PinSecurityManager(DataStorePinStorage(prefsRepo)).setPin("1234")
        prefsRepo.setBiometricEnabled(true)

        TerBetDatabaseSeeder.seedIfEmpty(app.container.database)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(app.container.database)

        app.container.appLockCoordinator.onStart(ProcessLifecycleOwner.get())

        val controller = Robolectric.buildActivity(MainActivity::class.java)
            .create()
            .start()
            .postCreate(null)
            .resume()
        val activity = controller.get()
        assertNotNull(activity)

        // Reset lock/pin flags cleanly so subsequent Robolectric tests sharing JVM DataStore start unlocked
        app.container.appLockCoordinator.unlock()
        prefsRepo.clearPinCredential()
        app.container.tokenVault.clearSession()
        controller.pause().stop().destroy()
    }

    @Test(timeout = 15_000L)
    fun corruptedKeystoreMasterKeyRecoversAndReEncrypts() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Inject a broken non-AES key under the DB master alias to simulate OEM keystore corruption
        keystoreKeys[KeystoreCryptoManager.DB_MASTER_KEY_ALIAS] = SecretKeySpec(byteArrayOf(1, 2, 3), "HmacSHA256")

        val crypto = KeystoreCryptoManager()
        val encrypted = crypto.encryptWithMasterKey("terbet-passphrase".encodeToByteArray())
        val decrypted = crypto.decryptWithMasterKey(encrypted).decodeToString()
        assertEquals("terbet-passphrase", decrypted)

        val provider = DatabasePassphraseProvider(AppPreferencesRepository(context), crypto)
        val passphrase = provider.getOrCreatePassphrase()
        assertEquals(32, passphrase.size)
        provider.zeroOut(passphrase)
    }

    @Test(timeout = 15_000L)
    fun corruptedDataStoreRecoversToSafeDefaultsWithoutCrash() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val corruptFile = File(context.cacheDir, "corrupt_terbet_prefs.preferences_pb")
        corruptFile.writeBytes(byteArrayOf(0x00, 0xFF.toByte(), 0x13, 0x37, 0x42))

        val handler = ReplaceFileCorruptionHandler { emptyPreferences() }
        val store = PreferenceDataStoreFactory.create(
            corruptionHandler = handler,
            produceFile = { corruptFile }
        )
        val prefs = store.data.first()
        assertEquals(null, prefs[stringPreferencesKey("theme_mode")])
        val emptySnapshot = handler.handleCorruption(CorruptionException("Corrupt protobuf"))
        assertTrue(emptySnapshot.asMap().isEmpty())
        corruptFile.delete()
    }

    @Test(timeout = 15_000L)
    fun systemHealthAndBiometricChecksNeverThrow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as TerBetApplication
        val health = app.container.systemHealthManager.checkHealth()
        assertTrue(health.deviceManufacturer.isNotBlank())
        val biometric = app.container.biometricAuthManager.checkAvailability()
        assertTrue(
            biometric == BiometricAvailability.Available ||
                biometric == BiometricAvailability.NotEnrolled ||
                biometric == BiometricAvailability.Unavailable
        )
    }

    @Test
    fun migrateDatabaseV6ToV7MatchesSchemaAndSeedsDefaults() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "test_migration_v6_v7.db")
        if (dbFile.exists()) dbFile.delete()

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqlite ->
            createV6Schema(sqlite, includeSomeV7Columns = false)
        }

        val migrated = Room.databaseBuilder(
            context,
            TerBetDatabase::class.java,
            dbFile.absolutePath
        )
            .addMigrations(
                TerBetDatabase.MIGRATION_2_3,
                TerBetDatabase.MIGRATION_3_4,
                TerBetDatabase.MIGRATION_4_5,
                TerBetDatabase.MIGRATION_5_6,
                TerBetDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()

        val cfg = migrated.orchestratorConfigDao().getConfig()
        assertNotNull(cfg)
        assertEquals("PARALLEL_PER_WALLET", cfg!!.arbitrationMode)
        assertTrue(migrated.sportsbookDao().count() >= 2)
        TerBetDatabaseSeeder.seedIfEmpty(migrated)
        migrated.close()
        dbFile.delete()
    }

    @Test
    fun migrateDatabaseV6ToV7IsIdempotentWhenPartialColumnsExist() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "test_migration_v6_v7_partial.db")
        if (dbFile.exists()) dbFile.delete()

        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqlite ->
            createV6Schema(sqlite, includeSomeV7Columns = true)
        }

        val migrated = Room.databaseBuilder(
            context,
            TerBetDatabase::class.java,
            dbFile.absolutePath
        )
            .addMigrations(
                TerBetDatabase.MIGRATION_2_3,
                TerBetDatabase.MIGRATION_3_4,
                TerBetDatabase.MIGRATION_4_5,
                TerBetDatabase.MIGRATION_5_6,
                TerBetDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()

        val cfg = migrated.orchestratorConfigDao().getConfig()
        assertNotNull(cfg)
        assertEquals("PARALLEL_PER_WALLET", cfg!!.arbitrationMode)
        migrated.close()
        dbFile.delete()
    }

    private fun createV6Schema(sqlite: SQLiteDatabase, includeSomeV7Columns: Boolean) {
        sqlite.execSQL("PRAGMA user_version = 6")
        val stratExtra = if (includeSomeV7Columns) {
            ", `progression_mode` TEXT NOT NULL DEFAULT 'UNIFORM_MULTIPLIER', `cold_pause_enabled` INTEGER NOT NULL DEFAULT 1"
        } else ""
        sqlite.execSQL(
            """
            CREATE TABLE `strategies` (
                `id` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL,
                `target_odds` REAL NOT NULL, `wait_below_odds` REAL NOT NULL,
                `consecutive_rounds` INTEGER NOT NULL, `loss_cooldown_rounds` INTEGER NOT NULL,
                `skip_instant_crash` INTEGER NOT NULL, `base_stake` REAL NOT NULL,
                `loss_multiplier` REAL NOT NULL, `max_steps` INTEGER NOT NULL,
                `panel_assignment` TEXT NOT NULL, `take_profit` REAL NOT NULL,
                `stop_loss` REAL NOT NULL, `custom_ladder_json` TEXT, `extra_config_json` TEXT,
                `is_template` INTEGER NOT NULL, `synced_to_cloud` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL$stratExtra, PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        val targetsExtra = if (includeSomeV7Columns) {
            ", `slice_lock_enabled` INTEGER NOT NULL DEFAULT 1"
        } else ""
        sqlite.execSQL(
            """
            CREATE TABLE `targets` (
                `id` TEXT NOT NULL, `title` TEXT NOT NULL, `timeframe` TEXT NOT NULL,
                `strategy_id` TEXT, `target_amount` REAL NOT NULL,
                `current_amount` REAL NOT NULL, `global_stop_loss` REAL NOT NULL,
                `start_time` INTEGER NOT NULL, `end_time` INTEGER NOT NULL,
                `status` TEXT NOT NULL, `synced_to_cloud` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL$targetsExtra, PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        val splitsExtra = if (includeSomeV7Columns) {
            ", `reference_wallet` REAL NOT NULL DEFAULT 50000.0"
        } else ""
        sqlite.execSQL(
            """
            CREATE TABLE `target_splits` (
                `id` TEXT NOT NULL, `target_id` TEXT NOT NULL, `provider_id` TEXT NOT NULL,
                `game_id` TEXT NOT NULL, `allocated_amount` REAL NOT NULL,
                `current_amount` REAL NOT NULL, `strategy_id` TEXT NOT NULL,
                `status` TEXT NOT NULL, `auto_lock_on_hit` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL$splitsExtra, PRIMARY KEY(`id`),
                FOREIGN KEY(`target_id`) REFERENCES `targets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(`strategy_id`) REFERENCES `strategies`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT
            )
            """.trimIndent()
        )
        sqlite.execSQL("CREATE INDEX `idx_target_splits_target_id` ON `target_splits` (`target_id`)")
        sqlite.execSQL("CREATE INDEX `idx_target_splits_strategy_id` ON `target_splits` (`strategy_id`)")
        sqlite.execSQL(
            """
            CREATE TABLE `browser_tabs` (
                `tab_id` TEXT NOT NULL, `provider_id` TEXT NOT NULL, `game_id` TEXT NOT NULL,
                `title` TEXT NOT NULL, `current_url` TEXT NOT NULL, `iframe_url` TEXT,
                `sort_order` INTEGER NOT NULL, `is_active_tab` INTEGER NOT NULL,
                `execution_mode` TEXT NOT NULL, `updated_at` INTEGER NOT NULL,
                PRIMARY KEY(`tab_id`)
            )
            """.trimIndent()
        )
        val runtimeExtra = if (includeSomeV7Columns) {
            ", `tab_state` TEXT NOT NULL DEFAULT 'IDLE'"
        } else ""
        sqlite.execSQL(
            """
            CREATE TABLE `bot_runtime_state` (
                `tab_id` TEXT NOT NULL, `provider_id` TEXT NOT NULL, `game_id` TEXT NOT NULL,
                `strategy_id` TEXT NOT NULL, `target_split_id` TEXT,
                `current_step` INTEGER NOT NULL, `current_stake` REAL NOT NULL,
                `trigger_streak_count` INTEGER NOT NULL, `cooldown_remaining` INTEGER NOT NULL,
                `recent_multipliers_json` TEXT NOT NULL, `session_profit` REAL NOT NULL,
                `session_max_drawdown` REAL NOT NULL, `deepest_step_reached` INTEGER NOT NULL,
                `is_running` INTEGER NOT NULL, `needs_resume_confirmation` INTEGER NOT NULL,
                `last_known_balance` REAL NOT NULL, `updated_at` INTEGER NOT NULL$runtimeExtra,
                PRIMARY KEY(`tab_id`),
                FOREIGN KEY(`tab_id`) REFERENCES `browser_tabs`(`tab_id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(`strategy_id`) REFERENCES `strategies`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
                FOREIGN KEY(`target_split_id`) REFERENCES `target_splits`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
            )
            """.trimIndent()
        )
        sqlite.execSQL("CREATE INDEX `idx_runtime_strategy_id` ON `bot_runtime_state` (`strategy_id`)")
        sqlite.execSQL("CREATE INDEX `idx_runtime_split_id` ON `bot_runtime_state` (`target_split_id`)")
        sqlite.execSQL(
            """
            CREATE TABLE `in_flight_bet_journal` (
                `bet_id` TEXT NOT NULL, `tab_id` TEXT NOT NULL, `round_timestamp` INTEGER NOT NULL,
                `stake` REAL NOT NULL, `target_odds` REAL NOT NULL, `panel` INTEGER NOT NULL,
                `balance_before` REAL NOT NULL, `execution_mode` TEXT NOT NULL,
                `status` TEXT NOT NULL, `resolved_at` INTEGER, PRIMARY KEY(`bet_id`),
                FOREIGN KEY(`tab_id`) REFERENCES `bot_runtime_state`(`tab_id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        sqlite.execSQL("CREATE INDEX `idx_inflight_tab_status` ON `in_flight_bet_journal` (`tab_id`, `status`)")
        sqlite.execSQL(
            """
            CREATE TABLE `bet_ledger` (
                `id` TEXT NOT NULL, `tab_id` TEXT NOT NULL, `provider_id` TEXT NOT NULL,
                `game_id` TEXT NOT NULL, `strategy_id` TEXT NOT NULL, `strategy_name` TEXT NOT NULL,
                `target_split_id` TEXT, `execution_mode` TEXT NOT NULL, `timestamp` INTEGER NOT NULL,
                `stake` REAL NOT NULL, `target_odds` REAL NOT NULL, `crash_multiplier` REAL NOT NULL,
                `result` TEXT NOT NULL, `pnl` REAL NOT NULL, `balance_after` REAL NOT NULL,
                `martingale_step` INTEGER NOT NULL, `synced_to_cloud` INTEGER NOT NULL, PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        sqlite.execSQL("CREATE INDEX `idx_ledger_timestamp` ON `bet_ledger` (`timestamp`)")
        sqlite.execSQL("CREATE INDEX `idx_ledger_synced` ON `bet_ledger` (`synced_to_cloud`)")
        sqlite.execSQL("CREATE INDEX `idx_ledger_provider_game` ON `bet_ledger` (`provider_id`, `game_id`)")
        sqlite.execSQL(
            """
            CREATE TABLE `sportsbook_sites` (
                `provider_id` TEXT NOT NULL, `display_name` TEXT NOT NULL, `base_url` TEXT NOT NULL,
                `logo_key` TEXT NOT NULL, `is_custom` INTEGER NOT NULL, `sort_order` INTEGER NOT NULL,
                `is_enabled` INTEGER NOT NULL, PRIMARY KEY(`provider_id`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE `ota_selector_cache` (
                `config_version` TEXT NOT NULL, `sha256_hash` TEXT NOT NULL, `payload_json` TEXT NOT NULL,
                `fetched_at` INTEGER NOT NULL, `is_active` INTEGER NOT NULL, PRIMARY KEY(`config_version`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE `dom_lobby_fingerprints` (
                `provider_id` TEXT NOT NULL, `game_id` TEXT NOT NULL, `lobby_url_pattern` TEXT NOT NULL,
                `css_selector` TEXT NOT NULL, `text_match` TEXT NOT NULL, `success_count` INTEGER NOT NULL,
                `last_verified_at` INTEGER NOT NULL, PRIMARY KEY(`provider_id`, `game_id`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE `saved_logins` (
                `id` TEXT NOT NULL, `provider_id` TEXT NOT NULL, `domain` TEXT NOT NULL,
                `label` TEXT NOT NULL, `username` TEXT NOT NULL, `password_ct` TEXT NOT NULL,
                `password_iv` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        sqlite.execSQL("CREATE INDEX `idx_saved_logins_domain` ON `saved_logins` (`domain`)")
        sqlite.execSQL("CREATE UNIQUE INDEX `idx_saved_logins_domain_user` ON `saved_logins` (`domain`, `username`)")
    }
}
