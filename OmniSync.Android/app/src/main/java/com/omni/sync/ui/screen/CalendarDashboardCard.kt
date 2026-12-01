package com.omni.sync.ui.screen

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.sync.viewmodel.MainViewModel
import omni.ui.OmniCard
import omni.ui.OmniColors
import omni.ui.StatusDot
import omni.ui.Tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

private data class CalendarItem(val title: String, val startsAt: String?, val endsAt: String?, val allDay: Boolean)
private data class CalendarPreview(val ongoing: List<CalendarItem>, val next: CalendarItem?)

private fun JSONObject.toCalendarItem(): CalendarItem = CalendarItem(
    title = optString("summary").ifBlank { "(Untitled)" },
    startsAt = optString("start").takeIf { it.isNotBlank() && it != "null" },
    endsAt = optString("end").takeIf { it.isNotBlank() && it != "null" },
    allDay = optBoolean("isAllDay")
)

private suspend fun loadCalendarPreview(gatewayUrl: String): CalendarPreview = withContext(Dispatchers.IO) {
    val connection = (URL(gatewayUrl.trimEnd('/') + "/gateway/api/sweep").openConnection() as HttpURLConnection)
    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.setRequestProperty("Accept", "application/json")
        if (connection.responseCode !in 200..299) error("Gateway HTTP ${connection.responseCode}")
        val response = connection.inputStream.bufferedReader().use { it.readText() }
        val calendar = JSONObject(response).getJSONObject("calendar")
        val ongoing = calendar.optJSONArray("ongoing")
        CalendarPreview(
            ongoing = (0 until (ongoing?.length() ?: 0)).mapNotNull { ongoing?.optJSONObject(it)?.toCalendarItem() },
            next = calendar.optJSONObject("next")?.toCalendarItem()
        )
    } finally {
        connection.disconnect()
    }
}

private fun formatCalendarTime(raw: String?, allDay: Boolean): String {
    if (raw == null) return "Time unavailable"
    if (allDay) return "All day"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching {
            val time = java.time.OffsetDateTime.parse(raw).atZoneSameInstant(java.time.ZoneId.systemDefault())
            return time.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault()))
        }
    }
    // Android 7 fallback. Normalise variable RFC3339 fractional seconds before parsing.
    return runCatching {
        val normalised = raw.replace(Regex("\\.[0-9]+(?=Z|[+-][0-9]{2}:[0-9]{2}$)"), "")
        val date = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).parse(normalised)
        SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(date ?: Date())
    }.getOrElse { raw.replace('T', ' ').take(16) }
}

/** Same ongoing/next calendar snapshot that OmniSweep reads from the production Rust Gateway. */
@Composable
fun CalendarDashboardCard(mainViewModel: MainViewModel, isConnected: Boolean) {
    val gatewayUrl = mainViewModel.getWebServerUrl()
    var preview by remember { mutableStateOf<CalendarPreview?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(gatewayUrl, isConnected, refreshKey) {
        if (!isConnected) return@LaunchedEffect
        do {
            runCatching { loadCalendarPreview(gatewayUrl) }
                .onSuccess { preview = it; error = null }
                .onFailure { error = it.message ?: "Calendar unavailable" }
            delay(5 * 60 * 1000L)
        } while (true)
    }

    OmniCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Calendar", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OmniButton(
                onClick = { refreshKey++ }, enabled = isConnected,
                variant = OmniButtonVariant.Ghost) { Text("Refresh") }
        }
        val events = preview
        when {
            !isConnected && events == null -> CalendarNote("Connect to OmniHub to see your next events.")
            events == null && error != null -> CalendarNote("Couldn't load the calendar: $error", OmniColors.Bad)
            events == null -> {
                // Skeleton shaped like one event while the first load runs.
                Box(Modifier.padding(top = 6.dp).fillMaxWidth(0.6f).height(14.dp).background(OmniColors.Surface2, MaterialTheme.shapes.extraSmall))
                Box(Modifier.padding(top = 6.dp).fillMaxWidth(0.35f).height(12.dp).background(OmniColors.Surface2, MaterialTheme.shapes.extraSmall))
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                events.ongoing.forEach { event ->
                    CalendarRow("Now", event.title, if (event.allDay) "All day" else "Until ${formatCalendarTime(event.endsAt, false)}", Tone.Accent)
                }
                events.next?.let { event ->
                    CalendarRow("Next", event.title, formatCalendarTime(event.startsAt, event.allDay), Tone.Neutral)
                }
                if (events.ongoing.isEmpty() && events.next == null) CalendarNote("Nothing coming up.")
                if (error != null) CalendarNote("Last refresh failed: $error", OmniColors.Bad)
            }
        }
    }
}

/** One event: status dot, title, and when (time in mono since it's data). */
@Composable
private fun CalendarRow(label: String, title: String, time: String, tone: Tone) {
    Row(verticalAlignment = Alignment.Top) {
        StatusDot(tone, Modifier.padding(top = 6.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "$label, $time",
                style = MaterialTheme.typography.bodySmall,
                color = OmniColors.Muted
            )
        }
    }
}

@Composable
private fun CalendarNote(text: String, color: androidx.compose.ui.graphics.Color = OmniColors.Muted) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}
