package us.alumino.worktime.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

data class PermissionState(
    val fineLocation: Boolean = false,
    val backgroundLocation: Boolean = false,
    val locationServicesOn: Boolean = false,
    val notifications: Boolean = false,
    val batteryExempt: Boolean = false,
) {
    /** Required for slot scans to run; notifications and battery are recommended only. */
    val allRequiredOk: Boolean get() = fineLocation && backgroundLocation && locationServicesOn
    val allOk: Boolean get() = allRequiredOk && notifications && batteryExempt

    companion object {
        fun read(ctx: Context): PermissionState {
            fun granted(p: String) =
                ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
            val lm = ctx.getSystemService(LocationManager::class.java)
            val pm = ctx.getSystemService(PowerManager::class.java)
            return PermissionState(
                fineLocation = granted(Manifest.permission.ACCESS_FINE_LOCATION),
                backgroundLocation = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                locationServicesOn = lm?.isLocationEnabled == true,
                notifications = granted(Manifest.permission.POST_NOTIFICATIONS),
                batteryExempt = pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true,
            )
        }
    }
}

private fun appDetailsIntent(ctx: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

private fun safeStart(ctx: Context, intent: Intent, fallback: Intent? = null) {
    try {
        ctx.startActivity(intent)
    } catch (e: Exception) {
        if (fallback != null) runCatching { ctx.startActivity(fallback) }
    }
}

private data class PermRow(
    val ok: Boolean,
    val title: String,
    val why: String,
    val required: Boolean,
    val fix: () -> Unit,
)

/**
 * Permission checklist. Collapses to a single line when everything is granted.
 * [onChanged] is invoked after a runtime-permission dialog returns; Settings-based
 * fixes are picked up by the activity's onResume refresh.
 */
@Composable
fun PermissionsCard(state: PermissionState, onChanged: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val activity = LocalActivity.current

    // Fine location must be requested together with coarse on API 31+.
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        onChanged()
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (!fine && activity?.shouldShowRequestPermissionRationale(
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == false
        ) {
            // Permanently denied: the dialog no longer appears, send the user to Settings.
            safeStart(ctx, appDetailsIntent(ctx))
        }
    }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        onChanged()
        if (!granted && activity?.shouldShowRequestPermissionRationale(
                Manifest.permission.POST_NOTIFICATIONS
            ) == false
        ) {
            safeStart(ctx, appDetailsIntent(ctx))
        }
    }

    if (state.allOk) {
        Text(
            "✓ All permissions OK",
            modifier = modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }

    val rows = listOf(
        PermRow(
            state.fineLocation, "Precise location",
            "Android requires it to read Wi-Fi scan results.", true,
        ) {
            locationLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            )
        },
        PermRow(
            state.backgroundLocation, "Background location",
            if (state.fineLocation) "Needed to scan from an alarm. Choose Location → Allow all the time."
            else "Grant precise location first, then choose Location → Allow all the time.",
            true,
        ) { safeStart(ctx, appDetailsIntent(ctx)) },
        PermRow(
            state.locationServicesOn, "Location services",
            "Wi-Fi scan results are empty while location is off.", true,
        ) {
            safeStart(ctx, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        },
        PermRow(
            state.notifications, "Notifications",
            "Recommended: shows the scan-in-progress notification.", false,
        ) { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
        PermRow(
            state.batteryExempt, "Battery optimization exemption",
            "Recommended: lets scans run while the phone is in Doze.", false,
        ) {
            safeStart(
                ctx,
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${ctx.packageName}"),
                ),
                fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            )
        },
    )

    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Permissions", style = MaterialTheme.typography.titleMedium)
            for (row in rows) PermissionRow(row)
        }
    }
}

@Composable
private fun PermissionRow(row: PermRow) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (row.ok) "✓" else "✗",
            color = when {
                row.ok -> MaterialTheme.colorScheme.primary
                row.required -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.tertiary
            },
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                row.title + if (row.required) "" else " (recommended)",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                row.why,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!row.ok) {
            Spacer(Modifier.width(8.dp))
            Button(onClick = row.fix) { Text("Fix") }
        }
    }
}
