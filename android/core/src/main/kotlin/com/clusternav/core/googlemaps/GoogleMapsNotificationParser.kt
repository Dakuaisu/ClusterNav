package com.clusternav.core.googlemaps

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

data class RawNavigationNotification(
    val packageName: String,
    val postedAtWallMs: Long,
    val isOngoing: Boolean,
    val title: String? = null,
    val text: String? = null,
    val subText: String? = null,
    val bigText: String? = null,
    val infoText: String? = null,
    val contentDescription: String? = null,
    val notificationKey: String? = null,
    val category: String? = null,
    val channelId: String? = null,
    val titleBig: String? = null,
    val summaryText: String? = null,
    val textLines: List<String> = emptyList(),
    val shortCriticalText: String? = null,
    val isPromotedOngoing: Boolean = false,
    val template: String? = null,
    val progress: Int? = null,
    val progressMax: Int? = null,
    val iconGlyph: TurnIconGlyph? = null
)

data class ParsedGoogleMapsTurn(
    val state: NavigationState,
    val step: GuidanceStep? = null,
    val remainingMetres: Int? = null,
    val remainingSeconds: Int? = null,
    val destinationEtaMs: Long? = null
) {
    fun toSnapshot(
        session: SessionId,
        generation: RouteGeneration,
        observedAt: MonotonicInstant,
        measurementAt: MonotonicInstant
    ): NavigationSnapshot = NavigationSnapshot(
        session = session,
        generation = generation,
        observedAt = observedAt,
        measurementAt = measurementAt,
        state = state,
        step = step,
        remainingMetres = remainingMetres,
        remainingSeconds = remainingSeconds,
        destinationEtaMs = destinationEtaMs
    )
}

enum class GoogleMapsClearCause {
    REMOVED,
    NOT_ONGOING,
    EMPTY_TEXT,
    MISSING_DISTANCE,
    UNRECOGNIZED_MANEUVER,
    LISTENER_DISCONNECTED,
    STALE_UNCHANGED,
    MOVED_PAST_TURN
}

sealed class GoogleMapsParseResult {
    data object Ignored : GoogleMapsParseResult()
    data class Clear(val cause: GoogleMapsClearCause) : GoogleMapsParseResult()
    data class Turn(val parsed: ParsedGoogleMapsTurn) : GoogleMapsParseResult()
}

// Parses English text extras and optional turn-icon geometry from Google Maps' ongoing
// navigation notification (including Android 16 Live Updates / ProgressStyle fields).
// Any missing or unrecognised wording/icon clears the dashboard instead of guessing.
object GoogleMapsNotificationParser {
    const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"

    private val bidiStripRegex = Regex("[\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]")
    private val spaceNormRegex = Regex("[\u00A0\u2007\u2009\u202F]")
    private val thousandsOnlyRegex = Regex("""^\d{1,3}(?:,\d{3})+$""")
    private val distanceRegex = Regex(
        """^\s*(?:in\s+)?(\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:[.,]\d+)?)\s*(km|m|mi|miles?|ft|feet|yd|yards?)\b\s*[-–—:,·•]?\s*(.*)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val inlineDistanceRegex = Regex(
        """\b(\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:[.,]\d+)?)\s*(km|m|mi|miles?|ft|feet|yd|yards?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val eta12Regex = Regex("""\b(?:eta|arriving(?:\s+at)?|arrive(?:\s+at)?)?\s*(\d{1,2}):(\d{2})\s*(a\.?m\.?|p\.?m\.?)\b""", RegexOption.IGNORE_CASE)
    private val eta24Regex = Regex("""\b(?:eta|arriving(?:\s+at)?|arrive(?:\s+at)?)?\s*([01]?\d|2[0-3]):([0-5]\d)\b""", RegexOption.IGNORE_CASE)
    private val durationHoursMinsRegex = Regex("""\b(\d+)\s*(?:hr|hrs|hour|hours|h)\s*(\d+)\s*(?:min|mins|minute|minutes|m)\b""", RegexOption.IGNORE_CASE)
    private val durationHoursRegex = Regex("""\b(\d+)\s*(?:hr|hrs|hour|hours|h)\b""", RegexOption.IGNORE_CASE)
    private val durationMinsRegex = Regex("""\b(\d+)\s*(?:min|mins|minute|minutes)\b""", RegexOption.IGNORE_CASE)
    private val standaloneDurationRegex = Regex(
        """^\s*(?:\d+\s*(?:hr|hrs|hour|hours|h)(?:\s*\d+\s*(?:min|mins|minute|minutes|m))?|\d+\s*(?:min|mins|minute|minutes))\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val standaloneDistanceRegex = Regex(
        """^\s*(\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:[.,]\d+)?)\s*(km|m|mi|miles?|ft|feet|yd|yards?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val standaloneEtaRegex = Regex(
        """^\s*(?:eta|arriving(?:\s+at)?|arrive(?:\s+at)?)?\s*(?:\d{1,2}:\d{2}\s*(?:a\.?m\.?|p\.?m\.?)|(?:[01]?\d|2[0-3]):[0-5]\d)(?:\s*eta)?\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val ordinalExitRegex = Regex("""\b(\d+)(?:st|nd|rd|th)?\s+exit\b""", RegexOption.IGNORE_CASE)
    private val wordOrdinalExitRegex = Regex("""\b(first|second|third|fourth|fifth|sixth|seventh|eighth)\s+exit\b""", RegexOption.IGNORE_CASE)
    private val roadSeparatorRegex = Regex("""\s+(?:onto|for|toward|towards|via|to stay on|to merge onto|on(?!\s+(?:the|your)\b|\s+(?:left|right)\s*$))\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val secondaryClauseRegex = Regex("""(?:(?:,|;|\.|·|•|\r?\n)\s*then|\s+(?:and\s+)?then)\b[\s\S]*$""", RegexOption.IGNORE_CASE)
    private val roadNameStripRegex = Regex("""\s(?:onto|for|towards?|on to|to stay on|via|to merge onto|(?:on|at|to)(?!\s+(?:the|your)\b|\s+(?:left|right)\s*$))\s""", RegexOption.IGNORE_CASE)
    private val compassDepartureRegex = Regex("""^head\s+(?:north(?:[\s-]?(?:east|west))?|south(?:[\s-]?(?:east|west))?|east|west|ne|nw|se|sw|n|s|e|w)(?:\b|$)|^head\s+(?:on|onto|toward|towards|via|to)\b""", RegexOption.IGNORE_CASE)
    private val leftWordRegex = Regex("""\bleft\b""", RegexOption.IGNORE_CASE)
    private val rightWordRegex = Regex("""\bright\b""", RegexOption.IGNORE_CASE)
    private val destinationPhraseRegex = Regex("""\b(?:destination\s+(?:will\s+be|is)\s+on|destination\s+ahead)\b""", RegexOption.IGNORE_CASE)
    private val explicitArrivalRegex = Regex("""\b(?:you have arrived|you've arrived|arrived at|destination reached)\b""", RegexOption.IGNORE_CASE)
    private val exactArrivedRegex = Regex("""^\s*arrived\s*$""", RegexOption.IGNORE_CASE)

    private val wordOrdinals = mapOf(
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4,
        "fifth" to 5, "sixth" to 6, "seventh" to 7, "eighth" to 8
    )

    fun parse(
        notification: RawNavigationNotification,
        drivingSide: DrivingSide = DrivingSide.LEFT,
        timeZone: TimeZone = TimeZone.getDefault(),
        iconMatcher: TurnIconMatcher = TurnIconMatcher.default()
    ): GoogleMapsParseResult {
        if (notification.packageName != GOOGLE_MAPS_PACKAGE) {
            return GoogleMapsParseResult.Ignored
        }
        if (!notification.isOngoing) {
            return GoogleMapsParseResult.Ignored
        }

        val hasNavMeta = notification.category.equals("navigation", ignoreCase = true) ||
            notification.isPromotedOngoing ||
            notification.iconGlyph != null

        fun norm(s: String?): String {
            if (s.isNullOrEmpty()) return ""
            val cleaned = spaceNormRegex.replace(bidiStripRegex.replace(s, ""), " ")
            val sb = StringBuilder(cleaned.length)
            var i = 0
            while (i < cleaned.length) {
                val cp = cleaned.codePointAt(i)
                val digit = Character.digit(cp, 10)
                if (cp !in '0'.code..'9'.code && digit in 0..9 && Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER.toInt()) {
                    sb.append(('0'.code + digit).toChar())
                } else {
                    sb.appendCodePoint(cp)
                }
                i += Character.charCount(cp)
            }
            return sb.toString().trim()
        }

        val title = norm(notification.title).takeIf { it.isNotEmpty() }
            ?: norm(notification.titleBig).takeIf { it.isNotEmpty() }
            ?: norm(notification.shortCriticalText)
        val text = norm(notification.text)
        val bigText = norm(notification.bigText)
        val subText = norm(notification.subText).takeIf { it.isNotEmpty() }
            ?: norm(notification.summaryText)
        val infoText = norm(notification.infoText)
        val extraLines = notification.textLines.map { norm(it) }.filter { it.isNotEmpty() }

        val combined = buildList {
            if (title.isNotEmpty()) add(title)
            if (text.isNotEmpty()) add(text)
            if (bigText.isNotEmpty()) add(bigText)
            if (subText.isNotEmpty()) add(subText)
            if (infoText.isNotEmpty()) add(infoText)
            addAll(extraLines)
        }
        if (combined.isEmpty()) {
            return if (hasNavMeta) {
                GoogleMapsParseResult.Clear(GoogleMapsClearCause.EMPTY_TEXT)
            } else {
                GoogleMapsParseResult.Ignored
            }
        }

        val allJoined = combined.joinToString(" | ")
        if (isRerouting(allJoined)) {
            return GoogleMapsParseResult.Turn(
                ParsedGoogleMapsTurn(state = NavigationState.Rerouting)
            )
        }

        val summaryText = (listOf(subText, infoText, text, bigText) + extraLines)
            .firstOrNull { containsTripSummary(it) }
            .orEmpty()
        val summary = parseSummary(summaryText, notification.postedAtWallMs, timeZone)

        val stepDistanceAndRemainder = extractStepDistance(title, text, bigText)
        val stepMetres = stepDistanceAndRemainder.first
        val primaryText = listOf(title, text, bigText)
            .map { secondaryClauseRegex.replace(it, "").trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        val isExplicitArrival = explicitArrivalRegex.containsMatchIn(primaryText) ||
            exactArrivedRegex.matches(secondaryClauseRegex.replace(title, "").trim()) ||
            exactArrivedRegex.matches(secondaryClauseRegex.replace(text, "").trim())
        val isDestinationAhead = destinationPhraseRegex.containsMatchIn(primaryText)

        if (isExplicitArrival || (isDestinationAhead && (stepMetres == null || stepMetres == 0))) {
            return GoogleMapsParseResult.Turn(
                ParsedGoogleMapsTurn(
                    state = NavigationState.Arrived,
                    step = GuidanceStep(Maneuver.ARRIVAL, distanceMetres = 0),
                    remainingMetres = summary.remainingMetres ?: 0,
                    remainingSeconds = summary.remainingSeconds ?: 0,
                    destinationEtaMs = summary.etaMs ?: notification.postedAtWallMs
                )
            )
        }

        if (isDestinationAhead && stepMetres != null && stepMetres > 0) {
            val remSeconds = summary.remainingSeconds
            val etaMs = summary.etaMs ?: remSeconds?.let { notification.postedAtWallMs + it * 1000L }
            return GoogleMapsParseResult.Turn(
                ParsedGoogleMapsTurn(
                    state = NavigationState.Active,
                    step = GuidanceStep(
                        maneuver = Maneuver.ARRIVAL,
                        distanceMetres = stepMetres
                    ),
                    remainingMetres = summary.remainingMetres ?: stepMetres,
                    remainingSeconds = remSeconds,
                    destinationEtaMs = etaMs
                )
            )
        }

        val effectiveStepMetres = stepMetres ?: return if (hasNavMeta) {
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.MISSING_DISTANCE)
        } else {
            GoogleMapsParseResult.Ignored
        }

        val instructionText = stepDistanceAndRemainder.second.orEmpty()
        val joinedInstruction = instructionText.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        var classifiedFromFirstLine = false
        val textClassified = if (joinedInstruction.isNotEmpty()) {
            classifyManeuver(joinedInstruction, drivingSide) ?: if (instructionText.contains('\n')) {
                val firstLine = instructionText.substringBefore('\n').trim()
                if (firstLine.isNotEmpty()) {
                    classifyManeuver(firstLine, drivingSide)?.also { classifiedFromFirstLine = true }
                } else {
                    null
                }
            } else {
                null
            }
        } else {
            null
        }
        val primaryClause = secondaryClauseRegex.replace(joinedInstruction.substringBefore('·').substringBefore('•'), "").trim()
        if (textClassified == null && compassDepartureRegex.containsMatchIn(primaryClause)) {
            return GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER)
        }
        val iconMatch = if (textClassified == null) {
            notification.iconGlyph?.let { iconMatcher.match(it, drivingSide) }
        } else {
            null
        }
        val classified = textClassified ?: iconMatch?.let {
            Classified(
                maneuver = it.label.maneuver,
                exit = it.label.roundaboutExit,
                direction = it.label.roundaboutDirection
            )
        } ?: return GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER)

        val (maneuver, roundaboutExit, roundaboutDirection) = classified
        val road = if (textClassified != null) {
            extractRoad(joinedInstruction) ?: if (classifiedFromFirstLine) {
                instructionText.substringAfter('\n')
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !isOnlyTripSummary(it) }
                    .joinToString(" ")
                    .trim()
                    .takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } else {
            joinedInstruction.substringBefore('·').substringBefore('•').trim()
                .takeIf { it.isNotEmpty() && !isOnlyTripSummary(it) }
        }
        val remMetres = summary.remainingMetres ?: effectiveStepMetres
        val remSeconds = summary.remainingSeconds
        val etaMs = summary.etaMs ?: remSeconds?.let { notification.postedAtWallMs + it * 1000L }

        return GoogleMapsParseResult.Turn(
            ParsedGoogleMapsTurn(
                state = NavigationState.Active,
                step = GuidanceStep(
                    maneuver = maneuver,
                    roundaboutExit = roundaboutExit,
                    roundaboutDirection = roundaboutDirection,
                    distanceMetres = effectiveStepMetres,
                    roadText = road
                ),
                remainingMetres = remMetres,
                remainingSeconds = remSeconds,
                destinationEtaMs = etaMs
            )
        )
    }

    private fun isRerouting(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("rerouting") || lower.contains("re-routing") ||
            lower.contains("finding faster route") || lower.contains("recalculating")
    }

    private fun cleanInstructionLines(raw: String, stripLeadingStandaloneDistance: Boolean = false): String {
        val lines = secondaryClauseRegex.replace(raw, "")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isOnlyTripSummary(it) }
            .toList()
        val trimmed = if (stripLeadingStandaloneDistance && lines.size > 1 && standaloneDistanceRegex.matches(lines.first())) {
            lines.drop(1)
        } else {
            lines
        }
        return trimmed.joinToString("\n")
    }

    private fun extractStepDistance(title: String, text: String, bigText: String): Pair<Int?, String?> {
        if (title.isNotEmpty()) {
            val match = distanceRegex.matchEntire(title)
            if (match != null) {
                val metres = toMetres(match.groupValues[1], match.groupValues[2])
                val tail = cleanInstructionLines(match.groupValues[3])
                val instruction = when {
                    tail.isNotEmpty() -> tail
                    text.isNotEmpty() && !isOnlyTripSummary(text) -> cleanInstructionLines(text)
                    bigText.isNotEmpty() && !isOnlyTripSummary(bigText) ->
                        cleanInstructionLines(bigText, stripLeadingStandaloneDistance = true)
                    else -> null
                }?.takeIf { it.isNotEmpty() }
                return metres to instruction
            }
        }
        val candidates = listOf(text, bigText, title).filter { it.isNotEmpty() }
        for (candidate in candidates) {
            val match = distanceRegex.matchEntire(candidate)
            if (match != null) {
                val metres = toMetres(match.groupValues[1], match.groupValues[2])
                val cleanedTail = cleanInstructionLines(match.groupValues[3]).takeIf { it.isNotEmpty() }
                val tail = cleanedTail
                    ?: listOf(text, title)
                        .firstOrNull { it.isNotEmpty() && it != candidate && !isOnlyTripSummary(it) }
                        ?.let { cleanInstructionLines(it) }
                        ?.takeIf { it.isNotEmpty() }
                return metres to tail
            }
        }
        if (text.isNotEmpty()) {
            val titleDist = inlineDistanceRegex.find(title)?.let { toMetres(it.groupValues[1], it.groupValues[2]) }
            if (titleDist != null && !isOnlyTripSummary(text)) {
                return titleDist to cleanInstructionLines(text).takeIf { it.isNotEmpty() }
            }
        }
        return null to null
    }

    private fun isOnlyTripSummary(text: String): Boolean {
        val parts = text.split('·', '•', '|', '\r', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        var hasTimeOrEta = false
        for (part in parts) {
            val isDur = standaloneDurationRegex.matches(part)
            val isEta = standaloneEtaRegex.matches(part)
            val isDist = standaloneDistanceRegex.matches(part)
            if (!isDur && !isEta && !isDist) return false
            if (isDur || isEta) hasTimeOrEta = true
        }
        return hasTimeOrEta
    }

    private fun containsTripSummary(text: String): Boolean =
        durationMinsRegex.containsMatchIn(text) ||
            durationHoursRegex.containsMatchIn(text) ||
            eta12Regex.containsMatchIn(text) ||
            eta24Regex.containsMatchIn(text)

    private data class Summary(
        val remainingMetres: Int? = null,
        val remainingSeconds: Int? = null,
        val etaMs: Long? = null
    )

    private fun parseSummary(summaryText: String, nowMs: Long, timeZone: TimeZone): Summary {
        if (summaryText.isEmpty()) return Summary()
        val lines = summaryText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val summaryLines = lines.filter { containsTripSummary(it) }.ifEmpty { lines }
        val parts = summaryLines
            .flatMap { it.split('·', '•', '|') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        var remSeconds: Int? = null
        var remMetres: Int? = null
        var etaMs: Long? = null
        for (part in parts) {
            if (etaMs == null) {
                etaMs = parseEta(part, nowMs, timeZone)
            }
            if (remSeconds == null) {
                remSeconds = parseDurationSeconds(part)
            }
            if (remMetres == null && !durationMinsRegex.containsMatchIn(part) && !durationHoursRegex.containsMatchIn(part)) {
                val dist = inlineDistanceRegex.find(part)
                if (dist != null) {
                    remMetres = toMetres(dist.groupValues[1], dist.groupValues[2])
                }
            }
        }
        return Summary(remainingMetres = remMetres, remainingSeconds = remSeconds, etaMs = etaMs)
    }

    private fun parseDurationSeconds(part: String): Int? {
        durationHoursMinsRegex.find(part)?.let {
            val h = it.groupValues[1].toIntOrNull() ?: return null
            val m = it.groupValues[2].toIntOrNull() ?: return null
            return h * 3600 + m * 60
        }
        durationHoursRegex.find(part)?.let {
            val h = it.groupValues[1].toIntOrNull() ?: return null
            return h * 3600
        }
        durationMinsRegex.find(part)?.let {
            val m = it.groupValues[1].toIntOrNull() ?: return null
            return m * 60
        }
        return null
    }

    private fun parseEta(part: String, nowMs: Long, timeZone: TimeZone): Long? {
        val m12 = eta12Regex.find(part)
        val hour24: Int
        val minute: Int
        if (m12 != null) {
            val rawHour = m12.groupValues[1].toIntOrNull() ?: return null
            minute = m12.groupValues[2].toIntOrNull() ?: return null
            if (rawHour !in 1..12 || minute !in 0..59) return null
            val pm = m12.groupValues[3].startsWith("p", ignoreCase = true)
            hour24 = when {
                pm && rawHour < 12 -> rawHour + 12
                !pm && rawHour == 12 -> 0
                else -> rawHour
            }
        } else {
            val m24 = eta24Regex.find(part) ?: return null
            hour24 = m24.groupValues[1].toIntOrNull() ?: return null
            minute = m24.groupValues[2].toIntOrNull() ?: return null
        }
        val cal = Calendar.getInstance(timeZone)
        cal.timeInMillis = nowMs
        cal.set(Calendar.HOUR_OF_DAY, hour24)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis + 60_000L < nowMs) {
            cal.add(Calendar.DAY_OF_MONTH, 1)
        }
        return cal.timeInMillis
    }

    private fun toMetres(numberText: String, unitText: String): Int? {
        val normalized = when {
            ',' in numberText && '.' in numberText && numberText.indexOf(',') < numberText.indexOf('.') ->
                numberText.replace(",", "")
            thousandsOnlyRegex.matches(numberText) ->
                numberText.replace(",", "")
            else -> numberText.replace(',', '.')
        }
        val value = normalized.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < 0.0) return null
        val factor = when (unitText.lowercase(Locale.ROOT)) {
            "m" -> 1.0
            "km" -> 1000.0
            "ft", "feet" -> 0.3048
            "yd", "yard", "yards" -> 0.9144
            "mi", "mile", "miles" -> 1609.344
            else -> return null
        }
        val metres = (value * factor).roundToInt()
        return metres.takeIf { it in 0..65_535_999 }
    }

    private data class Classified(
        val maneuver: Maneuver,
        val exit: Int? = null,
        val direction: RoundaboutDirection? = null
    )

    private fun classifyManeuver(instruction: String, drivingSide: DrivingSide): Classified? {
        // Strip secondary clauses (", then ...") before reading the immediate maneuver.
        val primaryClause = secondaryClauseRegex.replace(instruction.substringBefore('·').substringBefore('•'), "").trim()
        val rawLower = primaryClause.lowercase(Locale.ROOT)
        // Strip road/place names using ManeuverClassifier's rule so street names never decide a turn.
        val padded = " $rawLower "
        val nameMatch = roadNameStripRegex.find(padded)
        val hasRoadClause = nameMatch != null
        val lower = (if (nameMatch != null) padded.substring(0, nameMatch.range.first) + " " else padded).trim()
        val hasLeft = leftWordRegex.containsMatchIn(lower)
        val hasRight = rightWordRegex.containsMatchIn(lower)

        if (roundaboutInstructionRegex.containsMatchIn(lower)) {
            val maneuver = if (drivingSide == DrivingSide.LEFT) {
                Maneuver.ROUNDABOUT_CLOCKWISE
            } else {
                Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE
            }
            val exit = ordinalExitRegex.find(lower)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..8 }
                ?: wordOrdinalExitRegex.find(lower)?.let { wordOrdinals[it.groupValues[1].lowercase(Locale.ROOT)] }
            val dir = when {
                Regex("""\bsharp\s+left\b""").containsMatchIn(lower) -> RoundaboutDirection.SHARP_LEFT
                Regex("""\bslight\s+left\b""").containsMatchIn(lower) -> RoundaboutDirection.SLIGHT_LEFT
                Regex("""\bsharp\s+right\b""").containsMatchIn(lower) -> RoundaboutDirection.SHARP_RIGHT
                Regex("""\bslight\s+right\b""").containsMatchIn(lower) -> RoundaboutDirection.SLIGHT_RIGHT
                Regex("""\bu[-\s]turn\b""").containsMatchIn(lower) -> RoundaboutDirection.U_TURN
                Regex("""\b(?:turn|go)\s+left\b""").containsMatchIn(lower) -> RoundaboutDirection.LEFT
                Regex("""\b(?:turn|go)\s+right\b""").containsMatchIn(lower) -> RoundaboutDirection.RIGHT
                Regex("""\b(?:straight|continue)\b""").containsMatchIn(lower) -> RoundaboutDirection.STRAIGHT
                else -> null
            }
            return Classified(maneuver, exit, dir)
        }

        if (uTurnInstructionRegex.matches(lower)) {
            val maneuver = when {
                hasLeft && !hasRight -> Maneuver.U_TURN_LEFT
                hasRight && !hasLeft -> Maneuver.U_TURN_RIGHT
                drivingSide == DrivingSide.LEFT -> Maneuver.U_TURN_RIGHT
                else -> Maneuver.U_TURN_LEFT
            }
            return Classified(maneuver)
        }

        val maneuver = when {
            ferryTrainInstructionRegex.matches(lower) -> Maneuver.FERRY_TRAIN
            ferryInstructionRegex.matches(lower) -> Maneuver.FERRY
            sharpLeftInstructionRegex.matches(lower) -> Maneuver.SHARP_LEFT
            sharpRightInstructionRegex.matches(lower) -> Maneuver.SHARP_RIGHT
            slightLeftInstructionRegex.matches(lower) -> Maneuver.SLIGHT_LEFT
            slightRightInstructionRegex.matches(lower) -> Maneuver.SLIGHT_RIGHT
            forkInstructionRegex.matches(lower) && hasLeft && !hasRight -> Maneuver.FORK_LEFT
            forkInstructionRegex.matches(lower) && hasRight && !hasLeft -> Maneuver.FORK_RIGHT
            rampInstructionRegex.matches(lower) && hasLeft && !hasRight -> Maneuver.RAMP_LEFT
            rampInstructionRegex.matches(lower) && hasRight && !hasLeft -> Maneuver.RAMP_RIGHT
            keepLeftInstructionRegex.matches(lower) -> Maneuver.KEEP_LEFT
            keepRightInstructionRegex.matches(lower) -> Maneuver.KEEP_RIGHT
            mergeInstructionRegex.matches(lower) && (hasRoadClause || hasLeft || hasRight || lower == "merge") -> Maneuver.MERGE
            turnLeftInstructionRegex.matches(lower) -> Maneuver.TURN_LEFT
            turnRightInstructionRegex.matches(lower) -> Maneuver.TURN_RIGHT
            straightInstructionRegex.matches(lower) ||
                (lower == "continue" && hasRoadClause) ||
                stayOnInstructionRegex.matches(rawLower) -> Maneuver.STRAIGHT
            else -> return null
        }
        return Classified(maneuver)
    }

    private val roundaboutInstructionRegex = Regex(
        """^(?:at\s+the\s+(?:roundabout|rotary|traffic\s+circle)\b|enter\s+(?:the\s+)?(?:roundabout|rotary|traffic\s+circle)\b|take\s+(?:the\s+)?(?:\d+(?:st|nd|rd|th)?|first|second|third|fourth|fifth|sixth|seventh|eighth)\s+exit\b.*?\b(?:roundabout|rotary|traffic\s+circle)\b|(?:roundabout|rotary|traffic\s+circle)$)"""
    )
    private val uTurnInstructionRegex = Regex("""^(?:make\s+a\s+)?u[-\s]turn(?:\s+(?:left|right))?$""")
    private val ferryTrainInstructionRegex = Regex("""^(?:take|board|use)\s+(?:the\s+)?ferry\s+train$""")
    private val ferryInstructionRegex = Regex("""^(?:take|board|use)\s+(?:the\s+)?ferry$""")
    private val sharpLeftInstructionRegex = Regex("""^(?:(?:turn|make\s+a)\s+)?sharp\s+left(?:\s+turn)?$""")
    private val sharpRightInstructionRegex = Regex("""^(?:(?:turn|make\s+a)\s+)?sharp\s+right(?:\s+turn)?$""")
    private val slightLeftInstructionRegex = Regex("""^(?:(?:turn|make\s+a)\s+)?(?:slight|bear)\s+left(?:\s+turn)?$""")
    private val slightRightInstructionRegex = Regex("""^(?:(?:turn|make\s+a)\s+)?(?:slight|bear)\s+right(?:\s+turn)?$""")
    private val forkInstructionRegex = Regex("""^(?:take\s+(?:the\s+)?(?:(?:left|right)\s+)?fork(?:\s+(?:(?:to|on)\s+the\s+)?(?:left|right))?|fork\s+(?:to\s+the\s+|on\s+the\s+)?(?:left|right)|(?:keep|stay|take)\s+(?:left|right)\s+at\s+(?:the\s+)?fork)$""")
    private val rampInstructionRegex = Regex("""^(?:take\s+(?:the\s+)?(?:(?:left|right)\s+)?(?:exit|ramp)(?:\s+[a-z0-9-]+)?(?:\s+(?:(?:to|on)\s+the\s+)?(?:left|right))?|(?:exit|ramp)(?:\s+(?:to|on)\s+the)?\s+(?:left|right))$""")
    private val keepLeftInstructionRegex = Regex("""^(?:keep|stay)\s+(?:to\s+the\s+)?left$""")
    private val keepRightInstructionRegex = Regex("""^(?:keep|stay)\s+(?:to\s+the\s+)?right$""")
    private val mergeInstructionRegex = Regex("""^merge(?:\s+(?:left|right))?$""")
    private val turnLeftInstructionRegex = Regex("""^(?:turn\s+left|make\s+a\s+left(?:\s+turn)?)$""")
    private val turnRightInstructionRegex = Regex("""^(?:turn\s+right|make\s+a\s+right(?:\s+turn)?)$""")
    private val straightInstructionRegex = Regex("""^(?:continue\s+straight(?:\s+ahead)?|go\s+straight(?:\s+ahead)?|head\s+straight(?:\s+ahead)?|drive\s+straight(?:\s+ahead)?)$""")
    private val stayOnInstructionRegex = Regex("""^stay\s+on\s+(?!(?:rd|st|ave|ln|dr|blvd|way|ct|pl|plaza|lane|road|street|avenue)$).+""")

    private fun extractRoad(instruction: String): String? {
        val primary = secondaryClauseRegex.replace(instruction.substringBefore('·').substringBefore('•'), "").trim()
        val match = roadSeparatorRegex.find(primary)
        return match?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }
}
