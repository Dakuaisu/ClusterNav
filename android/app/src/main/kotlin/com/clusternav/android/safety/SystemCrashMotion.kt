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
) : CrashMotionClient, SensorEventListener {
    private enum class ClockDomain { BOOTTIME, MONOTONIC, FALLBACK }

    override var onSample: ((CrashMotionSample) -> Unit)? = null
    override var onAltitude: ((Double, MonotonicInstant) -> Unit)? = null
    override var onStatus: ((CrashMotionStatus) -> Unit)? = null

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val pressureSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PRESSURE)

    private var thread: HandlerThread? = null
    @Volatile
    private var running = false
    private val motionTime = MotionTimestampAdmission()
    private val altitudeTime = MotionTimestampAdmission()
    private var lastGravity = CrashVector(0.0, 0.0, 0.0)
    private var hasGravity = false
    private var lastAccelTimestampNs: Long? = null
    private var clockDomain: ClockDomain? = null
    private var lastRotation = CrashVector(0.0, 0.0, 0.0)
    private var basePressureHpa: Double? = null

    override val status: CrashMotionStatus
        get() = if (accelSensor != null) CrashMotionStatus.AUTHORIZED else CrashMotionStatus.UNAVAILABLE

    override fun start() {
        if (running) return
        val sm = sensorManager
        val accel = accelSensor
        if (sm == null || accel == null) {
            onStatus?.invoke(CrashMotionStatus.UNAVAILABLE)
            return
        }
        val before = clock.now
        val uptimeSec = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0
        val now = clock.now
        motionTime.begin(uptimeSec, before, now)
        altitudeTime.begin(uptimeSec, before, now)
        lastGravity = CrashVector(0.0, 0.0, 0.0)
        hasGravity = false
        lastAccelTimestampNs = null
        clockDomain = null
        lastRotation = CrashVector(0.0, 0.0, 0.0)
        basePressureHpa = null
        running = true
        val ht = HandlerThread("ClusterNav-CrashMotion").apply { start() }
        thread = ht
        val handler = Handler(ht.looper)
        val periodUs = 20_000 // 50 Hz
        sm.registerListener(this, accel, periodUs, handler)
        gravitySensor?.let { sm.registerListener(this, it, periodUs, handler) }
        gyroSensor?.let { sm.registerListener(this, it, periodUs, handler) }
        pressureSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, handler) }
        onStatus?.invoke(CrashMotionStatus.AUTHORIZED)
    }

    override fun stop() {
        if (!running) return
        running = false
        sensorManager?.unregisterListener(this)
        thread?.quitSafely()
        thread = null
    }

    private fun admitTimestamp(
        admission: MotionTimestampAdmission,
        eventTimestampNs: Long
    ): MonotonicInstant? {
        val before = clock.now
        val eventSec = eventTimestampNs / 1_000_000_000.0
        val boottimeSec = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0
        val monotonicSec = System.nanoTime() / 1_000_000_000.0
        val now = clock.now
        val domain = clockDomain ?: run {
            val chosen = when {
                abs(boottimeSec - eventSec) <= 0.5 -> ClockDomain.BOOTTIME
                abs(monotonicSec - eventSec) <= 0.5 -> ClockDomain.MONOTONIC
                else -> ClockDomain.FALLBACK
            }
            clockDomain = chosen
            if (chosen == ClockDomain.MONOTONIC) {
                motionTime.begin(monotonicSec, before, now)
                altitudeTime.begin(monotonicSec, before, now)
            }
            chosen
        }
        return when (domain) {
            ClockDomain.BOOTTIME -> admission.accept(eventSec, boottimeSec, before, now)
            ClockDomain.MONOTONIC -> admission.accept(eventSec, monotonicSec, before, now)
            ClockDomain.FALLBACK -> admission.accept(boottimeSec, boottimeSec, before, now)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!running) return
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                lastGravity = CrashVector(
                    event.values[0] / GRAVITY_MPS2,
                    event.values[1] / GRAVITY_MPS2,
                    event.values[2] / GRAVITY_MPS2
                )
                hasGravity = true
            }
            Sensor.TYPE_GYROSCOPE -> {
                lastRotation = CrashVector(
                    event.values[0].toDouble(),
                    event.values[1].toDouble(),
                    event.values[2].toDouble()
                )
            }
            Sensor.TYPE_PRESSURE -> {
                val hpa = event.values[0].toDouble()
                if (!hpa.isFinite() || hpa <= 0.0) return
                val base = basePressureHpa ?: hpa.also { basePressureHpa = it }
                val alt = SensorManager.getAltitude(base.toFloat(), hpa.toFloat()).toDouble()
                if (!alt.isFinite()) return
                val measured = admitTimestamp(altitudeTime, event.timestamp) ?: return
                onAltitude?.invoke(alt, measured)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val total = CrashVector(
                    event.values[0] / GRAVITY_MPS2,
                    event.values[1] / GRAVITY_MPS2,
                    event.values[2] / GRAVITY_MPS2
                )
                if (gravitySensor != null) {
                    if (!hasGravity) return
                } else if (!hasGravity) {
                    lastGravity = total
                    hasGravity = true
                    lastAccelTimestampNs = event.timestamp
                    return
                } else {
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
                val measured = admitTimestamp(motionTime, event.timestamp) ?: return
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

    companion object {
        private const val GRAVITY_MPS2 = 9.80665
        private const val GRAVITY_TAU_SEC = 0.5
    }
}
