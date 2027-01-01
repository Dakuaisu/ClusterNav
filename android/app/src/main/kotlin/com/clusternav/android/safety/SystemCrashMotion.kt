package com.clusternav.android.safety

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.safety.CrashMotionSample
import com.clusternav.core.safety.CrashVector

import kotlin.math.abs

class SystemCrashMotion(
    context: Context,
    private val clock: RideClock
) : CrashMotionClient {
    internal enum class ClockDomain { BOOTTIME, MONOTONIC, FALLBACK }

    internal class TimeChannel(private val admission: MotionTimestampAdmission) {
        internal var domain: ClockDomain? = null
            private set
        private var domainConfirmed = false
        private var mismatchCount = 0

        fun begin(uptimeSec: Double, before: MonotonicInstant, now: MonotonicInstant) {
            admission.begin(uptimeSec, before, now, preserveMonotonicFloor = false)
            domain = null
            domainConfirmed = false
            mismatchCount = 0
        }

        private fun chooseCloserDomain(eventSec: Double, boottimeSec: Double, monotonicSec: Double): ClockDomain {
            val bootErr = abs(boottimeSec - eventSec)
            val monoErr = abs(monotonicSec - eventSec)
            return when {
                monoErr < bootErr && monoErr <= MAX_DOMAIN_ERROR_SEC -> ClockDomain.MONOTONIC
                bootErr <= MAX_DOMAIN_ERROR_SEC -> ClockDomain.BOOTTIME
                monoErr <= MAX_DOMAIN_ERROR_SEC -> ClockDomain.MONOTONIC
                else -> ClockDomain.FALLBACK
            }
        }

        fun accept(
            eventTimestampNs: Long,
            boottimeSec: Double,
            monotonicSec: Double,
            before: MonotonicInstant,
            now: MonotonicInstant
        ): MonotonicInstant? {
            val eventSec = eventTimestampNs / 1_000_000_000.0
            val current = domain
            if (current == null) {
                val chosen = chooseCloserDomain(eventSec, boottimeSec, monotonicSec)
                domain = chosen
                domainConfirmed = chosen != ClockDomain.FALLBACK
                if (chosen == ClockDomain.MONOTONIC) {
                    admission.begin(monotonicSec, before, now, preserveMonotonicFloor = true)
                }
                mismatchCount = 0
                return acceptInDomain(chosen, eventSec, boottimeSec, monotonicSec, before, now)
            }
            if (current == ClockDomain.FALLBACK && !domainConfirmed) {
                val chosen = chooseCloserDomain(eventSec, boottimeSec, monotonicSec)
                if (chosen != ClockDomain.FALLBACK) {
                    domain = chosen
                    domainConfirmed = true
                    mismatchCount = 0
                    val refSec = if (chosen == ClockDomain.BOOTTIME) boottimeSec else monotonicSec
                    admission.begin(refSec, before, now, preserveMonotonicFloor = true)
                }
            } else if (current != ClockDomain.FALLBACK) {
                val refSec = if (current == ClockDomain.BOOTTIME) boottimeSec else monotonicSec
                val alt = if (current == ClockDomain.BOOTTIME) ClockDomain.MONOTONIC else ClockDomain.BOOTTIME
                val altSec = if (alt == ClockDomain.BOOTTIME) boottimeSec else monotonicSec
                val refErr = abs(refSec - eventSec)
                val altErr = abs(altSec - eventSec)
                val mismatch = refErr > MAX_DOMAIN_ERROR_SEC || (altErr <= ALT_PREFER_ERR_SEC && refErr > REF_SWITCH_ERR_SEC)
                if (mismatch) {
                    mismatchCount += 1
                    if (mismatchCount >= DOMAIN_MISMATCH_THRESHOLD) {
                        if (altErr <= MAX_DOMAIN_ERROR_SEC) {
                            domain = alt
                            domainConfirmed = true
                            admission.begin(altSec, before, now, preserveMonotonicFloor = true)
                        } else {
                            domain = ClockDomain.FALLBACK
                            domainConfirmed = false
                            admission.begin(boottimeSec, before, now, preserveMonotonicFloor = true)
                        }
                        mismatchCount = 0
                    }
                } else {
                    mismatchCount = 0
                }
            }
            return acceptInDomain(domain ?: ClockDomain.FALLBACK, eventSec, boottimeSec, monotonicSec, before, now)
        }

        private fun acceptInDomain(
            chosen: ClockDomain,
            eventSec: Double,
            boottimeSec: Double,
            monotonicSec: Double,
            before: MonotonicInstant,
            now: MonotonicInstant
        ): MonotonicInstant? = when (chosen) {
            ClockDomain.BOOTTIME -> admission.accept(eventSec, boottimeSec, before, now)
            ClockDomain.MONOTONIC -> admission.accept(eventSec, monotonicSec, before, now)
            ClockDomain.FALLBACK -> admission.accept(boottimeSec, boottimeSec, before, now)
        }
    }

    private inner class MotionSession(
        initialUptimeSec: Double,
        before: MonotonicInstant,
        now: MonotonicInstant
    ) : SensorEventListener {
        val motionChannel = TimeChannel(MotionTimestampAdmission()).apply { begin(initialUptimeSec, before, now) }
        val altitudeChannel = TimeChannel(MotionTimestampAdmission()).apply { begin(initialUptimeSec, before, now) }
        var lastGravity = CrashVector(0.0, 0.0, 0.0)
        var hasGravity = false
        var lastAccelTimestampNs: Long? = null
        var lastRotation = CrashVector(0.0, 0.0, 0.0)
        var basePressureHpa: Double? = null
        var thread: HandlerThread? = null
        @Volatile
        var active = true

        override fun onSensorChanged(event: SensorEvent) {
            if (!active || activeSession !== this) return
            val values = event.values
            when (event.sensor.type) {
                Sensor.TYPE_GRAVITY -> {
                    if (values.size < 3) return
                    val x = values[0] / GRAVITY_MPS2
                    val y = values[1] / GRAVITY_MPS2
                    val z = values[2] / GRAVITY_MPS2
                    if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
                    lastGravity = CrashVector(x, y, z)
                    hasGravity = true
                }
                Sensor.TYPE_GYROSCOPE -> {
                    if (values.size < 3) return
                    val x = values[0].toDouble()
                    val y = values[1].toDouble()
                    val z = values[2].toDouble()
                    if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
                    lastRotation = CrashVector(x, y, z)
                }
                Sensor.TYPE_PRESSURE -> {
                    if (values.isEmpty()) return
                    val hpa = values[0].toDouble()
                    if (!hpa.isFinite() || hpa <= 0.0) return
                    val before = clock.now
                    val boottimeSec = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0
                    val monotonicSec = System.nanoTime() / 1_000_000_000.0
                    val now = clock.now
                    val measured = altitudeChannel.accept(event.timestamp, boottimeSec, monotonicSec, before, now) ?: return
                    val base = basePressureHpa ?: hpa.also { basePressureHpa = it }
                    val alt = SensorManager.getAltitude(base.toFloat(), hpa.toFloat()).toDouble()
                    if (!alt.isFinite()) return
                    onAltitude?.invoke(alt, measured)
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    if (values.size < 3) return
                    val tx = values[0] / GRAVITY_MPS2
                    val ty = values[1] / GRAVITY_MPS2
                    val tz = values[2] / GRAVITY_MPS2
                    if (!tx.isFinite() || !ty.isFinite() || !tz.isFinite()) return
                    val total = CrashVector(tx, ty, tz)
                    if (gravitySensor != null && !hasGravity) return
                    val before = clock.now
                    val boottimeSec = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0
                    val monotonicSec = System.nanoTime() / 1_000_000_000.0
                    val now = clock.now
                    val measured = motionChannel.accept(event.timestamp, boottimeSec, monotonicSec, before, now) ?: return
                    if (gravitySensor == null) {
                        if (!hasGravity) {
                            lastGravity = total
                            hasGravity = true
                            lastAccelTimestampNs = event.timestamp
                            return
                        }
                        val prevNs = lastAccelTimestampNs ?: event.timestamp
                        lastAccelTimestampNs = event.timestamp
                        val dt = ((event.timestamp - prevNs) / 1_000_000_000.0).coerceIn(0.0, 1.0)
                        val alpha = (dt / (GRAVITY_TAU_SEC + dt)).coerceIn(0.01, 0.2)
                        lastGravity = CrashVector(
                            lastGravity.x + alpha * (total.x - lastGravity.x),
                            lastGravity.y + alpha * (total.y - lastGravity.y),
                            lastGravity.z + alpha * (total.z - lastGravity.z)
                        )
                    }
                    onSample?.invoke(
                        CrashMotionSample(
                            measuredAt = measured,
                            totalAccelerationG = total,
                            gravityG = lastGravity,
                            rotationRadians = lastRotation
                        )
                    )
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    @Volatile override var onSample: ((CrashMotionSample) -> Unit)? = null
    @Volatile override var onAltitude: ((Double, MonotonicInstant) -> Unit)? = null
    @Volatile override var onStatus: ((CrashMotionStatus) -> Unit)? = null

    private val lifecycleLock = Any()
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val pressureSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PRESSURE)

    @Volatile
    private var activeSession: MotionSession? = null

    override val status: CrashMotionStatus
        get() = if (accelSensor != null) CrashMotionStatus.AUTHORIZED else CrashMotionStatus.UNAVAILABLE

    override fun start() {
        val sm = sensorManager
        val accel = accelSensor
        if (sm == null || accel == null) {
            onStatus?.invoke(CrashMotionStatus.UNAVAILABLE)
            return
        }
        val started = synchronized(lifecycleLock) {
            if (activeSession != null) return
            val before = clock.now
            val uptimeSec = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0
            val now = clock.now
            val session = MotionSession(uptimeSec, before, now)
            val ht = HandlerThread("ClusterNav-CrashMotion").apply { start() }
            session.thread = ht
            val handler = Handler(ht.looper)
            val periodUs = 20_000 // 50 Hz
            val registered = sm.registerListener(session, accel, periodUs, handler)
            if (!registered) {
                session.active = false
                ht.quitSafely()
                session.thread = null
                false
            } else {
                activeSession = session
                gravitySensor?.let { sm.registerListener(session, it, periodUs, handler) }
                gyroSensor?.let { sm.registerListener(session, it, periodUs, handler) }
                pressureSensor?.let { sm.registerListener(session, it, SensorManager.SENSOR_DELAY_NORMAL, handler) }
                true
            }
        }
        onStatus?.invoke(if (started) CrashMotionStatus.AUTHORIZED else CrashMotionStatus.UNAVAILABLE)
    }

    override fun stop() {
        val session = synchronized(lifecycleLock) {
            activeSession?.also {
                activeSession = null
                it.active = false
            }
        } ?: return
        sensorManager?.unregisterListener(session)
        session.thread?.quitSafely()
        session.thread = null
    }

    companion object {
        private const val GRAVITY_MPS2 = 9.80665
        private const val GRAVITY_TAU_SEC = 0.5
        internal const val DOMAIN_MISMATCH_THRESHOLD = 5
        internal const val MAX_DOMAIN_ERROR_SEC = 0.35
        internal const val ALT_PREFER_ERR_SEC = 0.10
        internal const val REF_SWITCH_ERR_SEC = 0.25
    }
}
