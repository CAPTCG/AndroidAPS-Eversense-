package app.aaps.core.data.model

import app.aaps.core.data.iob.Iob
import kotlin.math.exp
import kotlin.math.ln

/**
 * Insulin on board from this bolus at [time].
 *
 * Lives next to the model because that is all it touches: the work is done by
 * [ICfg.iobCalcForTreatment], which is already here. It used to sit in `:core:objects`, which made
 * every chart that draws an insulin curve depend on that module.
 */
fun BS.iobCalc(time: Long): Iob =
    if (!isValid || type == BS.Type.PRIMING) Iob()
    else afrezzaIob(time) ?: iCfg.iobCalcForTreatment(this, time)

/**
 * Trio PR #1919, draft aadf88e55b: logarithmic interpolation of the 4 U and 12 U anchors.
 * AAPS already stores the equivalent amount, so use the cartridge label only to choose timing.
 */
private fun BS.afrezzaIob(time: Long): Iob? {
    if (!iCfg.isInhaled || type != BS.Type.NORMAL || isBasalInsulin || ids.pumpId != null) return null
    val cartridge = when (notes) {
        "Afrezza inhaled (4 U)", "Afrezza inhaled (4 U) • Trio draft" -> 4
        "Afrezza inhaled (8 U)", "Afrezza inhaled (8 U) • Trio draft" -> 8
        "Afrezza inhaled (12 U)", "Afrezza inhaled (12 U) • Trio draft" -> 12
        else -> return null
    }
    if (amount != cartridge / 2.0) return null

    val elapsed = (time - timestamp) / 60_000.0
    val fraction = ln(cartridge / 4.0) / ln(3.0)
    val peak = 33.4 + (42.6 - 33.4) * fraction
    val duration = 109.0 + (186.7 - 109.0) * fraction
    if (elapsed < 0 || elapsed >= duration) return Iob()

    val tau = peak * (1 - peak / duration) / (1 - 2 * peak / duration)
    val a = 2 * tau / duration
    val scale = 1 / (1 - a + (1 + a) * exp(-duration / tau))
    val decay = exp(-elapsed / tau)
    return Iob(
        iobContrib = amount * (1 - scale * (1 - a) *
            ((elapsed * elapsed / (tau * duration * (1 - a)) - elapsed / tau - 1) * decay + 1)),
        activityContrib = amount * (scale / (tau * tau)) * elapsed * (1 - elapsed / duration) * decay
    )
}
