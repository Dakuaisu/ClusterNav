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

class SystemCrashMotion(
    context: Context,
    private val clock: RideClock
) : CrashMotionClient, SensorEventListener {
    override var onSample: ((CrashMotionSample) -> Unit)? = null
    override var onAltitude: ((Double, MonotonicInstant) -> Unit)? = null
    override var onStatus: ((CrashMotionStatus) -> Unit)? = null

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val pressureSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PRESSURE)

    private var thread: HandlerThread? = null
    private var running = false
    private val motionTime = MotionTimestampAdmission()
    private val altitudeTime = MotionTimestampAdmission()
    private var lastGravity = CrashVector(0.0, 0.0, -1.0)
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

    override fun onSensorChanged(event: SensorEvent) {
        if (!running) return
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                lastGravity = CrashVector(
                    event.values[0] / GRAVITY_MPS2,
                    event.values[1] / GRAVITY_MPS2,
                    event.values[2] / GRAVITY_MPS2
                )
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
                val before = clock.now
                val uptimeSec = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0
                val now = clock.now
                val measured = altitudeTime.accept(event.timestamp / 1_000_000_000.0, uptimeSec, before, now) ?: return
                onAltitude?.invoke(alt, measured)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val before = clock.now
                val uptimeSec = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0
                val now = clock.now
                val measured = motionTime.accept(event.timestamp / 1_000_000_000.0, uptimeSec, before, now) ?: return
                val total = CrashVector(
                    event.values[0] / GRAVITY_MPS2,
                    event.values[1] / GRAVITY_MPS2,
                    event.values[2] / GRAVITY_MPS2
                )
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
    }
}
