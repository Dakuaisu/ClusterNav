package com.clusternav.android.hazards

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.clusternav.core.destinations.Coordinate
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor

data class HazardBounds(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double
) {
    fun contains(point: Coordinate): Boolean {
        if (point.latitude < south || point.latitude > north) return false
        return if (west <= east) {
            point.longitude in west..east
        } else {
            point.longitude >= west || point.longitude <= east
        }
    }

    fun intersects(other: HazardBounds): Boolean {
        if (north < other.south || south > other.north) return false
        val aRanges = if (west <= east) listOf(west to east) else listOf(west to 180.0, -180.0 to east)
        val bRanges = if (other.west <= other.east) listOf(other.west to other.east) else listOf(other.west to 180.0, -180.0 to other.east)
        return aRanges.any { (aw, ae) ->
            bRanges.any { (bw, be) -> ae >= bw && aw <= be }
        }
    }

    companion object {
        fun create(south: Double, west: Double, north: Double, east: Double): HazardBounds? {
            if (!south.isFinite() || !west.isFinite() || !north.isFinite() || !east.isFinite()) return null
            if (south !in -90.0..90.0 || north !in -90.0..90.0 || south > north) return null
            if (west !in -180.0..180.0 || east !in -180.0..180.0) return null
            return HazardBounds(south = south, west = west, north = north, east = east)
        }
    }
}

enum class RoadHazardKind(val code: Int) {
    SPEED_CAMERA(1),
    BUMP(2),
    HUMP(3),
    RUMBLE_STRIP(4);

    companion object {
        fun fromCode(code: Int): RoadHazardKind? = entries.firstOrNull { it.code == code }
    }
}

data class HazardRecord(
    val id: Long,
    val at: Coordinate,
    val kind: RoadHazardKind,
    val bearing: Double?,
    val oneway: Boolean
)

data class HazardPackMetadata(
    val region: String,
    val bounds: HazardBounds,
    val source: String,
    val sourceDate: String,
    val builtAt: String,
    val count: Int,
    val attribution: String,
    val licence: String
)

class HazardPack private constructor(
    val metadata: HazardPackMetadata,
    private val connection: SQLiteConnection,
    private val statement: SQLiteStatement,
    private val nearStatement: SQLiteStatement
) : Closeable {
    sealed class Failure(message: String) : Exception(message) {
        class NoRTree : Failure("This phone can't read road alert data.")
        class Unreadable : Failure("Couldn't open this road alert file.")
        class Invalid : Failure("This isn't a supported road alert file.")
    }

    private val lock = ReentrantLock()
    private var closed = false

    fun hazards(bounds: HazardBounds, near: Coordinate? = null): List<HazardRecord> = lock.withLock {
        if (closed) return emptyList()
        val ranges = if (bounds.west <= bounds.east) {
            listOf(bounds.west to bounds.east)
        } else {
            listOf(bounds.west to 180.0, -180.0 to bounds.east)
        }
        val activeStmt = if (near != null) nearStatement else statement
        val rows = mutableListOf<HazardRecord>()
        for ((west, east) in ranges) {
            try {
                activeStmt.bindLong(1, floor(bounds.south * SCALE).toLong())
                activeStmt.bindLong(2, ceil(bounds.north * SCALE).toLong())
                activeStmt.bindLong(3, floor(west * SCALE).toLong())
                activeStmt.bindLong(4, ceil(east * SCALE).toLong())
                if (near != null) {
                    val cosLat = cos(Math.toRadians(near.latitude))
                    activeStmt.bindDouble(5, near.latitude * SCALE)
                    activeStmt.bindDouble(6, near.longitude * SCALE)
                    activeStmt.bindDouble(7, cosLat * cosLat)
                }
                while (rows.size < MAX_QUERY_ROWS && activeStmt.step()) {
                    recordFrom(activeStmt)?.let { rows.add(it) }
                }
            } finally {
                activeStmt.reset()
                activeStmt.clearBindings()
            }
        }
        rows
    }

    override fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            try {
                nearStatement.close()
            } catch (_: Exception) {
            }
            try {
                statement.close()
            } catch (_: Exception) {
            }
            try {
                connection.close()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val APPLICATION_ID = 0x434E4856L
        const val USER_VERSION = 1L
        const val SCALE = 10_000_000.0
        const val MAX_QUERY_ROWS = 200
        // Standard SQLite C flags for BundledSQLiteDriver.open(fileName, flags).
        const val SQLITE_OPEN_READONLY = 0x00000001
        const val SQLITE_OPEN_URI = 0x00000040
        private const val SQLITE_INTEGER = 1
        private const val SQLITE_NULL = 5

        fun open(file: File, driver: SQLiteDriver = BundledSQLiteDriver()): HazardPack {
            if (!file.isFile || !file.canRead()) throw Failure.Unreadable()
            // Require rollback-journal format (header bytes 18 == 1 && 19 == 1), never WAL.
            val header = try {
                RandomAccessFile(file, "r").use { raf ->
                    val buf = ByteArray(20)
                    if (raf.read(buf) != 20) throw Failure.Invalid()
                    buf
                }
            } catch (e: Failure) {
                throw e
            } catch (_: Exception) {
                throw Failure.Unreadable()
            }
            if (header[18].toInt() != 1 || header[19].toInt() != 1) throw Failure.Invalid()

            val uri = toImmutableFileUri(file)
            val connection = try {
                if (driver is BundledSQLiteDriver) {
                    driver.open(uri, SQLITE_OPEN_READONLY or SQLITE_OPEN_URI)
                } else {
                    driver.open(file.absolutePath)
                }
            } catch (_: UnsatisfiedLinkError) {
                throw Failure.NoRTree()
            } catch (_: Exception) {
                throw Failure.Unreadable()
            }

            try {
                if (singleLong(connection, "SELECT sqlite_compileoption_used('ENABLE_RTREE')") == 0L) {
                    throw Failure.NoRTree()
                }
                if (singleLong(connection, "PRAGMA application_id") != APPLICATION_ID ||
                    singleLong(connection, "PRAGMA user_version") != USER_VERSION
                ) {
                    throw Failure.Invalid()
                }
                val metadata = readMetadata(connection)
                val probeStmt = connection.prepare("SELECT id FROM hazard LIMIT 1")
                try {
                    probeStmt.step()
                } finally {
                    probeStmt.close()
                }
                val sql = """
                    SELECT id, min_lat, min_lon, kind, bearing, oneway FROM hazard
                    WHERE max_lat >= ?1 AND min_lat <= ?2 AND max_lon >= ?3 AND min_lon <= ?4 LIMIT 200
                """.trimIndent()
                val nearSql = """
                    SELECT id, min_lat, min_lon, kind, bearing, oneway FROM hazard
                    WHERE max_lat >= ?1 AND min_lat <= ?2 AND max_lon >= ?3 AND min_lon <= ?4
                    ORDER BY ((CAST(min_lat AS REAL) - ?5) * (CAST(min_lat AS REAL) - ?5)) +
                        ((CAST(min_lon AS REAL) - ?6) * (CAST(min_lon AS REAL) - ?6) * ?7) ASC
                    LIMIT 200
                """.trimIndent()
                val stmt = connection.prepare(sql)
                val nearStmt = try {
                    connection.prepare(nearSql)
                } catch (t: Throwable) {
                    runCatching { stmt.close() }
                    throw t
                }
                return HazardPack(
                    metadata = metadata,
                    connection = connection,
                    statement = stmt,
                    nearStatement = nearStmt
                )
            } catch (e: Failure) {
                try {
                    connection.close()
                } catch (_: Exception) {
                }
                throw e
            } catch (_: Exception) {
                try {
                    connection.close()
                } catch (_: Exception) {
                }
                throw Failure.Invalid()
            }
        }

        private fun toImmutableFileUri(file: File): String {
            val raw = file.toURI().toASCIIString()
            val normalized = if (raw.startsWith("file:/") && !raw.startsWith("file:///")) {
                "file:///" + raw.removePrefix("file:/")
            } else {
                raw
            }
            return "$normalized?immutable=1"
        }

        private fun singleLong(connection: SQLiteConnection, sql: String): Long {
            val stmt = connection.prepare(sql)
            return try {
                if (!stmt.step()) throw Failure.Invalid()
                stmt.getLong(0)
            } finally {
                stmt.close()
            }
        }

        private fun readMetadata(connection: SQLiteConnection): HazardPackMetadata {
            val stmt = connection.prepare("SELECT key, value FROM meta")
            val values = mutableMapOf<String, String>()
            try {
                while (stmt.step()) {
                    if (stmt.isNull(0) || stmt.isNull(1)) throw Failure.Invalid()
                    values[stmt.getText(0)] = stmt.getText(1)
                }
            } finally {
                stmt.close()
            }
            if (values["format"] != "clusternav-hazards") throw Failure.Invalid()
            val region = values["region"]?.takeIf { it.isNotEmpty() } ?: throw Failure.Invalid()
            val source = values["source"]?.takeIf { it.isNotEmpty() } ?: throw Failure.Invalid()
            val sourceDate = values["source_date"]?.takeIf { it.isNotEmpty() } ?: throw Failure.Invalid()
            val builtAt = values["built_at"]?.takeIf { it.isNotEmpty() } ?: throw Failure.Invalid()
            val count = values["count"]?.toIntOrNull()?.takeIf { it >= 0 } ?: throw Failure.Invalid()
            val attribution = values["attribution"]?.takeIf { it.isNotEmpty() } ?: throw Failure.Invalid()
            val licence = values["licence"]?.takeIf { it.isNotEmpty() } ?: throw Failure.Invalid()
            val bboxParts = values["bbox"]?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }
                ?: throw Failure.Invalid()
            if (bboxParts.size != 4) throw Failure.Invalid()
            val bounds = HazardBounds.create(bboxParts[0], bboxParts[1], bboxParts[2], bboxParts[3])
                ?: throw Failure.Invalid()
            return HazardPackMetadata(
                region = region,
                bounds = bounds,
                source = source,
                sourceDate = sourceDate,
                builtAt = builtAt,
                count = count,
                attribution = attribution,
                licence = licence
            )
        }

        private fun recordFrom(stmt: SQLiteStatement): HazardRecord? {
            for (idx in listOf(0, 1, 2, 3, 5)) {
                if (stmt.isNull(idx) || stmt.getColumnType(idx) != SQLITE_INTEGER) return null
            }
            val id = stmt.getLong(0)
            val way = stmt.getLong(5)
            if (id <= 0L || (way != 0L && way != 1L)) return null
            val kind = RoadHazardKind.fromCode(stmt.getLong(3).toInt()) ?: return null
            val point = Coordinate.of(stmt.getLong(1) / SCALE, stmt.getLong(2) / SCALE) ?: return null
            val bearingType = stmt.getColumnType(4)
            val bearing: Double? = when (bearingType) {
                SQLITE_NULL -> null
                SQLITE_INTEGER -> {
                    val value = stmt.getLong(4)
                    if (value !in 0L until 360L) return null
                    value.toDouble()
                }
                else -> return null
            }
            return HazardRecord(
                id = id,
                at = point,
                kind = kind,
                bearing = bearing,
                oneway = way == 1L
            )
        }
    }
}
