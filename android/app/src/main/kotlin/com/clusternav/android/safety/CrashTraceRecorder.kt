package com.clusternav.android.safety

import android.content.SharedPreferences
import androidx.core.content.edit
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.safety.CrashMotionSample
import com.clusternav.core.safety.CrashTuning
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

class CrashTraceRecorder(private val prefs: SharedPreferences) {
    private data class Entry(val sample: CrashMotionSample, val altitude: Double?)

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _hasTrace = MutableStateFlow(false)
    val hasTrace: StateFlow<Boolean> = _hasTrace.asStateFlow()

    var sampleCount: Int = 0
        private set

    private val lock = Any()
    private val recent = mutableListOf<Entry>()
    private val captured = mutableListOf<Entry>()
    private var lastMeasured: MonotonicInstant? = null
    private var receivedCount = 0
    private var maximumGapSec = 0.0
    private var altitude: Pair<Double, MonotonicInstant>? = null
    private var peakTime: MonotonicInstant? = null
    private var captureUntil: MonotonicInstant? = null

    fun setEnabled(on: Boolean) = synchronized(lock) {
        _enabled.value = on
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        if (!on) {
            recent.clear()
            captured.clear()
            lastMeasured = null
            receivedCount = 0
            maximumGapSec = 0.0
            altitude = null
            peakTime = null
            captureUntil = null
            sampleCount = 0
            _hasTrace.value = false
        }
    }

    fun record(sample: CrashMotionSample, now: MonotonicInstant) = synchronized(lock) {
        if (!_enabled.value) return@synchronized
        if (sample.measuredAt > now || (now - sample.measuredAt) >= CrashTuning().maximumMotionAge) return@synchronized
        val prev = lastMeasured
        if (prev != null && sample.measuredAt <= prev) return@synchronized
        if (prev != null) {
            maximumGapSec = maxOf(maximumGapSec, (sample.measuredAt - prev).inWholeNanoseconds / 1_000_000_000.0)
        }
        lastMeasured = sample.measuredAt
        receivedCount += 1
        if (!_hasTrace.value) _hasTrace.value = true
        val height = altitude?.takeIf {
            sample.measuredAt >= it.second && (sample.measuredAt - it.second).inWholeSeconds < 5L
        }?.first
        val entry = Entry(sample, height)
        recent.add(entry)
        if (recent.size > LIMIT) recent.subList(0, recent.size - LIMIT).clear()
        val until = captureUntil
        if (until != null) {
            if (sample.measuredAt <= until) {
                captured.add(entry)
                if (captured.size > LIMIT) captured.subList(0, captured.size - LIMIT).clear()
                sampleCount = captured.size
            } else {
                captureUntil = null
            }
        }
    }

    fun recordAltitude(value: Double, measuredAt: MonotonicInstant, now: MonotonicInstant) = synchronized(lock) {
        if (!_enabled.value || !value.isFinite() || measuredAt > now || (now - measuredAt).inWholeSeconds >= 5L) return@synchronized
        if (altitude != null && measuredAt <= altitude!!.second) return@synchronized
        altitude = value to measuredAt
    }

    fun peak(instant: MonotonicInstant) = synchronized(lock) {
        if (!_enabled.value) return@synchronized
        val tuning = CrashTuning()
        val start = MonotonicInstant(instant.offset - tuning.beforeImpact)
        val end = instant + tuning.afterImpact
        peakTime = instant
        captured.clear()
        captured.addAll(recent.filter { it.sample.measuredAt >= start && it.sample.measuredAt <= end })
        sampleCount = captured.size
        val lastAt = recent.lastOrNull()?.sample?.measuredAt ?: start
        captureUntil = if (lastAt < end) end else null
    }

    fun export(): String? = synchronized(lock) {
        if (!_enabled.value) return@synchronized null
        val entries = if (captured.isEmpty()) recent.toList() else captured.toList()
        val reference = peakTime ?: entries.firstOrNull()?.sample?.measuredAt ?: return@synchronized null
        if (entries.isEmpty()) return@synchronized null
        val gap = String.format(Locale.ROOT, "%.3f", maximumGapSec)
        val refName = if (peakTime == null) "first_sample" else "candidate_peak"
        val summary = "# samples_received=$receivedCount,maximum_gap_seconds=$gap,reference=$refName"
        val header = "seconds_from_reference,total_x_g,total_y_g,total_z_g,gravity_x_g,gravity_y_g,gravity_z_g,rotation_x,rotation_y,rotation_z,relative_altitude_m"
        val rows = entries.map { entry ->
            val s = entry.sample
            val values = listOf(
                (s.measuredAt - reference).inWholeNanoseconds / 1_000_000_000.0,
                s.totalAccelerationG.x, s.totalAccelerationG.y, s.totalAccelerationG.z,
                s.gravityG.x, s.gravityG.y, s.gravityG.z,
                s.rotationRadians.x, s.rotationRadians.y, s.rotationRadians.z
            )
            val fields = values.map { String.format(Locale.ROOT, "%.3f", it) }
            val height = entry.altitude?.let { String.format(Locale.ROOT, "%.3f", it) }.orEmpty()
            (fields + height).joinToString(",")
        }
        (listOf(summary, header) + rows).joinToString("\n") + "\n"
    }

    companion object {
        private const val KEY_ENABLED = "crashMotionTraceEnabled"
        private const val LIMIT = 128
    }
}
