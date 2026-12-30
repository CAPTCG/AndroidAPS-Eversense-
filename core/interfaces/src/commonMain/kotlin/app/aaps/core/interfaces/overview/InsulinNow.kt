package app.aaps.core.interfaces.overview

import app.aaps.core.interfaces.overview.graph.TbrDisplayData
import app.aaps.core.interfaces.overview.graph.TbrState
import kotlinx.serialization.Serializable

/** Which way insulin goes against the profile now, see [insulinDirection]. Travels in the wear status. */
@Serializable
enum class InsulinDirection { MORE, LESS, NONE }

/**
 * Which way the loop moves insulin now. The loop's insulin required says only "more": the algorithm sets it when
 * the loop wants more insulin than the profile gives and leaves it at 0 otherwise, never below. So more comes from
 * it or from an SMB of the last loop run, also when the temp basal is 0 % at the same time; otherwise the temp
 * basal tells: below the profile less, above it more, none no change.
 *
 * @param insulinReq the last loop run's insulin required, null when there is no recent run, it has none, or the loop
 * does not give it by itself (open loop, or the loop is paused or disabled)
 */
fun insulinDirection(insulinReq: Double?, smbGiven: Boolean, tbr: TbrState): InsulinDirection = when {
    smbGiven || (insulinReq ?: 0.0) > 0.0 -> InsulinDirection.MORE
    tbr == TbrState.LOW                  -> InsulinDirection.LESS
    tbr == TbrState.HIGH                 -> InsulinDirection.MORE
    else                                 -> InsulinDirection.NONE
}

/**
 * What the loop does with insulin now, as the overview's insulin-now chip and the watch show it.
 *
 * @param direction which way the loop moves insulin, see [insulinDirection]
 * @param rateText the temp basal as a share of the profile basal, "100%" with none running
 * @param smbText the SMB the last loop run gave, with its unit ("0.40 U"), or empty. Empty also when the loop does not
 * give insulin by itself now
 */
data class InsulinNow(
    val direction: InsulinDirection = InsulinDirection.NONE,
    val rateText: String = "",
    val smbText: String = ""
) {
    val displayText: String
        get() {
            val arrow = when (direction) {
                InsulinDirection.MORE -> "↑"
                InsulinDirection.LESS -> "↓"
                InsulinDirection.NONE -> ""
            }
            return listOf(arrow, rateText, smbText).filter { it.isNotEmpty() }.joinToString(" ")
        }
}

/**
 * One source for what the loop does with insulin now and for the SMB state, so the overview and the watch never
 * show different things. On a client the last loop run is the master's, from its device status.
 */
interface InsulinNowProvider {

    fun smbState(switchedOn: Boolean, now: Long): SmbState

    /**
     * The last loop run counts only in closed loop and low glucose suspend. In the other modes nobody gives the insulin
     * of its result, so the temp basal alone tells.
     *
     * @param tbr the temp basal as the overview cache has it, or null; one that has ended by [now] counts as none
     * @param now the time to judge the temp basal and the last loop run by
     */
    suspend fun insulinNow(tbr: TbrDisplayData?, now: Long): InsulinNow
}

@Serializable
enum class SmbState { OFF, ON, BLOCKED }
