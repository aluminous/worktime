package us.alumino.worktime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.data.Location
import us.alumino.worktime.data.LocationWithBssids

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationsScreen(onOpen: (Long) -> Unit, onBack: () -> Unit) {
    val repo = App.instance.locations
    val locations by remember { repo.locations() }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()

    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Location?>(null) }
    var deleting by remember { mutableStateOf<LocationWithBssids?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Locations") },
                navigationIcon = { BackButton(onBack) },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { adding = true },
                icon = { AppIcon(R.drawable.ic_add, contentDescription = null) },
                text = { Text("Add location") },
            )
        },
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = inner.calculateTopPadding() + 8.dp,
                // Room for the FAB over the last row.
                bottom = inner.calculateBottomPadding() + 96.dp,
            ),
        ) {
            val list = locations ?: return@LazyColumn
            if (list.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        R.drawable.ic_location,
                        title = "No locations yet",
                        body = "Add a location, then pick its Wi-Fi access points from a scan.",
                    )
                }
            }
            items(list, key = { it.location.id }) { l ->
                LocationRow(
                    l,
                    onClick = { onOpen(l.location.id) },
                    onRename = { renaming = l.location },
                    onDelete = { deleting = l },
                )
            }
        }
    }

    if (adding) {
        NameDialog(
            title = "Add location",
            initial = "",
            confirmLabel = "Add",
            onDismiss = { adding = false },
            onConfirm = { name ->
                adding = false
                scope.launch { repo.add(name) }
            },
        )
    }
    renaming?.let { loc ->
        NameDialog(
            title = "Rename location",
            initial = loc.name,
            confirmLabel = "Rename",
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                scope.launch { repo.rename(loc.id, name) }
            },
        )
    }
    deleting?.let { l ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${l.location.name}”?") },
            text = {
                Text(
                    "Removes its ${Format.bssids(l.bssids.size)} and its matches from the day " +
                        "summaries. Scan events themselves are kept. This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { repo.delete(l.location.id) }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun LocationRow(
    l: LocationWithBssids,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val empty = l.bssids.isEmpty()
    ListItem(
        headlineContent = { Text(l.location.name) },
        supportingContent = {
            Text(
                if (empty) "No BSSIDs yet"
                else Format.bssids(l.bssids.size) + " · " +
                    (l.location.minRssi?.let { "min " + Format.dbm(it) } ?: "no signal threshold"),
                color = if (empty) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        leadingContent = {
            Box(
                Modifier
                    .size(40.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    R.drawable.ic_location,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    size = 20.dp,
                )
            }
        },
        trailingContent = {
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    AppIcon(R.drawable.ic_more_vert, contentDescription = "More options")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { AppIcon(R.drawable.ic_edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            AppIcon(
                                R.drawable.ic_delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun NameDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    val trimmed = name.trim()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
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
            TextButton(onClick = { onConfirm(trimmed) }, enabled = trimmed.isNotEmpty()) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
