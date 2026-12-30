package app.aaps.pump.omnipod.dash.driver

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.common.bledriver.comm.OmnipodBleManager
import app.aaps.pump.omnipod.common.bledriver.event.PodEvent
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.definition.BasalProgram
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.Command
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.state.OmnipodDashPodStateManager
import app.aaps.shared.tests.rx.TestAapsSchedulers
import com.google.common.truth.Truth.assertThat
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.subjects.PublishSubject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.time.ZonedDateTime
import org.mockito.kotlin.whenever

/**
 * The activation talks to the pod outside the command queue. [OmnipodDashManager.isActivationRunning]
 * is what tells the queue to keep away from the BLE link meanwhile (#5219), so it must be set for the
 * whole activation step and cleared on every way out of it.
 */
class OmnipodDashManagerImplActivationTest {

    private val podStateManager: OmnipodDashPodStateManager = mock()
    private val bleManager: OmnipodBleManager = mock()
    private lateinit var sut: OmnipodDashManagerImpl

    @BeforeEach
    fun setUp() {
        sut = OmnipodDashManagerImpl(mock<AAPSLogger>(), podStateManager, bleManager, TestAapsSchedulers())
    }

    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `an alarm stops activation before updating progress or sending another command`(partTwo: Boolean, timedOut: Boolean) {
        val progress = if (partTwo) ActivationProgress.PHASE_1_COMPLETED else ActivationProgress.NOT_STARTED
        whenever(podStateManager.activationProgress).thenReturn(progress)
        whenever(podStateManager.uniqueId).thenReturn(12345L)
        whenever(podStateManager.expiry).thenReturn(ZonedDateTime.now().plusDays(3))
        whenever(bleManager.pairNewPod()).thenReturn(Observable.empty())
        whenever(bleManager.connect(any<Long>())).thenReturn(Observable.empty())
        val alarm = if (timedOut) {
            val timeoutReply = "0216020e00000002000000000003ff021b80000000000000"
            AlarmStatusResponse(timeoutReply.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        } else mock<AlarmStatusResponse>()
        whenever(bleManager.sendCommand(any(), any())).thenAnswer {
            Observable.just<PodEvent>(PodEvent.ResponseReceived(it.getArgument<Command>(0), alarm))
        }
        val basal = BasalProgram(listOf(BasalProgram.Segment(0, 48, 100)))

        val activation = if (partTwo) sut.activatePodPart2(basal, null, null) else sut.activatePodPart1(null)
        activation.test().assertError { it.message?.startsWith("The pod stopped the activation") == true }

        verify(podStateManager).updateFromAlarmStatusResponse(alarm)
        verify(podStateManager, never()).activationProgress = any()
        verify(bleManager).sendCommand(any(), any())
        assertThat(sut.isActivationRunning).isFalse()
    }

    @Test
    fun `no activation is running before one is started`() {
        assertThat(sut.isActivationRunning).isFalse()
    }

    /** Pairing is where the queue cut the link: the progress is still NOT_STARTED at that point. */
    @Test
    fun `part 1 counts as running while pairing, and stops when pairing fails`() {
        val pairing = PublishSubject.create<PodEvent>()
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)
        whenever(bleManager.pairNewPod()).thenReturn(pairing)

        val observer = sut.activatePodPart1(null).test()
        assertThat(sut.isActivationRunning).isTrue()

        pairing.onError(IllegalStateException("pairing failed"))
        observer.assertError(IllegalStateException::class.java)
        assertThat(sut.isActivationRunning).isFalse()
    }

    /** Leaving the wizard disposes the activation. The flag must not stay set and block the queue for ever. */
    @Test
    fun `part 1 stops counting as running when it is disposed`() {
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.NOT_STARTED)
        whenever(bleManager.pairNewPod()).thenReturn(PublishSubject.create())

        val observer = sut.activatePodPart1(null).test()
        assertThat(sut.isActivationRunning).isTrue()

        observer.dispose()
        assertThat(sut.isActivationRunning).isFalse()
    }

    @Test
    fun `part 2 counts as running until it completes`() {
        // All part 2 steps are done, so only the connect is left to run.
        val connecting = PublishSubject.create<PodEvent>()
        whenever(podStateManager.activationProgress).thenReturn(ActivationProgress.CANNULA_INSERTED)
        whenever(bleManager.connect(any<Long>())).thenReturn(connecting)

        val observer = sut.activatePodPart2(mock<BasalProgram>(), null, null).test()
        assertThat(sut.isActivationRunning).isTrue()

        connecting.onComplete()
        observer.assertComplete()
        assertThat(sut.isActivationRunning).isFalse()
    }
}
