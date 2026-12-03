package com.aes.gcm.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aes.gcm.data.Glucose
import com.aes.gcm.data.ReadingRepository
import com.aes.gcm.source.JugglucoHistory
import com.aes.gcm.source.XdripBroadcastReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SPANS = listOf("3h" to 3, "8h" to 8, "12h" to 12, "24h" to 24)

@Composable
fun HomeScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val readings by ReadingRepository.readings.collectAsStateWithLifecycle()
    var unit by remember {
        mutableStateOf(if (prefs.getString("unit", "mgdl") == "mmol") Glucose.Unit.MMOL else Glucose.Unit.MGDL)
    }
    var spanHours by remember { mutableStateOf(3) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var historyStatus by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Tick every 30 s so "x min ago" and the chart's right edge stay current.
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }

    fun importHistory() {
        historyStatus = "Importing…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { JugglucoHistory.fetch() }
            historyStatus = result.fold(
                onSuccess = { list ->
                    ReadingRepository.addAll(list)
                    "Imported ${list.size} readings."
                },
                onFailure = { "Couldn't reach the web server on this phone. Turn it on in JugglucoNG or xDrip+." },
            )
        }
    }

    // Quietly try to fill history once when the screen opens; it's fine if the server is off.
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { JugglucoHistory.fetch(count = 300) }
        result.getOrNull()?.let { ReadingRepository.addAll(it) }
    }

    val latest = readings.lastOrNull()
    val isStale = latest == null || now - latest.timeMs > Glucose.STALE_MS
    val todayStats = Glucose.stats(Glucose.today(readings, now))

    Column(
        Modifier
            .fillMaxSize()
            .background(GcmColors.Page)
            .verticalScroll(rememberScrollState()),
    ) {
        Header(
            value = latest?.takeUnless { isStale }?.let { Glucose.format(it.mgdl, unit) },
            arrow = latest?.takeUnless { isStale }?.let { Glucose.arrow(it.trend) }.orEmpty(),
            unit = unit,
            ageText = latest?.let { ageText(now - it.timeMs) },
            onToggleUnit = {
                unit = if (unit == Glucose.Unit.MGDL) Glucose.Unit.MMOL else Glucose.Unit.MGDL
                prefs.edit().putString("unit", if (unit == Glucose.Unit.MMOL) "mmol" else "mgdl").apply()
            },
        )

        Column(Modifier.padding(horizontal = 14.dp)) {
            Spacer(Modifier.height(14.dp))
            TirCard(todayStats)
            Spacer(Modifier.height(14.dp))
            WhiteCard {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    for ((label, hours) in SPANS) {
                        val selected = hours == spanHours
                        Box(
                            Modifier
                                .weight(1f)
                                .padding(horizontal = 3.dp)
                                .background(if (selected) GcmColors.Band else Color.Transparent, RoundedCornerShape(10.dp))
                                .clickable { spanHours = hours }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                color = if (selected) GcmColors.Blue else Color(0xFF555A63),
                                fontSize = 17.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
                Text("Current glucose", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (latest == null) "● No data" else "● ${readings.count { it.timeMs >= now - spanHours * 3_600_000L }} readings in view",
                    color = GcmColors.TextMuted,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
                GlucoseChart(readings, spanHours * 3_600_000L, now, unit)
            }
            Spacer(Modifier.height(14.dp))
            val sourcePrefs = remember { context.getSharedPreferences(XdripBroadcastReceiver.SOURCE_PREFS, Context.MODE_PRIVATE) }
            SetupCard(
                sourceInfo = remember(latest) { sourcePrefs.getString(XdripBroadcastReceiver.KEY_SOURCE_INFO, null) },
                sensorStartedMs = remember(latest) { sourcePrefs.getLong(XdripBroadcastReceiver.KEY_SENSOR_STARTED, 0L) },
                nowMs = now,
                hasData = latest != null,
                historyStatus = historyStatus,
                onImport = ::importHistory,
            )
            Text(
                "Not a medical device. Check with a finger-prick meter or the official Ottai app before treatment decisions.",
                color = GcmColors.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 18.dp, horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun Header(
    value: String?,
    arrow: String,
    unit: Glucose.Unit,
    ageText: String?,
    onToggleUnit: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                Brush.linearGradient(
                    listOf(GcmColors.Teal, GcmColors.BlueLight, GcmColors.Blue),
                    start = Offset(0f, 1200f),
                    end = Offset(1200f, 0f),
                ),
            )
            .statusBarsPadding()
            .padding(horizontal = 22.dp, vertical = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("GCM", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onToggleUnit) {
                Text(unit.label, color = Color.White, fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(36.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value ?: "– –",
                color = Color.White,
                fontSize = 76.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (arrow.isNotEmpty()) {
                Text(arrow, color = Color.White, fontSize = 44.sp, modifier = Modifier.padding(start = 10.dp, bottom = 12.dp))
            }
        }
        Text(unit.label, color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp)
        Text(
            when {
                ageText == null -> "Waiting for the first reading"
                value == null -> "Last reading $ageText. Is JugglucoNG connected to the sensor?"
                else -> "Updated $ageText"
            },
            color = Color.White.copy(alpha = 0.85f),
            fontSize = 14.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 22.dp),
        )
    }
}

@Composable
private fun TirCard(stats: Glucose.RangeStats) {
    WhiteCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "TIR",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(GcmColors.Blue, RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                    Text("  Today's TIR", fontSize = 19.sp, fontWeight = FontWeight.Medium)
                }
                Text(
                    if (stats.count == 0) "70–180 mg/dL · no readings yet"
                    else "70–180 mg/dL · low ${stats.lowPercent}% · high ${stats.highPercent}%",
                    color = GcmColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                val pct = stats.tirPercent
                Canvas(Modifier.size(70.dp)) {
                    val stroke = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(GcmColors.Band, 0f, 360f, false, style = stroke)
                    if (pct != null) drawArc(GcmColors.InRange, -90f, 360f * pct / 100f, false, style = stroke)
                }
                Text(if (pct == null) "– –%" else "$pct%", color = GcmColors.Blue, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SetupCard(
    sourceInfo: String?,
    sensorStartedMs: Long,
    nowMs: Long,
    hasData: Boolean,
    historyStatus: String?,
    onImport: () -> Unit,
) {
    WhiteCard {
        Text(if (hasData) "Reading source" else "Connect your sensor", fontSize = 17.sp, fontWeight = FontWeight.Medium)
        if (hasData) {
            val day = if (sensorStartedMs > 0L && sensorStartedMs < nowMs) (nowMs - sensorStartedMs) / 86_400_000L + 1 else null
            Text(
                listOfNotNull(sourceInfo ?: "xDrip-format broadcast", day?.let { "sensor day $it" }).joinToString(" · "),
                color = GcmColors.TextMuted,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            Text(
                "Works with any sensor that JugglucoNG or xDrip+ can read (Ottai, Libre, Dexcom and more).\n" +
                    "1. Install JugglucoNG and connect it to your sensor.\n" +
                    "2. In JugglucoNG: Settings > Broadcast > xDrip broadcast, and tick \"GCM Reader\".\n" +
                    "3. Optional, for past readings: Settings > Web server > on. Then tap Import history.",
                color = Color(0xFF444A52),
                fontSize = 14.sp,
                lineHeight = 21.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onImport) { Text("Import history") }
            Spacer(Modifier.width(12.dp))
            historyStatus?.let { Text(it, fontSize = 13.sp, color = GcmColors.TextMuted) }
        }
    }
}

@Composable
private fun WhiteCard(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp)) { content() }
    }
}

private fun ageText(ageMs: Long): String {
    val min = ageMs / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 24 * 60 -> "${min / 60} h ago"
        else -> "${min / (24 * 60)} days ago"
    }
}
