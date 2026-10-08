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
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import us.alumino.worktime.R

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
    @DrawableRes val icon: Int,
    val title: String,
    val why: String,
    val required: Boolean,
    val fix: () -> Unit,
)

/**
 * Permission checklist as settings rows: a check when granted, else a Fix button.
 * [onChanged] is invoked after a runtime-permission dialog returns; Settings-based
 * fixes are picked up by the activity's onResume refresh.
 */
@Composable
fun PermissionRows(state: PermissionState, onChanged: () -> Unit, modifier: Modifier = Modifier) {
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

    val rows = listOf(
        PermRow(
            state.fineLocation, R.drawable.ic_my_location, "Precise location",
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
            state.backgroundLocation, R.drawable.ic_location, "Background location",
            if (state.fineLocation) "Needed to scan from an alarm. Choose Location → Allow all the time."
            else "Grant precise location first, then choose Location → Allow all the time.",
            true,
        ) { safeStart(ctx, appDetailsIntent(ctx)) },
        PermRow(
            state.locationServicesOn, R.drawable.ic_wifi, "Location services",
            "Wi-Fi scan results are empty while location is off.", true,
        ) {
            safeStart(ctx, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        },
        PermRow(
            state.notifications, R.drawable.ic_notifications, "Notifications",
            "Recommended: shows the scan-in-progress notification.", false,
        ) { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
        PermRow(
            state.batteryExempt, R.drawable.ic_battery, "Unrestricted battery",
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

    Column(modifier.fillMaxWidth()) {
        for (row in rows) PermissionRow(row)
    }
}

@Composable
private fun PermissionRow(row: PermRow) {
    val missingRequired = !row.ok && row.required
    ListItem(
        headlineContent = { Text(row.title) },
        supportingContent = { Text(row.why) },
        leadingContent = {
            AppIcon(
                row.icon,
                contentDescription = null,
                tint = if (missingRequired) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            when {
                row.ok -> AppIcon(
                    R.drawable.ic_check_circle,
                    contentDescription = "Granted",
                    tint = MaterialTheme.colorScheme.primary,
                )
                row.required -> Button(onClick = row.fix) { Text("Fix") }
                else -> OutlinedButton(onClick = row.fix) { Text("Fix") }
            }
        },
    )
}
