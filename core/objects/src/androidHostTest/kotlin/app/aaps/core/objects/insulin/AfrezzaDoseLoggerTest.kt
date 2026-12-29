package app.aaps.core.objects.insulin

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.objects.insulin.AfrezzaDoseLogger.Curve
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AfrezzaDoseLoggerTest {

    private val config = mock<Config>()
    private val insulinManager = mock<InsulinManager>()
    private val hardLimits = mock<HardLimits>()
    private val persistence = mock<PersistenceLayer>()
    private val preferences = mock<Preferences>()
    private val logger = AfrezzaDoseLogger(config, insulinManager, hardLimits, persistence, mock<DateUtil>(), preferences)

    @Test
    fun confirmationShowsCartridgeAndRecordedAmounts() {
        for ((cartridge, recorded) in listOf(4 to 2, 8 to 4, 12 to 6)) {
            assertEquals(
                "Record the $cartridge U cartridge you already inhaled?\nAmount recorded for IOB: $recorded U\nIOB curve: Trio draft",
                AfrezzaDoseLogger.confirmationMessage(cartridge, Curve.TRIO)
            )
        }
        assertNull(AfrezzaDoseLogger.confirmationMessage(6, Curve.AAPS))
        verifyNoInteractions(persistence)
    }

    @Test
    fun recordsTheApprovedCartridgeMappingWithInhaledIdentity() = runTest {
        val inhaled = ICfg("Afrezza", 16_200_000L, 3_300_000L, isInhaled = true)
        whenever(insulinManager.insulins).thenReturn(arrayListOf(inhaled.copy(insulinLabel = "Injected", isInhaled = false), inhaled))
        whenever(hardLimits.diaInhaledRange()).thenReturn(3.0..5.0)
        whenever(hardLimits.peakInhaledRange()).thenReturn(30..75)
        val saved = mutableListOf<BS>()
        whenever(persistence.insertOrUpdateBolus(any(), any(), any(), anyOrNull())).thenAnswer {
            val bolus = it.getArgument<BS>(0)
            saved += bolus
            PersistenceLayer.TransactionResult<BS>().apply { inserted.add(bolus) }
        }

        for (units in listOf(4, 8, 12)) assertTrue(logger.record(units, Curve.TRIO))

        assertEquals(listOf(2.0, 4.0, 6.0), saved.map { it.amount })
        assertEquals(listOf(4, 8, 12).map { "Afrezza inhaled ($it U) • Trio draft" }, saved.map { it.notes })
        logger.record(8, Curve.AAPS)
        assertEquals("Afrezza inhaled (8 U) • Saved AAPS profile", saved.last().notes)
        assertTrue(saved.all { it.iCfg.isInhaled && it.ids.pumpId == null })
    }

    @Test
    fun missingPreferenceDefaultsToAapsAndAnExplicitTrioChoiceIsPreserved() {
        val key = BooleanNonKey.AfrezzaUseSavedCurve
        whenever(preferences.get(key)).thenAnswer { key.defaultValue }
        assertEquals(Curve.AAPS, logger.selectedCurve())

        logger.selectCurve(Curve.TRIO)
        verify(preferences).put(key, false)
        whenever(preferences.get(key)).thenReturn(false)
        assertEquals(Curve.TRIO, logger.selectedCurve())
    }

    @Test
    fun invalidCartridgesAndClientRequestsDoNotWriteTreatments() = runTest {
        assertFalse(logger.record(6, Curve.AAPS))

        whenever(config.AAPSCLIENT).thenReturn(true)
        assertFalse(logger.record(4, Curve.AAPS))

        verifyNoInteractions(persistence)
    }
}
