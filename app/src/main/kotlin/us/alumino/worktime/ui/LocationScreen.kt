package us.alumino.worktime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.data.BssidStats
import us.alumino.worktime.data.Location
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.data.Sightings
import us.alumino.worktime.scan.WifiScanner

private val BSSID_RE = Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$")
private const val DEFAULT_MIN_RSSI = -75

private fun parseRssi(text: String): Int? =
    text.trim().replace('−', '-').toIntOrNull()?.takeIf { it in -127..0 }

/** Editor for one location's BSSIDs and minimum signal. Calls [onBack] if the location disappears. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationScreen(locationId: Long, permissions: PermissionState, onBack: () -> Unit) {
    val all by remember { App.instance.locations.locations() }.collectAsState(initial = null)
    val list = all
    val current = list?.firstOrNull { it.location.id == locationId }
    if (list != null && current == null) {
        LaunchedEffect(locationId) { onBack() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(current?.location?.name ?: "") },
                navigationIcon = { BackButton(onBack) },
            )
        }
    ) { inner ->
        if (list != null && current != null) {
            // Keyed so the threshold fields initialise from the loaded location exactly once.
            key(locationId) {
                LocationEditor(
                    current = current,
                    others = list.filter { it.location.id != locationId },
                    permissions = permissions,
                    contentPadding = PaddingValues(
                        top = inner.calculateTopPadding(),
                        bottom = inner.calculateBottomPadding() + 16.dp,
                    ),
                )
            }
        }
    }
}

@Composable
private fun LocationEditor(
    current: LocationWithBssids,
    others: List<LocationWithBssids>,
    permissions: PermissionState,
    contentPadding: PaddingValues,
) {
    val ctx = LocalContext.current
    val repo = App.instance.locations
    val scope = rememberCoroutineScope()
    val id = current.location.id
    val designated = remember(current) { current.bssids.map { it.bssid }.toSet() }
    // bssid -> the other locations that already use it.
    val elsewhere = remember(others) {
        others.flatMap { o -> o.bssids.map { it.bssid to o.location } }
            .groupBy({ it.first }, { it.second })
    }

    // Sightings from service scans over the retention window (start fixed when the editor opens).
    val sightingDao = App.instance.db.sightingDao()
    val windowStart = remember { Sightings.windowStartMs() }
    val statsList by remember { sightingDao.stats(windowStart) }.collectAsState(initial = emptyList())
    val stats = remember(statsList) { statsList.associateBy { it.bssid } }
    val totalSlots by remember { sightingDao.slotCount(windowStart) }.collectAsState(initial = 0)

    var manual by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }

    val initialMin = current.location.minRssi
    var rssiOn by remember { mutableStateOf(initialMin != null) }
    var rssiText by remember { mutableStateOf((initialMin ?: DEFAULT_MIN_RSSI).toString()) }
    val rssiValue = parseRssi(rssiText)

    var scanning by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<WifiScanner.ScanOutcome?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }

    // Writes are launched per keystroke/tap; the (FIFO) mutex keeps them in order.
    val writeLock = remember { Mutex() }

    fun setMin(v: Int?) {
        scope.launch { writeLock.withLock { repo.setMinRssi(id, v) } }
    }

    fun setMember(bssid: String, member: Boolean) {
        scope.launch {
            writeLock.withLock { if (member) repo.addBssid(id, bssid) else repo.removeBssid(id, bssid) }
        }
    }

    fun setColor(argb: Int) {
        scope.launch { writeLock.withLock { repo.setColor(id, argb) } }
    }

    fun setIcon(symbol: String) {
        scope.launch { writeLock.withLock { repo.setIcon(id, symbol) } }
    }

    fun setTracked(on: Boolean) {
        scope.launch { writeLock.withLock { repo.setTracked(id, on) } }
    }

    fun addManual() {
        val b = manual.trim().lowercase()
        if (BSSID_RE.matches(b)) {
            setMember(b, true)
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

    // Custom (non-ListItem) rows use the same 16dp gutter as ListItem.
    val gutter = Modifier.padding(horizontal = 16.dp)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item(key = "appearance-header") { SectionHeader("Appearance") }
        item(key = "appearance") {
            Appearance(current.location, onColor = ::setColor, onIcon = ::setIcon, modifier = gutter)
        }
        item(key = "designated-header") { SectionHeader("Access points") }
        if (designated.isEmpty()) {
            item(key = "designated-empty") {
                Text(
                    "None yet. Scan below or add a BSSID manually.",
                    gutter.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(designated.sorted(), key = { "d-$it" }) { b ->
                val st = stats[b]
                ListItem(
                    headlineContent = { Text(b, fontFamily = FontFamily.Monospace) },
                    supportingContent = {
                        if (st == null) {
                            Text(
                                "Not seen in the last ${Sightings.WINDOW_DAYS} days",
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            )
                        } else {
                            val seen = Format.seen(st.slotCount, totalSlots) + " · " + Format.lastSeen(st.lastSeenMs)
                            val band = if (st.frequencyMhz != 0) Format.band(st.frequencyMhz) + " · " else ""
                            Text(
                                if (st.ssid.isNotEmpty()) "${st.ssid} · $band${seen.lowercaseFirst()}" else band + seen,
                            )
                        }
                    },
                    leadingContent = {
                        AppIcon(
                            R.drawable.ic_wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingContent = {
                        IconButton(onClick = { setMember(b, false) }) {
                            AppIcon(R.drawable.ic_close, contentDescription = "Remove $b")
                        }
                    },
                )
            }
        }
        item(key = "manual") {
            Row(gutter.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.Top) {
                OutlinedTextField(
                    value = manual,
                    onValueChange = { manual = it; manualError = null },
                    modifier = Modifier.weight(1f),
                    label = { Text("Add BSSID") },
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
                FilledTonalButton(
                    onClick = { addManual() },
                    enabled = manual.isNotBlank(),
                    modifier = Modifier.padding(top = 8.dp).height(56.dp),
                ) { Text("Add") }
            }
        }
        item(key = "rssi-header") { SectionHeader("Matching") }
        item(key = "tracked") {
            val tracked = current.location.tracked
            ListItem(
                headlineContent = { Text("Track time") },
                supportingContent = {
                    Text(
                        if (tracked) "Hours here count toward the day"
                        else "Shown in scans and on the map, but no hours"
                    )
                },
                trailingContent = { Switch(checked = tracked, onCheckedChange = null) },
                modifier = Modifier.toggleable(tracked, role = Role.Switch, onValueChange = ::setTracked),
            )
        }
        item(key = "rssi") {
            ListItem(
                headlineContent = { Text("Minimum signal") },
                supportingContent = { Text("A match requires RSSI ≥ this value") },
                trailingContent = {
                    Switch(
                        checked = rssiOn,
                        onCheckedChange = { on ->
                            rssiOn = on
                            if (on) {
                                val v = rssiValue ?: DEFAULT_MIN_RSSI
                                rssiText = v.toString()
                                setMin(v)
                            } else {
                                setMin(null)
                            }
                        },
                    )
                },
            )
        }
        if (rssiOn) {
            item(key = "rssi-value") {
                OutlinedTextField(
                    value = rssiText,
                    onValueChange = { text ->
                        rssiText = text
                        val v = parseRssi(text)
                        if (v != null) setMin(v)
                    },
                    modifier = gutter.width(160.dp),
                    label = { Text("Threshold") },
                    singleLine = true,
                    isError = rssiValue == null,
                    suffix = { Text("dBm") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }
        item(key = "scan-header") { SectionHeader("Nearby networks") }
        item(key = "scan-controls") {
            Column(gutter.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { startScan() },
                        enabled = !scanning,
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                    ) {
                        AppIcon(R.drawable.ic_wifi, contentDescription = null, size = ButtonDefaults.IconSize)
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text("Scan")
                    }
                    Spacer(Modifier.width(16.dp))
                    if (scanning) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Scanning…", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Text(
                            outcome?.let {
                                val n = it.networks.size
                                (if (n == 1) "1 network" else "$n networks") + " · ${it.source}"
                            }
                                ?: "Tick the access points that mean you're here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
            NetworkRow(
                n,
                checked = n.bssid in designated,
                otherLocations = elsewhere[n.bssid].orEmpty(),
                stats = stats[n.bssid],
                totalSlots = totalSlots,
            ) { checked -> setMember(n.bssid, checked) }
        }
    }
}

/** "Seen in …" -> "seen in …" (for use after an SSID). */
private fun String.lowercaseFirst(): String = replaceFirstChar { it.lowercase() }

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun NetworkRow(
    n: WifiScanner.Network,
    checked: Boolean,
    otherLocations: List<Location>,
    stats: BssidStats?,
    totalSlots: Int,
    onToggle: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(n.bssid, fontFamily = FontFamily.Monospace) },
        supportingContent = {
            Column {
                if (n.ssid.isEmpty()) {
                    Text("Hidden network", fontStyle = FontStyle.Italic)
                } else {
                    Text(n.ssid)
                }
                Format.bandWidth(n.frequencyMhz, n.channelWidthMhz)?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall)
                }
                // Only service scans are recorded; the picker scan itself is not a sighting.
                if (stats != null) {
                    Text(
                        Format.seen(stats.slotCount, totalSlots),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (otherLocations.isNotEmpty()) {
                    FlowRow(
                        Modifier.padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Also in",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                        otherLocations.forEach { LocationChip(it) }
                    }
                }
            }
        },
        leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
        trailingContent = { RssiReading(n.rssi) },
        modifier = Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = onToggle),
    )
}

/** Preview chip, colour swatches and icon grid; taps write through immediately. */
@Composable
private fun Appearance(
    location: Location,
    onColor: (Int) -> Unit,
    onIcon: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val outline = MaterialTheme.colorScheme.onSurface
    val label = MaterialTheme.typography.labelMedium
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LocationChip(location, size = ChipSize.Medium)
        Text("Colour", Modifier.padding(top = 8.dp), style = label, color = dim)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LocationStyle.PALETTE.forEach { c ->
                val selected = c == location.color
                // Selected swatch: a ring with a gap, so it reads on any fill.
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .then(if (selected) Modifier.border(2.dp, outline, CircleShape) else Modifier)
                        .selectable(selected, role = Role.RadioButton) { onColor(c) }
                        .padding(if (selected) 5.dp else 2.dp)
                        .background(Color(c), CircleShape),
                )
            }
        }
        Text("Icon", Modifier.padding(top = 8.dp), style = label, color = dim)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LocationStyle.ICONS.forEach { symbol ->
                val selected = symbol == location.icon
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .then(
                            if (selected) Modifier.border(2.dp, outline, RoundedCornerShape(12.dp))
                            else Modifier
                        )
                        .selectable(selected, role = Role.RadioButton) { onIcon(symbol) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(symbol, style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}
