package app.aaps.core.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AfrezzaIobTest {

    private val minute = 60_000L
    private val inhaled = ICfg("Afrezza", 240 * minute, 55 * minute, isInhaled = true)
    private val pump = ICfg("Pump", 480 * minute, 55 * minute)

    private fun dose(cartridge: Int) = BS(
        timestamp = 0L, amount = cartridge / 2.0, type = BS.Type.NORMAL,
        notes = "Afrezza inhaled ($cartridge U)", iCfg = inhaled
    )

    @Test
    fun recordedAmountIsUsedOnceAndEachCartridgeHasItsOwnDuration() {
        for ((cartridge, cutoff) in listOf(4 to 109, 8 to 159, 12 to 187)) {
            val bolus = dose(cartridge)
            assertEquals(bolus.amount, bolus.iobCalc(0).iobContrib, 1e-10)
            assertTrue(bolus.iobCalc((cutoff - 1) * minute).iobContrib > 0.0)
            assertEquals(0.0, bolus.iobCalc(cutoff * minute).iobContrib)
            assertEquals(0.0, bolus.iobCalc(cutoff * minute).activityContrib)
        }
    }

    @Test
    fun pumpAndUnrecognizedRecordsKeepTheirSavedCurve() {
        for (bolus in listOf(
            dose(8).copy(iCfg = pump),
            dose(8).copy(ids = IDs(pumpId = 42)),
            dose(8).copy(notes = null),
            dose(8).copy(amount = 8.0),
            dose(8).copy(isBasalInsulin = true)
        )) {
            val now = 90 * minute
            assertEquals(bolus.iCfg.iobCalcForTreatment(bolus, now), bolus.iobCalc(now))
        }
    }
}
