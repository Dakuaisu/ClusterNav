package com.clusternav.core.setup

import com.clusternav.core.domain.BluetoothUuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class DashboardReport(
    val advertised: List<String>,
    val longestUnansweredWrite: Int,
    val longestWrite: Int,
    val name: String,
    val services: List<Service>
) {
    @Serializable
    data class Characteristic(val id: String, val properties: List<String>)

    @Serializable
    data class Service(val characteristics: List<Characteristic>, val id: String)

    fun toPrettyJson(): String =
        prettyJson.encodeToString(this)

    companion object {
        private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }
        private val wordRegex = Regex("[\\p{L}\\p{N}]+")

        fun create(
            rawName: String,
            advertised: List<String>,
            services: List<Service>,
            longestWrite: Int,
            longestUnansweredWrite: Int
        ) = DashboardReport(
            advertised = advertised,
            longestUnansweredWrite = longestUnansweredWrite,
            longestWrite = longestWrite,
            name = withoutSerial(rawName),
            services = services
        )

        fun withoutSerial(name: String): String = wordRegex.replace(name) { match ->
            val word = match.value
            if (word.none { it.isDigit() }) return@replace word
            val kept = if (word.all { it.isDigit() }) {
                if (word.length <= 3) 3 else 0
            } else {
                maxOf(5, word.takeWhile { it.isLetter() }.length)
            }
            if (word.length <= kept + 1) word else word.take(kept) + "x".repeat(word.length - kept)
        }

        // Firmware-update / DFU / OTA services must never be written to.
        // Includes TI OAD (F000FFC_, F000FFD_), Nordic legacy & buttonless DFU, MCUmgr, Silicon Labs OTA, and Dialog SUOTA.
        private val blockedPrefixes = setOf(
            "F000FFC",
            "F000FFD",
            "0000FE59",
            "0000FEF5",
            "8EC90001", "8EC90002", "8EC90003", "8EC90004",
            "00001530", "00001531", "00001532", "00001534",
            "8D53DC1D-1DB7-4CD3-868B-8A527460AA84",
            "1D14D6EE-FD63-4FA1-BFA4-8F47B42119F0",
            "DA2E7828"
        )

        fun isBlockedFirmwareUuid(characteristicUuid: String, serviceUuid: String?): Boolean {
            val ch = BluetoothUuid.canonical(characteristicUuid)
            val sv = serviceUuid?.let { BluetoothUuid.canonical(it) }.orEmpty()
            return blockedPrefixes.any { ch.startsWith(it) || sv.startsWith(it) }
        }
    }
}
