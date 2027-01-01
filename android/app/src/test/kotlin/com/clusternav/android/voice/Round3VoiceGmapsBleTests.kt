package com.clusternav.android.voice

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.speech.tts.UtteranceProgressListener
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.AndroidBleLink
import com.clusternav.android.ble.DashboardInspector
import com.clusternav.android.ble.HondaKeyStore
import com.clusternav.android.ble.TripperServerHandle
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Round3VoiceGmapsBleTests {
    private class TestSpeechBackend(
        var speakResult: Boolean = true
    ) : SpeechBackend {
        override val isReady: Boolean = true
        override val isInCallOrRingtone: Boolean = false
        val spoken = mutableListOf<Pair<String, String>>()
        var focusRequests = 0
        var focusAbandons = 0
        var listener: UtteranceProgressListener? = null

        override fun hasExternalOutput(): Boolean = true
        override fun requestAudioFocus(): Boolean {
            focusRequests += 1
            return true
        }
        override fun abandonAudioFocus() {
            focusAbandons += 1
        }
        override fun playChime(isCancelled: () -> Boolean) = Unit
        override fun speakEngine(text: String, queueMode: Int, utteranceId: String): Boolean {
            if (!speakResult) return false
            spoken.add(utteranceId to text)
            return true
        }
        override fun stopEngine() = Unit
        override fun shutdown() = Unit
        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener) {
            this.listener = listener
        }
        override fun voices(): Set<android.speech.tts.Voice> = emptySet()
        override fun setVoice(voice: android.speech.tts.Voice) = Unit
        override fun setLanguage(locale: java.util.Locale) = Unit
        override fun setAudioAttributes(attrs: android.media.AudioAttributes) = Unit
    }

    @Test
    fun voiceGuideRetryAbandonsFocusWhenAnnouncementFailsAndTransientLossPreservesFocus() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val backend = TestSpeechBackend(speakResult = true)
        val guide = AndroidVoiceGuide(app, clock, backendOverride = backend)
        guide.configure(
            enabled = true,
            style = VoiceStyle.DETAILED,
            voiceName = null,
            languageCode = "en-GB",
            allowSpeakerFallback = true,
            headsetWake = com.clusternav.core.guidance.HeadsetWake.OFF
        )
        assertTrue(guide.announce("First", "Primero", importance = VoiceImportance.URGENT))
        val firstId = backend.spoken.single().first
        // Queue a second announcement while first is speaking.
        assertFalse(guide.announce("Second", "Segundo", importance = VoiceImportance.URGENT))

        // Simulate transient focus loss (heldByInterruption = true); onDone must not abandon focus.
        val heldField = AndroidVoiceGuide::class.java.getDeclaredField("heldByInterruption").apply { isAccessible = true }
        heldField.setBoolean(guide, true)
        val abandonsBefore = backend.focusAbandons
        backend.listener?.onDone(firstId)
        assertEquals(abandonsBefore, backend.focusAbandons)

        // When retryIfAudible runs and playAnnouncementNow returns false, focus MUST be abandoned.
        backend.speakResult = false
        guide.retryIfAudible()
        assertTrue("Expected focus abandon when retry announcement fails", backend.focusAbandons > abandonsBefore)
        guide.shutdown()
    }

    @Test
    fun voiceGuideDeferredOnUtteranceFinishedRespectsNewRoute() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val backend = TestSpeechBackend(speakResult = true)
        val guide = AndroidVoiceGuide(app, clock, backendOverride = backend)
        guide.configure(
            enabled = true,
            style = VoiceStyle.DETAILED,
            voiceName = null,
            languageCode = "en-GB",
            allowSpeakerFallback = true,
            headsetWake = com.clusternav.core.guidance.HeadsetWake.OFF
        )
        assertTrue(guide.announce("Old", "Viejo", importance = VoiceImportance.URGENT))
        val firstId = backend.spoken.single().first
        assertFalse(guide.announce("Queued old", "Viejo en cola", importance = VoiceImportance.URGENT))
        guide.newRoute()
        backend.listener?.onDone(firstId)
        assertEquals("Old route queued announcement must not play after newRoute()", 1, backend.spoken.size)
        guide.shutdown()
    }

    @Test
    fun gmapsBridgeImportIconLabelsDispatchesEvaluationOffIoThread() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bridge = GoogleMapsBridge(
            coordinator = coordinator,
            clock = clock,
            drivingSideProvider = { com.clusternav.core.guidance.DrivingSide.LEFT },
            context = app
        )
        bridge.start()
        val badZip = ByteArray(10) { 0 }
        val res = withContext(Dispatchers.IO) {
            bridge.importIconLabels(badZip)
        }
        assertTrue(res is com.clusternav.android.googlemaps.ImportLabelsResult.Failure)
        bridge.stop()
    }

    @Test
    fun androidBleLinkAbortsWhenTripperServerOpenFails() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val mac = "44:55:66:77:88:BB"
        shadowOf(adapter.getRemoteDevice(mac)).setName("RE_DISP")
        val svc = BluetoothGattService(
            UUID.fromString(com.clusternav.core.drivers.ClusterProfile.tripper.service),
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        ).apply {
            addCharacteristic(
                BluetoothGattCharacteristic(
                    UUID.fromString(com.clusternav.core.drivers.ClusterProfile.tripper.write),
                    BluetoothGattCharacteristic.PROPERTY_WRITE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE
                )
            )
        }
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var gatt: BluetoothGatt? = null
        var cb: BluetoothGattCallback? = null
        val prefs = app.getSharedPreferences("r3-tripper-fail", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, callback ->
                cb = callback
                device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
            },
            characteristicWriter = { _, _, _, _ -> true },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            tripperServerFactory = { _, _, _ ->
                object : TripperServerHandle {
                    override val isOpen: Boolean = false
                    override fun open(): Boolean = false
                    override fun close() = Unit
                }
            }
        )
        try {
            link.connect(mac)
            val activeGatt = gatt!!
            val activeCb = cb!!
            activeCb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            activeCb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue(
                "Expected reconnect/fail when Tripper GATT server fails to open, got ${link.state.value}",
                link.state.value is BikeLinkState.Reconnecting || link.state.value is BikeLinkState.Failed
            )
        } finally {
            link.close()
        }
    }

    @Test
    fun dashboardInspectorClosesStaleGattReturnedAfterStop() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val scope = TestScope(StandardTestDispatcher())
        var inspectorRef: DashboardInspector? = null
        var returnedGatt: BluetoothGatt? = null
        val inspector = DashboardInspector(app, scope) { device, callback ->
            inspectorRef?.stop()
            device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE).also { returnedGatt = it }
        }
        inspectorRef = inspector
        inspector.read(DashboardInspector.Device("11:22:33:44:55:66", "TestDash", emptyList(), -50))
        assertEquals(DashboardInspector.Step.Idle, inspector.step.value)
        val gattField = DashboardInspector::class.java.getDeclaredField("gatt").apply { isAccessible = true }
        assertTrue("Stale gatt must not be retained after stop()", gattField.get(inspector) == null && returnedGatt != null)
    }
}
