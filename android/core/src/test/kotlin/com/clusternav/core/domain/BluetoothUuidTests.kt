package com.clusternav.core.domain

import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.WriteCompletionRouter
import com.clusternav.core.setup.DashboardReport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BluetoothUuidTests {
    @Test
    fun canonicalExpandsShortUuidsAndMatchesFullAndroidForms() {
        assertEquals("0000FFF1-0000-1000-8000-00805F9B34FB", BluetoothUuid.canonical("fff1"))
        assertEquals("00005352-0000-1000-8000-00805F9B34FB", BluetoothUuid.canonical("5352"))
        assertEquals("00002345-0000-1000-8000-00805F9B34FB", BluetoothUuid.canonical("00002345"))
        assertTrue(BluetoothUuid.matches("FFF1", "0000fff1-0000-1000-8000-00805f9b34fb"))
        assertTrue(BluetoothUuid.matches("2345", "00002345-0000-1000-8000-00805F9B34FB"))
        assertFalse(BluetoothUuid.matches("FFF1", "0000FFF2-0000-1000-8000-00805F9B34FB"))
    }

    @Test
    fun routerMatchesShortProfileWriteUuidAgainstFullAndroidUuid() {
        val router = WriteCompletionRouter(mapOf("FFF1" to ClusterChannel.NAVIGATION))
        val full = "0000fff1-0000-1000-8000-00805f9b34fb"
        assertEquals(
            WriteCompletionRouter.BeginResult.ChannelBusy,
            router.beginRaw(full, pumpBusyOn = ClusterChannel.NAVIGATION)
        )
        val reg = router.beginRaw(full, pumpBusyOn = null) as WriteCompletionRouter.BeginResult.Registered
        assertTrue(router.holds(ClusterChannel.NAVIGATION))
        assertEquals(WriteCompletionRouter.Owner.Raw(reg.id), router.complete("fff1"))
        assertEquals(WriteCompletionRouter.Owner.Pump(ClusterChannel.NAVIGATION), router.complete(full))
    }

    @Test
    fun blockedFirmwareMatchesAllSwiftFamiliesIncludingShortForms() {
        assertTrue(DashboardReport.isBlockedFirmwareUuid("F000FFC1-0451-4000-B000-000000000000", null))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("F000FFD1-0451-4000-B000-000000000000", null))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("1D14D6EE-FD63-4FA1-BFA4-8F47B42119F0", null))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("FEF5", null))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("0000fef5-0000-1000-8000-00805f9b34fb", null))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("FE59", null))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("0000fe59-0000-1000-8000-00805f9b34fb", null))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("1234", "0000fef5-0000-1000-8000-00805f9b34fb"))
        assertFalse(DashboardReport.isBlockedFirmwareUuid("0000fff1-0000-1000-8000-00805f9b34fb", "0000fff0-0000-1000-8000-00805f9b34fb"))
    }
}
