package us.alumino.worktime.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import us.alumino.worktime.schedule.AlarmScheduler

enum class Screen { MAIN, LOCATIONS, LOCATION, LOG, DAY }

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
                var screen by rememberSaveable { mutableStateOf(Screen.MAIN) }
                // localDate ("yyyy-MM-dd") shown by Screen.DAY.
                var selectedDate by rememberSaveable { mutableStateOf<String?>(null) }
                // Location edited by Screen.LOCATION.
                var selectedLocationId by rememberSaveable { mutableStateOf<Long?>(null) }
                BackHandler(enabled = screen != Screen.MAIN) {
                    screen = if (screen == Screen.LOCATION) Screen.LOCATIONS else Screen.MAIN
                }
                when (screen) {
                    Screen.MAIN -> MainScreen(
                        permissions = permissions,
                        refreshKey = resumeTick,
                        onPermissionsChanged = { refreshPermissions() },
                        onNavigate = { screen = it },
                        onOpenDay = {
                            selectedDate = it
                            screen = Screen.DAY
                        },
                    )
                    Screen.LOCATIONS -> LocationsScreen(
                        onOpen = {
                            selectedLocationId = it
                            screen = Screen.LOCATION
                        },
                        onBack = { screen = Screen.MAIN },
                    )
                    Screen.LOCATION -> {
                        val id = selectedLocationId
                        if (id == null) {
                            LaunchedEffect(Unit) { screen = Screen.LOCATIONS }
                        } else {
                            LocationScreen(
                                locationId = id,
                                permissions = permissions,
                                onBack = { screen = Screen.LOCATIONS },
                            )
                        }
                    }
                    Screen.LOG -> LogScreen(onBack = { screen = Screen.MAIN })
                    Screen.DAY -> {
                        val date = selectedDate
                        if (date == null) {
                            LaunchedEffect(Unit) { screen = Screen.MAIN }
                        } else {
                            DayScreen(localDate = date, onBack = { screen = Screen.MAIN })
                        }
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
