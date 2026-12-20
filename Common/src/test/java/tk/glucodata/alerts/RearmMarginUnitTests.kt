package tk.glucodata.alerts

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tk.glucodata.Applic
import tk.glucodata.Log
import tk.glucodata.WearAlertConfigSyncTests
import tk.glucodata.resetAlertRepositoryFlags

/**
 * B1: the rearm margin is stored canonically in mg/dL and converted to display
 * units on read, with a one-time legacy migration and a plausibility clamp, so
 * a margin written in mg/dL can never become a 10 mmol/L hysteresis after a
 * unit switch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = RearmMarginUnitTests.TestApplication::class,
    shadows = [WearAlertConfigSyncTests.NativeAlarmSink::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RearmMarginUnitTests {

    class TestApplication : Applic() {
        override fun onCreate() {}
    }

    private var savedUnit = 0

    @Before
    fun setup() {
        val app = ApplicationProvider.getApplicationContext<TestApplication>()
        Applic.app = app
        savedUnit = Applic.unit
        Applic.unit = 1
        Log.doLog = false
        WearAlertConfigSyncTests.NativeAlarmSink.reset()
        alertPrefs().edit().clear().commit()
        resetAlertRepositoryFlags()
    }

    @After
    fun tearDown() {
        Applic.unit = savedUnit
        alertPrefs().edit().clear().commit()
        resetAlertRepositoryFlags()
    }

    private fun alertPrefs(): SharedPreferences =
        Applic.app.getSharedPreferences("tk.glucodata.alerts", Context.MODE_PRIVATE)

    private fun loadedMargin(type: AlertType): Float =
        AlertRepository.loadConfig(type).rearmMargin
            ?: error("rearmMargin unexpectedly null for $type")

    private fun seedRawRearmMargin(type: AlertType, value: Float) {
        alertPrefs().edit().putFloat("alert_${type.id}_rearmMargin", value).commit()
    }

    private fun persistedMargin(type: AlertType): Float =
        alertPrefs().getFloat("alert_${type.id}_rearmMargin", Float.NaN)

    private companion object {
        const val REARM_MARGIN_MIGRATION_KEY = "alert_rearm_margin_unit_v1"
    }

    // ------------------------------------------------------------ repository

    @Test
    fun marginSavedInMgDlReadsBackAsSamePhysicalMarginInMmolAndBack() {
        Applic.unit = 0
        val config = AlertDefaults.defaultConfig(AlertType.VERY_LOW, isMmol = false).copy(
            enabled = true,
            threshold = 58f,
            rearmMargin = 10f,
        )
        AlertRepository.saveConfig(config)
        // Canonical store: written in mg/dL.
        assertEquals(10f, persistedMargin(AlertType.VERY_LOW), 0.01f)

        Applic.unit = 1
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.05f)

        Applic.unit = 0
        // Back in mg/dL the same physical margin reads ~10 again (tolerance
        // covers a migration re-persist of 0.6 mmol -> ~10.8 mg/dL).
        assertEquals(10f, loadedMargin(AlertType.VERY_LOW), 1.0f)
    }

    @Test
    fun marginSavedInMmolModeIsStoredCanonicallyInMgDl() {
        Applic.unit = 1
        val config = AlertDefaults.defaultConfig(AlertType.VERY_LOW, isMmol = true).copy(
            enabled = true,
            rearmMargin = 0.6f,
        )
        AlertRepository.saveConfig(config)
        // Canonical store: 0.6 mmol/L == 0.6 * 18.0182 mg/dL.
        assertEquals(0.6f * 18.0182f, persistedMargin(AlertType.VERY_LOW), 0.5f)

        // Read back in mmol/L: the same physical margin survives a save/load cycle.
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.05f)

        // And in mg/dL mode the same physical margin reads ~10.8 mg/dL.
        Applic.unit = 0
        assertEquals(0.6f * 18.0182f, loadedMargin(AlertType.VERY_LOW), 0.5f)
    }

    @Test
    fun legacyMgDlMarginInMmolModeIsMigratedToCanonicalMgDl() {
        Applic.unit = 1
        seedRawRearmMargin(AlertType.VERY_LOW, 10.0f)

        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.05f)
        // Re-persisted canonically in mg/dL: 0.6 mmol * 18.0182 ~= 10.8.
        assertEquals(10.8f, persistedMargin(AlertType.VERY_LOW), 0.5f)
        assertTrue(alertPrefs().getBoolean(REARM_MARGIN_MIGRATION_KEY, false))

        // One-time only: a fresh in-memory flag must not convert again, the
        // persisted migration key alone guards the canonical value.
        resetAlertRepositoryFlags()
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.05f)
        assertEquals(10.8f, persistedMargin(AlertType.VERY_LOW), 0.5f)
    }

    @Test
    fun legacyMgDlMarginInMgDlModeIsLeftAlone() {
        Applic.unit = 0
        seedRawRearmMargin(AlertType.VERY_LOW, 10.0f)

        assertEquals(10.0f, loadedMargin(AlertType.VERY_LOW), 0.01f)
        assertEquals(10.0f, persistedMargin(AlertType.VERY_LOW), 0.01f)
    }

    @Test
    fun legacyMmolMarginInMmolModeSurvivesMigration() {
        Applic.unit = 1
        seedRawRearmMargin(AlertType.VERY_LOW, 0.6f)

        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.05f)

        // Still the same physical margin after a fresh process-style reload
        // (in-memory flag reset, migration key persists).
        resetAlertRepositoryFlags()
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.05f)
    }

    @Test
    fun implausibleCanonicalMarginInMmolModeFallsBackToUnitDefault() {
        Applic.unit = 1
        // 180 mg/dL canonical (= 10 mmol) survived migration; the read clamp
        // must ignore it instead of re-arming with a 10 mmol hysteresis.
        seedRawRearmMargin(AlertType.VERY_LOW, 180f)
        alertPrefs().edit().putBoolean(REARM_MARGIN_MIGRATION_KEY, true).commit()

        assertEquals(
            AlertDefaults.THRESHOLD_REARM_MARGIN_MMOL,
            loadedMargin(AlertType.VERY_LOW),
            0.001f,
        )
    }

    @Test
    fun implausibleCanonicalMarginInMgDlModeFallsBackToUnitDefault() {
        Applic.unit = 0
        seedRawRearmMargin(AlertType.VERY_LOW, 180f)
        alertPrefs().edit().putBoolean(REARM_MARGIN_MIGRATION_KEY, true).commit()

        assertEquals(
            AlertDefaults.THRESHOLD_REARM_MARGIN_MGDL,
            loadedMargin(AlertType.VERY_LOW),
            0.001f,
        )
    }

    @Test
    fun plausibleLargeCanonicalMarginIsPreserved() {
        alertPrefs().edit().putBoolean(REARM_MARGIN_MIGRATION_KEY, true).commit()

        Applic.unit = 1
        seedRawRearmMargin(AlertType.VERY_LOW, 36f) // 2.0 mmol: large but in range
        assertEquals(2.0f, loadedMargin(AlertType.VERY_LOW), 0.05f)

        Applic.unit = 0
        seedRawRearmMargin(AlertType.VERY_LOW, 50f) // UI maximum in mg/dL
        assertEquals(50f, loadedMargin(AlertType.VERY_LOW), 0.01f)
    }

    @Test
    fun zeroMarginOptOutSurvivesUnitSwitch() {
        Applic.unit = 0
        AlertRepository.saveConfig(
            AlertDefaults.defaultConfig(AlertType.VERY_LOW, isMmol = false).copy(
                enabled = true,
                threshold = 58f,
                rearmMargin = 0f,
            )
        )
        assertEquals(0f, persistedMargin(AlertType.VERY_LOW), 0f)

        Applic.unit = 1
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)

        Applic.unit = 0
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)
    }

    @Test
    fun legacyZeroMarginInMmolModeStaysZeroAfterMigration() {
        Applic.unit = 1
        seedRawRearmMargin(AlertType.VERY_LOW, 0f)

        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)
        assertEquals(0f, persistedMargin(AlertType.VERY_LOW), 0f)
    }
}
