package tk.glucodata.alerts

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import tk.glucodata.Applic
import tk.glucodata.CurrentDisplaySource
import tk.glucodata.LiveReadingLanes
import tk.glucodata.Log
import tk.glucodata.Notify
import tk.glucodata.WearAlertConfigSync
import tk.glucodata.WearAlertConfigSyncTests
import tk.glucodata.resetAlertRepositoryFlags
import tk.glucodata.ui.DisplayValues

/**
 * T6 storage and delta-alarm unit contract:
 *
 * - Threshold (PERSISTENT_HIGH), deltaBorder and deltaThreshold are stored canonically as
 *   whole mg/dL Ints (`alert_<id>_thresholdMgdl`, `alert_<id>_deltaBorderMgdl`,
 *   `alert_<id>_deltaThresholdMgdl`), rounded exactly once on a conscious write. Loads
 *   convert to the current display unit and never write back. The legacy display-unit
 *   float keys are read-only fallbacks and are never written, changed or removed.
 * - Re-saving the unchanged effective display value must not rewrite the canonical Int
 *   (120 mg/dL shown as 6.7 mmol/L would otherwise round-trip to 121).
 * - [AlertRuntimeManager] converts value/threshold/border from display units to mg/dL
 *   before [DeltaAlarmState] sees them, so an unchanged glucose across a display-unit
 *   switch cannot look like a steep fall/rise, while a genuine steep run after the
 *   switch still fires.
 *
 * The delta-alarm tests drive the real runtime ([AlertRuntimeManager.resetForTests] +
 * [AlertRuntimeManager.onNewReading]). Verified in source: the `glucoseValue` argument
 * of `onNewReading` is in display units (it wraps `LiveReadingLanes.stock`, whose values
 * are documented as display units, and the BLE caller converts mg/dL to mmol/L before
 * publishing), and `CurrentDisplaySource.resolveIncomingReading` resolves with
 * `isMmol = Applic.unit == 1`, so `Snapshot.primaryValue` is a display-unit value.
 * [DisplaySource] therefore forwards the incoming display value faithfully and the
 * unit switch is exercised by changing [Applic.unit] between feeds, exactly the
 * interleaving the production conversion must survive. [AlertRuntimeEvaluation] only
 * reports the standard-glucose family, so delta delivery is asserted through the
 * recording [AlarmSink] shadow of `Notify.triggerSupplementalGlucoseAlert`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = AlertThresholdDeltaUnitTests.TestApplication::class,
    shadows = [
        AlertThresholdDeltaUnitTests.DisplaySource::class,
        AlertThresholdDeltaUnitTests.AlarmSink::class,
        WearAlertConfigSyncTests.NativeAlarmSink::class,
    ],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AlertThresholdDeltaUnitTests {

    class TestApplication : Applic() {
        override fun onCreate() {}
    }

    /** Faithful display resolution: the incoming reading is already in display units. */
    @Implements(CurrentDisplaySource::class)
    class DisplaySource {
        companion object {
            @JvmStatic @Implementation
            fun resolveCurrent(
                maxAgeMillis: Long,
                preferredSensorId: String?,
                historyWindowMs: Long,
            ): CurrentDisplaySource.Snapshot? = null

            @JvmStatic @Implementation
            fun resolveIncomingReading(
                reading: LiveReadingLanes,
                rate: Float,
                time: Long,
                sensor: String?,
                generation: Int,
                index: Int,
                source: String,
                historyWindowMs: Long,
                preferIncomingSample: Boolean,
            ): CurrentDisplaySource.Snapshot? {
                val value = when {
                    reading.isResolved -> reading.resolvedValue
                    reading.stockAuto.isFinite() && reading.stockAuto > 0.1f -> reading.stockAuto
                    else -> reading.stockRaw
                }
                if (!value.isFinite()) return null
                val isMmol = Applic.unit == 1
                val sharedMgdl = Math.round(value * if (isMmol) 18.0182f else 1f)
                return CurrentDisplaySource.Snapshot(
                    time, rate, sensor, generation, index, 0, source,
                    value, Float.NaN, value, sharedMgdl, isMmol,
                    DisplayValues(value, primaryStr = value.toString(), fullFormatted = value.toString()),
                )
            }
        }
    }

    /** Records every alert the real runtime delivers; suppresses real notification effects. */
    @Implements(Notify::class)
    class AlarmSink {
        companion object {
            val deliveredGlucose = mutableListOf<Int>()
            val deliveredMessage = mutableListOf<Int>()

            fun reset() {
                deliveredGlucose.clear()
                deliveredMessage.clear()
            }

            @JvmStatic @Implementation fun __staticInitializer__() = Unit

            @JvmStatic @Implementation
            fun glucosestr(gl: Float): String = gl.toString()

            @JvmStatic @Implementation
            fun cancelRetrySession(kind: Int, reason: String) = Unit

            @JvmStatic @Implementation
            fun refreshRetryReading(
                kind: Int,
                glucoseValue: Float,
                rate: Float,
                message: String,
                readingTimeMs: Long,
            ) = Unit

            @JvmStatic @Implementation
            fun triggerSupplementalGlucoseAlert(
                kind: Int,
                glucoseValue: Float,
                rate: Float,
                message: String,
            ): Boolean {
                deliveredGlucose += kind
                return true
            }

            @JvmStatic @Implementation
            fun triggerSupplementalMessageAlert(kind: Int, message: String): Boolean {
                deliveredMessage += kind
                return true
            }
        }
    }

    private var savedUnit = 0
    private var feedBaseMs = 0L

    @Before
    fun setup() {
        val app = ApplicationProvider.getApplicationContext<TestApplication>()
        Applic.app = app
        savedUnit = Applic.unit
        Applic.unit = 1
        Log.doLog = false
        WearAlertConfigSyncTests.NativeAlarmSink.reset()
        // Keep the native-backed standard alerts silent so they cannot mask delta delivery.
        WearAlertConfigSyncTests.NativeAlarmSink.hasLow = false
        WearAlertConfigSyncTests.NativeAlarmSink.hasHigh = false
        WearAlertConfigSyncTests.NativeAlarmSink.hasVeryLow = false
        WearAlertConfigSyncTests.NativeAlarmSink.hasVeryHigh = false
        WearAlertConfigSyncTests.NativeAlarmSink.hasPreLow = false
        WearAlertConfigSyncTests.NativeAlarmSink.hasPreHigh = false
        WearAlertConfigSyncTests.NativeAlarmSink.hasLoss = false
        alertPrefs().edit().clear().commit()
        app.getSharedPreferences("tk.glucodata.snooze", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("signal_restored_reading", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("tk.glucodata_preferences", Context.MODE_PRIVATE).edit().clear().commit()
        resetAlertRepositoryFlags()
        AlarmSink.reset()
        assertTrue(AlertRuntimeManager.resetForTests())
    }

    @After
    fun tearDown() {
        assertTrue(AlertRuntimeManager.resetForTests())
        Applic.unit = savedUnit
        alertPrefs().edit().clear().commit()
        resetAlertRepositoryFlags()
    }

    // ------------------------------------------------------------- helpers

    private fun alertPrefs(): SharedPreferences =
        Applic.app.getSharedPreferences("tk.glucodata.alerts", Context.MODE_PRIVATE)

    private fun enabledKey(type: AlertType) = "alert_${type.id}_enabled"
    private fun thresholdLegacyKey(type: AlertType) = "alert_${type.id}_threshold"
    private fun thresholdCanonicalKey(type: AlertType) = "alert_${type.id}_thresholdMgdl"
    private fun deltaThresholdLegacyKey(type: AlertType) = "alert_${type.id}_deltaThreshold"
    private fun deltaThresholdCanonicalKey(type: AlertType) = "alert_${type.id}_deltaThresholdMgdl"
    private fun deltaBorderLegacyKey(type: AlertType) = "alert_${type.id}_deltaBorder"
    private fun deltaBorderCanonicalKey(type: AlertType) = "alert_${type.id}_deltaBorderMgdl"

    // loadFromPrefs only consults the stored fields once an enabled key exists (as after
    // any real save), so every seed writes it alongside the value under test.
    private fun seedLegacyThreshold(type: AlertType, value: Float) {
        alertPrefs().edit()
            .putBoolean(enabledKey(type), true)
            .putFloat(thresholdLegacyKey(type), value)
            .commit()
    }

    private fun seedCanonicalThreshold(type: AlertType, valueMgDl: Int) {
        alertPrefs().edit()
            .putBoolean(enabledKey(type), true)
            .putInt(thresholdCanonicalKey(type), valueMgDl)
            .commit()
    }

    private fun seedLegacyDeltaThreshold(type: AlertType, value: Float) {
        alertPrefs().edit()
            .putBoolean(enabledKey(type), true)
            .putFloat(deltaThresholdLegacyKey(type), value)
            .commit()
    }

    private fun seedCanonicalDeltaThreshold(type: AlertType, valueMgDl: Int) {
        alertPrefs().edit()
            .putBoolean(enabledKey(type), true)
            .putInt(deltaThresholdCanonicalKey(type), valueMgDl)
            .commit()
    }

    private fun seedLegacyDeltaBorder(type: AlertType, value: Float) {
        alertPrefs().edit()
            .putBoolean(enabledKey(type), true)
            .putFloat(deltaBorderLegacyKey(type), value)
            .commit()
    }

    private fun seedCanonicalDeltaBorder(type: AlertType, valueMgDl: Int) {
        alertPrefs().edit()
            .putBoolean(enabledKey(type), true)
            .putInt(deltaBorderCanonicalKey(type), valueMgDl)
            .commit()
    }

    private fun canonicalInt(key: String): Int? =
        if (alertPrefs().contains(key)) alertPrefs().getInt(key, 0) else null

    private fun legacyFloat(key: String): Float? =
        if (alertPrefs().contains(key)) alertPrefs().getFloat(key, 0f) else null

    private fun assertLegacyUnchanged(key: String, expected: Float) {
        val actual = legacyFloat(key)
        assertTrue("legacy key $key must still exist", actual != null)
        // Delta 0f: the legacy key must remain exactly (byte-)unchanged.
        assertEquals("legacy key $key must be unchanged", expected, actual!!, 0f)
    }

    private fun loadedThreshold(type: AlertType): Float =
        AlertRepository.loadConfig(type).threshold
            ?: error("threshold unexpectedly null for $type")

    private fun loadedDeltaThreshold(type: AlertType): Float =
        AlertRepository.loadConfig(type).deltaThreshold
            ?: error("deltaThreshold unexpectedly null for $type")

    private fun loadedDeltaBorder(type: AlertType): Float =
        AlertRepository.loadConfig(type).deltaBorder
            ?: error("deltaBorder unexpectedly null for $type")

    private fun persistentConfig(threshold: Float?, isMmol: Boolean): AlertConfig =
        AlertDefaults.defaultConfig(AlertType.PERSISTENT_HIGH, isMmol).copy(
            enabled = true,
            threshold = threshold,
        )

    private fun deltaConfig(
        type: AlertType,
        isMmol: Boolean,
        deltaThreshold: Float?,
        deltaBorder: Float?,
    ): AlertConfig =
        AlertDefaults.defaultConfig(type, isMmol).copy(
            enabled = true,
            deltaThreshold = deltaThreshold,
            deltaBorder = deltaBorder,
            deltaCount = 3,
            deltaIntervalMinutes = 5,
            earlyTriggerEnabled = false,
        )

    private fun feed(displayValue: Float, atMinute: Long) {
        AlertRuntimeManager.onNewReading(
            SENSOR,
            displayValue,
            0f,
            feedBaseMs + atMinute * MINUTE_MS,
            0,
        )
    }

    private fun assertNothingDelivered(context: String) {
        assertTrue("$context: no glucose alert may be delivered", AlarmSink.deliveredGlucose.isEmpty())
        assertTrue("$context: no message alert may be delivered", AlarmSink.deliveredMessage.isEmpty())
    }

    private companion object {
        const val SENSOR = "sensor-A"
        const val MINUTE_MS = 60_000L
    }

    // ------------------------------------------- A) unit-switch delta alarms (real path)

    @Test
    fun fallingUnchanged108AcrossMgToMmolSwitchDoesNotTrigger() {
        // Arrange: FALLING_FAST at its mg/dL defaults (threshold 10, border 120, count 3).
        feedBaseMs = System.currentTimeMillis() - 180 * MINUTE_MS
        Applic.unit = 0
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = false, deltaThreshold = 10f, deltaBorder = 120f),
        )

        // Act: the same glucose before the switch, in mg/dL.
        feed(108f, 0)
        feed(108f, 5)
        feed(108f, 10)

        // Act: switch the display unit and keep feeding the same glucose (108 mg/dL = 6.0 mmol/L).
        Applic.unit = 1
        feed(6.0f, 15)
        feed(6.0f, 20)
        feed(6.0f, 25)
        feed(6.0f, 30)

        // Assert: enough post-switch intervals for a run passed with no movement, so nothing fired.
        assertNothingDelivered("unchanged 108 across mg/dL -> mmol/L")
    }

    @Test
    fun risingUnchanged180AcrossMmolToMgSwitchDoesNotTrigger() {
        // Arrange: RISING_FAST at its mmol/L defaults (threshold 0.6, border 10.0, count 3).
        feedBaseMs = System.currentTimeMillis() - 180 * MINUTE_MS
        Applic.unit = 1
        AlertRepository.saveConfig(
            deltaConfig(AlertType.RISING_FAST, isMmol = true, deltaThreshold = 0.6f, deltaBorder = 10.0f),
        )

        // Act: the same glucose before the switch, in mmol/L (180 mg/dL = 10.0 mmol/L).
        feed(10.0f, 0)
        feed(10.0f, 5)
        feed(10.0f, 10)

        // Act: switch the display unit and keep feeding the same glucose, in mg/dL.
        Applic.unit = 0
        feed(180f, 15)
        feed(180f, 20)
        feed(180f, 25)
        feed(180f, 30)

        // Assert
        assertNothingDelivered("unchanged 180 across mmol/L -> mg/dL")
    }

    @Test
    fun fallingRunInProgressThenUnchangedAfterSwitchDoesNotTrigger() {
        // Arrange: a genuine falling run of two steep intervals is already accumulated.
        feedBaseMs = System.currentTimeMillis() - 180 * MINUTE_MS
        Applic.unit = 0
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = false, deltaThreshold = 10f, deltaBorder = 120f),
        )
        feed(150f, 0)
        feed(140f, 5) // drop 1
        feed(130f, 10) // drop 2
        assertNothingDelivered("after two steep mg/dL drops")

        // Act: switch units; the glucose is unchanged (130 mg/dL = 7.2 mmol/L).
        // Mixed-unit history would read this as a third steep drop and fire.
        Applic.unit = 1
        feed(7.2f, 15)
        feed(7.2f, 20)
        feed(7.2f, 25)

        // Assert: the run breaks instead of completing on the switch.
        assertNothingDelivered("unchanged 130 across mg/dL -> mmol/L mid-run")
    }

    @Test
    fun risingRunInProgressThenUnchangedAfterSwitchDoesNotTrigger() {
        // Arrange: a genuine rising run of two steep intervals is already accumulated.
        feedBaseMs = System.currentTimeMillis() - 180 * MINUTE_MS
        Applic.unit = 1
        AlertRepository.saveConfig(
            deltaConfig(AlertType.RISING_FAST, isMmol = true, deltaThreshold = 0.6f, deltaBorder = 10.0f),
        )
        feed(8.2f, 0)
        feed(8.9f, 5) // +0.7 mmol/L = +12.6 mg/dL -> rise 1
        feed(9.6f, 10) // rise 2
        assertNothingDelivered("after two steep mmol/L rises")

        // Act: switch units; the glucose is unchanged (9.6 mmol/L = 173 mg/dL).
        Applic.unit = 0
        feed(173f, 15)
        feed(173f, 20)
        feed(173f, 25)

        // Assert: the run breaks instead of completing on the switch.
        assertNothingDelivered("unchanged 173 across mmol/L -> mg/dL mid-run")
    }

    @Test
    fun genuineSteepFallingRunAfterMgToMmolSwitchTriggers() {
        // Arrange: flat mg/dL readings, then switch to mmol/L before the genuine fall.
        feedBaseMs = System.currentTimeMillis() - 180 * MINUTE_MS
        Applic.unit = 0
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = false, deltaThreshold = 10f, deltaBorder = 120f),
        )
        feed(150f, 0)
        feed(150f, 5)

        // Act: flat in mmol/L, then -0.7 mmol/L (-12.6 mg/dL) per 5-minute interval.
        Applic.unit = 1
        feed(8.3f, 10) // 149.6 mg/dL, flat
        feed(7.6f, 15) // 136.9 mg/dL -> drop 1
        assertNothingDelivered("after the first steep mmol/L drop")
        feed(6.9f, 20) // 124.3 mg/dL -> drop 2
        assertNothingDelivered("after the second steep mmol/L drop")

        // Act: the third steep drop crosses the 120 mg/dL (6.7 mmol/L) border.
        feed(6.2f, 25) // 111.7 mg/dL -> drop 3

        // Assert: exactly the falling alarm fires, once.
        assertEquals(listOf(AlertType.FALLING_FAST.id), AlarmSink.deliveredGlucose)
        assertTrue(AlarmSink.deliveredMessage.isEmpty())
    }

    @Test
    fun genuineSteepRisingRunAfterMmolToMgSwitchTriggers() {
        // Arrange: flat mmol/L readings, then switch to mg/dL before the genuine rise.
        feedBaseMs = System.currentTimeMillis() - 180 * MINUTE_MS
        Applic.unit = 1
        AlertRepository.saveConfig(
            deltaConfig(AlertType.RISING_FAST, isMmol = true, deltaThreshold = 0.6f, deltaBorder = 10.0f),
        )
        feed(10.0f, 0)
        feed(10.0f, 5)

        // Act: flat in mg/dL, then +15 mg/dL per 5-minute interval.
        Applic.unit = 0
        feed(180f, 10) // flat
        feed(195f, 15) // rise 1
        assertNothingDelivered("after the first steep mg/dL rise")
        feed(210f, 20) // rise 2
        assertNothingDelivered("after the second steep mg/dL rise")

        // Act: the third steep rise.
        feed(225f, 25)

        // Assert: exactly the rising alarm fires, once.
        assertEquals(listOf(AlertType.RISING_FAST.id), AlarmSink.deliveredGlucose)
        assertTrue(AlarmSink.deliveredMessage.isEmpty())
    }

    @Test
    fun displayToMgDlConvertsOnlyInMmolMode() {
        // Act / Assert: mmol/L mode converts, mg/dL modes (0 and 2) pass the display value through.
        Applic.unit = 1
        assertEquals(108.1092f, AlertRuntimeManager.displayToMgDl(6.0f), 0.01f)
        assertEquals(10.81092f, AlertRuntimeManager.displayToMgDl(0.6f), 0.01f)

        Applic.unit = 0
        assertEquals(108f, AlertRuntimeManager.displayToMgDl(108f), 0f)
        assertEquals(6.0f, AlertRuntimeManager.displayToMgDl(6.0f), 0f)

        Applic.unit = 2
        assertEquals(108f, AlertRuntimeManager.displayToMgDl(108f), 0f)
    }

    // ------------------------------------------- B) threshold writes and reads

    @Test
    fun thresholdSavedInMgDlIsCanonicalInt121AndReadsAcrossUnits() {
        // Arrange: a deviating stored value so the conscious write is not the unchanged guard.
        seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, 100)
        Applic.unit = 0

        // Act
        AlertRepository.saveConfig(persistentConfig(threshold = 121f, isMmol = false))

        // Assert: stored once as whole mg/dL; 6.7 in mmol mode; 121 again back in mg/dL.
        assertEquals(121, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertNull(legacyFloat(thresholdLegacyKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(121f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)

        Applic.unit = 1
        assertEquals(6.7f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)

        Applic.unit = 0
        assertEquals(121f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
        assertEquals(121, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
    }

    @Test
    fun thresholdSavedInMmolRoundsOnceToCanonical121() {
        // Arrange: deviating canonical 100 (reads 5.6 mmol/L, not the 6.7 being written).
        seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, 100)
        Applic.unit = 1

        // Act: conscious write of 6.7 mmol/L.
        AlertRepository.saveConfig(persistentConfig(threshold = 6.7f, isMmol = true))

        // Assert: round(6.7 * 18.0182) == 121 stored; reads 6.7 (mmol) and 121 (mg/dL).
        assertEquals(121, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertNull(legacyFloat(thresholdLegacyKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(6.7f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)

        Applic.unit = 0
        assertEquals(121f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
    }

    @Test
    fun thresholdUnchangedDisplaySavePreservesCanonical120() {
        // Arrange: canonical 120 displays as 6.7 mmol/L; re-saving 6.7 unguarded would store 121.
        seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, 120)
        Applic.unit = 1
        val loaded = AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH)
        assertEquals(6.7f, loaded.threshold!!, 0.001f)

        // Act: re-save the unchanged display value, changing only a neighbour field.
        AlertRepository.saveConfig(loaded.copy(defaultSnoozeMinutes = 25))

        // Assert: key stays 120, and the neighbour change proves the save actually ran.
        assertEquals(120, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertNull(legacyFloat(thresholdLegacyKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(25, AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH).defaultSnoozeMinutes)
        assertEquals(6.7f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)

        Applic.unit = 0
        assertEquals(120f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
    }

    @Test
    fun thresholdSavingDefaultWithNothingStoredCreatesNoCanonicalKey() {
        // Act (mmol): save a config carrying the default display threshold (neighbour changed).
        Applic.unit = 1
        val mmolDefault = AlertDefaults.defaultConfig(AlertType.PERSISTENT_HIGH, isMmol = true)
        AlertRepository.saveConfig(mmolDefault.copy(enabled = true, defaultSnoozeMinutes = 25))

        // Assert: canonical key stays absent, reading still yields the default.
        assertNull(canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertNull(legacyFloat(thresholdLegacyKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(10.0f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
        assertEquals(25, AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH).defaultSnoozeMinutes)

        // Act (mg/dL): same with the mg/dL default.
        Applic.unit = 0
        val mgdlDefault = AlertDefaults.defaultConfig(AlertType.PERSISTENT_HIGH, isMmol = false)
        AlertRepository.saveConfig(mgdlDefault.copy(enabled = true, defaultSnoozeMinutes = 30))

        // Assert
        assertNull(canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(180f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
    }

    @Test
    fun thresholdSavingNullRemovesOnlyCanonicalKeyAndLeavesLegacyUntouched() {
        // Arrange: both keys present.
        seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, 121)
        seedLegacyThreshold(AlertType.PERSISTENT_HIGH, 180f)
        Applic.unit = 0

        // Act: save with threshold == null (neighbour field changed to prove the save ran).
        AlertRepository.saveConfig(
            persistentConfig(threshold = null, isMmol = false).copy(defaultSnoozeMinutes = 25),
        )

        // Assert: only the canonical key is removed; the legacy key is untouched
        // and now governs the read again.
        assertNull(canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), 180f)
        assertEquals(25, AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH).defaultSnoozeMinutes)
        assertEquals(180f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)

        Applic.unit = 1
        assertEquals(10.0f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
    }

    @Test
    fun deltaBorderSavedInMgDlAndMmolRoundTripsAndRoundsOnce() {
        // Arrange: deviating canonical 100 so the conscious writes are not guard-suppressed.
        seedCanonicalDeltaBorder(AlertType.FALLING_FAST, 100)
        Applic.unit = 0

        // Act / Assert (mg/dL): 120 stored as canonical 120; reads 6.7 in mmol mode.
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = false, deltaThreshold = 10f, deltaBorder = 120f),
        )
        assertEquals(120, canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertNull(legacyFloat(deltaBorderLegacyKey(AlertType.FALLING_FAST)))
        assertEquals(120f, loadedDeltaBorder(AlertType.FALLING_FAST), 0f)

        Applic.unit = 1
        assertEquals(6.7f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)

        // Act (mmol): a conscious 6.7 write against a deviating seed rounds once to 121.
        seedCanonicalDeltaBorder(AlertType.FALLING_FAST, 100)
        Applic.unit = 1
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = true, deltaThreshold = 0.6f, deltaBorder = 6.7f),
        )

        // Assert
        assertEquals(121, canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertNull(legacyFloat(deltaBorderLegacyKey(AlertType.FALLING_FAST)))
        assertEquals(6.7f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)

        Applic.unit = 0
        assertEquals(121f, loadedDeltaBorder(AlertType.FALLING_FAST), 0f)
    }

    @Test
    fun deltaBorderUnchangedSavePreservesCanonicalAndNullRemovesOnlyCanonical() {
        // Arrange (guard): canonical 120 displays as 6.7 mmol/L next to a legacy 180.
        seedCanonicalDeltaBorder(AlertType.FALLING_FAST, 120)
        seedLegacyDeltaBorder(AlertType.FALLING_FAST, 180f)
        Applic.unit = 1
        val loaded = AlertRepository.loadConfig(AlertType.FALLING_FAST)
        assertEquals(6.7f, loaded.deltaBorder!!, 0.001f)

        // Act / Assert: unchanged re-save keeps 120 (not 121) and the legacy float.
        AlertRepository.saveConfig(loaded.copy(defaultSnoozeMinutes = 25))
        assertEquals(120, canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertLegacyUnchanged(deltaBorderLegacyKey(AlertType.FALLING_FAST), 180f)
        assertEquals(25, AlertRepository.loadConfig(AlertType.FALLING_FAST).defaultSnoozeMinutes)

        // Act (null): only the canonical key is removed; the legacy value governs again.
        Applic.unit = 0
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = false, deltaThreshold = 10f, deltaBorder = null)
                .copy(defaultSnoozeMinutes = 30),
        )
        assertNull(canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertLegacyUnchanged(deltaBorderLegacyKey(AlertType.FALLING_FAST), 180f)
        assertEquals(180f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)

        Applic.unit = 1
        assertEquals(10.0f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
    }

    @Test
    fun savingDefaultBorderAndDeltaThresholdCreatesNoCanonicalKeys() {
        // Act (mmol): defaults for both delta fields (neighbour changed).
        Applic.unit = 1
        AlertRepository.saveConfig(
            AlertDefaults.defaultConfig(AlertType.FALLING_FAST, isMmol = true)
                .copy(enabled = true, defaultSnoozeMinutes = 25),
        )

        // Assert
        assertNull(canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertNull(canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertNull(legacyFloat(deltaBorderLegacyKey(AlertType.FALLING_FAST)))
        assertNull(legacyFloat(deltaThresholdLegacyKey(AlertType.FALLING_FAST)))
        assertEquals(6.7f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
        assertEquals(0.6f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)

        // Act (mg/dL): same with the mg/dL defaults.
        Applic.unit = 0
        AlertRepository.saveConfig(
            AlertDefaults.defaultConfig(AlertType.FALLING_FAST, isMmol = false)
                .copy(enabled = true, defaultSnoozeMinutes = 30),
        )

        // Assert
        assertNull(canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertNull(canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertEquals(120f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
        assertEquals(10f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
    }

    // ------------------------------------------- B) legacy glucose-value reads

    @Test
    fun legacyThreshold40IsMgDlAnd22Point5IsMmolInBothUnits() {
        // Arrange: legacy-only 40, the smallest plausible mg/dL value.
        seedLegacyThreshold(AlertType.PERSISTENT_HIGH, 40f)

        // Act / Assert: 40 mg/dL in mg/dL mode, 2.2 mmol/L in mmol mode; nothing written.
        Applic.unit = 0
        assertEquals(40f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
        Applic.unit = 1
        assertEquals(2.2f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
        assertNull(canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), 40f)

        // Arrange: legacy-only 22.5, the largest plausible mmol/L value.
        alertPrefs().edit().clear().commit()
        seedLegacyThreshold(AlertType.PERSISTENT_HIGH, 22.5f)

        // Act / Assert: 22.5 mmol/L in mmol mode, 405.41 mg/dL in mg/dL mode; nothing written.
        Applic.unit = 1
        assertEquals(22.5f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
        Applic.unit = 0
        assertEquals(405.4095f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.1f)
        assertNull(canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), 22.5f)
    }

    @Test
    fun legacyThresholdStrictlyBetweenDefaultsInBothUnitsAndPersistsNothing() {
        // Arrange: values strictly between 22.5 mmol/L and 40 mg/dL fit neither unit.
        for (implausible in listOf(30f, 22.6f, 39.9f)) {
            alertPrefs().edit().clear().commit()
            seedLegacyThreshold(AlertType.PERSISTENT_HIGH, implausible)

            // Act / Assert: type default in both units.
            Applic.unit = 0
            assertEquals("legacy $implausible in mg/dL mode", 180f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
            Applic.unit = 1
            assertEquals("legacy $implausible in mmol mode", 10.0f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)

            // Act: saving the loaded defaults (neighbour changed) persists no threshold value.
            AlertRepository.saveConfig(
                AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH).copy(defaultSnoozeMinutes = 25),
            )
            Applic.unit = 0
            AlertRepository.saveConfig(
                AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH).copy(defaultSnoozeMinutes = 30),
            )

            // Assert: neighbour persisted (the saves ran), canonical absent, legacy untouched.
            assertEquals(30, AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH).defaultSnoozeMinutes)
            assertNull(canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
            assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), implausible)
        }
    }

    @Test
    fun legacyThresholdNegativeAndNonFiniteDefaultsInBothUnits() {
        // Arrange: values that can never be a real threshold.
        for (invalid in listOf(-5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            alertPrefs().edit().clear().commit()
            seedLegacyThreshold(AlertType.PERSISTENT_HIGH, invalid)

            // Act / Assert: type default in both units; stored value untouched, nothing created.
            Applic.unit = 0
            assertEquals("legacy $invalid in mg/dL mode", 180f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
            Applic.unit = 1
            assertEquals("legacy $invalid in mmol mode", 10.0f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
            assertNull(canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
            val persisted = legacyFloat(thresholdLegacyKey(AlertType.PERSISTENT_HIGH))
            assertTrue(
                "legacy $invalid must be stored unchanged",
                persisted != null &&
                    ((persisted.isNaN() && invalid.isNaN()) || persisted == invalid),
            )
        }
    }

    @Test
    fun legacyDeltaBorderBoundariesReadAsUnitsAndBetweenOrInvalidDefaults() {
        // Arrange: legacy-only 40 for the falling border (smallest plausible mg/dL).
        seedLegacyDeltaBorder(AlertType.FALLING_FAST, 40f)

        // Act / Assert: 40 mg/dL and 2.2 mmol/L; nothing written.
        Applic.unit = 0
        assertEquals(40f, loadedDeltaBorder(AlertType.FALLING_FAST), 0f)
        Applic.unit = 1
        assertEquals(2.2f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
        assertNull(canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertLegacyUnchanged(deltaBorderLegacyKey(AlertType.FALLING_FAST), 40f)

        // Arrange: legacy-only 22.5 (largest plausible mmol/L).
        alertPrefs().edit().clear().commit()
        seedLegacyDeltaBorder(AlertType.FALLING_FAST, 22.5f)

        // Act / Assert: 22.5 mmol/L and 405.41 mg/dL; nothing written.
        Applic.unit = 1
        assertEquals(22.5f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
        Applic.unit = 0
        assertEquals(405.4095f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.1f)
        assertNull(canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
        assertLegacyUnchanged(deltaBorderLegacyKey(AlertType.FALLING_FAST), 22.5f)

        // Arrange / Act / Assert: strictly-between, negative and non-finite values
        // fall back to the falling border default (120 / 6.7) in both units.
        for (invalid in listOf(30f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            alertPrefs().edit().clear().commit()
            seedLegacyDeltaBorder(AlertType.FALLING_FAST, invalid)

            Applic.unit = 0
            assertEquals("legacy border $invalid in mg/dL mode", 120f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
            Applic.unit = 1
            assertEquals("legacy border $invalid in mmol mode", 6.7f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
            assertNull(canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
            val persisted = legacyFloat(deltaBorderLegacyKey(AlertType.FALLING_FAST))
            assertTrue(
                "legacy border $invalid must be stored unchanged",
                persisted != null &&
                    ((persisted.isNaN() && invalid.isNaN()) || persisted == invalid),
            )
        }
    }

    @Test
    fun canonicalGlucoseOutOfRangeDefaultsWithoutLegacyFallbackAnd500IsAccepted() {
        // Arrange: invalid canonical values (501, -1) next to a plausible legacy 200.
        for (invalid in listOf(501, -1)) {
            alertPrefs().edit().clear().commit()
            seedLegacyThreshold(AlertType.PERSISTENT_HIGH, 200f)
            seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, invalid)

            // Act / Assert: type default in both units (not the legacy 200 / 11.1 reading),
            // and neither key is rewritten.
            Applic.unit = 0
            assertEquals("canonical $invalid in mg/dL mode", 180f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
            Applic.unit = 1
            assertEquals("canonical $invalid in mmol mode", 10.0f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
            assertEquals(invalid, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
            assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), 200f)

            // Same for the falling delta border: 501 must not fall back to legacy 200.
            alertPrefs().edit().clear().commit()
            seedLegacyDeltaBorder(AlertType.FALLING_FAST, 200f)
            seedCanonicalDeltaBorder(AlertType.FALLING_FAST, invalid)
            Applic.unit = 0
            assertEquals("border canonical $invalid in mg/dL mode", 120f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
            Applic.unit = 1
            assertEquals("border canonical $invalid in mmol mode", 6.7f, loadedDeltaBorder(AlertType.FALLING_FAST), 0.001f)
            assertEquals(invalid, canonicalInt(deltaBorderCanonicalKey(AlertType.FALLING_FAST)))
            assertLegacyUnchanged(deltaBorderLegacyKey(AlertType.FALLING_FAST), 200f)
        }

        // Arrange: 500 is the canonical ceiling and is accepted.
        alertPrefs().edit().clear().commit()
        seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, 500)

        // Act / Assert
        Applic.unit = 0
        assertEquals(500f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
        Applic.unit = 1
        assertEquals(27.7f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
        assertEquals(500, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
    }

    // ------------------------------------------- B) deltaThreshold storage

    @Test
    fun deltaThresholdCanonicalRoundTripsAcrossUnits() {
        // Arrange: canonical 11 (the stored form of the 0.6 mmol/L default).
        seedCanonicalDeltaThreshold(AlertType.FALLING_FAST, 11)

        // Act / Assert: reads 0.6 in mmol mode and 11 in mg/dL mode.
        Applic.unit = 1
        assertEquals(0.6f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
        Applic.unit = 0
        assertEquals(11f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0f)

        // Act: conscious mg/dL write of 15 against a deviating seed.
        seedCanonicalDeltaThreshold(AlertType.FALLING_FAST, 5)
        Applic.unit = 0
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = false, deltaThreshold = 15f, deltaBorder = 120f),
        )

        // Assert: canonical 15; reads 15 mg/dL and 0.8 mmol/L.
        assertEquals(15, canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertNull(legacyFloat(deltaThresholdLegacyKey(AlertType.FALLING_FAST)))
        assertEquals(15f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0f)
        Applic.unit = 1
        assertEquals(0.8f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)

        // Act: conscious mmol/L write of 0.6 against a deviating seed rounds once to 11.
        seedCanonicalDeltaThreshold(AlertType.FALLING_FAST, 5)
        Applic.unit = 1
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = true, deltaThreshold = 0.6f, deltaBorder = 6.7f),
        )
        assertEquals(11, canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertEquals(0.6f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
        Applic.unit = 0
        assertEquals(11f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0f)
    }

    @Test
    fun deltaThresholdLegacyAmbiguous1And2Point5DefaultAndPersistNothing() {
        // Arrange: [1, 2.5] fits both sliders (2 mg/dL or 2 mmol/L) for both delta types.
        for (type in listOf(AlertType.FALLING_FAST, AlertType.RISING_FAST)) {
            for (ambiguous in listOf(1.0f, 2.5f)) {
                alertPrefs().edit().clear().commit()
                seedLegacyDeltaThreshold(type, ambiguous)

                // Act / Assert: type default in both units; nothing persisted by loads.
                Applic.unit = 0
                assertEquals("$type legacy $ambiguous in mg/dL mode", 10f, loadedDeltaThreshold(type), 0.001f)
                Applic.unit = 1
                assertEquals("$type legacy $ambiguous in mmol mode", 0.6f, loadedDeltaThreshold(type), 0.001f)

                // Act: saving the loaded defaults (neighbour changed) writes no canonical key.
                AlertRepository.saveConfig(
                    AlertRepository.loadConfig(type).copy(defaultSnoozeMinutes = 25),
                )
                assertEquals(25, AlertRepository.loadConfig(type).defaultSnoozeMinutes)
                assertNull(canonicalInt(deltaThresholdCanonicalKey(type)))
                assertLegacyUnchanged(deltaThresholdLegacyKey(type), ambiguous)
            }
        }
    }

    @Test
    fun deltaThresholdLegacyUnambiguousRangesReadAsMmolOrMgDl() {
        // Arrange: (raw legacy float, expected mg/dL reading, expected mmol/L reading).
        // [0.1, 1) can only be mmol/L; (2.5, 40] only mg/dL; (40, 45.0455] is the
        // old-sync mmol/L -> mg/dL conversion, still mg/dL.
        val cases = listOf(
            Triple(0.1f, 1.80182f, 0.1f),
            Triple(0.5f, 9.0091f, 0.5f),
            Triple(3.0f, 3.0f, 0.2f),
            Triple(40f, 40f, 2.2f),
            Triple(45f, 45f, 2.5f),
        )
        for ((raw, expectedMgDl, expectedMmol) in cases) {
            alertPrefs().edit().clear().commit()
            seedLegacyDeltaThreshold(AlertType.FALLING_FAST, raw)

            // Act / Assert
            Applic.unit = 0
            assertEquals("legacy delta $raw in mg/dL mode", expectedMgDl, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.01f)
            Applic.unit = 1
            assertEquals("legacy delta $raw in mmol mode", expectedMmol, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
            assertNull(canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
            assertLegacyUnchanged(deltaThresholdLegacyKey(AlertType.FALLING_FAST), raw)
        }
    }

    @Test
    fun deltaThresholdAboveCeilingAndOutOfRangeCanonicalDefaultWithoutLegacyFallback() {
        // Arrange: legacy values above the 45.0455 ceiling, and non-positive/non-finite ones.
        for (invalid in listOf(46f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            alertPrefs().edit().clear().commit()
            seedLegacyDeltaThreshold(AlertType.FALLING_FAST, invalid)

            // Act / Assert: type default in both units; stored value untouched.
            Applic.unit = 0
            assertEquals("legacy delta $invalid in mg/dL mode", 10f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
            Applic.unit = 1
            assertEquals("legacy delta $invalid in mmol mode", 0.6f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
            assertNull(canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
            val persisted = legacyFloat(deltaThresholdLegacyKey(AlertType.FALLING_FAST))
            assertTrue(
                "legacy delta $invalid must be stored unchanged",
                persisted != null &&
                    ((persisted.isNaN() && invalid.isNaN()) || persisted == invalid),
            )
        }

        // Arrange: out-of-range canonical values next to a plausible legacy 0.5 mmol/L.
        for (invalid in listOf(46, -1)) {
            alertPrefs().edit().clear().commit()
            seedLegacyDeltaThreshold(AlertType.FALLING_FAST, 0.5f)
            seedCanonicalDeltaThreshold(AlertType.FALLING_FAST, invalid)

            // Act / Assert: type default in both units, never the legacy reading.
            Applic.unit = 0
            assertEquals("canonical delta $invalid in mg/dL mode", 10f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
            Applic.unit = 1
            assertEquals("canonical delta $invalid in mmol mode", 0.6f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
            assertEquals(invalid, canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
            assertLegacyUnchanged(deltaThresholdLegacyKey(AlertType.FALLING_FAST), 0.5f)
        }

        // Arrange: canonical 45 (largest whole value at or below the ceiling) is accepted.
        alertPrefs().edit().clear().commit()
        seedCanonicalDeltaThreshold(AlertType.FALLING_FAST, 45)
        Applic.unit = 0
        assertEquals(45f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0f)
        Applic.unit = 1
        assertEquals(2.5f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
    }

    @Test
    fun deltaThresholdUnchangedSavePreservesCanonical10AndNullRemovesOnlyCanonical() {
        // Arrange (guard): canonical 10 displays as 0.6 mmol/L; an unguarded re-save would store 11.
        seedCanonicalDeltaThreshold(AlertType.FALLING_FAST, 10)
        seedLegacyDeltaThreshold(AlertType.FALLING_FAST, 0.5f)
        Applic.unit = 1
        val loaded = AlertRepository.loadConfig(AlertType.FALLING_FAST)
        assertEquals(0.6f, loaded.deltaThreshold!!, 0.001f)

        // Act / Assert: unchanged re-save keeps canonical 10 and the legacy float.
        AlertRepository.saveConfig(loaded.copy(defaultSnoozeMinutes = 25))
        assertEquals(10, canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertLegacyUnchanged(deltaThresholdLegacyKey(AlertType.FALLING_FAST), 0.5f)
        assertEquals(25, AlertRepository.loadConfig(AlertType.FALLING_FAST).defaultSnoozeMinutes)

        // Act (null): only the canonical key is removed; the legacy value governs again.
        Applic.unit = 0
        AlertRepository.saveConfig(
            deltaConfig(AlertType.FALLING_FAST, isMmol = false, deltaThreshold = null, deltaBorder = 120f)
                .copy(defaultSnoozeMinutes = 30),
        )
        assertNull(canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertLegacyUnchanged(deltaThresholdLegacyKey(AlertType.FALLING_FAST), 0.5f)
        assertEquals(9.0091f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.01f)

        Applic.unit = 1
        assertEquals(0.5f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
    }

    // ------------------------------------------- B) legacy keys stay byte-identical

    @Test
    fun legacyKeysByteIdenticalAfterLoadSaveCyclesAndOnlyCanonicalChangesOnConsciousWrite() {
        // Arrange: legacy-only floats for threshold, deltaBorder and deltaThreshold.
        seedLegacyThreshold(AlertType.PERSISTENT_HIGH, 180f)
        seedLegacyDeltaBorder(AlertType.FALLING_FAST, 120f)
        seedLegacyDeltaThreshold(AlertType.FALLING_FAST, 0.6f)

        // Arrange: a conscious change 180 -> 190 mg/dL creates the threshold canonical key.
        Applic.unit = 0
        val initial = AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH)
        assertEquals(180f, initial.threshold!!, 0.001f)
        AlertRepository.saveConfig(initial.copy(threshold = 190f))
        assertEquals(190, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), 180f)

        // Warm-up: the very first load/save round trips can materialise one-time state
        // (e.g. the default-threshold migration flag, cleanup flag, defaults for missing
        // keys) unrelated to these fields. One unchanged round trip per type and unit
        // before the snapshot isolates the rollback assertion below.
        Applic.unit = 1
        val warmMmol = AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH)
        assertEquals(10.5f, warmMmol.threshold!!, 0.001f)
        AlertRepository.saveConfig(warmMmol)
        val warmFallingMmol = AlertRepository.loadConfig(AlertType.FALLING_FAST)
        assertEquals(6.7f, warmFallingMmol.deltaBorder!!, 0.001f)
        assertEquals(0.6f, warmFallingMmol.deltaThreshold!!, 0.001f)
        AlertRepository.saveConfig(warmFallingMmol)
        Applic.unit = 0
        val warmMgdl = AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH)
        assertEquals(190f, warmMgdl.threshold!!, 0f)
        AlertRepository.saveConfig(warmMgdl)
        val warmFallingMgdl = AlertRepository.loadConfig(AlertType.FALLING_FAST)
        assertEquals(120f, warmFallingMgdl.deltaBorder!!, 0f)
        assertEquals(10.81092f, warmFallingMgdl.deltaThreshold!!, 0.01f)
        AlertRepository.saveConfig(warmFallingMgdl)
        assertEquals(190, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))

        // Arrange: snapshot of every preference (keys, values and stored types).
        val snapshot = HashMap(alertPrefs().all)

        // Act: unchanged load+save cycles for both types in both units.
        repeat(2) {
            Applic.unit = 1
            val loadedMmol = AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH)
            assertEquals(10.5f, loadedMmol.threshold!!, 0.001f)
            AlertRepository.saveConfig(loadedMmol)
            val loadedFallingMmol = AlertRepository.loadConfig(AlertType.FALLING_FAST)
            assertEquals(6.7f, loadedFallingMmol.deltaBorder!!, 0.001f)
            assertEquals(0.6f, loadedFallingMmol.deltaThreshold!!, 0.001f)
            AlertRepository.saveConfig(loadedFallingMmol)

            Applic.unit = 0
            val loadedMgdl = AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH)
            assertEquals(190f, loadedMgdl.threshold!!, 0f)
            AlertRepository.saveConfig(loadedMgdl)
            val loadedFallingMgdl = AlertRepository.loadConfig(AlertType.FALLING_FAST)
            assertEquals(120f, loadedFallingMgdl.deltaBorder!!, 0f)
            assertEquals(10.81092f, loadedFallingMgdl.deltaThreshold!!, 0.01f)
            AlertRepository.saveConfig(loadedFallingMgdl)
        }

        // Assert: prefs are completely identical to the snapshot; all three legacy
        // float keys are still exact Floats with their seeded values.
        assertEquals(
            "prefs must be identical after unchanged load/save round trips",
            snapshot,
            HashMap(alertPrefs().all),
        )
        assertTrue(alertPrefs().all[thresholdLegacyKey(AlertType.PERSISTENT_HIGH)] is Float)
        assertTrue(alertPrefs().all[deltaBorderLegacyKey(AlertType.FALLING_FAST)] is Float)
        assertTrue(alertPrefs().all[deltaThresholdLegacyKey(AlertType.FALLING_FAST)] is Float)
        assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), 180f)
        assertLegacyUnchanged(deltaBorderLegacyKey(AlertType.FALLING_FAST), 120f)
        assertLegacyUnchanged(deltaThresholdLegacyKey(AlertType.FALLING_FAST), 0.6f)
        assertEquals(190, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))

        // Act: a conscious change 190 -> 200 mg/dL.
        Applic.unit = 0
        val beforeChange = AlertRepository.loadConfig(AlertType.PERSISTENT_HIGH)
        AlertRepository.saveConfig(beforeChange.copy(threshold = 200f))

        // Assert: only the canonical threshold key deviates from the snapshot; every
        // other key (names, values, types) is unchanged and no legacy key was rewritten.
        val after = HashMap(alertPrefs().all)
        assertEquals(snapshot.keys, after.keys)
        assertEquals(200, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        for ((key, value) in snapshot) {
            if (key != thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)) {
                assertEquals("pref $key must be unchanged by the conscious threshold change", value, after[key])
            }
        }
        assertLegacyUnchanged(thresholdLegacyKey(AlertType.PERSISTENT_HIGH), 180f)
        assertLegacyUnchanged(deltaBorderLegacyKey(AlertType.FALLING_FAST), 120f)
        assertLegacyUnchanged(deltaThresholdLegacyKey(AlertType.FALLING_FAST), 0.6f)
        assertEquals(200f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
    }

    // ------------------------------------------- B) wear sync round trips

    @Test
    fun syncUnchangedThresholdBorderAndDeltaPreserveCanonicalInBothDirections() {
        // Arrange: canonical values that round-trip exactly between the units
        // (180 mg/dL = 10.0 mmol/L, 11 mg/dL = 0.6 mmol/L).
        seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, 180)
        seedCanonicalDeltaThreshold(AlertType.FALLING_FAST, 11)
        seedCanonicalDeltaBorder(AlertType.RISING_FAST, 180)

        // Act (direction 1): phone (mg/dL) -> watch (mmol/L), same physical values.
        Applic.unit = 1
        val appliedFromMgdl = WearAlertConfigSync.apply(
            WearAlertConfigSync.Snapshot(
                sourceIsMmol = false,
                configs = listOf(
                    AlertConfig(
                        type = AlertType.PERSISTENT_HIGH,
                        enabled = true,
                        threshold = 180f,
                        durationMinutes = 60,
                    ),
                    AlertConfig(
                        type = AlertType.FALLING_FAST,
                        enabled = true,
                        deltaThreshold = 11f,
                        deltaCount = 3,
                    ),
                    AlertConfig(
                        type = AlertType.RISING_FAST,
                        enabled = true,
                        deltaCount = 3,
                        deltaBorder = 180f,
                    ),
                ),
            ),
            targetIsMmol = true,
        )

        // Assert: applied, but every canonical Int is untouched and no legacy key appears.
        assertEquals(3, appliedFromMgdl)
        assertEquals(180, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(11, canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertEquals(180, canonicalInt(deltaBorderCanonicalKey(AlertType.RISING_FAST)))
        assertNull(legacyFloat(thresholdLegacyKey(AlertType.PERSISTENT_HIGH)))
        assertNull(legacyFloat(deltaThresholdLegacyKey(AlertType.FALLING_FAST)))
        assertNull(legacyFloat(deltaBorderLegacyKey(AlertType.RISING_FAST)))
        assertEquals(10.0f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
        assertEquals(0.6f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0.001f)
        assertEquals(10.0f, loadedDeltaBorder(AlertType.RISING_FAST), 0.001f)

        // Act (direction 2): phone (mmol/L) -> watch (mg/dL), same physical values.
        Applic.unit = 0
        val appliedFromMmol = WearAlertConfigSync.apply(
            WearAlertConfigSync.Snapshot(
                sourceIsMmol = true,
                configs = listOf(
                    AlertConfig(
                        type = AlertType.PERSISTENT_HIGH,
                        enabled = true,
                        threshold = 10.0f,
                        durationMinutes = 60,
                    ),
                    AlertConfig(
                        type = AlertType.FALLING_FAST,
                        enabled = true,
                        deltaThreshold = 0.6f,
                        deltaCount = 3,
                    ),
                    AlertConfig(
                        type = AlertType.RISING_FAST,
                        enabled = true,
                        deltaCount = 3,
                        deltaBorder = 10.0f,
                    ),
                ),
            ),
            targetIsMmol = false,
        )

        // Assert: applied, canonical Ints still untouched; mg/dL readings are exact.
        assertEquals(3, appliedFromMmol)
        assertEquals(180, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(11, canonicalInt(deltaThresholdCanonicalKey(AlertType.FALLING_FAST)))
        assertEquals(180, canonicalInt(deltaBorderCanonicalKey(AlertType.RISING_FAST)))
        assertEquals(180f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
        assertEquals(11f, loadedDeltaThreshold(AlertType.FALLING_FAST), 0f)
        assertEquals(180f, loadedDeltaBorder(AlertType.RISING_FAST), 0f)
    }

    @Test
    fun syncGenuineThresholdChangeWritesConvertedCanonical() {
        // Arrange: canonical 180 on the watch, in mmol/L mode.
        seedCanonicalThreshold(AlertType.PERSISTENT_HIGH, 180)
        Applic.unit = 1

        // Act: the phone (mg/dL) genuinely changes the threshold to 200.
        val applied = WearAlertConfigSync.apply(
            WearAlertConfigSync.Snapshot(
                sourceIsMmol = false,
                configs = listOf(
                    AlertConfig(
                        type = AlertType.PERSISTENT_HIGH,
                        enabled = true,
                        threshold = 200f,
                        durationMinutes = 60,
                    ),
                ),
            ),
            targetIsMmol = true,
        )

        // Assert: converted to 11.1 mmol/L on the watch and stored once as canonical 200.
        assertEquals(1, applied)
        assertEquals(200, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        assertNull(legacyFloat(thresholdLegacyKey(AlertType.PERSISTENT_HIGH)))
        assertEquals(11.1f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0.001f)
        Applic.unit = 0
        assertEquals(200f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)

        // Act (reverse direction): the phone (mmol/L) genuinely changes it back to 10.0.
        // The watch target unit is mg/dL, so Applic.unit must match it during apply.
        Applic.unit = 0
        val appliedBack = WearAlertConfigSync.apply(
            WearAlertConfigSync.Snapshot(
                sourceIsMmol = true,
                configs = listOf(
                    AlertConfig(
                        type = AlertType.PERSISTENT_HIGH,
                        enabled = true,
                        threshold = 10.0f,
                        durationMinutes = 60,
                    ),
                ),
            ),
            targetIsMmol = false,
        )

        // Assert: converted to 180 mg/dL and stored as canonical 180.
        assertEquals(1, appliedBack)
        assertEquals(180, canonicalInt(thresholdCanonicalKey(AlertType.PERSISTENT_HIGH)))
        Applic.unit = 0
        assertEquals(180f, loadedThreshold(AlertType.PERSISTENT_HIGH), 0f)
    }
}
