package edu.aub.helpagent.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val permissions = ActivityResultContracts.RequestMultiplePermissions()
    private val requestPermissions = registerForActivityResult(permissions) { }

    override fun onResume() { super.onResume(); edu.aub.helpagent.platform.WakeWordService.setAppVisible(true); vm.graph.preloadModel(); vm.graph.gps.start() }
    override fun onPause() { edu.aub.helpagent.platform.WakeWordService.setAppVisible(false); vm.graph.gps.stop(); super.onPause() }
    override fun onStop() { vm.graph.releaseModelIfIdle(); super.onStop() }

    /** The long-press "Start now" shortcut on the app icon. */
    private fun handleShortcut(intent: android.content.Intent?) {
        if (intent?.action == ACTION_START_INCIDENT) edu.aub.helpagent.platform.QuickStart.startOrResume(applicationContext, callNow = true)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleShortcut(intent)
        if (edu.aub.helpagent.BuildConfig.DEBUG) edu.aub.helpagent.platform.DebugCommands.handle(vm.graph, intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions.launch(
            buildList {
                add(Manifest.permission.CALL_PHONE); add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.RECORD_AUDIO)
                add(Manifest.permission.READ_PHONE_STATE); add(Manifest.permission.READ_CALL_LOG)
                add(Manifest.permission.SEND_SMS); add(Manifest.permission.RECEIVE_SMS); add(Manifest.permission.READ_PHONE_NUMBERS)
                if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.POST_NOTIFICATIONS); add(Manifest.permission.NEARBY_WIFI_DEVICES) }
            }.toTypedArray()
        )
        handleShortcut(intent)
        // Listening for "Help me, agent" can only be (re)started while the app is open, e.g. after a reboot.
        if (vm.graph.settings.wakeWord) edu.aub.helpagent.platform.WakeWordService.start(applicationContext)
        // Debug builds only: `--es bench <file>` runs the on-device prompt bench (see LlmBench).
        if (edu.aub.helpagent.BuildConfig.DEBUG) {
            intent?.getStringExtra("bench")?.let { edu.aub.helpagent.llm.LlmBench.run(applicationContext, it) }
            edu.aub.helpagent.platform.DebugCommands.handle(vm.graph, intent)
        }
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Palette.Red, secondary = Palette.Grey, background = Color.White, surface = Color.White,
                    onBackground = Palette.Ink, onSurface = Palette.Ink,
                ),
            ) {
                Surface {
                    var screen by remember { mutableStateOf(Screen.MAIN) }
                    var settingsReturn by remember { mutableStateOf(Screen.MAIN) }
                    val openSettings: () -> Unit = {
                        settingsReturn = screen
                        screen = Screen.SETTINGS
                    }
                    var guideTopic by remember { mutableStateOf("") }
                    var libraryFromIncident by remember { mutableStateOf(false) }
                    val openGuide: (String) -> Unit = { id -> vm.openGuide(id); guideTopic = id; screen = Screen.GUIDE }
                    // Debug builds: `--es guide <topic>` opens a guide directly (for testing from adb).
                    val debugGuide by edu.aub.helpagent.platform.DebugCommands.guide.collectAsState()
                    androidx.compose.runtime.LaunchedEffect(debugGuide) { debugGuide?.let { openGuide(it); edu.aub.helpagent.platform.DebugCommands.guide.value = null } }
                    // "They told me to do CPR": the agent asks for the CPR guide; it opens once the steps have been said.
                    val incident by vm.state.collectAsState()
                    var guideShownAt by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(vm.state.value.guideRequest?.at ?: 0L) }
                    androidx.compose.runtime.LaunchedEffect(incident.guideRequest) {
                        val request = incident.guideRequest ?: return@LaunchedEffect
                        if (request.at <= guideShownAt || incident.phase.isClosed) return@LaunchedEffect
                        guideShownAt = request.at
                        kotlinx.coroutines.withTimeoutOrNull(2_000) { vm.speaking.first { it } }
                        vm.speaking.first { !it }
                        openGuide(request.topicId)
                    }
                    BackHandler(enabled = screen != Screen.MAIN) {
                        screen = when (screen) {
                            Screen.SETTINGS -> settingsReturn
                            Screen.DEBUG, Screen.FEASIBILITY -> Screen.SETTINGS
                            else -> Screen.MAIN
                        }
                    }
                    when (screen) {
                        Screen.MAIN -> MainScreen(
                            vm,
                            onOpenSettings = openSettings,
                            onOpenHelpers = { screen = Screen.HELPERS },
                            onOpenMap = { screen = Screen.MAP },
                            onOpenGuide = openGuide,
                            onOpenChat = { screen = Screen.CHAT },
                            onOpenAnimations = { fromIncident ->
                                libraryFromIncident = fromIncident
                                screen = Screen.ANIMATIONS
                            },
                        )
                        Screen.ANIMATIONS -> AnimationLibraryScreen(libraryFromIncident, onClose = { screen = Screen.MAIN })
                        Screen.CHAT -> ChatScreen(
                            vm, onBack = { screen = Screen.MAIN }, onOpenGuide = openGuide, onOpenSettings = openSettings,
                        )
                        Screen.GUIDE -> GuideScreen(vm, guideTopic, onClose = { screen = Screen.MAIN })
                        Screen.SETTINGS -> SettingsScreen(
                            vm, onBack = { screen = settingsReturn },
                            onOpenFeasibility = { screen = Screen.FEASIBILITY }, onOpenDebug = { screen = Screen.DEBUG },
                        )
                        Screen.DEBUG -> DebugScreen(vm, onBack = { screen = Screen.SETTINGS })
                        Screen.FEASIBILITY -> FeasibilityScreen(vm, onBack = { screen = Screen.SETTINGS })
                        Screen.HELPERS -> HelperScreen(vm, onBack = { screen = Screen.MAIN })
                        Screen.MAP -> MapScreen(vm, onBack = { screen = Screen.MAIN })
                    }
                }
            }
        }
    }
}

enum class Screen { MAIN, SETTINGS, DEBUG, FEASIBILITY, HELPERS, GUIDE, CHAT, MAP, ANIMATIONS }

const val ACTION_START_INCIDENT = "edu.aub.helpagent.START_INCIDENT"
