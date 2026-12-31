package app.aaps.core.objects.insulin

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.AfrezzaInsulinModel
import app.aaps.core.data.model.iobCalc
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.utils.DateUtil
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AfrezzaDoseLoggerTest {

    private val config = mock<Config>()
    private val persistence = mock<PersistenceLayer>()
    private val logger = AfrezzaDoseLogger(config, persistence, mock<DateUtil>())

    @Test
    fun recordsLabelledUnitsAndAppliesPotencyOnce() = runTest {
        val saved = mutableListOf<BS>()
        whenever(persistence.insertOrUpdateBolus(any(), any(), any(), anyOrNull())).thenAnswer {
            val bolus = it.getArgument<BS>(0)
            saved += bolus
            PersistenceLayer.TransactionResult<BS>().apply { inserted.add(bolus) }
        }

        for (units in listOf(4, 8, 12)) assertTrue(logger.record(units))

        assertEquals(listOf(4.0, 8.0, 12.0), saved.map { it.amount })
        assertEquals(listOf(2.0, 4.0, 6.0), saved.map { it.iobCalc(it.timestamp).iobContrib })
        assertTrue(saved.all(AfrezzaInsulinModel::appliesTo))
        assertTrue(AfrezzaDoseLogger.confirmationMessage(8)!!.contains("Initial amount counted for IOB: 4 U"))
    }

    @Test
    fun invalidCartridgesAndClientRequestsDoNotWriteTreatments() = runTest {
        assertFalse(logger.record(6))

        whenever(config.AAPSCLIENT).thenReturn(true)
        assertFalse(logger.record(4))

        verifyNoInteractions(persistence)
    }
}
