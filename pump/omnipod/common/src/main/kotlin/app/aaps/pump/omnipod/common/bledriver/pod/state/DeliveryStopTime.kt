package app.aaps.pump.omnipod.common.bledriver.pod.state

import app.aaps.pump.omnipod.common.bledriver.pod.definition.isFault
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse

internal fun AlarmStatusResponse.deliveryStoppedAt(lastUpdate: Long?, now: Long): Long? {
    if (!alarmType.isFault()) return null
    val faultMinute = alarmTime.toInt() and 0xffff
    if (faultMinute == 0 || faultMinute == 0xffff) return null
    val minutesSinceFault = (minutesSinceActivation.toInt() and 0xffff) - faultMinute
    if (minutesSinceFault < 0) return null

    // Pod times have whole-minute precision. Use the latest possible stop time.
    val latest = now - (minutesSinceFault - 1).coerceAtLeast(0) * 60_000L
    return maxOf(latest, lastUpdate ?: latest).coerceAtMost(now)
}
