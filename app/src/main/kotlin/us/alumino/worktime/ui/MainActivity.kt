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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import us.alumino.worktime.schedule.AlarmScheduler

enum class Screen { MAIN, PICKER, LOG }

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
                BackHandler(enabled = screen != Screen.MAIN) { screen = Screen.MAIN }
                when (screen) {
                    Screen.MAIN -> MainScreen(
                        permissions = permissions,
                        refreshKey = resumeTick,
                        onPermissionsChanged = { refreshPermissions() },
                        onNavigate = { screen = it },
                    )
                    Screen.PICKER -> PickerScreen(
                        permissions = permissions,
                        onBack = { screen = Screen.MAIN },
                    )
                    Screen.LOG -> LogScreen(onBack = { screen = Screen.MAIN })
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
