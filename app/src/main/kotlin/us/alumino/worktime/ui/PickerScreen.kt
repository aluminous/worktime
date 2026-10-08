package us.alumino.worktime.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.Prefs
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.scan.WifiScanner

private val BSSID_RE = Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$")
private const val DEFAULT_MIN_RSSI = -75

private fun updateBssids(ctx: Context, prefs: Prefs, transform: (Set<String>) -> Set<String>) {
    prefs.bssids = transform(prefs.bssids)
    AlarmScheduler.ensureNextAlarm(ctx)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickerScreen(permissions: PermissionState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = App.instance.prefs
    val snapshot by remember { prefs.flow() }.collectAsState(initial = prefs.snapshot())
    val scope = rememberCoroutineScope()

    var manual by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }

    var rssiOn by remember { mutableStateOf(prefs.minRssi != null) }
    var rssiText by remember { mutableStateOf((prefs.minRssi ?: DEFAULT_MIN_RSSI).toString()) }
    val rssiValue = rssiText.trim().replace('−', '-').toIntOrNull()?.takeIf { it in -127..0 }

    var scanning by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<WifiScanner.ScanOutcome?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }

    fun addManual() {
        val b = manual.trim().lowercase()
        if (BSSID_RE.matches(b)) {
            updateBssids(ctx, prefs) { it + b }
            manual = ""
            manualError = null
        } else {
            manualError = "Expected aa:bb:cc:dd:ee:ff"
        }
    }

    fun startScan() {
        scanning = true
        scanError = null
        scope.launch {
            try {
                outcome = WifiScanner(ctx).scanOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                scanError = "Scan failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                scanning = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pick BSSIDs") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", style = MaterialTheme.typography.titleLarge)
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
            item(key = "designated-header") {
                Text("Designated", style = MaterialTheme.typography.titleMedium)
            }
            if (snapshot.bssids.isEmpty()) {
                item(key = "designated-empty") {
                    Text(
                        "None yet. Scan below or add one manually.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(snapshot.bssids.sorted(), key = { "d-$it" }) { b ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            b,
                            Modifier.weight(1f),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        IconButton(onClick = { updateBssids(ctx, prefs) { it - b } }) {
                            Text("✕", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            item(key = "manual") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = manual,
                        onValueChange = { manual = it; manualError = null },
                        modifier = Modifier.weight(1f),
                        label = { Text("BSSID") },
                        placeholder = { Text("aa:bb:cc:dd:ee:ff") },
                        singleLine = true,
                        isError = manualError != null,
                        supportingText = manualError?.let { msg -> { Text(msg) } },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { addManual() }),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { addManual() }, enabled = manual.isNotBlank()) { Text("Add") }
                }
            }
            item(key = "rssi") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Minimum signal", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "A match requires RSSI ≥ this value",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = rssiText,
                        onValueChange = { text ->
                            rssiText = text
                            val v = text.trim().replace('−', '-').toIntOrNull()
                            if (rssiOn && v != null && v in -127..0) prefs.minRssi = v
                        },
                        modifier = Modifier.width(110.dp),
                        enabled = rssiOn,
                        singleLine = true,
                        isError = rssiOn && rssiValue == null,
                        suffix = { Text("dBm") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = rssiOn,
                        onCheckedChange = { on ->
                            rssiOn = on
                            if (on) {
                                val v = rssiValue ?: DEFAULT_MIN_RSSI
                                rssiText = v.toString()
                                prefs.minRssi = v
                            } else {
                                prefs.minRssi = null
                            }
                        },
                    )
                }
            }
            item(key = "scan-divider") { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
            item(key = "scan-controls") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { startScan() }, enabled = !scanning) { Text("Scan") }
                        Spacer(Modifier.width(12.dp))
                        if (scanning) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Scanning…", style = MaterialTheme.typography.bodyMedium)
                        } else {
                            outcome?.let {
                                Text(
                                    "source: ${it.source} · ${it.networks.size} networks",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (!permissions.fineLocation) {
                        Hint("Precise location permission is required to see scan results.")
                    } else if (!permissions.locationServicesOn) {
                        Hint("Location services are off; scan results will be empty.")
                    }
                    outcome?.let {
                        if (!scanning && it.source != "scan") {
                            Hint("Scan throttled; results may be cached.")
                        }
                    }
                    scanError?.let { Hint(it) }
                }
            }
            val networks = outcome?.networks.orEmpty()
            items(networks, key = { "n-${it.bssid}" }) { n ->
                NetworkRow(n, checked = n.bssid in snapshot.bssids) { checked ->
                    updateBssids(ctx, prefs) { if (checked) it + n.bssid else it - n.bssid }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun NetworkRow(n: WifiScanner.Network, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onToggle(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onToggle)
        Column(Modifier.weight(1f)) {
            Text(n.bssid, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyLarge)
            if (n.ssid.isEmpty()) {
                Text(
                    "<hidden>",
                    fontStyle = FontStyle.Italic,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(n.ssid, style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(Format.dbm(n.rssi), style = MaterialTheme.typography.bodyMedium)
    }
}
