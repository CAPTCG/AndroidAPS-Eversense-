package app.aaps.plugins.aps.openAPSSMB

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.iobCalc
import kotlin.math.ceil
import kotlin.math.ln
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.core.interfaces.aps.RT
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Test

/**
 * Offline comparison only. The draft model is from nightscout/Trio PR #1919 at aadf88e55b.
 * Both controllers see the same virtual response model within each scenario.
 */
class OfflineAfrezzaReplayTest : TestBaseWithProfile() {
    private fun profile() = OapsProfile(
        dia = 8.0,
        min_5m_carbimpact = 0.0,
        max_iob = 7.0,
        max_daily_basal = 1.0,
        max_basal = 4.0,
        min_bg = 100.0,
        max_bg = 100.0,
        target_bg = 100.0,
        carb_ratio = 10.0,
        sens = 30.0,
        autosens_adjust_targets = false,
        max_daily_safety_multiplier = 3.0,
        current_basal_safety_multiplier = 4.0,
        high_temptarget_raises_sensitivity = false,
        low_temptarget_lowers_sensitivity = false,
        sensitivity_raises_target = false,
        resistance_lowers_target = false,
        adv_target_adjustments = false,
        exercise_mode = false,
        half_basal_exercise_target = 160,
        maxCOB = 120,
        skip_neutral_temps = false,
        remainingCarbsCap = 90,
        enableUAM = true,
        A52_risk_enable = false,
        SMBInterval = 3,
        enableSMB_with_COB = false,
        enableSMB_with_temptarget = false,
        allowSMB_with_high_temptarget = false,
        enableSMB_always = true,
        enableSMB_after_carbs = false,
        maxSMBBasalMinutes = 30,
        maxUAMSMBBasalMinutes = 30,
        bolus_increment = 0.1,
        carbsReqThreshold = 1,
        current_basal = 1.0,
        temptargetSet = false,
        autosens_max = 1.2,
        out_units = "mg/dl",
        lgsThreshold = null,
        variable_sens = 30.0,
        insulinDivisor = 75,
        TDD = 40.0
    )


    private val zero = 1656358800000L
    private val minute = 60_000L
    private val pumpConfig = ICfg("Synthetic pump insulin", 480 * minute, 55 * minute)

    private class State(overlap: Boolean, pumpConfig: ICfg, zero: Long, minute: Long) {
        val pump = mutableListOf<BS>()
        val basal = mutableListOf<BS>()
        val glucose = mutableListOf(180.0)
        var rate = 1.0
        var expires = 0
        var deliveredSmb = 0.0
        var deliveredBasal = 0.0
        var lastBolus = zero
        init {
            if (overlap) pump += BS(timestamp = zero - 30 * minute, amount = 3.0, type = BS.Type.NORMAL, iCfg = pumpConfig)
        }
        fun bg(at: Int): Double = glucose[(at / 5).coerceAtLeast(0)]
    }

    private fun run(at: Int, cartridge: Int, state: State, trio: Boolean): RT {
        val now = zero + at * minute
        val f = ln(cartridge / 4.0) / ln(3.0)
        val peak = if (trio) 33.4 + 9.2 * f else 55.0
        val end = if (trio) 109.0 + 77.7 * f else 240.0
        val inhaled = BS(timestamp = zero, amount = cartridge / 2.0, type = BS.Type.NORMAL,
            notes = "Afrezza inhaled ($cartridge U)", iCfg = ICfg("Afrezza", 240 * minute, 55 * minute, isInhaled = true))
        val forecast = Array(48) { i ->
            val t = now + i * 5 * minute
            val age = at + i * 5.0
            val expected = trioContribution(inhaled.amount, age, peak, end)
            val actual = if (trio) inhaled.iobCalc(t) else inhaled.iCfg.iobCalcForTreatment(inhaled, t)
            if (trio) {
                check(kotlin.math.abs(actual.iobContrib - expected.first) < 1e-9)
                check(kotlin.math.abs(actual.activityContrib - expected.second) < 1e-9)
            }
            val af = actual.iobContrib to actual.activityContrib
            val pump = state.pump.map { it.iobCalc(t) }
            val basal = state.basal.map { it.iobCalc(t) }
            val total = IobTotal(t, iob = af.first + pump.sumOf { it.iobContrib } + basal.sumOf { it.iobContrib },
                activity = af.second + pump.sumOf { it.activityContrib } + basal.sumOf { it.activityContrib },
                basaliob = basal.sumOf { it.iobContrib }, lastBolusTime = state.lastBolus)
            var zeroIob = 0.0
            var zeroActivity = 0.0
            val elapsed = i * 5 - 1
            if (elapsed > 0) {
                val count = ceil(elapsed / 5.0).toInt()
                val spacing = elapsed.toDouble() / count
                repeat(count) { j ->
                    val omitted = BS(timestamp = now + minute + ((j + 0.5) * spacing * minute).toLong(),
                        amount = -spacing / 60.0, type = BS.Type.NORMAL, iCfg = pumpConfig).iobCalc(t)
                    zeroIob += omitted.iobContrib
                    zeroActivity += omitted.activityContrib
                }
            }
            total.iobWithZeroTemp = total.copy(iob = total.iob + zeroIob, activity = total.activity + zeroActivity, basaliob = total.basaliob + zeroIob)
            total
        }
        return DetermineBasalSMB(profileUtil, fabricPrivacy).determine_basal(
            glucose_status = GlucoseStatusSMB(state.bg(at), 0.0, state.bg(at) - state.bg(at - 5),
                (state.bg(at) - state.bg(at - 15)) / 3, (state.bg(at) - state.bg(at - 40)) / 8, now),
            currenttemp = CurrentTemp((state.expires - at).coerceAtLeast(0), state.rate, null),
            iob_data_array = forecast,
            profile = profile(),
            autosens_data = AutosensResult(ratio = 1.0),
            meal_data = MealData(carbs = 0.0, mealCOB = 0.0, slopeFromMaxDeviation = 0.0,
                slopeFromMinDeviation = 0.0, lastBolusTime = state.lastBolus, lastCarbTime = zero - 240 * minute),
            microBolusAllowed = true, currentTime = now, flatBGsDetected = false, dynIsfMode = false
        )
    }

    private fun trioContribution(amount: Double, t: Double, peak: Double, end: Double): Pair<Double, Double> {
        if (t >= end) return 0.0 to 0.0
        val tau = peak * (1 - peak / end) / (1 - 2 * peak / end)
        val a = 2 * tau / end
        val s = 1 / (1 - a + (1 + a) * kotlin.math.exp(-end / tau))
        val d = kotlin.math.exp(-t / tau)
        return amount * (1 - s * (1 - a) * ((t * t / (tau * end * (1 - a)) - t / tau - 1) * d + 1)) to
            amount * s / (tau * tau) * t * (1 - t / end) * d
    }

    @Test fun replay() {
        for (trioPlant in listOf(false, true)) for (overlap in listOf(false, true)) for (dose in listOf(4, 8, 12)) for (trio in listOf(false, true)) {
            val state = State(overlap, pumpConfig, zero, minute)
            val fraction = ln(dose / 4.0) / ln(3.0)
            val plantPeak = if (trioPlant) 33.4 + 9.2 * fraction else 55.0
            val plantEnd = if (trioPlant) 109.0 + 77.7 * fraction else 240.0
            for (t in 0 until 240 step 5) {
                val now = zero + t * minute
                if (t >= state.expires) state.rate = 1.0
                val recommendation = run(t, dose, state, trio)
                check(recommendation.eventualBG != null)
                val smb = recommendation.units ?: 0.0
                if (smb > 0) {
                    state.pump += BS(timestamp = now, amount = smb, type = BS.Type.NORMAL, iCfg = pumpConfig)
                    state.deliveredSmb += smb
                    state.lastBolus = now
                }
                val duration = recommendation.duration
                val rate = recommendation.rate
                if (duration != null && rate != null) {
                    state.expires = t + duration
                    state.rate = if (duration > 0) rate else 1.0
                }
                val end = minOf(t + 5, state.expires).coerceAtLeast(t)
                val activeMinutes = end - t
                val basalUnits = (state.rate * activeMinutes + (5 - activeMinutes)) / 60.0
                state.deliveredBasal += basalUnits
                if (activeMinutes > 0) {
                    state.basal += BS(timestamp = now + activeMinutes * minute / 2, amount = (state.rate - 1) * activeMinutes / 60.0,
                        type = BS.Type.NORMAL, iCfg = pumpConfig)
                }
                val next = now + 5 * minute
                // Virtual plant: scheduled basal balances background needs. Integrate excess insulin
                // effect from the drop in remaining IOB, then add a fixed glucose disturbance.
                val usedByPump = (state.pump + state.basal).sumOf {
                    val start = maxOf(now, it.timestamp)
                    it.iobCalc(start).iobContrib - it.iobCalc(next).iobContrib
                }
                val rise = when {
                    t < 90 -> 5.5
                    t < 150 -> 1.0
                    else -> 0.0
                }
                val usedByAfrezza = trioContribution(dose / 2.0, t.toDouble(), plantPeak, plantEnd).first -
                    trioContribution(dose / 2.0, t + 5.0, plantPeak, plantEnd).first
                val glucose = state.bg(t) + rise - 30.0 * (usedByPump + usedByAfrezza)
                check(glucose.isFinite())
                state.glucose += glucose
                println("CLOSED," + listOf(trioPlant,overlap,dose,trio,t+5,glucose,recommendation.eventualBG,smb,state.rate,
                    state.deliveredSmb,state.deliveredBasal,state.deliveredSmb+state.deliveredBasal).joinToString(","))
            }
        }
    }
}
