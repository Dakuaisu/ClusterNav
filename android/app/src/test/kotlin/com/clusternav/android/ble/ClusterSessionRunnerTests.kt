package com.clusternav.android.ble

import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.CharacteristicProperties
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.drivers.ClusterSession
import com.clusternav.core.drivers.ClusterStep
import com.clusternav.core.drivers.HeroSession
import com.clusternav.core.drivers.HondaGATT
import com.clusternav.core.drivers.HondaSession
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

@OptIn(ExperimentalCoroutinesApi::class)
class ClusterSessionRunnerTests {

    private class FakeSessionPort(
        val props: Map<String, CharacteristicProperties>
    ) : ClusterSessionRunner.Port {
        val log = mutableListOf<String>()
        val writes = mutableListOf<Triple<String, ByteArray, WriteMode>>()
        var failNextListen = false
        var failNextRead = false
        var failNextWrite = false

        override fun characteristicProperties(uuid: String): CharacteristicProperties? =
            props.entries.firstOrNull { it.key.equals(uuid, ignoreCase = true) }?.value

        override fun enableNotify(uuid: String): Boolean {
            log.add("listen:${uuid.uppercase()}")
            return !failNextListen
        }

        override fun read(uuid: String): Boolean {
            log.add("read:${uuid.uppercase()}")
            return !failNextRead
        }

        override fun write(bytes: ByteArray, uuid: String, mode: WriteMode): Boolean {
            log.add("write:${uuid.uppercase()}:${mode.name}")
            writes.add(Triple(uuid.uppercase(), bytes.copyOf(), mode))
            return !failNextWrite
        }
    }

    @Test
    fun heroWaitsForBothSubscriptionsAndCreditsBeforeReadyAndRefillsCreditsAfterReady() = runTest {
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val port = FakeSessionPort(
            mapOf(
                HeroSession.BIKE_CREDITS to CharacteristicProperties.NOTIFY,
                HeroSession.DATA to CharacteristicProperties.NOTIFY,
                HeroSession.CREDITS to CharacteristicProperties.WRITE
            )
        )
        var readyCount = 0
        var interrupted = false
        var incompatible: BikeLinkFailure? = null
        val runner = ClusterSessionRunner(
            scope = scope,
            port = port,
            onReady = { readyCount++ },
            onRemember = {},
            onButton = {},
            onIncompatible = { incompatible = it },
            onInterrupted = { interrupted = true }
        )

        runner.start(HeroSession())
        assertEquals(0, readyCount)
        assertEquals(listOf("listen:${HeroSession.BIKE_CREDITS}"), port.log)

        runner.onDescriptorWrite(HeroSession.BIKE_CREDITS, success = true)
        assertEquals(0, readyCount)
        assertEquals(listOf("listen:${HeroSession.BIKE_CREDITS}", "listen:${HeroSession.DATA}"), port.log)

        runner.onDescriptorWrite(HeroSession.DATA, success = true)
        assertEquals(0, readyCount)
        assertEquals(1, port.writes.size)
        assertEquals(10, port.writes[0].second.single().toInt())

        // Still NOT ready until the credit write completes!
        assertEquals(0, readyCount)
        runner.onWriteCompleted(HeroSession.CREDITS, success = true)
        assertEquals(1, readyCount)
        assertFalse(interrupted)
        assertNull(incompatible)

        // Post-ready DATA notification must refill 1 credit through the runner.
        runner.onReceived(byteArrayOf(1, 2, 3), HeroSession.DATA)
        assertEquals(2, port.writes.size)
        assertEquals(1, port.writes[1].second.single().toInt())
        runner.onWriteCompleted(HeroSession.CREDITS, success = true)
        assertFalse(interrupted)
    }

    @Test
    fun hondaCompletesFullRsaExchangeAssignmentsScreenReadyAndDispatchesButton() = runTest {
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val port = FakeSessionPort(
            mapOf(
                HondaGATT.SECURITY_STATUS to CharacteristicProperties.READ,
                HondaGATT.SECURITY_CONTROL to CharacteristicProperties.WRITE,
                HondaGATT.SECURITY_ANSWER to CharacteristicProperties.READ,
                HondaGATT.ASSIGN to (CharacteristicProperties.WRITE_WITHOUT_RESPONSE or CharacteristicProperties.NOTIFY),
                HondaGATT.BUTTONS to CharacteristicProperties.NOTIFY,
                HondaGATT.SCREEN to (CharacteristicProperties.WRITE_WITHOUT_RESPONSE or CharacteristicProperties.NOTIFY)
            )
        )
        var ready = false
        var remembered: ByteArray? = null
        val buttons = mutableListOf<HandlebarEvent>()
        var incompatible: BikeLinkFailure? = null
        var interrupted = false
        val runner = ClusterSessionRunner(
            scope = scope,
            port = port,
            onReady = { ready = true },
            onRemember = { remembered = it },
            onButton = { buttons.add(it) },
            onIncompatible = { incompatible = it },
            onInterrupted = { interrupted = true }
        )

        runner.start(HondaSession(key = null))
        assertEquals(listOf("read:${HondaGATT.SECURITY_STATUS}"), port.log)

        // Status [0] -> unpaired -> triggers RSA-1024 exchange write + read SECURITY_ANSWER.
        runner.onReadCompleted(HondaGATT.SECURITY_STATUS, byteArrayOf(0), success = true)
        val pubMsg = port.writes.single().second
        assertEquals(0x02, pubMsg[0].toInt() and 0xFF)
        val rawModulus = pubMsg.copyOfRange(1, pubMsg.size)
        assertEquals(128, rawModulus.size)
        runner.onWriteCompleted(HondaGATT.SECURITY_CONTROL, success = true)
        assertEquals("read:${HondaGATT.SECURITY_ANSWER}", port.log.last())

        // Encrypt 16-byte shared AES key + Modbus CRC-16 with phone's published RSA-1024 public key (NoPadding, bytes 110..127).
        val sharedKey = ByteArray(16) { (it + 7).toByte() }
        var crc = 0
        for (b in sharedKey) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) { crc = if ((crc and 1) == 1) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        val block = ByteArray(128)
        sharedKey.copyInto(block, destinationOffset = 110)
        block[126] = (crc and 0xFF).toByte()
        block[127] = ((crc ushr 8) and 0xFF).toByte()
        val modBig = java.math.BigInteger(1, rawModulus)
        val rsaPub = KeyFactory.getInstance("RSA")
            .generatePublic(java.security.spec.RSAPublicKeySpec(modBig, java.math.BigInteger.valueOf(65537)))
        val rsa = Cipher.getInstance("RSA/ECB/NoPadding")
        rsa.init(Cipher.ENCRYPT_MODE, rsaPub)
        val encryptedKey = rsa.doFinal(block)

        runner.onReadCompleted(HondaGATT.SECURITY_ANSWER, encryptedKey, success = true)
        val proofWrite = port.writes.last()
        assertEquals(HondaGATT.SECURITY_CONTROL, proofWrite.first)
        runner.onWriteCompleted(HondaGATT.SECURITY_CONTROL, success = true)
        assertEquals("read:${HondaGATT.SECURITY_ANSWER}", port.log.last())

        val aesCipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        aesCipher.init(Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(sharedKey, "AES"))
        val accepted = byteArrayOf(1, 0) + aesCipher.doFinal(byteArrayOf(1))
        runner.onReadCompleted(HondaGATT.SECURITY_ANSWER, accepted, success = true)
        assertTrue(remembered!!.contentEquals(sharedKey))
        // Listen steps execute sequentially before assignments!
        runner.onDescriptorWrite(HondaGATT.ASSIGN, success = true)
        runner.onDescriptorWrite(HondaGATT.BUTTONS, success = true)
        runner.onDescriptorWrite(HondaGATT.SCREEN, success = true)

        for (slot in HondaSession.assignments) {
            val reply = byteArrayOf(slot[0], slot[1], slot[2], 1)
            runner.onReceived(reply, HondaGATT.ASSIGN)
        }
        advanceTimeBy(350)
        runCurrent()
        assertFalse(ready)
        runner.onReceived(byteArrayOf(0x0A, 0x00, 0x01), HondaGATT.SCREEN)
        assertTrue(ready)
        assertFalse(interrupted)
        assertNull(incompatible)

        runner.onReceived(byteArrayOf(0x04), HondaGATT.BUTTONS)
        assertEquals(1, buttons.size)
        assertEquals(HandlebarButton.select, buttons.single().button)
    }

    @Test
    fun missingNonWritableAndGattErrorsFailProperlyAndFallbackWriteModeWorks() = runTest {
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        var incompatible: BikeLinkFailure? = null
        var interrupted = 0
        val emptyPort = FakeSessionPort(emptyMap())
        val runner1 = ClusterSessionRunner(scope, emptyPort, {}, {}, {}, { incompatible = it }, { interrupted++ })
        runner1.start(object : ClusterSession {
            override fun start() = listOf(ClusterStep.Listen("FFF2"))
            override fun received(bytes: ByteArray, characteristic: String) = emptyList<ClusterStep>()
        })
        assertEquals(BikeLinkFailure.CharacteristicNotFound("FFF2"), incompatible)

        incompatible = null
        val roPort = FakeSessionPort(mapOf("FFF1" to CharacteristicProperties.READ))
        val runner2 = ClusterSessionRunner(scope, roPort, {}, {}, {}, { incompatible = it }, { interrupted++ })
        runner2.start(object : ClusterSession {
            override fun start() = listOf(ClusterStep.Write(byteArrayOf(1), "FFF1", response = true))
            override fun received(bytes: ByteArray, characteristic: String) = emptyList<ClusterStep>()
        })
        assertEquals(BikeLinkFailure.CharacteristicNotWritable("FFF1"), incompatible)

        // Fallback from requested response=true to WITHOUT_RESPONSE when only WWR exists:
        // must STILL wait for onWriteCompleted before Ready so Hero's credits finish first.
        val wwrPort = FakeSessionPort(mapOf("FFF1" to CharacteristicProperties.WRITE_WITHOUT_RESPONSE))
        var ready = false
        val runner3 = ClusterSessionRunner(scope, wwrPort, { ready = true }, {}, {}, { incompatible = it }, { interrupted++ })
        runner3.start(object : ClusterSession {
            override fun start() = listOf(ClusterStep.Write(byteArrayOf(1), "FFF1", response = true), ClusterStep.Ready)
            override fun received(bytes: ByteArray, characteristic: String) = emptyList<ClusterStep>()
        })
        assertEquals(WriteMode.WITHOUT_RESPONSE, wwrPort.writes.single().third)
        assertFalse("Must wait for write completion before Ready even when falling back to WITHOUT_RESPONSE", ready)
        runner3.onWriteCompleted("FFF1", success = true)
        assertTrue(ready)

        // GATT error on write interrupts link; post-ready answer timeout interrupts after 3 s.
        val rwPort = FakeSessionPort(mapOf("FFF1" to CharacteristicProperties.WRITE))
        val runner4 = ClusterSessionRunner(scope, rwPort, { ready = true }, {}, {}, { incompatible = it }, { interrupted++ })
        runner4.start(object : ClusterSession {
            override fun start() = listOf(ClusterStep.Ready, ClusterStep.Write(byteArrayOf(9), "FFF1", response = true))
            override fun received(bytes: ByteArray, characteristic: String) = emptyList<ClusterStep>()
        })
        val beforeTimeout = interrupted
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(beforeTimeout + 1, interrupted)
    }
}
