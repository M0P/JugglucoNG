package tk.glucodata.alerts

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tk.glucodata.Applic
import tk.glucodata.Log
import tk.glucodata.WearAlertConfigSync
import tk.glucodata.WearAlertConfigSyncTests
import tk.glucodata.resetAlertRepositoryFlags

/**
 * T2 storage contract for the rearm margin:
 *
 * - The canonical value is whole mg/dL under `alert_<typeId>_rearmMarginMgdl`
 *   (Int), rounded exactly once when consciously written. Reads never write back.
 * - The legacy display-unit float `alert_<typeId>_rearmMargin` is read-only
 *   fallback interpretation: never written, changed or deleted by any path,
 *   and there is no migration marker (`alert_rearm_margin_unit_v1`).
 * - Re-saving the unchanged display value must not rewrite the canonical int
 *   (10 mg/dL shown as 0.6 mmol/L would otherwise round-trip to 11).
 * - Wear sync resolves an incoming margin that still equals the local one
 *   (compared in the transfer unit) to the existing display value, so the
 *   stored canonical int survives phone -> watch sync untouched.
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

    // ------------------------------------------------------------- helpers

    private fun alertPrefs(): SharedPreferences =
        Applic.app.getSharedPreferences("tk.glucodata.alerts", Context.MODE_PRIVATE)

    private fun legacyKey(type: AlertType) = "alert_${type.id}_rearmMargin"

    private fun canonicalKey(type: AlertType) = "alert_${type.id}_rearmMarginMgdl"

    private fun loadedMargin(type: AlertType): Float =
        AlertRepository.loadConfig(type).rearmMargin
            ?: error("rearmMargin unexpectedly null for $type")

    private fun seedLegacyMargin(type: AlertType, value: Float) {
        alertPrefs().edit().putFloat(legacyKey(type), value).commit()
    }

    private fun seedCanonicalMargin(type: AlertType, valueMgDl: Int) {
        alertPrefs().edit().putInt(canonicalKey(type), valueMgDl).commit()
    }

    /** Canonical whole-mg/dL value, or null when the canonical key is absent. */
    private fun canonicalMargin(type: AlertType): Int? =
        if (alertPrefs().contains(canonicalKey(type))) {
            alertPrefs().getInt(canonicalKey(type), 0)
        } else {
            null
        }

    /** Legacy float value, or null when the legacy key is absent. */
    private fun legacyMargin(type: AlertType): Float? =
        if (alertPrefs().contains(legacyKey(type))) {
            alertPrefs().getFloat(legacyKey(type), 0f)
        } else {
            null
        }

    private fun assertLegacyUnchanged(type: AlertType, expected: Float) {
        val actual = legacyMargin(type)
        assertTrue("legacy rearm key for $type must still exist", actual != null)
        // Delta 0f: the legacy key must remain exactly (byte-)unchanged.
        assertEquals("legacy rearm key for $type must be unchanged", expected, actual!!, 0f)
    }

    private fun assertNoMigrationMarker() {
        assertFalse(
            "no rearm-margin unit migration marker must be created",
            alertPrefs().contains(REARM_MARGIN_MIGRATION_KEY),
        )
    }

    private fun veryLowConfig(isMmol: Boolean, rearmMargin: Float?): AlertConfig =
        AlertDefaults.defaultConfig(AlertType.VERY_LOW, isMmol = isMmol).copy(
            enabled = true,
            rearmMargin = rearmMargin,
        )

    /** Minimal phone-authored snapshot carrying only the rearm margin under test. */
    private fun syncSnapshot(sourceIsMmol: Boolean, rearmMargin: Float?): WearAlertConfigSync.Snapshot =
        WearAlertConfigSync.Snapshot(
            sourceIsMmol = sourceIsMmol,
            configs = listOf(
                AlertConfig(
                    type = AlertType.VERY_LOW,
                    enabled = true,
                    threshold = if (sourceIsMmol) 3.2f else 58f,
                    rearmMargin = rearmMargin,
                ),
            ),
        )

    private companion object {
        const val REARM_MARGIN_MIGRATION_KEY = "alert_rearm_margin_unit_v1"
    }

    // ------------------------------------------------- conscious writes (save)

    @Test
    fun marginSavedInMgDlIsStoredAsCanonicalInt10AndReadsBackAcrossUnits() {
        // Arrange: a deviating stored value (canonical 5) plus a conscious write
        // of 10 mg/dL in mg/dL mode. The deviating prior state is required: the
        // save guard compares against the effective display value, which falls
        // back to the mg/dL default (10) when nothing is stored — saving 10 with
        // no prior state would deliberately leave the key absent instead of
        // materialising the default.
        seedCanonicalMargin(AlertType.VERY_LOW, 5)
        Applic.unit = 0

        // Act
        AlertRepository.saveConfig(veryLowConfig(isMmol = false, rearmMargin = 10f))

        // Assert: stored once as whole mg/dL; 0.6 in mmol mode; 10 again back in mg/dL.
        assertEquals(10, canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()

        Applic.unit = 1
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        Applic.unit = 0
        assertEquals(10f, loadedMargin(AlertType.VERY_LOW), 0.001f)
        assertEquals(10, canonicalMargin(AlertType.VERY_LOW))
    }

    @Test
    fun marginSavedInMmolIsRoundedOnceToCanonicalInt11() {
        // Arrange: a deviating stored value (canonical 5 reads as 0.3 mmol/L,
        // not the 0.6 being written) plus a conscious write of 0.6 mmol/L.
        // Without a prior state the effective value would be the mmol default
        // (0.6) and the guard would leave the key absent rather than fix the
        // default as canonical 11.
        seedCanonicalMargin(AlertType.VERY_LOW, 5)
        Applic.unit = 1

        // Act
        AlertRepository.saveConfig(veryLowConfig(isMmol = true, rearmMargin = 0.6f))

        // Assert: round(0.6 * 18.0182) == 11 stored; reads 0.6 (mmol) and 11 (mg/dL).
        assertEquals(11, canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        Applic.unit = 0
        assertEquals(11f, loadedMargin(AlertType.VERY_LOW), 0.001f)
    }

    @Test
    fun savingUnchangedDisplayValueDoesNotRewriteCanonicalInt() {
        // Arrange: canonical 10 seeded; in mmol mode it displays as 0.6.
        seedCanonicalMargin(AlertType.VERY_LOW, 10)
        Applic.unit = 1
        val loaded = AlertRepository.loadConfig(AlertType.VERY_LOW)
        assertEquals(0.6f, loaded.rearmMargin!!, 0.001f)

        // Act: re-save the unchanged 0.6 display value, changing only a neighbour field.
        AlertRepository.saveConfig(loaded.copy(defaultSnoozeMinutes = 25))

        // Assert: key stays 10 (not rewritten to round(0.6 * 18.0182) == 11),
        // and the neighbouring change proves the save actually ran.
        assertEquals(10, canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(25, AlertRepository.loadConfig(AlertType.VERY_LOW).defaultSnoozeMinutes)
    }

    @Test
    fun savingDefaultMarginWithNothingStoredLeavesCanonicalKeyAbsent() {
        // Arrange: nothing stored at all; the default margin is 0.6 mmol / 10 mg/dL.
        Applic.unit = 1

        // Act: save a config carrying the default display margin (neighbour changed).
        val mmolDefault = AlertDefaults.defaultConfig(AlertType.VERY_LOW, isMmol = true)
        AlertRepository.saveConfig(mmolDefault.copy(defaultSnoozeMinutes = 25))

        // Assert: canonical key stays absent, reading still yields the default.
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.001f)
        assertEquals(25, AlertRepository.loadConfig(AlertType.VERY_LOW).defaultSnoozeMinutes)

        // Act (mg/dL): same with the mg/dL default.
        Applic.unit = 0
        val mgdlDefault = AlertDefaults.defaultConfig(AlertType.VERY_LOW, isMmol = false)
        AlertRepository.saveConfig(mgdlDefault.copy(defaultSnoozeMinutes = 30))

        // Assert
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertEquals(10f, loadedMargin(AlertType.VERY_LOW), 0.001f)
        assertNoMigrationMarker()
    }

    @Test
    fun savingExplicitZeroStoresCanonicalZeroAndStaysZeroAcrossUnits() {
        // Arrange / Act: explicit opt-out (0) written in mg/dL mode.
        Applic.unit = 0
        AlertRepository.saveConfig(veryLowConfig(isMmol = false, rearmMargin = 0f))

        // Assert: canonical Int 0 written (distinct from "no value stored").
        assertEquals(0, canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()

        Applic.unit = 1
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)

        Applic.unit = 0
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)
    }

    @Test
    fun savingNullRearmMarginRemovesOnlyCanonicalKeyAndLeavesLegacyUntouched() {
        // Arrange: both keys present.
        seedCanonicalMargin(AlertType.VERY_LOW, 10)
        seedLegacyMargin(AlertType.VERY_LOW, 20f)
        Applic.unit = 0

        // Act: save with rearmMargin == null (neighbour field changed to prove the save ran).
        AlertRepository.saveConfig(
            veryLowConfig(isMmol = false, rearmMargin = null).copy(defaultSnoozeMinutes = 25),
        )

        // Assert: only the canonical key is removed; the legacy key is untouched
        // and now governs the read again.
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertLegacyUnchanged(AlertType.VERY_LOW, 20f)
        assertNoMigrationMarker()
        assertEquals(25, AlertRepository.loadConfig(AlertType.VERY_LOW).defaultSnoozeMinutes)
        assertEquals(20f, loadedMargin(AlertType.VERY_LOW), 0.001f)
    }

    @Test
    fun repeatedUnitSwitchLoadSaveCyclesDoNotDrift() {
        // Arrange: a deviating stored value (canonical 5) so that the initial
        // conscious write of 10 mg/dL actually materialises canonical 10 — with
        // nothing stored, 10 equals the mg/dL default and the guard would leave
        // the key absent. Only a stored 10 can drift to 11 on re-save, which is
        // exactly what the cycles below must prove impossible.
        seedCanonicalMargin(AlertType.VERY_LOW, 5)
        Applic.unit = 0
        AlertRepository.saveConfig(veryLowConfig(isMmol = false, rearmMargin = 10f))
        assertEquals(10, canonicalMargin(AlertType.VERY_LOW))

        // Act: ping-pong mmol -> mg/dL, loading and re-saving the loaded config each time.
        repeat(3) {
            Applic.unit = 1
            val loadedMmol = AlertRepository.loadConfig(AlertType.VERY_LOW)
            assertEquals(0.6f, loadedMmol.rearmMargin!!, 0.001f)
            AlertRepository.saveConfig(loadedMmol)

            Applic.unit = 0
            val loadedMgdl = AlertRepository.loadConfig(AlertType.VERY_LOW)
            assertEquals(10f, loadedMgdl.rearmMargin!!, 0.001f)
            AlertRepository.saveConfig(loadedMgdl)
        }

        // Assert: still exactly 10, never drifted to 11.
        assertEquals(10, canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
    }

    // ------------------------------------------------------- canonical reads

    @Test
    fun canonicalMarginWinsOverLegacyMarginInBothUnits() {
        // Arrange: both keys present, canonical 20 vs legacy 10.
        seedLegacyMargin(AlertType.VERY_LOW, 10f)
        seedCanonicalMargin(AlertType.VERY_LOW, 20)

        // Act / Assert: canonical value governs in both display units.
        Applic.unit = 0
        assertEquals(20f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        Applic.unit = 1
        assertEquals(1.1f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        // Assert: reading changed nothing.
        assertEquals(20, canonicalMargin(AlertType.VERY_LOW))
        assertLegacyUnchanged(AlertType.VERY_LOW, 10f)
        assertNoMigrationMarker()
    }

    @Test
    fun storedCanonicalZeroWinsOverLegacyAndReadsZeroInBothUnits() {
        // Arrange: canonical 0 (explicit opt-out) alongside a plausible legacy value.
        seedLegacyMargin(AlertType.VERY_LOW, 10f)
        seedCanonicalMargin(AlertType.VERY_LOW, 0)

        // Act / Assert
        Applic.unit = 0
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)

        Applic.unit = 1
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)

        assertEquals(0, canonicalMargin(AlertType.VERY_LOW))
        assertLegacyUnchanged(AlertType.VERY_LOW, 10f)
    }

    @Test
    fun outOfRangeCanonicalMarginDefaultsAndNeverFallsBackToLegacy() {
        // Arrange: invalid canonical values (-1, 55) next to a plausible legacy 20.
        // 54.0546 is the canonical ceiling, so every whole value >= 55 is out of range.
        for (invalid in listOf(-1, 55, 100)) {
            alertPrefs().edit().clear().commit()
            seedLegacyMargin(AlertType.VERY_LOW, 20f)
            seedCanonicalMargin(AlertType.VERY_LOW, invalid)

            // Act / Assert: unit default in both units (not the legacy 20 / 1.1 reading),
            // and neither key is rewritten.
            Applic.unit = 1
            assertEquals(
                "canonical $invalid in mmol mode",
                AlertDefaults.THRESHOLD_REARM_MARGIN_MMOL,
                loadedMargin(AlertType.VERY_LOW),
                0.001f,
            )
            Applic.unit = 0
            assertEquals(
                "canonical $invalid in mg/dL mode",
                AlertDefaults.THRESHOLD_REARM_MARGIN_MGDL,
                loadedMargin(AlertType.VERY_LOW),
                0.001f,
            )
            assertEquals(invalid, canonicalMargin(AlertType.VERY_LOW))
            assertLegacyUnchanged(AlertType.VERY_LOW, 20f)
            assertNoMigrationMarker()
        }
    }

    @Test
    fun canonicalMargin54IsAcceptedInBothUnits() {
        // Arrange: 54 is the largest whole mg/dL at or below the 54.0546 ceiling.
        seedCanonicalMargin(AlertType.VERY_LOW, 54)

        // Act / Assert
        Applic.unit = 0
        assertEquals(54f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        Applic.unit = 1
        assertEquals(3.0f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        assertEquals(54, canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
    }

    // ---------------------------------------------------------- legacy reads

    @Test
    fun legacyOnly10ReadsAsMgDlInBothUnitsAndNoLoadOrSaveWritesAnything() {
        // Arrange: only the legacy float key, written by an old app version in mg/dL.
        seedLegacyMargin(AlertType.VERY_LOW, 10f)

        // Act: load in mmol mode and re-save the loaded config (neighbour changed).
        Applic.unit = 1
        val loadedMmol = AlertRepository.loadConfig(AlertType.VERY_LOW)
        AlertRepository.saveConfig(loadedMmol.copy(defaultSnoozeMinutes = 25))

        // Assert: 0.6 in mmol mode; legacy untouched; no canonical key, no marker.
        assertEquals(0.6f, loadedMmol.rearmMargin!!, 0.001f)
        assertLegacyUnchanged(AlertType.VERY_LOW, 10f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(25, AlertRepository.loadConfig(AlertType.VERY_LOW).defaultSnoozeMinutes)

        // Act: load in mg/dL mode and re-save there too.
        Applic.unit = 0
        val loadedMgdl = AlertRepository.loadConfig(AlertType.VERY_LOW)
        AlertRepository.saveConfig(loadedMgdl.copy(defaultSnoozeMinutes = 30))

        // Assert: 10 in mg/dL mode; still nothing written besides the neighbour field.
        assertEquals(10f, loadedMgdl.rearmMargin!!, 0.001f)
        assertLegacyUnchanged(AlertType.VERY_LOW, 10f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
    }

    @Test
    fun legacyMarginAtOrBelowThreeIsAmbiguousAndDefaultsButAboveThreeReadsAsMgDl() {
        // Arrange: 2.0 could be 2 mg/dL or 2 mmol/L — ambiguous in both units.
        seedLegacyMargin(AlertType.VERY_LOW, 2.0f)

        // Act / Assert: unit default in both units; loads (and a save of the loaded
        // defaults) persist nothing and leave the legacy value alone.
        Applic.unit = 1
        assertEquals(
            AlertDefaults.THRESHOLD_REARM_MARGIN_MMOL,
            loadedMargin(AlertType.VERY_LOW),
            0.001f,
        )
        AlertRepository.saveConfig(
            AlertRepository.loadConfig(AlertType.VERY_LOW).copy(defaultSnoozeMinutes = 25),
        )

        Applic.unit = 0
        assertEquals(
            AlertDefaults.THRESHOLD_REARM_MARGIN_MGDL,
            loadedMargin(AlertType.VERY_LOW),
            0.001f,
        )
        assertLegacyUnchanged(AlertType.VERY_LOW, 2.0f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()

        // Arrange: exactly 3.0 is still ambiguous (top of the mmol slider range).
        alertPrefs().edit().clear().commit()
        seedLegacyMargin(AlertType.VERY_LOW, 3.0f)

        Applic.unit = 1
        assertEquals(
            AlertDefaults.THRESHOLD_REARM_MARGIN_MMOL,
            loadedMargin(AlertType.VERY_LOW),
            0.001f,
        )
        Applic.unit = 0
        assertEquals(
            AlertDefaults.THRESHOLD_REARM_MARGIN_MGDL,
            loadedMargin(AlertType.VERY_LOW),
            0.001f,
        )
        assertLegacyUnchanged(AlertType.VERY_LOW, 3.0f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()

        // Arrange: 4.0 is above the ambiguous range and reads unambiguously as mg/dL.
        alertPrefs().edit().clear().commit()
        seedLegacyMargin(AlertType.VERY_LOW, 4.0f)

        Applic.unit = 0
        assertEquals(4.0f, loadedMargin(AlertType.VERY_LOW), 0.001f)
        Applic.unit = 1
        assertEquals(0.2f, loadedMargin(AlertType.VERY_LOW), 0.001f)
        assertLegacyUnchanged(AlertType.VERY_LOW, 4.0f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
    }

    @Test
    fun legacyZeroStaysZeroInBothUnitsAndIsNeverRewritten() {
        // Arrange
        seedLegacyMargin(AlertType.VERY_LOW, 0f)

        // Act / Assert: explicit opt-out survives in both units, even after a save
        // of the loaded zero margin.
        Applic.unit = 1
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)
        AlertRepository.saveConfig(
            AlertRepository.loadConfig(AlertType.VERY_LOW).copy(defaultSnoozeMinutes = 25),
        )

        Applic.unit = 0
        assertEquals(0f, loadedMargin(AlertType.VERY_LOW), 0f)

        assertLegacyUnchanged(AlertType.VERY_LOW, 0f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
    }

    @Test
    fun legacyNegativeOrAboveCanonicalCeilingDefaultsInBothUnitsAndPersistsNothing() {
        // Arrange: -1 (negative), 55 and 180 (above the 54.0546 canonical ceiling).
        for (invalid in listOf(-1f, 55f, 180f)) {
            alertPrefs().edit().clear().commit()
            seedLegacyMargin(AlertType.VERY_LOW, invalid)

            // Act / Assert: unit default in both units; legacy value untouched,
            // no canonical key and no marker created by the reads.
            Applic.unit = 1
            assertEquals(
                "legacy $invalid in mmol mode",
                AlertDefaults.THRESHOLD_REARM_MARGIN_MMOL,
                loadedMargin(AlertType.VERY_LOW),
                0.001f,
            )
            Applic.unit = 0
            assertEquals(
                "legacy $invalid in mg/dL mode",
                AlertDefaults.THRESHOLD_REARM_MARGIN_MGDL,
                loadedMargin(AlertType.VERY_LOW),
                0.001f,
            )
            assertLegacyUnchanged(AlertType.VERY_LOW, invalid)
            assertNull(canonicalMargin(AlertType.VERY_LOW))
            assertNoMigrationMarker()
        }
    }

    @Test
    fun legacyNonFiniteMarginDefaultsInBothUnitsAndPersistsNothing() {
        // Arrange: NaN and both infinities can never be a real margin.
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            alertPrefs().edit().clear().commit()
            seedLegacyMargin(AlertType.VERY_LOW, invalid)

            // Act / Assert: unit default in both units; stored value untouched.
            Applic.unit = 1
            assertEquals(
                "legacy $invalid in mmol mode",
                AlertDefaults.THRESHOLD_REARM_MARGIN_MMOL,
                loadedMargin(AlertType.VERY_LOW),
                0.001f,
            )
            Applic.unit = 0
            assertEquals(
                "legacy $invalid in mg/dL mode",
                AlertDefaults.THRESHOLD_REARM_MARGIN_MGDL,
                loadedMargin(AlertType.VERY_LOW),
                0.001f,
            )
            val persisted = legacyMargin(AlertType.VERY_LOW)
            assertTrue(
                "legacy $invalid must be stored unchanged",
                persisted != null &&
                    ((persisted.isNaN() && invalid.isNaN()) || persisted == invalid),
            )
            assertNull(canonicalMargin(AlertType.VERY_LOW))
            assertNoMigrationMarker()
        }
    }

    @Test
    fun legacyMarginAtCanonicalCeiling54Point0546IsAcceptedInBothUnits() {
        // Arrange: exactly the canonical ceiling (3 mmol/L expressed in mg/dL).
        seedLegacyMargin(AlertType.VERY_LOW, 54.0546f)

        // Act / Assert: accepted as mg/dL — 3.0 in mmol mode, 54.0546 in mg/dL mode.
        Applic.unit = 1
        assertEquals(3.0f, loadedMargin(AlertType.VERY_LOW), 0.001f)
        // Re-saving the loaded 3.0 must not materialise a canonical key either.
        AlertRepository.saveConfig(
            AlertRepository.loadConfig(AlertType.VERY_LOW).copy(defaultSnoozeMinutes = 25),
        )

        Applic.unit = 0
        assertEquals(54.0546f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        assertLegacyUnchanged(AlertType.VERY_LOW, 54.0546f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
    }

    @Test
    fun legacyCanonicalisedMargin10Point81092ReadsAs0Point6MmolAnd10Point81MgDl() {
        // Arrange: value an old canonicalising build persisted for a 0.6 mmol margin.
        seedLegacyMargin(AlertType.VERY_LOW, 10.81092f)

        // Act / Assert: same physical margin in both units, stored float untouched.
        Applic.unit = 1
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        Applic.unit = 0
        assertEquals(10.81092f, loadedMargin(AlertType.VERY_LOW), 0.01f)

        assertLegacyUnchanged(AlertType.VERY_LOW, 10.81092f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
    }

    @Test
    fun noSaveOrSyncPathEverWritesTheLegacyKey() {
        // Arrange: only the legacy key exists, holding an old canonicalised float.
        seedLegacyMargin(AlertType.VERY_LOW, 10.81092f)
        Applic.unit = 1

        // Act 1: consciously change the margin via saveConfig (0.6 -> 0.7 mmol).
        AlertRepository.saveConfig(
            AlertRepository.loadConfig(AlertType.VERY_LOW).copy(rearmMargin = 0.7f),
        )

        // Assert 1: canonical Int 13 written; legacy float byte-identical.
        assertEquals(13, canonicalMargin(AlertType.VERY_LOW))
        assertLegacyUnchanged(AlertType.VERY_LOW, 10.81092f)
        assertNoMigrationMarker()

        // Act 2: a real change arriving via phone sync (0.7 -> 0.8 mmol).
        val applied = WearAlertConfigSync.apply(
            syncSnapshot(sourceIsMmol = true, rearmMargin = 0.8f),
            targetIsMmol = true,
        )

        // Assert 2: canonical Int 14 written; legacy float still byte-identical.
        assertEquals(1, applied)
        assertEquals(14, canonicalMargin(AlertType.VERY_LOW))
        assertLegacyUnchanged(AlertType.VERY_LOW, 10.81092f)
        assertNoMigrationMarker()
        assertEquals(0.8f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        Applic.unit = 0
        assertEquals(14f, loadedMargin(AlertType.VERY_LOW), 0.001f)
        assertLegacyUnchanged(AlertType.VERY_LOW, 10.81092f)
    }

    // ------------------------------------------------------------- wear sync

    @Test
    fun resolveForTargetReturnsExistingDisplayValueWhenIncomingMatchesItsConversion() {
        // Arrange: phone sends 0.6 mmol; watch locally holds 10 mg/dL (or 0.6 mmol).
        val incomingMmol = AlertConfig(
            type = AlertType.VERY_LOW,
            enabled = true,
            threshold = 3.2f,
            rearmMargin = 0.6f,
        )
        val existingMgdl = AlertConfig(
            type = AlertType.VERY_LOW,
            enabled = true,
            threshold = 58f,
            rearmMargin = 10f,
        )
        val existingMmol = AlertConfig(
            type = AlertType.VERY_LOW,
            enabled = true,
            threshold = 3.2f,
            rearmMargin = 0.6f,
        )

        // Act
        val resolvedMgdl = WearAlertConfigSync.resolveForTarget(
            incomingMmol, existingMgdl, sourceIsMmol = true, targetIsMmol = false,
        )
        val resolvedMmol = WearAlertConfigSync.resolveForTarget(
            incomingMmol, existingMmol, sourceIsMmol = true, targetIsMmol = true,
        )
        val resolvedChanged = WearAlertConfigSync.resolveForTarget(
            incomingMmol.copy(rearmMargin = 0.7f), existingMgdl,
            sourceIsMmol = true, targetIsMmol = false,
        )

        // Assert: unchanged margin keeps the existing display value (10, not the
        // converted 11); a real change (0.7 mmol) still converts to 13 mg/dL.
        assertEquals(10f, resolvedMgdl.rearmMargin!!, 0.001f)
        assertEquals(0.6f, resolvedMmol.rearmMargin!!, 0.001f)
        assertEquals(13f, resolvedChanged.rearmMargin!!, 0.001f)
    }

    @Test
    fun syncOfUnchangedMmolMarginLeavesCanonical10OnMgDlWatch() {
        // Arrange: watch in mg/dL mode with canonical 10; phone sends the same
        // physical margin as 0.6 mmol.
        seedCanonicalMargin(AlertType.VERY_LOW, 10)
        Applic.unit = 0

        // Act
        val applied = WearAlertConfigSync.apply(
            syncSnapshot(sourceIsMmol = true, rearmMargin = 0.6f),
            targetIsMmol = false,
        )

        // Assert: canonical key untouched (not converted to 11), nothing else written.
        assertEquals(1, applied)
        assertEquals(10, canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(10f, loadedMargin(AlertType.VERY_LOW), 0.001f)
    }

    @Test
    fun syncOfUnchangedMmolMarginLeavesCanonical10OnMmolWatch() {
        // Arrange: watch in mmol mode with canonical 10 (displays as 0.6);
        // phone sends 0.6 mmol — no 10 -> 0.6 -> 11 round-trip may happen.
        seedCanonicalMargin(AlertType.VERY_LOW, 10)
        Applic.unit = 1

        // Act
        val applied = WearAlertConfigSync.apply(
            syncSnapshot(sourceIsMmol = true, rearmMargin = 0.6f),
            targetIsMmol = true,
        )

        // Assert
        assertEquals(1, applied)
        assertEquals(10, canonicalMargin(AlertType.VERY_LOW))
        assertNull(legacyMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(0.6f, loadedMargin(AlertType.VERY_LOW), 0.001f)
    }

    @Test
    fun syncOfChangedMmolMarginWritesRoundedCanonical13() {
        // Arrange: watch in mmol mode with canonical 10; phone changes margin to 0.7.
        seedCanonicalMargin(AlertType.VERY_LOW, 10)
        Applic.unit = 1

        // Act
        val applied = WearAlertConfigSync.apply(
            syncSnapshot(sourceIsMmol = true, rearmMargin = 0.7f),
            targetIsMmol = true,
        )

        // Assert: round(0.7 * 18.0182) == 13 stored; reads 0.7 / 13.
        assertEquals(1, applied)
        assertEquals(13, canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(0.7f, loadedMargin(AlertType.VERY_LOW), 0.001f)

        Applic.unit = 0
        assertEquals(13f, loadedMargin(AlertType.VERY_LOW), 0.001f)
    }

    @Test
    fun syncOfUnchangedMarginOverLegacyOnlyLeavesLegacyUntouchedAndCreatesNoCanonicalKey() {
        // Arrange: watch in mg/dL mode holding only the legacy float 10;
        // phone sends the same physical margin as 0.6 mmol.
        seedLegacyMargin(AlertType.VERY_LOW, 10f)
        Applic.unit = 0

        // Act
        val applied = WearAlertConfigSync.apply(
            syncSnapshot(sourceIsMmol = true, rearmMargin = 0.6f),
            targetIsMmol = false,
        )

        // Assert: legacy float byte-identical, canonical key still absent.
        assertEquals(1, applied)
        assertLegacyUnchanged(AlertType.VERY_LOW, 10f)
        assertNull(canonicalMargin(AlertType.VERY_LOW))
        assertNoMigrationMarker()
        assertEquals(10f, loadedMargin(AlertType.VERY_LOW), 0.001f)
    }
}
