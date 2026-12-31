package app.aaps.core.objects.insulin

import app.aaps.core.data.model.AfrezzaInsulinModel
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.utils.DateUtil
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Records a user-confirmed inhalation in the treatment history. */
@SingleIn(AppScope::class)
@Inject
class AfrezzaDoseLogger(
    private val config: Config,
    private val persistence: PersistenceLayer,
    private val dateUtil: DateUtil
) {

    val isAvailable: Boolean get() = !config.AAPSCLIENT

    suspend fun record(units: Int, source: Sources = Sources.InsulinDialog): Boolean {
        val amount = recordedAmount(units) ?: return false
        if (!isAvailable) return false
        val result = persistence.insertOrUpdateBolus(
            bolus = BS(timestamp = dateUtil.now(), amount = amount, type = BS.Type.NORMAL, notes = "Afrezza inhaled ($units U)", iCfg = ICfg(AfrezzaInsulinModel.LABEL, AfrezzaInsulinModel.MAX_DURATION_MS, 3_300_000L)),
            action = Action.BOLUS,
            source = source
        )
        return result.inserted.isNotEmpty()
    }

    companion object {

        fun confirmationMessage(units: Int): String? {
            val amount = recordedAmount(units) ?: return null
            val initialIob = AfrezzaInsulinModel.initialIob(amount).toInt()
            return "Record the $units U cartridge you already inhaled?\nInitial amount counted for IOB: $initialIob U\nIOB curve: Trio draft"
        }

        // Store labelled units so the Trio model can select timing before applying potency.
        fun recordedAmount(units: Int): Double? = when (units) {
            4, 8, 12 -> units.toDouble()
            else -> null
        }
    }
}
