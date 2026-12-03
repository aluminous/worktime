package us.alumino.worktime.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.map.CoGraph
import us.alumino.worktime.map.Node
import us.alumino.worktime.ui.AppIcon
import us.alumino.worktime.ui.Format
import us.alumino.worktime.ui.LocationChip
import us.alumino.worktime.ui.LocationDot
import us.alumino.worktime.ui.SectionHeader

/** The SSIDs of a node's members ("Guest / Office"), or "Hidden network". */
internal fun Node.title(): String = ssids.joinToString(" / ").ifEmpty { "Hidden network" }

@Composable
internal fun NodeSheet(
    g: CoGraph,
    i: Int,
    locations: List<LocationWithBssids>,
    lastRssi: Int?,
    forSlot: Boolean,
    /** Nodes in [i]'s connected component when filtering to it would hide something, else null. */
    connected: Int?,
    /** The map is filtered: offer "Show all" instead. */
    filtered: Boolean,
    /** Applies the filter to [i]'s component, or clears it when [filtered]; closes the sheet. */
    onFocus: () -> Unit,
) {
    val node = g.nodes[i]
    val repo = App.instance.locations
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    // A grouped AP counts as designated if any member is; adding or removing acts on all members.
    val (designated, others) = locations.partition { l -> l.bssids.any { it.bssid in node.members } }
    val neighbours = remember(g, i) {
        g.edges.filter { it.a == i || it.b == i }.sortedBy { it.distance }
    }
    LazyColumn(Modifier.fillMaxWidth()) {
        item(key = "head") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(node.title(), style = MaterialTheme.typography.titleLarge)
                if (node.grouped) {
                    Text(Format.bssids(node.members.size), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        node.members.indices.joinToString("\n") { m ->
                            val f = node.memberFrequencies[m]
                            node.members[m] + if (f != 0) "  " + Format.band(f) else ""
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(node.bssid, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "Seen in ${node.scans} scans · best ${Format.dbmProximity(node.bestRssi)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (node.lastSeenMs > 0) {
                    Text(
                        "First seen ${Format.day(node.firstSeenMs)} · last seen ${Format.next(node.lastSeenMs)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Format.bandWidth(node.frequencyMhz, node.channelWidthMhz)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                lastRssi?.let {
                    Text(
                        (if (forSlot) "In that scan" else "In the last scan") + " · ${Format.dbm(it)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (designated.isEmpty()) {
                    Text(
                        "Not designated for a location",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Designated for",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        designated.forEach { l ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                LocationChip(l.location)
                                IconButton(
                                    onClick = {
                                        scope.launch { node.members.forEach { repo.removeBssid(l.location.id, it) } }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    AppIcon(
                                        R.drawable.ic_close,
                                        contentDescription = "Remove from ${l.location.name}",
                                        size = 16.dp,
                                    )
                                }
                            }
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    others.forEach { l ->
                        AssistChip(
                            onClick = { scope.launch { node.members.forEach { repo.addBssid(l.location.id, it) } } },
                            label = { Text("+ ${l.location.name}") },
                            leadingIcon = { LocationDot(l.location, size = 18.dp) },
                        )
                    }
                    AssistChip(
                        onClick = { creating = true },
                        label = { Text("New location…") },
                        leadingIcon = { AppIcon(R.drawable.ic_add, contentDescription = null, size = 18.dp) },
                    )
                }
                when {
                    filtered -> TextButton(onClick = onFocus) { Text("Show all") }
                    connected != null -> TextButton(onClick = onFocus) { Text("Show only connected ($connected)") }
                }
            }
        }
        item(key = "nb-header") {
            SectionHeader(if (neighbours.isEmpty()) "No neighbours" else "Neighbours (${neighbours.size})")
        }
        items(neighbours, key = { "${it.a}-${it.b}" }) { e ->
            val other = g.nodes[if (e.a == i) e.b else e.a]
            ListItem(
                headlineContent = { Text(other.title()) },
                supportingContent = {
                    val name = if (other.grouped) other.shortLabel else other.bssid
                    Text("$name · %.0f m · ${e.count} together".format(e.distance))
                },
            )
        }
        item(key = "end") { HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 24.dp)) }
    }
    if (creating) {
        NewLocationDialog(
            onDismiss = { creating = false },
            onConfirm = { name ->
                creating = false
                scope.launch {
                    val id = repo.add(name)
                    node.members.forEach { repo.addBssid(id, it) }
                }
            },
        )
    }
}

/** Name prompt for a new location that will hold the selected BSSID (as in LocationsScreen). */
@Composable
private fun NewLocationDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val trimmed = name.trim()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New location") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (trimmed.isNotEmpty()) onConfirm(trimmed) }),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(trimmed) }, enabled = trimmed.isNotEmpty()) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
