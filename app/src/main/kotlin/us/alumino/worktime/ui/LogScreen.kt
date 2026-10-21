package us.alumino.worktime.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.data.EventWithMatches
import us.alumino.worktime.data.Location

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(onBack: () -> Unit) {
    val dao = App.instance.db.scanEventDao()
    val loaded by remember { dao.recent(500) }.collectAsState(initial = null)
    val events = loaded.orEmpty()
    val locations by remember { App.instance.locations.locations() }.collectAsState(initial = emptyList())
    // id -> Location, for labelling matches (dot + name) in sort order.
    val byId = remember(locations) { locations.associate { it.location.id to it.location } }
    val scope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Raw log") },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = { confirmClear = true }, enabled = events.isNotEmpty()) {
                        AppIcon(R.drawable.ic_delete, contentDescription = "Clear log")
                    }
                },
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = inner.calculateTopPadding() + 8.dp,
                bottom = inner.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (loaded?.isEmpty() == true) {
                item(key = "empty") {
                    EmptyState(
                        R.drawable.ic_list,
                        title = "No scan events",
                        body = "Every scan, scheduled or manual, is listed here.",
                    )
                }
            }
            items(events, key = { it.event.id }) { em ->
                val matched = em.matches
                    .sortedWith(compareBy({ byId[it.locationId]?.sortOrder ?: Int.MAX_VALUE }, { it.locationId }))
                    .map { byId[it.locationId] ?: Location(it.locationId, "#${it.locationId}", null, Int.MAX_VALUE) }
                    .distinct()
                EventRow(em, matched)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear log?") },
            text = { Text("Deletes all scan events, including the day summaries. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch { dao.deleteAll() }
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun EventRow(em: EventWithMatches, matched: List<Location>) {
    val e = em.event
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Format.logTime(e.scannedAtMs),
                Modifier.weight(1f),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
            )
            val tint = if (e.matched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            Text(if (e.matched) "✓" else "✗", color = tint, style = MaterialTheme.typography.bodyMedium)
            for (l in matched) {
                Spacer(Modifier.width(6.dp))
                LocationDot(l)
                Spacer(Modifier.width(4.dp))
                Text(l.name, color = tint, style = MaterialTheme.typography.bodyMedium)
            }
            e.rssi?.let {
                Spacer(Modifier.width(6.dp))
                RssiReading(it, color = tint)
            }
        }
        Text(
            "slot ${Format.hm(e.slotStartMs)} off ${Format.signed(e.offsetMin)} · ${e.source}",
            style = MaterialTheme.typography.bodySmall,
            color = dim,
        )
        Text(
            "${e.resultCount} results" + (e.ageMs?.let { " · age ${it / 1000}s" } ?: "") +
                (e.pressureHpa?.let { " · ${Format.hpa(it)}" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = dim,
        )
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}
