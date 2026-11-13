package edu.aub.helpagent.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val permissions = ActivityResultContracts.RequestMultiplePermissions()
    private val requestPermissions = registerForActivityResult(permissions) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions.launch(
            buildList {
                add(Manifest.permission.CALL_PHONE); add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.RECORD_AUDIO)
                add(Manifest.permission.READ_PHONE_STATE)
                if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.POST_NOTIFICATIONS); add(Manifest.permission.NEARBY_WIFI_DEVICES) }
            }.toTypedArray()
        )
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFFB71C1C), secondary = Color(0xFF37474F))) {
                Surface {
                    var screen by remember { mutableStateOf(Screen.MAIN) }
                    when (screen) {
                        Screen.MAIN -> MainScreen(vm, onOpenFeasibility = { screen = Screen.FEASIBILITY }, onOpenHelpers = { screen = Screen.HELPERS })
                        Screen.FEASIBILITY -> FeasibilityScreen(vm, onBack = { screen = Screen.MAIN })
                        Screen.HELPERS -> HelperScreen(vm, onBack = { screen = Screen.MAIN })
                    }
                }
            }
        }
    }
}

enum class Screen { MAIN, FEASIBILITY, HELPERS }
