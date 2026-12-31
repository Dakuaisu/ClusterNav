package com.clusternav.android.ble

import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.BluetoothUuid
import com.clusternav.core.domain.CharacteristicProperties
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.drivers.ClusterSession
import com.clusternav.core.drivers.ClusterStep
import com.clusternav.core.input.HandlebarEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ClusterSessionRunner(
    private val scope: CoroutineScope,
    private val port: Port,
    private val onReady: () -> Unit,
    private val onRemember: (ByteArray) -> Unit,
    private val onButton: (HandlebarEvent) -> Unit,
    private val onIncompatible: (BikeLinkFailure) -> Unit,
    private val onInterrupted: () -> Unit,
    private val answerLimit: Duration = 3.seconds
) {
    interface Port {
        fun characteristicProperties(uuid: String): CharacteristicProperties?
        fun enableNotify(uuid: String): Boolean
        fun read(uuid: String): Boolean
        fun write(bytes: ByteArray, uuid: String, mode: WriteMode): Boolean
    }

    private var session: ClusterSession? = null
    private val steps = ArrayDeque<ClusterStep>()
    private var waitingFor: ClusterStep? = null
    private var stepTimer: Job? = null
    private var answerTimer: Job? = null
    private var waitTimer: Job? = null
    private var epoch = 0

    var isReady: Boolean = false
        private set

    val isActive: Boolean
        get() = session != null

    fun start(newSession: ClusterSession) {
        stop()
        session = newSession
        isReady = false
        run(newSession.start())
    }

    fun stop() {
        epoch += 1
        session = null
        steps.clear()
        waitingFor = null
        isReady = false
        stepTimer?.cancel()
        stepTimer = null
        answerTimer?.cancel()
        answerTimer = null
        waitTimer?.cancel()
        waitTimer = null
    }

    fun onDescriptorWrite(uuid: String, success: Boolean) {
        if (session == null) return
        val expected = waitingFor as? ClusterStep.Listen ?: return
        if (!BluetoothUuid.matches(expected.characteristic, uuid)) return
        if (!success) {
            onInterrupted()
            return
        }
        finished(expected)
    }

    fun onReadCompleted(uuid: String, bytes: ByteArray?, success: Boolean) {
        val activeSession = session ?: return
        if (!success || bytes == null) {
            if (!isReady) {
                onInterrupted()
            } else {
                val expected = waitingFor as? ClusterStep.Read
                if (expected != null && BluetoothUuid.matches(expected.characteristic, uuid)) {
                    finished(expected)
                }
            }
            return
        }
        val expected = waitingFor as? ClusterStep.Read
        if (expected != null && BluetoothUuid.matches(expected.characteristic, uuid)) {
            waitingFor = null
            answerTimer?.cancel()
        }
        val answer = activeSession.received(bytes, uuid)
        dispatchAnswer(answer)
    }

    fun onWriteCompleted(uuid: String, success: Boolean) {
        if (session == null) return
        val expected = waitingFor as? ClusterStep.Write ?: return
        if (!expected.response || !BluetoothUuid.matches(expected.characteristic, uuid)) return
        if (!success) {
            onInterrupted()
            return
        }
        finished(expected)
    }

    fun onReceived(bytes: ByteArray, uuid: String) {
        val activeSession = session ?: return
        val answer = activeSession.received(bytes, uuid)
        dispatchAnswer(answer)
    }

    private fun dispatchAnswer(answer: List<ClusterStep>) {
        // Button presses never wait behind a step that is awaiting a response.
        for (step in answer) {
            if (step is ClusterStep.Button) onButton(step.event)
        }
        val next = answer.filter { it !is ClusterStep.Button }
        if (next.isNotEmpty()) {
            stepTimer?.cancel()
            stepTimer = null
            steps.removeAll { it is ClusterStep.Timer }
        }
        run(next)
    }

    private fun run(more: List<ClusterStep>) {
        if (session == null) return
        val refusal = more.firstOrNull { it is ClusterStep.Refuse } as? ClusterStep.Refuse
        if (refusal != null) {
            take(refusal)
            return
        }
        more.forEach { steps.addLast(it) }
        while (waitingFor == null && session != null && steps.isNotEmpty()) {
            take(steps.removeFirst())
        }
    }

    private fun finished(step: ClusterStep) {
        if (waitingFor !== step) return
        waitingFor = null
        answerTimer?.cancel()
        answerTimer = null
        run(emptyList())
    }

    private fun take(step: ClusterStep) {
        val runEpoch = epoch
        when (step) {
            is ClusterStep.Listen -> {
                val props = port.characteristicProperties(step.characteristic)
                if (props == null || CharacteristicProperties.NOTIFY !in props) {
                    onIncompatible(BikeLinkFailure.CharacteristicNotFound(step.characteristic))
                    return
                }
                waitingFor = step
                if (!port.enableNotify(step.characteristic)) {
                    onInterrupted()
                }
            }
            is ClusterStep.Read -> {
                val props = port.characteristicProperties(step.characteristic)
                if (props == null || CharacteristicProperties.READ !in props) {
                    onIncompatible(BikeLinkFailure.CharacteristicNotFound(step.characteristic))
                    return
                }
                waitingFor = step
                if (!port.read(step.characteristic)) {
                    onInterrupted()
                }
            }
            is ClusterStep.Write -> {
                val props = port.characteristicProperties(step.characteristic)
                if (props == null) {
                    onIncompatible(BikeLinkFailure.CharacteristicNotFound(step.characteristic))
                    return
                }
                val wantedFlag = if (step.response) CharacteristicProperties.WRITE else CharacteristicProperties.WRITE_WITHOUT_RESPONSE
                val mode = if (wantedFlag in props) {
                    if (step.response) WriteMode.WITH_RESPONSE else WriteMode.WITHOUT_RESPONSE
                } else {
                    props.preferredWriteMode ?: run {
                        onIncompatible(BikeLinkFailure.CharacteristicNotWritable(step.characteristic))
                        return
                    }
                }
                val waitsForCompletion = step.response || mode == WriteMode.WITH_RESPONSE
                val waitedStep = if (waitsForCompletion && !step.response) {
                    step.copy(response = true)
                } else {
                    step
                }
                if (waitsForCompletion) {
                    awaitAnswer(waitedStep)
                }
                if (!port.write(step.bytes, step.characteristic, mode)) {
                    onInterrupted()
                }
            }
            is ClusterStep.Wait -> {
                waitingFor = step
                waitTimer?.cancel()
                waitTimer = scope.launch {
                    delay(step.milliseconds.milliseconds)
                    if (epoch == runEpoch && session != null) {
                        finished(step)
                    }
                }
            }
            is ClusterStep.Timer -> {
                stepTimer?.cancel()
                stepTimer = scope.launch {
                    delay(step.milliseconds.milliseconds)
                    if (epoch == runEpoch && session != null) {
                        val timed = session?.timedOut().orEmpty()
                        run(timed)
                    }
                }
            }
            is ClusterStep.Remember -> onRemember(step.key)
            is ClusterStep.Ready -> {
                stepTimer?.cancel()
                stepTimer = null
                steps.removeAll { it is ClusterStep.Timer }
                isReady = true
                onReady()
            }
            is ClusterStep.Button -> onButton(step.event)
            is ClusterStep.Refuse -> onIncompatible(BikeLinkFailure.Refused(step.reason))
        }
    }

    private fun awaitAnswer(step: ClusterStep.Write) {
        waitingFor = step
        if (!isReady) return
        val runEpoch = epoch
        answerTimer?.cancel()
        answerTimer = scope.launch {
            delay(answerLimit)
            if (epoch == runEpoch && session != null && waitingFor === step) {
                onInterrupted()
            }
        }
    }
}
