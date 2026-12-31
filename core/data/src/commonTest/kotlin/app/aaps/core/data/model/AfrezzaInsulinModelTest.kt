package app.aaps.core.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AfrezzaInsulinModelTest {

    @Test
    fun matchesPinnedTrioAnchorsAndContributions() {
        assertEquals(33.4 to 109.0, AfrezzaInsulinModel.timing(4.0))
        assertEquals(42.6 to 186.7, AfrezzaInsulinModel.timing(12.0))
        assertEquals(55.0 to 384.6, AfrezzaInsulinModel.timing(48.0))
        assertEquals(AfrezzaInsulinModel.timing(4.0), AfrezzaInsulinModel.timing(2.0))
        assertEquals(AfrezzaInsulinModel.timing(48.0), AfrezzaInsulinModel.timing(60.0))

        val expectedAtHour = listOf(
            Triple(4.0, 0.5377210949184708, 0.022893686505265815),
            Triple(12.0, 3.048075792611508, 0.057956953588940395),
            Triple(48.0, 16.41920621384042, 0.17009975577802866)
        )
        for ((dose, iob, activity) in expectedAtHour) {
            val result = externalDose(dose).iobCalc(3_600_000L)
            assertEquals(iob, result.iobContrib, 1e-10)
            assertEquals(activity, result.activityContrib, 1e-10)
        }
    }

    @Test
    fun countsLabelledUnitsOnceAndStaysFiniteAroundTheSingularity() {
        for (dose in listOf(2.0, 4.0, 4.5077, 8.0, 12.0, 24.0, 48.0, 60.0)) {
            val record = externalDose(dose)
            assertEquals(dose, record.amount)
            var previous = dose * 0.5
            assertEquals(previous, record.iobCalc(0L).iobContrib, 1e-10)
            for (minute in 1..385) {
                val result = record.iobCalc(minute * 60_000L)
                assertTrue(result.iobContrib in -1e-10..(previous + 1e-10))
                assertTrue(result.activityContrib.isFinite() && result.activityContrib >= 0)
                previous = result.iobContrib
            }
            assertEquals(0.0, previous)
        }
    }

    @Test
    fun keepsTheExistingCurveForOrdinaryInsulinAndPumpRecords() {
        val afrezza = externalDose(8.0)
        val pumpRecord = afrezza.copy(ids = IDs(pumpId = 42))
        val otherInsulin = afrezza.copy(iCfg = afrezza.iCfg.copy(insulinLabel = "Other"))
        for (record in listOf(pumpRecord, otherInsulin)) {
            val expected = record.iCfg.iobCalcForTreatment(record, 3_600_000L)
            assertEquals(expected.iobContrib, record.iobCalc(3_600_000L).iobContrib)
            assertEquals(expected.activityContrib, record.iobCalc(3_600_000L).activityContrib)
        }
        assertEquals(0.0, afrezza.copy(isValid = false).iobCalc(0L).iobContrib)
        assertEquals(0.0, afrezza.iobCalc(-1L).iobContrib)
        assertEquals(0.0, afrezza.iobCalc(AfrezzaInsulinModel.MAX_DURATION_MS).iobContrib)
    }

    private fun externalDose(dose: Double) = BS(
        timestamp = 0L,
        amount = dose,
        type = BS.Type.NORMAL,
        iCfg = ICfg(AfrezzaInsulinModel.LABEL, 18_000_000L, 3_300_000L)
    )
}
