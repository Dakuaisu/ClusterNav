package com.clusternav.core.drivers

import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import com.clusternav.core.setup.BikeCapabilityReport
import com.clusternav.core.setup.BikeSetupCatalog
import com.clusternav.core.setup.DashboardReport
import com.clusternav.core.setup.SetupObservation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ClusterDriverTests {
    @Test
    fun onlyDashboardsARiderHasConfirmedGoUnmarked() {
        val unmarked = ClusterProfile.all.filter { !it.isExperimental }.map { it.id }
        assertEquals(listOf(ClusterDriverId.BAJAJ_OTC), unmarked)
        assertEquals(9, ClusterProfile.all.size)
    }

    @Test
    fun suzukiFiltersKnownModelsAndRejectsTft() {
        assertNotNull(SuzukiModel.fromName("SBM210000000"))
        assertEquals(SuzukiModel.Family.A, SuzukiModel.fromName("SAS010000000")?.family)
        assertNull(SuzukiModel.fromName("SSC110000000"))
        assertNull(SuzukiModel.fromName("SHORT"))
        val driver = SuzukiDriver(SuzukiModel.fromName("SBM210000000")!!)
        assertEquals(10, driver.clear.size)
        val g = ClusterGuidance(
            maneuver = Maneuver.TURN_LEFT,
            stepMetres = 255,
            remainingMetres = 4_200,
            remainingMinutes = 10,
            arrivalHour24 = 9,
            arrivalMinute = 30
        )
        val frame = driver.display(g)!!.packets.single()
        assertEquals(30, frame.size)
        assertEquals(0xA5, frame[0].toInt() and 0xFF)
        assertEquals(0x7F, frame[29].toInt() and 0xFF)
    }

    @Test
    fun tvsRejectsIqubeAndRefusesAuthLockedDashboards() {
        assertFalse(ClusterProfile.tvs.accepts("TVS iQube 1234"))
        assertNull(ClusterProfile.likely("TVS iQube"))
        assertNull(ClusterProfile.tvs.driver("TVS Ntorq", tvsModel = null))
        val ntorq = NtorqDriver()
        assertNotNull(ntorq.refusal(ByteArray(20).also { it[0] = 0x9A.toByte(); it[1] = 0xF2.toByte() }))
        val rb = ntorq.display(
            ClusterGuidance(
                maneuver = Maneuver.ROUNDABOUT_CLOCKWISE,
                roundaboutExit = 2,
                stepMetres = 120,
                remainingMetres = 2_000,
                remainingMinutes = 5,
                arrivalHour24 = 10,
                arrivalMinute = 0
            )
        )
        assertEquals("RNDABT X2", rb?.name)
        val apache = ApacheDriver()
        assertEquals(20, apache.clear.single().size)
        assertNull(apache.display(ClusterGuidance(ClusterGuidance.Phase.REROUTING, Maneuver.STRAIGHT, stepMetres = 0, remainingMetres = 0, remainingMinutes = 0, arrivalHour24 = 0, arrivalMinute = 0)))
    }

    @Test
    fun tripperPinHandshakeAndCrc16Work() {
        val clock = ClusterClock(10, 15, 0)
        val (hs, initial) = TripperHandshake.begin(paired = false, clock = clock)
        assertEquals(TripperHandshake.Step.NeedsPin(wasWrong = false), hs.step)
        assertEquals(0x29B1, TripperFrame.crc16("123456789".toByteArray()))
        assertTrue(TripperFrame.isValid(initial.single()))
        assertNull(hs.enter("12345"))
        val pinFrame = hs.enter("123456")!!
        assertEquals(TripperHandshake.Step.CheckingPin, hs.step)
        assertTrue(TripperFrame.isValid(pinFrame))
        val badPayload = pinFrame.copyOf().also { it[2] = (it[2].toInt() xor 0x01).toByte() }
        val badCrc = pinFrame.copyOf().also { it[pinFrame.lastIndex] = (it[pinFrame.lastIndex].toInt() xor 0x01).toByte() }
        assertFalse(TripperFrame.isValid(badPayload))
        assertFalse(TripperFrame.isValid(badCrc))

        val badReply = TripperFrame.make(byteArrayOf(0x20, 0x00))
        hs.received(badReply, clock)
        assertEquals(TripperHandshake.Step.NeedsPin(wasWrong = true), hs.step)
        hs.enter("654321")
        val okReply = TripperFrame.make(byteArrayOf(0x20, 0x01))
        assertEquals(3, hs.received(okReply, clock).size)
        assertEquals(TripperHandshake.Step.Done, hs.step)
    }

    @Test
    fun heroStripsSlashesAndKawasakiRefusesNonNavCluster() {
        assertFalse(HeroDriver.road("A/B Road").contains('/'))
        val hero = HeroDriver()
        assertEquals(2, hero.clear.size)

        val kawaSession = KawasakiSession()
        kawaSession.start()
        val refuse = ByteArray(14).also { it[0] = 0x1A; it[12] = 0xF0.toByte() }
        assertTrue(kawaSession.received(refuse, KawasakiFrame.CONTROL).single() is ClusterStep.Refuse)
    }

    @Test
    fun hondaCryptoExchangeRoundTripAndSerialStripping() {
        val session = HondaSession(key = null)
        assertEquals(listOf(ClusterStep.Read(HondaGATT.SECURITY_STATUS)), session.start())

        val exchangeSteps = session.received(byteArrayOf(0), HondaGATT.SECURITY_STATUS)
        val writePub = exchangeSteps[0] as ClusterStep.Write
        assertEquals(HondaGATT.SECURITY_CONTROL, writePub.characteristic)
        assertTrue(writePub.response)
        assertEquals(0x02, writePub.bytes[0].toInt() and 0xFF)
        assertEquals(129, writePub.bytes.size)
        assertEquals(ClusterStep.Read(HondaGATT.SECURITY_ANSWER), exchangeSteps[1])

        // Reconstruct bike-side RSAPublicKey from the 128-byte modulus and encrypt a known AES key + CRC.
        val modulus = java.math.BigInteger(1, writePub.bytes.copyOfRange(1, 129))
        val pubKey = java.security.KeyFactory.getInstance("RSA")
            .generatePublic(java.security.spec.RSAPublicKeySpec(modulus, java.math.BigInteger.valueOf(65537)))
        val expectedSharedKey = ByteArray(16) { (it * 7 + 3).toByte() }
        val plain = ByteArray(128)
        expectedSharedKey.copyInto(plain, destinationOffset = 110)
        HondaCrypto.crc(expectedSharedKey).copyInto(plain, destinationOffset = 126)
        val rsa = javax.crypto.Cipher.getInstance("RSA/ECB/NoPadding").apply {
            init(javax.crypto.Cipher.ENCRYPT_MODE, pubKey)
        }
        val encryptedAnswer = rsa.doFinal(plain)

        val proofSteps = session.received(encryptedAnswer, HondaGATT.SECURITY_ANSWER)
        val proofWrite = proofSteps[0] as ClusterStep.Write
        assertEquals(HondaGATT.SECURITY_CONTROL, proofWrite.characteristic)
        assertEquals(0x01, proofWrite.bytes[0].toInt() and 0xFF)
        assertEquals(0x00, proofWrite.bytes[1].toInt() and 0xFF)
        val proofPlain = HondaCrypto.aes(
            javax.crypto.Cipher.DECRYPT_MODE,
            expectedSharedKey,
            proofWrite.bytes.copyOfRange(2, proofWrite.bytes.size)
        )!!
        assertTrue(proofPlain.contentEquals(byteArrayOf(3) + HondaCrypto.crc(byteArrayOf(3))))
        assertEquals(ClusterStep.Read(HondaGATT.SECURITY_ANSWER), proofSteps[1])

        val accepted = byteArrayOf(1, 0) + HondaCrypto.aes(javax.crypto.Cipher.ENCRYPT_MODE, expectedSharedKey, byteArrayOf(1))!!
        val postProof = session.received(accepted, HondaGATT.SECURITY_ANSWER)
        val remembered = postProof[0] as ClusterStep.Remember
        assertTrue(remembered.key.contentEquals(expectedSharedKey))
        assertEquals(ClusterStep.Listen(HondaGATT.ASSIGN), postProof[1])
        assertEquals(ClusterStep.Listen(HondaGATT.BUTTONS), postProof[2])
        assertEquals(ClusterStep.Listen(HondaGATT.SCREEN), postProof[3])
        assertTrue((postProof[4] as ClusterStep.Write).bytes.contentEquals(HondaSession.assignments[0]))

        // Acknowledge all 27 slot assignments.
        var lastSteps: List<ClusterStep> = emptyList()
        for (a in HondaSession.assignments) {
            lastSteps = session.received(byteArrayOf(a[0], a[1], a[2], 1), HondaGATT.ASSIGN)
        }
        assertTrue((lastSteps[0] as ClusterStep.Write).bytes.contentEquals(byteArrayOf(3)))
        assertEquals(ClusterStep.Wait(300), lastSteps[1])
        assertTrue((lastSteps[2] as ClusterStep.Write).bytes.contentEquals(byteArrayOf(0x0A, 0)))
        assertEquals(ClusterStep.Timer(5_000), lastSteps[3])

        // Activate screen -> Ready, then press Select button (0x04).
        assertEquals(listOf(ClusterStep.Ready), session.received(byteArrayOf(0x0A, 0x00, 0x01), HondaGATT.SCREEN))
        assertEquals(
            listOf(ClusterStep.Button(com.clusternav.core.input.HandlebarEvent(com.clusternav.core.input.HandlebarButton.select, com.clusternav.core.input.HandlebarEvent.Kind.Tap))),
            session.received(byteArrayOf(0x04), HondaGATT.BUTTONS)
        )

        // Corrupted RSA CRC must refuse.
        val badSession = HondaSession(key = null)
        badSession.start()
        val badWrite = badSession.received(byteArrayOf(0), HondaGATT.SECURITY_STATUS)[0] as ClusterStep.Write
        val badMod = java.math.BigInteger(1, badWrite.bytes.copyOfRange(1, 129))
        val badPub = java.security.KeyFactory.getInstance("RSA")
            .generatePublic(java.security.spec.RSAPublicKeySpec(badMod, java.math.BigInteger.valueOf(65537)))
        val badPlain = plain.copyOf().also { it[127] = (it[127].toInt() xor 0xFF).toByte() }
        val badEnc = javax.crypto.Cipher.getInstance("RSA/ECB/NoPadding").apply {
            init(javax.crypto.Cipher.ENCRYPT_MODE, badPub)
        }.doFinal(badPlain)
        assertTrue(badSession.received(badEnc, HondaGATT.SECURITY_ANSWER).single() is ClusterStep.Refuse)

        assertEquals("Pulsar N250", DashboardReport.withoutSerial("Pulsar N250"))
        assertEquals("SBM21xxxxxxx", DashboardReport.withoutSerial("SBM210123456"))
        assertTrue(DashboardReport.isBlockedFirmwareUuid("8EC90001-F315-4F60-9FB8-838830DAEA50", null))
    }

    @Test
    fun bikeCapabilityReportVerdictMatchesRules() {
        val report = BikeCapabilityReport(
            appVersion = "1.0",
            dateEpochMs = 1_767_000_000_000L,
            gatt = SetupObservation.PASS,
            clearTransport = SetupObservation.PASS,
            samples = BikeSetupCatalog.samples.associate { it.id to SetupObservation.PASS },
            arrowAppeared = SetupObservation.PASS,
            stopFrameVisual = SetupObservation.PASS
        )
        assertEquals("Works as tested (parked)", report.verdict)
        assertTrue(report.shareText().contains("Works as tested (parked)"))
        assertEquals("Not compatible as tested", report.copy(stopFrameVisual = SetupObservation.FAIL).verdict)
    }
}
