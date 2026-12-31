package app.aaps.core.data.model

import app.aaps.core.data.iob.Iob
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.nextUp
import kotlin.math.pow

/**
 * Draft Trio Afrezza model, pinned to 5b8a6ae2b45c (PR #1919).
 * External Afrezza records store labelled units. The potency is applied only to curve contributions.
 */
object AfrezzaInsulinModel {

    const val LABEL = "Afrezza"
    const val MAX_DURATION_MS = 23_076_000L
    private const val POTENCY = 0.5

    private data class Anchor(val logDose: Double, val peak: Double, val end: Double)

    private val low = Anchor(ln(4.0), 33.4, 109.0)
    private val middle = Anchor(ln(12.0), 42.6, 186.7)
    private val high = Anchor(ln(48.0), 55.0, 384.6)

    fun appliesTo(bolus: BS): Boolean =
        bolus.iCfg.insulinLabel.equals(LABEL, ignoreCase = true) &&
            bolus.type == BS.Type.NORMAL && !bolus.isBasalInsulin &&
            bolus.ids.pumpId == null && bolus.ids.temporaryId == null && bolus.ids.pumpSerial == null

    internal fun timing(labelledDose: Double): Pair<Double, Double> {
        val logDose = ln(labelledDose)
        if (logDose <= low.logDose) return low.peak to low.end
        if (logDose >= high.logDose) return high.peak to high.end
        val start = if (logDose <= middle.logDose) low else middle
        val end = if (logDose <= middle.logDose) middle else high
        val fraction = (logDose - start.logDose) / (end.logDose - start.logDose)
        return (start.peak + (end.peak - start.peak) * fraction) to
            (start.end + (end.end - start.end) * fraction)
    }

    private data class Constants(val tau: Double, val c0: Double, val c1: Double, val c2: Double)

    private fun constants(peak: Double, end: Double): Constants {
        val tau = peak * (1 - peak / end) / (1 - 2 * peak / end)
        val a = 2 * tau / end
        val scale = 1 / (1 - a + (1 + a) * exp(-end / tau))
        return Constants(tau, scale / tau.pow(2), scale * (1 - a), tau * end * (1 - a))
    }

    fun initialIob(labelledDose: Double): Double = labelledDose * POTENCY

    internal fun contributions(labelledDose: Double, minutes: Double): Iob {
        if (!labelledDose.isFinite() || labelledDose <= 0 || minutes < 0) return Iob()
        val (peak, end) = timing(labelledDose)
        if (minutes >= end) return Iob()
        val initial = constants(peak, end)
        // Trio's guard for the zero denominator around 4.5077 labelled units.
        val curve = if (initial.c2 == 0.0) constants(peak.nextUp(), end) else initial
        val insulin = initialIob(labelledDose)
        val decay = exp(-minutes / curve.tau)
        val activity = insulin * curve.c0 * minutes * (1 - minutes / end) * decay
        val iob = insulin * (1 - curve.c1 * ((minutes.pow(2) / curve.c2 - minutes / curve.tau - 1) * decay + 1))
        return if (iob.isFinite() && activity.isFinite()) Iob(iobContrib = iob, activityContrib = activity) else Iob()
    }
}
