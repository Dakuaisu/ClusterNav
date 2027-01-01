package com.clusternav.android.ui.ride

import android.content.Intent
import android.text.format.DateFormat
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Thunderstorm
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.core.weather.WeatherConditions
import com.clusternav.core.weather.WeatherForecast
import com.clusternav.core.weather.WeatherHazard
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object WeatherPresentation {
    const val SOURCE_URL = "https://open-meteo.com/"

    fun summary(conditions: WeatherConditions, startTemperature: Double?): String {
        val parts = mutableListOf<String>()
        val hazards = WeatherHazard.at(conditions, startTemperature)
        if (WeatherHazard.THUNDERSTORM in hazards) parts.add("Thunderstorms")
        if (WeatherHazard.COLDER in hazards) parts.add("Colder")
        number(conditions.temperatureCelsius)?.let { parts.add("$it°C") }
        number(conditions.rainProbability)?.let { parts.add("$it% rain") }
        val rain = conditions.precipitationMillimetres
        if (rain != null && rain.isFinite() && rain >= 1.0) {
            parts.add(String.format(Locale.getDefault(), "%.1f mm/h", rain))
        }
        if (WeatherHazard.GUSTS in hazards) {
            number(conditions.gustsKilometresPerHour)?.let { parts.add("gusts $it km/h") }
        }
        return if (parts.isEmpty()) "Forecast unavailable" else parts.joinToString(" · ")
    }

    fun icon(conditions: WeatherConditions): ImageVector {
        val hazards = WeatherHazard.at(conditions, startTemperature = null)
        return when {
            WeatherHazard.THUNDERSTORM in hazards -> Icons.Rounded.Thunderstorm
            WeatherHazard.RAIN in hazards -> Icons.Rounded.WaterDrop
            WeatherHazard.GUSTS in hazards -> Icons.Rounded.Air
            else -> Icons.Rounded.Cloud
        }
    }

    fun accessibleLines(time: String, summary: String): String =
        (listOf(time) + summary.split(" · ")).joinToString("\n")

    private fun number(value: Double?): Int? =
        value?.takeIf { it.isFinite() && abs(it) < 100_000.0 }?.roundToInt()
}

@Composable
fun WeatherForecastChips(
    forecasts: List<WeatherForecast>,
    modifier: Modifier = Modifier,
    darkSurface: Boolean = false
) {
    val startTemp = forecasts.firstOrNull()?.conditions?.temperatureCelsius
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        forecasts.forEach { forecast ->
            WeatherForecastChip(
                forecast = forecast,
                startTemperature = startTemp,
                darkSurface = darkSurface
            )
        }
    }
}

@Composable
fun WeatherForecastChip(
    forecast: WeatherForecast,
    startTemperature: Double?,
    modifier: Modifier = Modifier,
    darkSurface: Boolean = false
) {
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }
    val time = remember(forecast.sample.arrivalMs, timeFormat) { timeFormat.format(Date(forecast.sample.arrivalMs)) }
    val summary = WeatherPresentation.summary(forecast.conditions, startTemperature)
    val largeText = LocalConfiguration.current.fontScale >= 1.5f
    val chipColor = if (darkSurface) Color(0xEE182233) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val textColor = if (darkSurface) Color.White else MaterialTheme.colorScheme.onSurface

    val containerModifier = modifier
        .widthIn(max = if (largeText) 320.dp else 260.dp)
        .defaultMinSize(minHeight = 44.dp)
        .background(chipColor, RoundedCornerShape(20.dp))
        .padding(horizontal = 14.dp, vertical = 10.dp)
        .semantics(mergeDescendants = true) {
            contentDescription = "Forecast at $time: $summary"
        }

    if (largeText) {
        Column(modifier = containerModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(
                imageVector = WeatherPresentation.icon(forecast.conditions),
                contentDescription = null,
                tint = Color(0xFFFF9800),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = WeatherPresentation.accessibleLines(time, summary),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = textColor
            )
        }
    } else {
        Row(
            modifier = containerModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = WeatherPresentation.icon(forecast.conditions),
                contentDescription = null,
                tint = Color(0xFFFF9800),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "$time · $summary",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = textColor
            )
        }
    }
}

@Composable
fun WeatherAttribution(
    modifier: Modifier = Modifier,
    darkSurface: Boolean = false
) {
    val context = LocalContext.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = "Weather data by Open-Meteo.com",
            style = MaterialTheme.typography.bodySmall,
            color = if (darkSurface) Color(0xFF90CAF9) else MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, WeatherPresentation.SOURCE_URL.toUri()))
                }
            }
        )
        Text(
            text = "Not tried on the road.",
            style = MaterialTheme.typography.bodySmall,
            color = if (darkSurface) Color(0xFFB0BEC5) else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun ActiveWeatherCard(
    forecasts: List<WeatherForecast>,
    modifier: Modifier = Modifier
) {
    if (forecasts.isEmpty()) return
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xDD101622),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            WeatherForecastChips(forecasts = forecasts, darkSurface = true)
            WeatherAttribution(darkSurface = true)
        }
    }
}
