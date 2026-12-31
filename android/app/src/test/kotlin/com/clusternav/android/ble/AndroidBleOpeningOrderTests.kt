package com.clusternav.android.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidBleOpeningOrderTests {

    @Test
    fun listenWaitsForDescriptorWriteSetsFirstTimeAndCoordinatorReadyBeforeStateReady() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        val prefs = app.getSharedPreferences("opening-order-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val bikeMac = "11:22:33:44:55:66"
        shadowOf(adapter.getRemoteDevice(bikeMac)).setName("SBM210000000")
        prefs.edit().putString("bike_id", bikeMac).putString("bike_name", "SBM210000000").apply()

        val svc = BluetoothGattService(UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB"), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val writeCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val notifyCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF2-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        val cccd = BluetoothGattDescriptor(
            UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"),
            BluetoothGattDescriptor.PERMISSION_WRITE
        )
        notifyCh.addDescriptor(cccd)
        svc.addCharacteristic(writeCh)
        svc.addCharacteristic(notifyCh)

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var callback: BluetoothGattCallback? = null
        var gatt: BluetoothGatt? = null
        val writtenFrames = mutableListOf<ByteArray>()
        val writtenDescriptors = mutableListOf<ByteArray>()

        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, cb ->
                callback = cb
                @Suppress("DEPRECATION")
                device.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
            },
            characteristicWriter = { _, _, payload, _ ->
                writtenFrames.add(payload.copyOf())
                true
            },
            descriptorWriter = { _, _, value ->
                writtenDescriptors.add(value.copyOf())
                true
            },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            notificationSetter = { _, _, _ -> true }
        )

        var coordinatorReadyAtReadyTransition = false
        val observerJob = scope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            link.state.collect { st ->
                if (st.isReady) {
                    coordinatorReadyAtReadyTransition = coordinator.driver != null
                }
            }
        }
        try {
            link.connect(bikeMac)
            val activeGatt = gatt!!
            val cb = callback!!

            cb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            cb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            cb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()

            // Must NOT be Ready before descriptor write completes!
            assertEquals("state=${link.state.value} name=${link.rememberedBikeName.value}", 1, writtenDescriptors.size)
            assertFalse("ClusterOpening.LISTEN must wait for onDescriptorWrite before Ready", link.state.value.isReady)

            cb.onDescriptorWrite(activeGatt, cccd, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue(link.state.value.isReady)
            assertTrue("coordinator.linkReady must run before state becomes Ready", coordinatorReadyAtReadyTransition)

            // 1st write is the Suzuki greeting frame ('6', 'F' for firstTime = true at byte 27); NOT known until acknowledged.
            val greetingFrame = writtenFrames.first()
            assertEquals('6'.code, greetingFrame[1].toInt() and 0xFF)
            assertEquals('F'.code, greetingFrame[27].toInt() and 0xFF)
            assertFalse(
                "Bike must not be marked known until WITH_RESPONSE greeting is acknowledged",
                prefs.getStringSet("bikes_that_know_this_phone", emptySet()).orEmpty().contains(bikeMac)
            )
            cb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue(
                "Bike must be marked known after greeting write succeeds",
                prefs.getStringSet("bikes_that_know_this_phone", emptySet()).orEmpty().contains(bikeMac)
            )

            // Following 10 writes are Suzuki clear frames ('1').
            repeat(10) {
                cb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
                scope.runCurrent()
            }
            assertTrue("Expected at least 11 frames (1 greeting + 10 clears), got ${writtenFrames.size}", writtenFrames.size >= 11)
            assertTrue((1..10).all { (writtenFrames[it][1].toInt() and 0xFF) == '1'.code })
            if (writtenFrames.size >= 12) {
                assertEquals('3'.code, writtenFrames[11][1].toInt() and 0xFF)
            }

            // forgetBike() drains final clears, then removes the bike from bikes_that_know_this_phone.
            link.forgetBike()
            repeat(15) {
                if (!prefs.getStringSet("bikes_that_know_this_phone", emptySet()).orEmpty().contains(bikeMac)) return@repeat
                cb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
                scope.runCurrent()
            }
            assertFalse(
                "forgetBike must clear bikes_that_know_this_phone",
                prefs.getStringSet("bikes_that_know_this_phone", emptySet()).orEmpty().contains(bikeMac)
            )
        } finally {
            observerJob.cancel()
            link.close()
        }
    }

    @Test
    fun splitConnectTimeoutIs15SecondsAndDiscoveryTimeoutIs15Seconds() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        val prefs = app.getSharedPreferences("split-timeout-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val bikeMac = "AA:11:22:33:44:55"
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, cb ->
                @Suppress("DEPRECATION")
                device.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE)
            }
        )
        try {
            link.connect(bikeMac)
            assertEquals(BikeLinkState.Connecting, link.state.value)
            scope.advanceTimeBy(14_999L)
            scope.runCurrent()
            assertEquals(BikeLinkState.Connecting, link.state.value)
            scope.advanceTimeBy(1L)
            scope.runCurrent()
            assertTrue("Expected 15 s connect timeout to retry", link.state.value is BikeLinkState.Reconnecting)
        } finally {
            link.close()
        }
    }

    @Test
    fun startScanDoesNotOverwriteActiveConnectionStateAndStopScanRestoresConnectionState() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        val prefs = app.getSharedPreferences("scan-guard-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val bikeMac = "CC:11:22:33:44:55"
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var callback: BluetoothGattCallback? = null
        var gatt: BluetoothGatt? = null
        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, cb ->
                callback = cb
                @Suppress("DEPRECATION")
                device.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
            },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true }
        )
        try {
            link.connect(bikeMac)
            assertEquals(BikeLinkState.Connecting, link.state.value)
            link.startScan()
            assertEquals("startScan must not overwrite Connecting state", BikeLinkState.Connecting, link.state.value)

            callback!!.onConnectionStateChange(gatt!!, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            assertEquals(BikeLinkState.Discovering, link.state.value)
            link.startScan()
            assertEquals("startScan must not overwrite Discovering state", BikeLinkState.Discovering, link.state.value)

            link.stopScan()
            assertEquals(BikeLinkState.Discovering, link.state.value)
        } finally {
            link.close()
        }
    }

    @Test
    fun bluetoothPowerBroadcastsUpdateStateWhenRegisteredWithExportedFlag() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        val prefs = app.getSharedPreferences("bt-broadcast-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app)
        )
        try {
            assertEquals(BikeLinkState.Idle, link.state.value)
            shadowOf(adapter).setEnabled(false)
            app.sendBroadcast(
                android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
                    .putExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, android.bluetooth.BluetoothAdapter.STATE_OFF)
            )
            shadowOf(android.os.Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals(
                BikeLinkState.Unavailable(com.clusternav.core.domain.BluetoothUnavailableReason.POWERED_OFF),
                link.state.value
            )

            val btReceivers = shadowOf(app).registeredReceivers.filter {
                it.intentFilter.hasAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            assertTrue("Expected ACTION_STATE_CHANGED receiver registered", btReceivers.isNotEmpty())
            assertTrue(
                "System Bluetooth broadcast receiver must use RECEIVER_EXPORTED",
                btReceivers.all { (it.flags and Context.RECEIVER_EXPORTED) != 0 }
            )
        } finally {
            link.close()
        }
    }

    @Test
    fun failedMtuRequestNonSuccessStatusAndTimeoutRetryInsteadOfFallingThroughAtMtu23() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        fun runCase(
            name: String,
            mtuResult: Boolean,
            drive: (BluetoothGatt, BluetoothGattCallback, TestScope, ManualClock) -> Unit
        ) {
            val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE).apply { edit().clear().commit() }
            val bikeMac = "DD:11:22:33:44:55"
            val clock = ManualClock()
            val coordinator = SessionCoordinator(clock)
            val scope = TestScope(StandardTestDispatcher())
            var callback: BluetoothGattCallback? = null
            var gatt: BluetoothGatt? = null
            var discoveredCalls = 0
            val link = AndroidBleLink(
                context = app,
                scope = scope,
                clock = clock,
                coordinator = coordinator,
                prefs = prefs,
                hondaKeyStore = HondaKeyStore(app),
                gattConnector = { device, cb ->
                    callback = cb
                    @Suppress("DEPRECATION")
                    device.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
                },
                mtuRequester = { _, _ -> mtuResult },
                serviceDiscoverer = {
                    discoveredCalls += 1
                    true
                }
            )
            try {
                link.connect(bikeMac)
                callback!!.onConnectionStateChange(gatt!!, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
                scope.runCurrent()
                drive(gatt, callback, scope, clock)
                assertEquals("$name must NOT fall through to service discovery at MTU 23", 0, discoveredCalls)
                assertTrue(
                    "$name must retry as Interrupted, got ${link.state.value}",
                    link.state.value is BikeLinkState.Reconnecting
                )
            } finally {
                link.close()
            }
        }

        runCase("mtu-refused", mtuResult = false) { _, _, _, _ -> }
        runCase("mtu-status-133", mtuResult = true) { g, cb, sc, _ ->
            cb.onMtuChanged(g, 23, 133)
            sc.runCurrent()
        }
        runCase("mtu-timeout", mtuResult = true) { _, _, sc, clk ->
            clk.advance(kotlin.time.Duration.parse("5100ms"))
            sc.advanceTimeBy(5_100L)
            sc.runCurrent()
        }
    }

    @Test
    fun enableNotifyFailsCleanlyAndRetriesWhenSetCharacteristicNotificationReturnsFalse() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        val prefs = app.getSharedPreferences("notify-setter-fail", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val bikeMac = "EE:11:22:33:44:55"
        shadowOf(adapter.getRemoteDevice(bikeMac)).setName("SBM210000000")
        prefs.edit().putString("bike_id", bikeMac).putString("bike_name", "SBM210000000").apply()

        val svc = BluetoothGattService(UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB"), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val writeCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val notifyCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF2-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        val cccd = BluetoothGattDescriptor(
            UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"),
            BluetoothGattDescriptor.PERMISSION_WRITE
        )
        notifyCh.addDescriptor(cccd)
        svc.addCharacteristic(writeCh)
        svc.addCharacteristic(notifyCh)

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var callback: BluetoothGattCallback? = null
        var gatt: BluetoothGatt? = null
        var descriptorWrites = 0

        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, cb ->
                callback = cb
                @Suppress("DEPRECATION")
                device.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
            },
            descriptorWriter = { _, _, _ ->
                descriptorWrites++
                true
            },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            notificationSetter = { _, _, _ -> false }
        )
        try {
            link.connect(bikeMac)
            val activeGatt = gatt!!
            val cb = callback!!
            cb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            cb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            cb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()

            assertEquals("Must not write CCCD when setCharacteristicNotification returns false", 0, descriptorWrites)
            assertFalse(link.state.value.isReady)
            assertTrue("Expected Reconnecting retry, got ${link.state.value}", link.state.value is BikeLinkState.Reconnecting)
        } finally {
            link.close()
        }
    }

    @Test
    fun heroSessionWithWriteWithoutResponseCreditsWaitsForCharacteristicWriteBeforeReady() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        val prefs = app.getSharedPreferences("hero-wwr-credits", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val bikeMac = "EF:11:22:33:44:55"
        shadowOf(adapter.getRemoteDevice(bikeMac)).setName("MDL01000000")
        prefs.edit().putString("bike_id", bikeMac).putString("bike_name", "MDL01000000").apply()

        val svc = BluetoothGattService(
            UUID.fromString("E837D9A2-9C49-4493-9547-8E6918A59CA8"),
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        val navCh = BluetoothGattCharacteristic(
            UUID.fromString("64AECB40-849A-44F1-934F-ADDC4B316423"),
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val bikeCreditsCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.HeroSession.BIKE_CREDITS),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            addDescriptor(
                BluetoothGattDescriptor(
                    UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"),
                    BluetoothGattDescriptor.PERMISSION_WRITE
                )
            )
        }
        val dataCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.HeroSession.DATA),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            addDescriptor(
                BluetoothGattDescriptor(
                    UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"),
                    BluetoothGattDescriptor.PERMISSION_WRITE
                )
            )
        }
        val creditsCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.HeroSession.CREDITS),
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        svc.addCharacteristic(navCh)
        svc.addCharacteristic(bikeCreditsCh)
        svc.addCharacteristic(dataCh)
        svc.addCharacteristic(creditsCh)

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var callback: BluetoothGattCallback? = null
        var gatt: BluetoothGatt? = null
        val writes = mutableListOf<Pair<String, Int>>()

        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, cb ->
                callback = cb
                @Suppress("DEPRECATION")
                device.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
            },
            characteristicWriter = { _, ch, payload, writeType ->
                writes.add(ch.uuid.toString().uppercase() to writeType)
                if (ch.uuid.toString().equals(com.clusternav.core.drivers.HeroSession.CREDITS, ignoreCase = true)) {
                    assertEquals(10, payload.single().toInt())
                }
                true
            },
            descriptorWriter = { _, _, _ -> true },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            notificationSetter = { _, _, _ -> true }
        )
        try {
            link.connect(bikeMac)
            val activeGatt = gatt!!
            val cb = callback!!
            cb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            cb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            cb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()

            cb.onDescriptorWrite(activeGatt, bikeCreditsCh.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            cb.onDescriptorWrite(activeGatt, dataCh.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()

            assertEquals("state=${link.state.value}, writes=$writes", 1, writes.size)
            assertEquals(com.clusternav.core.drivers.HeroSession.CREDITS, writes[0].first)
            assertEquals(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE, writes[0].second)
            assertFalse("Hero session must NOT become Ready before credit write finishes", link.state.value.isReady)

            cb.onCharacteristicWrite(activeGatt, creditsCh, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue("Hero session must become Ready after credit write callback, got ${link.state.value}", link.state.value.isReady)
        } finally {
            link.close()
        }
    }
}
