package com.clusternav.core.drivers

import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.protocol.GeneralStatusEncoder
import com.clusternav.core.protocol.Maneuver
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

object HondaGATT {
    const val SECURITY = "592C1017-9C7B-4A35-ABA6-F268592FB8FC"
    const val SECURITY_CONTROL = "4FA28B27-6938-48F8-980E-7C7C9ACC6C1E"
    const val SECURITY_ANSWER = "EBB3656F-03A5-44CE-A22C-70CFCCF5E247"
    const val SECURITY_STATUS = "A65B7152-589E-4933-A426-8F729BFAD439"
    const val ASSIGNMENT = "F0746E98-61D6-4570-BE7E-7635C65C21CB"
    const val ASSIGN = "4F5FBE6B-474B-4820-833F-95BFBF525D9F"
    const val SCREEN = "D2E23443-F1AD-4293-A70B-A9FD163F7B00"
    const val BUTTONS = "6C060578-D1D9-460A-B86F-EB97F01B2227"

    fun button(byte: Int): HandlebarButton? = when (byte and 0xFF) {
        0x01 -> HandlebarButton.previous
        0x02 -> HandlebarButton.next
        0x03 -> HandlebarButton.back
        0x04 -> HandlebarButton.select
        0x07 -> HandlebarButton.mute
        0x08 -> HandlebarButton.menu
        else -> null
    }
}

class HondaDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.honda
    override val keepaliveInterval: Duration = 8.seconds
    override val keepaliveOnlyWhenQuiet: Boolean = true
    override val repeatInterval: Duration = 3.seconds

    override fun display(guidance: ClusterGuidance): ClusterDisplay? = when (guidance.phase) {
        ClusterGuidance.Phase.REROUTING -> null
        ClusterGuidance.Phase.ARRIVED -> ClusterDisplay("Destination", packets = listOf(screen(40, "0 m")))
        ClusterGuidance.Phase.TURN -> icon(guidance.maneuver)?.let { id ->
            ClusterDisplay(guidance.maneuver.name, packets = listOf(screen(id, distance(guidance.stepMetres))))
        }
    }

    override val clear: List<ByteArray>
        get() = listOf(
            byteArrayOf(2, 0, 0, 0, 0),
            byteArrayOf(3, 0, 0, 0),
            byteArrayOf(2, 0, 0, 0, 0),
            byteArrayOf(0x01, 0, 0x05, 0x0A) + "Navigation".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0, 1, 4, 3, 1, 4, 1, 0, 2, 1, 2, 0, 0, 0)
        )

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray = byteArrayOf(0x0A, 1)

    override fun numbered(packet: ByteArray, count: Int): ByteArray {
        if (packet.size <= 1) return packet
        val copy = packet.copyOf()
        copy[1] = (0x70 + (count and 0x7F)).toByte()
        return copy
    }

    override fun session(key: ByteArray?): ClusterSession = HondaSession(key)

    companion object {
        fun icon(maneuver: Maneuver): Int? = when (maneuver) {
            Maneuver.STRAIGHT -> 39
            Maneuver.TURN_LEFT -> 53
            Maneuver.TURN_RIGHT -> 44
            Maneuver.SLIGHT_LEFT -> 55
            Maneuver.SLIGHT_RIGHT -> 46
            Maneuver.SHARP_LEFT -> 54
            Maneuver.SHARP_RIGHT -> 45
            Maneuver.U_TURN_LEFT -> 56
            Maneuver.U_TURN_RIGHT -> 47
            Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT -> 57
            Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT -> 48
            Maneuver.RAMP_LEFT -> 59
            Maneuver.RAMP_RIGHT -> 50
            Maneuver.MERGE -> 42
            Maneuver.FERRY -> 78
            Maneuver.ARRIVAL -> 40
            Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE,
            Maneuver.FERRY_TRAIN, Maneuver.UNSUPPORTED -> null
        }

        fun distance(metres: Int): String {
            val m = metres.coerceIn(0, 99_999_999)
            return if (m < 1_000) "$m m" else "${m / 1_000}.${(m / 100) % 10} km"
        }

        fun screen(icon: Int, text: String): ByteArray {
            val bytes = GeneralStatusEncoder.utf8Prefix(text, 32)
            return byteArrayOf(0x01, 0, 0x05, 0x0A) +
                "Navigating".toByteArray(Charsets.UTF_8) +
                byteArrayOf(0, 1, 4, 3, 1, 4, 1, 0, 5, 0, icon.toByte(), 0, bytes.size.toByte()) +
                bytes + byteArrayOf(0, 0)
        }
    }
}

class HondaSession(private var key: ByteArray?) : ClusterSession {
    private sealed class Stage {
        data object Status : Stage()
        data object Exchange : Stage()
        data object Proof : Stage()
        data class Assigning(val index: Int) : Stage()
        data class Screen(val tries: Int) : Stage()
        data object Ready : Stage()
    }

    private var stage: Stage = Stage.Status
    private var privateKeyDer: ByteArray? = null

    override fun start(): List<ClusterStep> = listOf(ClusterStep.Read(HondaGATT.SECURITY_STATUS))

    private fun prove(sharedKey: ByteArray): List<ClusterStep> {
        val proof = HondaCrypto.proof(sharedKey) ?: return listOf(ClusterStep.Refuse(FAILED))
        stage = Stage.Proof
        return listOf(
            ClusterStep.Write(proof, HondaGATT.SECURITY_CONTROL, response = true),
            ClusterStep.Read(HondaGATT.SECURITY_ANSWER)
        )
    }

    private fun assign(index: Int): List<ClusterStep> {
        if (index >= assignments.size) {
            stage = Stage.Screen(tries = 1)
            return listOf(
                ClusterStep.Write(byteArrayOf(3), HondaGATT.ASSIGN, response = false),
                ClusterStep.Wait(300),
                ClusterStep.Write(byteArrayOf(0x0A, 0), HondaGATT.SCREEN, response = false),
                ClusterStep.Timer(5_000)
            )
        }
        stage = Stage.Assigning(index)
        return listOf(
            ClusterStep.Write(assignments[index], HondaGATT.ASSIGN, response = false),
            ClusterStep.Timer(3_000)
        )
    }

    override fun received(bytes: ByteArray, characteristic: String): List<ClusterStep> {
        val ch = characteristic.uppercase(Locale.ROOT)
        val s = stage
        return when {
            s == Stage.Status && ch == HondaGATT.SECURITY_STATUS -> {
                if (bytes.contentEquals(byteArrayOf(1))) {
                    key?.let { prove(it) } ?: listOf(ClusterStep.Refuse(NOT_PAIRED))
                } else {
                    val made = HondaCrypto.makeKey() ?: return listOf(ClusterStep.Refuse(FAILED))
                    privateKeyDer = made.first
                    stage = Stage.Exchange
                    listOf(
                        ClusterStep.Write(byteArrayOf(2) + made.second, HondaGATT.SECURITY_CONTROL, response = true),
                        ClusterStep.Read(HondaGATT.SECURITY_ANSWER)
                    )
                }
            }
            s == Stage.Exchange && ch == HondaGATT.SECURITY_ANSWER -> {
                val priv = privateKeyDer ?: return listOf(ClusterStep.Refuse(FAILED))
                val shared = HondaCrypto.sharedKey(bytes, priv) ?: return listOf(ClusterStep.Refuse(FAILED))
                key = shared
                privateKeyDer = null
                prove(shared)
            }
            s == Stage.Proof && ch == HondaGATT.SECURITY_ANSWER -> {
                val shared = key ?: return listOf(ClusterStep.Refuse(FAILED))
                if (!HondaCrypto.isAccepted(bytes, shared)) return listOf(ClusterStep.Refuse(FAILED))
                listOf(
                    ClusterStep.Remember(shared),
                    ClusterStep.Listen(HondaGATT.ASSIGN),
                    ClusterStep.Listen(HondaGATT.BUTTONS),
                    ClusterStep.Listen(HondaGATT.SCREEN)
                ) + assign(0)
            }
            s is Stage.Assigning && ch == HondaGATT.ASSIGN -> {
                if (bytes.size < 4) return emptyList()
                val expected = assignments[s.index]
                if (bytes[0] != expected[0] || bytes[1] != expected[1] || bytes[2] != expected[2]) {
                    return emptyList()
                }
                val code = bytes[3].toInt() and 0xFF
                if (code == 1 || code == 13) {
                    assign(s.index + 1)
                } else {
                    listOf(ClusterStep.Refuse("This Honda's dashboard didn't accept the app's screens."))
                }
            }
            s is Stage.Screen && ch == HondaGATT.SCREEN -> {
                if (bytes.size < 3 || (bytes[0].toInt() and 0xFF) != 0x0A || (bytes[2].toInt() and 0xFF) != 1) {
                    return emptyList()
                }
                stage = Stage.Ready
                listOf(ClusterStep.Ready)
            }
            s == Stage.Ready && ch == HondaGATT.BUTTONS -> {
                if (bytes.size != 1) return emptyList()
                val btn = HondaGATT.button(bytes[0].toInt()) ?: return emptyList()
                listOf(ClusterStep.Button(HandlebarEvent(btn, HandlebarEvent.Kind.Tap)))
            }
            else -> emptyList()
        }
    }

    override fun timedOut(): List<ClusterStep> = when (val s = stage) {
        is Stage.Assigning -> listOf(
            ClusterStep.Refuse("This Honda's dashboard stopped answering. Turn the ignition off and on, then connect again.")
        )
        is Stage.Screen -> if (s.tries < 3) {
            val nextTries = s.tries + 1
            stage = Stage.Screen(nextTries)
            listOf(
                ClusterStep.Write(byteArrayOf(0x0A, s.tries.toByte()), HondaGATT.SCREEN, response = false),
                ClusterStep.Timer(5_000)
            )
        } else {
            listOf(ClusterStep.Refuse("Switch the Honda's dashboard to its phone screen with the Mode button, then connect again."))
        }
        else -> emptyList()
    }

    companion object {
        const val NOT_PAIRED =
            "This Honda is paired with another phone or app. Delete the phone pairing in the dashboard's Bluetooth menu, turn the ignition off and on, then connect again."
        private const val FAILED =
            "The Honda didn't accept this phone. Delete the phone pairing in the dashboard's Bluetooth menu and connect again."

        val assignments: List<ByteArray> = run {
            val functions = listOf(
                byteArrayOf(5, 1, 7, 0x80.toByte(), 0),
                byteArrayOf(6, 1, 7, 0x81.toByte(), 0),
                byteArrayOf(1, 2), byteArrayOf(2, 2), byteArrayOf(3, 2), byteArrayOf(4, 2),
                byteArrayOf(7, 2), byteArrayOf(8, 2), byteArrayOf(9, 2), byteArrayOf(10, 2)
            )
            val colours = intArrayOf(
                0xD64747, 0x38A843, 0x309A87, 0x247365, 0x0B2722, 0x7846A3, 0x57327A, 0x271637,
                0x457AB1, 0x345C86, 0x121F2C, 0xD8842B, 0xAA6927, 0x4C280A, 0x717171, 0x4B4B4B, 0x272727
            )
            functions.mapIndexed { idx, bytes -> byteArrayOf(1, (idx + 1).toByte(), 0) + bytes } +
                colours.mapIndexed { idx, rgb ->
                    byteArrayOf(
                        2, (idx + 11).toByte(), 0, (idx + 2).toByte(),
                        ((rgb ushr 16) and 0xFF).toByte(),
                        ((rgb ushr 8) and 0xFF).toByte(),
                        (rgb and 0xFF).toByte()
                    )
                }
        }
    }
}

internal object HondaCrypto {
    fun crc(bytes: ByteArray): ByteArray {
        var crc = 0
        for (byte in bytes) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) == 1) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return byteArrayOf((crc and 0xFF).toByte(), ((crc ushr 8) and 0xFF).toByte())
    }

    fun makeKey(): Pair<ByteArray, ByteArray>? = runCatching {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(1024)
        val pair = kpg.generateKeyPair()
        val pub = pair.public as RSAPublicKey
        val modBytes = pub.modulus.toByteArray()
        val modulus128 = when {
            modBytes.size == 128 -> modBytes
            modBytes.size == 129 && modBytes[0].toInt() == 0 -> modBytes.copyOfRange(1, 129)
            modBytes.size < 128 -> ByteArray(128 - modBytes.size) + modBytes
            else -> return null
        }
        pair.private.encoded to modulus128
    }.getOrNull()

    fun sharedKey(answer: ByteArray, privateKeyDer: ByteArray): ByteArray? {
        if (answer.size != 128) return null
        return runCatching {
            val priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privateKeyDer))
            val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, priv)
            val plain = cipher.doFinal(answer)
            val normalized = when {
                plain.size == 128 -> plain
                plain.size < 128 -> ByteArray(128 - plain.size) + plain
                else -> plain.copyOfRange(plain.size - 128, plain.size)
            }
            val shared = normalized.copyOfRange(110, 126)
            val expectedCrc = normalized.copyOfRange(126, 128)
            if (crc(shared).contentEquals(expectedCrc)) shared else null
        }.getOrNull()
    }

    fun proof(key: ByteArray): ByteArray? {
        val payload = byteArrayOf(3) + crc(byteArrayOf(3))
        val enc = aes(Cipher.ENCRYPT_MODE, key, payload) ?: return null
        return byteArrayOf(1, 0) + enc
    }

    fun isAccepted(answer: ByteArray, key: ByteArray): Boolean {
        if (answer.size <= 2) return false
        val plain = aes(Cipher.DECRYPT_MODE, key, answer.copyOfRange(2, answer.size)) ?: return false
        return plain.isNotEmpty() && (plain[0].toInt() and 0xFF) == 1
    }

    fun aes(mode: Int, key: ByteArray, input: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(mode, SecretKeySpec(key, "AES"))
        cipher.doFinal(input)
    }.getOrNull()
}
