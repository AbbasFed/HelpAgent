package edu.aub.helpagent

import android.content.Context
import edu.aub.helpagent.core.agent.GuidedAgent
import edu.aub.helpagent.core.agent.JsonlStepLogger
import edu.aub.helpagent.core.agent.MemoryStepLogger
import edu.aub.helpagent.core.agent.PromptBuilder
import edu.aub.helpagent.core.coordinator.Controller
import edu.aub.helpagent.core.coordinator.IncidentCoordinator
import edu.aub.helpagent.core.data.AgentMode
import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.data.ConfigJson
import edu.aub.helpagent.core.data.ConfigLoader
import edu.aub.helpagent.core.data.Settings
import edu.aub.helpagent.core.policy.PolicyEngine
import edu.aub.helpagent.core.ports.SystemClock
import edu.aub.helpagent.core.ports.UuidIdGenerator
import edu.aub.helpagent.core.store.IncidentStore
import edu.aub.helpagent.core.tools.ActionValidator
import edu.aub.helpagent.core.tools.ToolContext
import edu.aub.helpagent.core.tools.ToolExecutor
import edu.aub.helpagent.core.tools.ToolRegistry
import edu.aub.helpagent.helpers.AndroidHelperHub
import edu.aub.helpagent.llm.MediaPipeLlmClient
import edu.aub.helpagent.platform.AndroidDialer
import edu.aub.helpagent.platform.AndroidLocationProvider
import edu.aub.helpagent.platform.AndroidScheduler
import edu.aub.helpagent.platform.AndroidSignalMonitor
import edu.aub.helpagent.platform.AndroidSpeaker
import edu.aub.helpagent.platform.SqlitePersistence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Settings persisted in SharedPreferences; defaults come from core's settings.json. */
class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** Shipped defaults (placeholder test numbers); the UI warns while they are unchanged. */
    val defaults: Settings = ConfigJson.json.decodeFromString(Settings.serializer(), ConfigLoader.resource(ConfigLoader.SETTINGS))
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings

    private fun load(): Settings = prefs.getString("json", null)
        ?.let { runCatching { ConfigJson.json.decodeFromString(Settings.serializer(), it) }.getOrNull() } ?: defaults

    fun update(f: (Settings) -> Settings) {
        val next = f(_settings.value)
        prefs.edit().putString("json", ConfigJson.json.encodeToString(Settings.serializer(), next)).apply()
        _settings.value = next
    }
}

/** Hand-wired dependency graph (no DI framework). One instance per process. */
class AppGraph private constructor(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settingsRepo = SettingsRepository(context)
    val settings: Settings get() = settingsRepo.settings.value

    /** Config is rebuilt lazily when settings change (allow-list, mode). */
    val config: AppConfig get() = ConfigLoader.fromResources(settings)

    val clock = SystemClock()
    val ids = UuidIdGenerator()
    val persistence = SqlitePersistence(context)
    val store = IncidentStore(persistence, clock, ids)
    /**
     * Set by the first screen of this process. Android can recreate the screen (for example on return from
     * the phone's call screen) without restarting the app; restoring again then would say "Resuming where we
     * left off" over whatever was being said.
     */
    val restoreChecked = java.util.concurrent.atomic.AtomicBoolean(false)
    val speaker = AndroidSpeaker(context) { settings.voice }
    val location = AndroidLocationProvider(context)
    val dialer = AndroidDialer(context, { settings.allowedNumbers }, { config.policy }, speaker)
    val signal = AndroidSignalMonitor(context)
    /** Follows the GPS while the app is on screen (started and stopped by the activity). */
    val gps by lazy { edu.aub.helpagent.platform.GpsWatcher(context, { store.current.incidentId }, onFix = ::updateHere) { coordinator.submit(it) } }
    /** Street, area and landmark names from the offline map (read on the phone, no network). */
    val places = edu.aub.helpagent.platform.MapPlaceLookup(context)
    private val _here = MutableStateFlow<edu.aub.helpagent.core.location.LocationCard?>(null)
    /** Where the phone is right now, kept ready while the app is open so it is known before anyone calls. */
    val here: StateFlow<edu.aub.helpagent.core.location.LocationCard?> = _here

    private fun updateHere(lat: Double, lng: Double, accuracyM: Double) {
        val old = _here.value
        val moved = old?.let { edu.aub.helpagent.core.location.PlaceTalk.distanceAndDirection(it.lat, it.lng, lat, lng).first } ?: Int.MAX_VALUE
        if (old != null && accuracyM >= old.accuracyM * 0.8 - 2 && moved < maxOf(25.0, accuracyM)) return
        scope.launch(Dispatchers.IO) { _here.value = edu.aub.helpagent.core.location.LocationCards.make(places, lat, lng, accuracyM) }
    }
    val scheduler = AndroidScheduler(context)
    val helperHub = AndroidHelperHub(context, { coordinator }, { settings.ownNumber.ifBlank { lineNumber() } }, { config.policy }, { store.current })

    /** The SIM's own number when the phone knows it (many SIMs do not store it). */
    private fun lineNumber(): String = runCatching {
        @Suppress("DEPRECATION", "MissingPermission")
        (context.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager).line1Number ?: ""
    }.getOrDefault("")

    // Everything below depends on config; it is rebuilt when settings change via rebuild().
    @Volatile var policy = PolicyEngine(config); private set
    @Volatile var registry: ToolRegistry; private set
    @Volatile var handover: edu.aub.helpagent.core.tools.HandoverSession; private set
    @Volatile var ctx: ToolContext; private set
    @Volatile var executor: ToolExecutor; private set
    @Volatile var prompts: PromptBuilder; private set

    val memoryLog = MemoryStepLogger()
    val stepLogFile = File(context.filesDir, "logs/agent-steps.jsonl")
    val stepLogger = JsonlStepLogger(stepLogFile, memoryLog)

    @Volatile var llm: MediaPipeLlmClient? = null
        private set

    private val _draft = MutableStateFlow("")
    /** The assistant's reply while it is still being written. */
    val draft: StateFlow<String> = _draft
    /** True when the free-conversation model (text + photos) is in use. */
    @Volatile var conversational = false
        private set

    @Volatile private var controller: Controller
    val coordinator: IncidentCoordinator

    init {
        val (r, h) = ToolRegistry.standard(config, speaker)
        registry = r; handover = h
        ctx = ToolContext(store, config, policy, clock, ids, location, dialer, speaker, signal, scheduler, helperHub, places)
        executor = ToolExecutor(registry, ActionValidator(registry), ctx)
        prompts = PromptBuilder(config, registry)
        controller = buildController()
        coordinator = IncidentCoordinator({ ctx }, { executor }, { handover }) { controller }
        coordinator.start(scope)
        edu.aub.helpagent.platform.CallWatcher(context, store, scope) { coordinator.submit(it) }.start()
    }

    /**
     * Both modes run the guided agent (fixed guidance, explain first). In AI mode a model is
     * attached so it can suggest a topic for sentences the word matcher does not know and
     * describe photos; nothing it produces is acted on without the user confirming.
     */
    private fun buildController(): Controller = when (settings.agentMode) {
        AgentMode.BASELINE -> { conversational = false; GuidedAgent(null, executor, ctx, stepLogger) }
        AgentMode.LLM -> {
            // The larger model is preferred. Measured on the phone on 30 sentences the word matcher
            // does not know: Gemma 3n suggested the right topic 27 times and never for a neutral
            // sentence; Gemma 1B was right 11 times and suggested topics for "his name is Sami".
            // When only the small model is on the phone it is used as a fallback (text only, no photos),
            // so phones without room for Gemma 3n still get suggestions. Every suggestion is still
            // confirmed by the user before any steps are said.
            val chat = settings.chatModelPath
            val small = settings.modelPath
            val (path, vision) = when {
                File(chat).exists() -> chat to true
                File(small).exists() -> small to false
                else -> null to false
            }
            if (path == null) {
                conversational = false
                GuidedAgent(null, executor, ctx, stepLogger)
            } else {
                val client = llm?.takeIf { it.id.endsWith(File(path).name) }
                    ?: MediaPipeLlmClient(context, path, maxTokens = 1024, vision = vision).also { llm?.close(); llm = it }
                // Loaded when the app is on screen (preloadModel), not here: this graph is also built in the
                // background (voice wake-up, helper texts), and a model of several GB there gets the whole app
                // killed by Android for memory, listener included. It also loads on first use.
                conversational = vision
                GuidedAgent(client, executor, ctx, stepLogger, vision = vision)
            }
        }
    }

    /** Call after settings change. Store, scheduler and coordinator keep running. */
    fun rebuild() {
        val cfg = config
        policy = PolicyEngine(cfg)
        val (r, h) = ToolRegistry.standard(cfg, speaker)
        registry = r; handover = h
        ctx = ToolContext(store, cfg, policy, clock, ids, location, dialer, speaker, signal, scheduler, helperHub, places)
        executor = ToolExecutor(registry, ActionValidator(registry), ctx)
        prompts = PromptBuilder(cfg, registry)
        controller = buildController()
    }

    /** Called when the app comes on screen: load the model now so the first answer is not delayed. */
    fun preloadModel() { llm?.let { c -> scope.launch { runCatching { c.ensureLoaded() } } } }

    /**
     * The app left the screen with no incident under way and voice listening on: free the model's memory so
     * Android does not kill the listener for it. Never during an incident (the dialer covers the app on every call).
     */
    fun releaseModelIfIdle() {
        if (!settings.wakeWord || edu.aub.helpagent.platform.QuickStart.inProgress(this)) return
        llm?.let { c -> scope.launch { runCatching { c.release() } } }
    }

    val controllerId: String get() = controller.id

    companion object {
        @Volatile private var instance: AppGraph? = null
        /** The graph if this process already built it (no side effects). */
        fun peek(): AppGraph? = instance
        fun get(context: Context): AppGraph = instance ?: synchronized(this) {
            instance ?: AppGraph(context.applicationContext).also { instance = it }
        }
    }
}
