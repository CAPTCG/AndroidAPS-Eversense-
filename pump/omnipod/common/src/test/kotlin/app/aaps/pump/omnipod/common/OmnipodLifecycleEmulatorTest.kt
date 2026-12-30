package app.aaps.pump.omnipod.common

import app.aaps.pump.omnipod.common.bledriver.comm.session.ResponseUtil
import app.aaps.pump.omnipod.common.bledriver.pod.command.DeactivateCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramAlertsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.ProgramBolusCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.SilenceAlertsCommand
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.Command
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BeepRepetitionType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BeepType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.Response
import app.aaps.pump.omnipod.common.bledriver.pod.response.ResponseType
import com.google.common.truth.Truth.assertThat
import java.nio.ByteBuffer
import java.util.EnumSet
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/** Command-level lifecycle scenarios adapted from Nightscout PR #5896 and the original Dash fixture. */
class OmnipodLifecycleEmulatorTest {

    @ParameterizedTest
    @EnumSource(PodModel::class)
    fun `the pod delivers 80 pulses after reporting zero and timestamps the fault at depletion`(model: PodModel) {
        val pod = LifecyclePod(model, reservoirPulses = 20, pulseInterval = 18_000)

        val zero = pod.replyAt(20 * 18_000L, status()) as DefaultStatusResponse
        assertThat(zero.reservoirPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(zero.deliveryStatus).isEqualTo(DeliveryStatus.BASAL_ACTIVE)
        assertThat(zero.podStatus).isEqualTo(PodStatus.RUNNING_BELOW_MIN_VOLUME)

        val lastRunning = pod.replyAt(30 * MINUTE - 1, status()) as DefaultStatusResponse
        assertThat(lastRunning.totalPulsesDelivered.toInt()).isEqualTo(99)

        val fault = pod.replyAt(45 * MINUTE, status()) as AlarmStatusResponse
        assertThat(fault.alarmType).isEqualTo(AlarmType.ALARM_EMPTY_RESERVOIR)
        assertThat(fault.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(fault.podStatusWhenAlarmOccurred).isEqualTo(PodStatus.RUNNING_BELOW_MIN_VOLUME)
        assertThat(fault.totalPulsesDelivered.toInt()).isEqualTo(100)
        assertThat(fault.reservoirPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(fault.alarmTime.toInt()).isEqualTo(30)
        assertThat(fault.minutesSinceActivation.toInt()).isEqualTo(45)
    }

    @ParameterizedTest
    @EnumSource(PodModel::class)
    fun `expiration timers start at programming and the timed alert clears by itself`(model: PodModel) {
        val pod = LifecyclePod(model)
        pod.replyAt(3 * MINUTE, expiryAlerts(reminder = 4076, expiration = 4316, duration = 420, imminent = 4736))

        fun alertsAt(minute: Int) = (pod.replyAt(minute * MINUTE, status()) as DefaultStatusResponse).activeAlerts

        assertThat(alertsAt(4078)).isEmpty()
        assertThat(alertsAt(4079)).containsExactly(AlertType.USER_SET_EXPIRATION)
        pod.replyAt(4079 * MINUTE, silenceReminder())
        assertThat(alertsAt(4318)).isEmpty()
        assertThat(alertsAt(4319)).containsExactly(AlertType.EXPIRATION)
        assertThat(alertsAt(4738)).containsExactly(AlertType.EXPIRATION)
        assertThat(alertsAt(4739)).containsExactly(AlertType.EXPIRATION_IMMINENT)
        assertThat(alertsAt(4784)).containsExactly(AlertType.EXPIRATION_IMMINENT)
    }

    @ParameterizedTest
    @EnumSource(PodModel::class)
    fun `a depleted pod refuses a bolus and returns its fault when deactivation succeeds`(model: PodModel) {
        val pod = LifecyclePod(model, reservoirPulses = 20, pulseInterval = 18_000)
        pod.replyAt(0, expiryAlerts(reminder = 15, expiration = 35, duration = 10, imminent = 50))
        pod.replyAt(20 * MINUTE, silenceReminder())

        val bolus = ProgramBolusCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(13).setNonce(NONCE)
            .setNumberOfUnits(0.5).setDelayBetweenPulsesInEighthSeconds(16)
            .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0)).build()
        val refused = pod.replyAt(45 * MINUTE, bolus) as AlarmStatusResponse
        assertThat(refused.podStatus).isEqualTo(PodStatus.ALARM)
        assertThat(refused.alarmType).isEqualTo(AlarmType.ALARM_EMPTY_RESERVOIR)
        assertThat(refused.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(2)
        assertThat(refused.totalPulsesDelivered.toInt()).isEqualTo(100)
        assertThat(refused.bolusPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(refused.activeAlerts).isEmpty()

        val removed = pod.replyAt(49 * MINUTE, deactivate()) as AlarmStatusResponse
        assertThat(removed.podStatus).isEqualTo(PodStatus.DEACTIVATED)
        assertThat(removed.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(removed.alarmType).isEqualTo(refused.alarmType)
        assertThat(removed.alarmTime).isEqualTo(refused.alarmTime)
        assertThat(removed.totalPulsesDelivered).isEqualTo(refused.totalPulsesDelivered)
        assertThat(removed.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(14)
        assertThat(pod.replyAt(50 * MINUTE, status())).isNull()
        if (model == PodModel.OMNIPOD_5) {
            assertThat(refused.encoded.takeLast(2)).containsExactly(0xcb.toByte(), 0x07.toByte()).inOrder()
            assertThat(removed.encoded.takeLast(2)).containsExactly(0x07.toByte(), 0xcb.toByte()).inOrder()
        }
    }

    @ParameterizedTest
    @EnumSource(PodModel::class)
    fun `activation timeout reports lump of coal without inventing a fault code`(model: PodModel) {
        val pod = LifecyclePod(model, activated = false)
        val activationReply = pod.replyAt(
            539 * MINUTE,
            expiryAlerts(reminder = 4076, expiration = 4316, duration = 420, imminent = 4736)
        ) as AlarmStatusResponse
        assertThat(activationReply.podStatus).isEqualTo(PodStatus.LUMP_OF_COAL)
        assertThat(activationReply.alarmType).isEqualTo(AlarmType.NONE)
        assertThat(activationReply.totalPulsesDelivered.toInt()).isEqualTo(0)
        assertThat((pod.replyAt(539 * MINUTE, status()) as DefaultStatusResponse).podStatus).isEqualTo(PodStatus.LUMP_OF_COAL)

        val deactivationReply = pod.replyAt(540 * MINUTE, deactivate()) as AlarmStatusResponse
        assertThat(deactivationReply.podStatus).isEqualTo(PodStatus.DEACTIVATED)
        assertThat(deactivationReply.alarmType).isEqualTo(AlarmType.NONE)
        assertThat(pod.replyAt(541 * MINUTE, status())).isNull()
    }

    @ParameterizedTest
    @EnumSource(PodModel::class)
    fun `a pod stops at 80 hours and a late read preserves the fault minute`(model: PodModel) {
        val pod = LifecyclePod(model)
        val running = pod.replyAt(EXPIRATION_TIME - 1, status()) as DefaultStatusResponse
        val fault = pod.replyAt(EXPIRATION_TIME, status()) as AlarmStatusResponse
        val later = pod.replyAt(EXPIRATION_TIME + MINUTE, status()) as AlarmStatusResponse

        assertThat(fault.alarmType).isEqualTo(AlarmType.ALARM_PUMP_EXPIRED)
        assertThat(fault.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(fault.totalPulsesDelivered.toInt()).isAtMost(running.totalPulsesDelivered.toInt() + 1)
        assertThat(later.totalPulsesDelivered).isEqualTo(fault.totalPulsesDelivered)
        assertThat(later.alarmTime.toInt()).isEqualTo(4800)
        assertThat(later.minutesSinceActivation.toInt()).isEqualTo(4801)
    }

    @ParameterizedTest
    @EnumSource(PodModel::class)
    fun `low reservoir alert fires at its threshold and silence clears it`(model: PodModel) {
        val pod = LifecyclePod(model, reservoirPulses = 930, pulseInterval = 2_000)
        val configure = ProgramAlertsCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(1).setNonce(NONCE)
            .setAlertConfigurations(
                listOf(
                    AlertConfiguration(
                        AlertType.LOW_RESERVOIR, true, 0, false, AlertTrigger.ReservoirVolumeTrigger(460),
                        BeepType.FOUR_TIMES_BIP_BEEP, BeepRepetitionType.XXX3
                    )
                )
            ).build()

        pod.replyAt(0, configure)
        assertThat((pod.replyAt(19_999, status()) as DefaultStatusResponse).activeAlerts).isEmpty()
        assertThat((pod.replyAt(20_000, status()) as DefaultStatusResponse).activeAlerts).containsExactly(AlertType.LOW_RESERVOIR)
        pod.replyAt(20_001, silenceReminder(AlertType.LOW_RESERVOIR))
        assertThat((pod.replyAt(22_000, status()) as DefaultStatusResponse).activeAlerts).isEmpty()
        val reprogrammed = pod.replyAt(22_001, configure) as DefaultStatusResponse
        assertThat(reprogrammed.activeAlerts).containsExactly(AlertType.LOW_RESERVOIR)
    }

    @ParameterizedTest
    @EnumSource(PodModel::class)
    fun `overlapping bolus returns an illegal state fault with bolus in progress flagged`(model: PodModel) {
        val pod = LifecyclePod(model)
        val bolus = ProgramBolusCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(13).setNonce(NONCE)
            .setNumberOfUnits(0.5).setDelayBetweenPulsesInEighthSeconds(16)
            .setProgramReminder(ProgramReminder(atStart = false, atEnd = false, atInterval = 0)).build()

        val started = pod.replyAt(MINUTE, bolus) as DefaultStatusResponse
        assertThat(started.deliveryStatus).isEqualTo(DeliveryStatus.BOLUS_AND_BASAL_ACTIVE)
        val fault = pod.replyAt(MINUTE + 4_000, bolus) as AlarmStatusResponse
        assertThat(fault.alarmType).isEqualTo(AlarmType.ALARM_ILLEGAL_PUMP_STATE)
        assertThat(fault.immediateBolusWhenAlarmOccurred).isTrue()
        assertThat(fault.bolusPulsesRemaining.toInt()).isEqualTo(8)
        val later = pod.replyAt(2 * MINUTE, status()) as AlarmStatusResponse
        assertThat(later.totalPulsesDelivered).isEqualTo(fault.totalPulsesDelivered)
        assertThat(later.alarmTime).isEqualTo(fault.alarmTime)
    }

    private fun deactivate() = DeactivateCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(14).setNonce(NONCE).build()

    enum class PodModel { DASH, OMNIPOD_5 }

    private fun status() = GetStatusCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(3)
        .setStatusResponseType(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE).build()

    private fun expiryAlerts(reminder: Short, expiration: Short, duration: Short, imminent: Short): Command {
        fun alert(type: AlertType, trigger: Short, duration: Short) = AlertConfiguration(
            type, true, duration, false, AlertTrigger.TimerTrigger(trigger),
            BeepType.FOUR_TIMES_BIP_BEEP, BeepRepetitionType.XXX3
        )
        return ProgramAlertsCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(1).setNonce(NONCE)
            .setAlertConfigurations(
                listOf(
                    alert(AlertType.USER_SET_EXPIRATION, reminder, 0),
                    alert(AlertType.EXPIRATION, expiration, duration),
                    alert(AlertType.EXPIRATION_IMMINENT, imminent, 0)
                )
            ).build()
    }

    private fun silenceReminder(type: AlertType = AlertType.USER_SET_EXPIRATION) =
        SilenceAlertsCommand.Builder().setUniqueId(POD_ID).setSequenceNumber(2).setNonce(NONCE)
            .setAlertTypes(EnumSet.of(type)).build()

    /** Models an already activated pod and only the commands used by these scenarios. Time is relative to activation. */
    private class LifecyclePod(
        private val model: PodModel,
        private val reservoirPulses: Int = 4_000,
        private val pulseInterval: Long = 360_000,
        private val activated: Boolean = true
    ) {

        private data class Bolus(val started: Long, val pulses: Int, val interval: Long) {

            fun deliveredAt(time: Long) = ((time - started) / interval).coerceIn(0, pulses.toLong()).toInt()
            fun remainingAt(time: Long) = pulses - deliveredAt(time)
        }

        private data class Timer(val starts: Long, val ends: Long?)

        private val timers = mutableMapOf<Int, Timer>()
        private var activeBolus: Bolus? = null
        private var completedBolusPulses = 0
        private var overlapFaultAt: Long? = null
        private var lowReservoirPulses: Int? = null
        private var silenced = 0
        private var programmingSequence = 0
        private var deactivated = false
        private var lastRequest = 0L
        private val depletionTime = (reservoirPulses + 80) * pulseInterval

        fun replyAt(time: Long, command: Command): Response? {
            require(time >= lastRequest)
            lastRequest = time
            if (deactivated) return null

            val scheduledStop = if (activated) minOf(depletionTime, EXPIRATION_TIME) else ACTIVATION_LIMIT
            if (time < scheduledStop && command is ProgramBolusCommand && activeBolus?.remainingAt(time)?.let { it > 0 } == true) {
                overlapFaultAt = overlapFaultAt ?: time
            }
            val stopTime = overlapFaultAt ?: scheduledStop
            val faulted = time >= stopTime
            val fault = when {
                !activated -> AlarmType.NONE
                overlapFaultAt != null -> AlarmType.ALARM_ILLEGAL_PUMP_STATE
                stopTime == depletionTime -> AlarmType.ALARM_EMPTY_RESERVOIR
                else -> AlarmType.ALARM_PUMP_EXPIRED
            }
            if (!activated && command is GetStatusCommand && faulted && !deactivated) {
                return ResponseUtil.parseResponse(hex("1d0e00001000400927ff"))
            }
            when {
                command is DeactivateCommand && faulted -> {
                    programmingSequence = command.sequenceNumber.toInt()
                    deactivated = true
                }
                faulted -> require(command is GetStatusCommand || command is ProgramBolusCommand || (!activated && command is ProgramAlertsCommand))
                command is ProgramBolusCommand -> {
                    completedBolusPulses += activeBolus?.deliveredAt(time) ?: 0
                    // The interlock block starts after the six-byte frame header.
                    val encoded = ByteBuffer.wrap(command.encoded)
                    val pulses = encoded.getShort(18).toInt()
                    val eighthSeconds = encoded.getShort(16).toInt()
                    activeBolus = Bolus(time, pulses, eighthSeconds * 125L / pulses)
                    programmingSequence = command.sequenceNumber.toInt()
                }
                command is ProgramAlertsCommand -> {
                    programTimers(command, time)
                    programmingSequence = command.sequenceNumber.toInt()
                }
                command is SilenceAlertsCommand -> {
                    silenced = silenced or (command.encoded[12].toInt() and 0xff)
                    programmingSequence = command.sequenceNumber.toInt()
                }
                else -> require(command is GetStatusCommand)
            }

            val deliveryTime = if (activated) minOf(time, stopTime) else 0L
            val remaining = activeBolus?.remainingAt(deliveryTime) ?: 0
            val total = (deliveryTime / pulseInterval).toInt() + completedBolusPulses + (activeBolus?.deliveredAt(deliveryTime) ?: 0)
            val reservoir = (reservoirPulses - total).coerceIn(0, 1023)
            val minute = (time / MINUTE).toInt()
            val timerAlerts = timers.entries.fold(0) { bits, (slot, timer) ->
                if (deliveryTime >= timer.starts && (timer.ends == null || deliveryTime < timer.ends)) bits or (1 shl slot) else bits
            }
            val lowReservoirAlert = lowReservoirPulses?.let { reservoir <= it } == true
            val reservoirAlert = if (lowReservoirAlert) 1 shl AlertType.LOW_RESERVOIR.index.toInt() else 0
            val alerts = (timerAlerts or reservoirAlert) and silenced.inv()

            val bytes = if (faulted) {
                if (!activated && !deactivated) {
                    return ResponseUtil.parseResponse(hex("0216020e00000002000000000003ff021b80000000000000"))
                }
                ByteBuffer.allocate(24)
                    .put(0x02).put(22).put(0x02) // Additional status, alarm page.
                    .put(if (deactivated) PodStatus.DEACTIVATED.value else PodStatus.ALARM.value)
                    .put(DeliveryStatus.SUSPENDED.value)
                    .putShort(remaining.toShort()).put(programmingSequence.toByte()).putShort(total.toShort())
                    .put(fault.code.toByte()).putShort(if (activated) (stopTime / MINUTE).toShort() else 0)
                    .putShort(reservoir.toShort()).putShort(minute.toShort()).put(alerts.toByte())
                    .put(0).put((PodStatus.RUNNING_BELOW_MIN_VOLUME.value.toInt() or if (remaining > 0) 0x10 else 0).toByte())
                    .put(0).put(0)
                    // Based on the observed empty O5 reply. Other fault tails are not inferred.
                    .putShort(if (model == PodModel.OMNIPOD_5 && fault == AlarmType.ALARM_EMPTY_RESERVOIR) {
                        if (deactivated) 0x07cb else 0xcb07.toShort()
                    } else 0)
                    .array()
            } else {
                val status = if (reservoir == 1023) PodStatus.RUNNING_ABOVE_MIN_VOLUME else PodStatus.RUNNING_BELOW_MIN_VOLUME
                val delivery = if (remaining > 0) DeliveryStatus.BOLUS_AND_BASAL_ACTIVE else DeliveryStatus.BASAL_ACTIVE
                ByteBuffer.allocate(10)
                    .put(0x1d).put(((delivery.value.toInt() shl 4) or status.value.toInt()).toByte())
                    .putInt((total shl 15) or (programmingSequence shl 11) or remaining)
                    .putInt((alerts shl 23) or (minute shl 10) or reservoir)
                    .array()
            }
            return ResponseUtil.parseResponse(bytes)
        }

        private fun programTimers(command: ProgramAlertsCommand, time: Long) {
            val bytes = command.encodedWithoutHeaderAndCRC32
            // Skip the command type, length, and nonce. Each expiry alert is a six-byte slot.
            for (offset in 6 until bytes.size step 6) {
                val flags = bytes[offset].toInt() and 0xff
                val slot = flags shr 4
                val duration = ((flags and 1) shl 8) or (bytes[offset + 1].toInt() and 0xff)
                val trigger = ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)
                if (flags and 4 != 0 && slot == AlertType.LOW_RESERVOIR.index.toInt()) {
                    lowReservoirPulses = if (flags and 8 != 0) trigger * 2 else null
                } else {
                    val starts = time + trigger * MINUTE
                    if (flags and 8 != 0) timers[slot] = Timer(starts, if (duration == 0) null else starts + duration * MINUTE)
                    else timers.remove(slot)
                }
                silenced = silenced and (1 shl slot).inv()
            }
        }
    }

    private companion object {
        fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        const val MINUTE = 60_000L
        const val ACTIVATION_LIMIT = 120 * MINUTE
        const val EXPIRATION_TIME = 4800 * MINUTE
        const val POD_ID = 0x02420001
        const val NONCE = 1229869870
    }
}
