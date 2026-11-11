package us.alumino.worktime.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.ui.map.MapScreen

/** Navigation destinations (type-safe routes). */
@Serializable object MainRoute
@Serializable object SettingsRoute
@Serializable object LocationsRoute
@Serializable data class LocationRoute(val locationId: Long)
@Serializable object LogRoute
/** [slotStartMs] highlights that slot's scan results; 0 highlights the most recent scan. */
@Serializable data class MapRoute(val slotStartMs: Long = 0L)
/** [localDate] is "yyyy-MM-dd". */
@Serializable data class DayRoute(val localDate: String)

/**
 * Pops [entry] only while it is the resumed destination, so a double tap on Back
 * (or a late callback) during a transition cannot pop the screen underneath too.
 */
private fun NavHostController.popFrom(entry: NavBackStackEntry) {
    if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) popBackStack()
}

/** Navigates only from the resumed destination (drops taps during transitions). */
private fun NavHostController.navigateFrom(entry: NavBackStackEntry, route: Any) {
    if (entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) navigate(route)
}

class MainActivity : ComponentActivity() {

    private var permissions by mutableStateOf(PermissionState())

    /** Bumped on every resume so screens can re-read non-observable state (next alarm). */
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissions = PermissionState.read(this)
        setContent {
            val ctx = LocalContext.current
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx)
            else dynamicLightColorScheme(ctx)
            MaterialTheme(colorScheme = colors) {
                val nav = rememberNavController()
                // NavHost's default transitions (fade) and predictive back; the back stack
                // survives rotation and process death.
                NavHost(navController = nav, startDestination = MainRoute) {
                    composable<MainRoute> { entry ->
                        MainScreen(
                            permissions = permissions,
                            refreshKey = resumeTick,
                            onOpenSettings = { nav.navigateFrom(entry, SettingsRoute) },
                            onOpenLocations = { nav.navigateFrom(entry, LocationsRoute) },
                            onOpenMap = { nav.navigateFrom(entry, MapRoute()) },
                            onOpenDay = { nav.navigateFrom(entry, DayRoute(it)) },
                        )
                    }
                    composable<SettingsRoute> { entry ->
                        SettingsScreen(
                            permissions = permissions,
                            onPermissionsChanged = { refreshPermissions() },
                            onOpenLocations = { nav.navigateFrom(entry, LocationsRoute) },
                            onOpenLog = { nav.navigateFrom(entry, LogRoute) },
                            onBack = { nav.popFrom(entry) },
                        )
                    }
                    composable<LocationsRoute> { entry ->
                        LocationsScreen(
                            onOpen = { nav.navigateFrom(entry, LocationRoute(it)) },
                            onBack = { nav.popFrom(entry) },
                        )
                    }
                    composable<LocationRoute> { entry ->
                        LocationScreen(
                            locationId = entry.toRoute<LocationRoute>().locationId,
                            permissions = permissions,
                            onBack = { nav.popFrom(entry) },
                        )
                    }
                    composable<LogRoute> { entry ->
                        LogScreen(onBack = { nav.popFrom(entry) })
                    }
                    composable<MapRoute> { entry ->
                        MapScreen(
                            slotStartMs = entry.toRoute<MapRoute>().slotStartMs,
                            onBack = { nav.popFrom(entry) },
                        )
                    }
                    composable<DayRoute> { entry ->
                        DayScreen(
                            localDate = entry.toRoute<DayRoute>().localDate,
                            onOpenMap = { nav.navigateFrom(entry, MapRoute(it)) },
                            onBack = { nav.popFrom(entry) },
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AlarmScheduler.ensureNextAlarm(this)
        refreshPermissions()
    }

    override fun onResume() {
        super.onResume()
        // The user may be returning from Settings (background location, battery, location toggle).
        refreshPermissions()
        resumeTick++
    }

    private fun refreshPermissions() {
        permissions = PermissionState.read(this)
    }
}
