package com.clusternav.core

import com.clusternav.core.drivers.ClusterClock
import com.clusternav.core.drivers.ClusterProfile
import com.clusternav.core.drivers.HeroDriver
import com.clusternav.core.drivers.SuzukiDriver
import com.clusternav.core.drivers.SuzukiFrame
import com.clusternav.core.drivers.SuzukiModel
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.packs.FileDigest
import com.clusternav.core.protocol.HexBytes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.Locale

class LocaleFormattingTests {
    private val hostileLocales = listOf(
        Locale.forLanguageTag("ar-EG-u-nu-arab"),
        Locale.GERMANY,
        Locale.forLanguageTag("tr-TR")
    )

    @Test
    fun protocolFormatsAndCaseFoldingStayAsciiUnderHostileLocales() {
        val prev = Locale.getDefault()
        val tempFile = Files.createTempFile("digest-locale", ".bin").toFile().apply {
            writeBytes("abc".toByteArray(Charsets.UTF_8))
        }
        try {
            for (loc in hostileLocales) {
                Locale.setDefault(loc)
                // Suzuki distance & time must use ASCII digits and '.'
                assertEquals("0250" to "M", SuzukiFrame.distance(250))
                assertEquals("04.2" to "K", SuzukiFrame.distance(4_200))
                assertEquals("0120" to "K", SuzukiFrame.distance(120_000))
                val suzuki = SuzukiDriver(SuzukiModel.fromName("SBM210000000")!!)
                val navFrame = suzuki.navigation(1, 250, 4_200, 14 to 5)
                assertEquals("0250M", String(navFrame, 4, 5, Charsets.UTF_8))
                assertEquals("0205PM", String(navFrame, 9, 6, Charsets.UTF_8))
                assertEquals("04.2K", String(navFrame, 18, 5, Charsets.UTF_8))
                val statusFrame = suzuki.status(ClusterClock(14, 5, 9), 3, 2)
                assertEquals("020509NN", String(statusFrame, 8, 8, Charsets.UTF_8))

                // Hero navigation time must use ASCII digits.
                val heroFrame = HeroDriver.navigation('I', 250, ClusterClock(14, 5, 0), 4_200, "Main Rd")
                val heroText = String(heroFrame, Charsets.UTF_8)
                assertTrue(heroText.contains("02p05"), "Hero time corrupted under $loc: $heroText")

                // GroupInvite room hex must use ASCII hex digits.
                val invite = GroupInvite(ByteArray(16) { it.toByte() })
                assertTrue(invite.room.matches(Regex("^[0-9a-f]{32}$")), "Room corrupted under $loc: ${invite.room}")

                // FileDigest sha256 must match known SHA-256("abc").
                assertEquals(
                    "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                    FileDigest.sha256(tempFile)
                )

                // Turkish dotted-I must NOT break TVS iQube rejection or profile detection!
                assertFalse(ClusterProfile.tvs.accepts("TVS iQube 1234"), "iQube accepted under $loc")
                assertTrue(HexBytes.format(byteArrayOf(0x0A, 0x1F)) == "0A 1F")
            }
        } finally {
            Locale.setDefault(prev)
            tempFile.delete()
        }
    }
}
