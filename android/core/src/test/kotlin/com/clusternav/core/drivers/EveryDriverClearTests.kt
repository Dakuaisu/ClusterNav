package com.clusternav.core.drivers

import com.clusternav.core.protocol.TbtFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EveryDriverClearTests {
    @Test
    fun everyDriverProducesValidClearFrames() {
        // 1. Bajaj N250 (default TbtFrame.stop: frameType STOP=0, unit metres=1 -> 0x10)
        val bajajStop = TbtFrame.stop()
        assertEquals(48, bajajStop.size)
        assertEquals(0x10, bajajStop[0].toInt() and 0xFF)
        assertEquals(0x00, bajajStop[1].toInt() and 0xFF)
        assertTrue(TbtFrame.hasValidChecksum(bajajStop))

        // 2. Suzuki Ride Connect (10 frames, type '1', active='0')
        val suzukiClear = SuzukiDriver(SuzukiModel.fromName("SBM210000000")!!).clear
        assertEquals(10, suzukiClear.size)
        suzukiClear.forEach { f ->
            assertEquals(30, f.size)
            assertEquals(0xA5, f[0].toInt() and 0xFF)
            assertEquals('1'.code, f[1].toInt() and 0xFF)
            assertEquals('0'.code, f[24].toInt() and 0xFF)
            assertEquals(0x7F, f[29].toInt() and 0xFF)
        }

        // 3. TVS Ntorq / Jupiter / Raider
        val ntorqClear = NtorqDriver().clear
        assertEquals(1, ntorqClear.size)
        assertEquals(20, ntorqClear[0].size)
        assertEquals(0x5A, ntorqClear[0][0].toInt() and 0xFF)
        assertEquals(0x4E, ntorqClear[0][1].toInt() and 0xFF)
        assertEquals(0, ntorqClear[0][11].toInt() and 0xFF)
        assertEquals(0xFF, ntorqClear[0][19].toInt() and 0xFF)

        // 4. TVS Apache RTR 160 2V (XOR 0xEB sealed 20-byte frame)
        val apacheClear = ApacheDriver().clear
        assertEquals(1, apacheClear.size)
        assertEquals(20, apacheClear[0].size)
        assertEquals(0x5A, apacheClear[0][0].toInt() and 0xFF)
        assertEquals(0x4E, apacheClear[0][1].toInt() and 0xFF)
        assertEquals(0xFF, apacheClear[0][19].toInt() and 0xFF)
        // Verify checksum after un-XORing bytes 2..18.
        val unsealed = apacheClear[0].copyOf().also { b ->
            for (i in 2..18) b[i] = (b[i].toInt() xor 0xEB).toByte()
        }
        val sum = (0..17).sumOf { unsealed[it].toInt() and 0xFF } and 0xFF
        assertEquals((255 - sum) and 0xFF, unsealed[18].toInt() and 0xFF)

        // 5. Royal Enfield Tripper Pod (CRC-16 valid 20-byte stop command 0x10 0x11 0x1C)
        val tripperClear = TripperDriver().clear
        assertEquals(1, tripperClear.size)
        assertTrue(TripperFrame.isValid(tripperClear[0]))
        assertEquals(0x10, tripperClear[0][0].toInt() and 0xFF)
        assertEquals(0x11, tripperClear[0][1].toInt() and 0xFF)
        assertEquals(0x1C, tripperClear[0][2].toInt() and 0xFF)

        // 6. Kawasaki Rideology BLE5 (35-byte turn clear with flag 3, icon 0xFF, unit 15)
        val kawaClear = KawasakiDriver().clear
        assertEquals(1, kawaClear.size)
        assertEquals(35, kawaClear[0].size)
        assertEquals(0x30, kawaClear[0][7].toInt() and 0xFF)
        assertEquals(0xF0, kawaClear[0][13].toInt() and 0xFF)
        assertEquals(0xFF, kawaClear[0][17].toInt() and 0xFF)

        // 7. Hero Xpulse 210 (2 frames delimited by 0x0A)
        val heroClear = HeroDriver().clear
        assertEquals(2, heroClear.size)
        heroClear.forEach { f ->
            assertEquals(0x0A, f.first().toInt() and 0xFF)
            assertEquals(0x0A, f.last().toInt() and 0xFF)
        }
        assertEquals('1'.code, heroClear[0][1].toInt() and 0xFF)
        assertEquals('G'.code, heroClear[0][2].toInt() and 0xFF)
        assertEquals('3'.code, heroClear[1][1].toInt() and 0xFF)

        // 8. Honda RoadSync (4 reset frames ending with "Navigation" screen reset)
        val hondaClear = HondaDriver().clear
        assertEquals(4, hondaClear.size)
        assertTrue(String(hondaClear[3], Charsets.UTF_8).contains("Navigation"))

        // 9. MV Agusta (FINISH framed with CR and RS)
        val mvClear = MVAgustaDriver().clear
        assertEquals(1, mvClear.size)
        assertTrue(String(mvClear[0], Charsets.UTF_8).startsWith("\rFINISH\u001E"))
        assertTrue(String(mvClear[0], Charsets.UTF_8).endsWith("\r"))

        // 10. Open HUD v1 (2-byte clear frame [0x04, 0x00])
        val hudClear = OpenHUDDriver().clear
        assertEquals(1, hudClear.size)
        assertTrue(hudClear[0].contentEquals(byteArrayOf(0x04, 0x00)))
    }
}
