package edu.aub.helpagent.platform

import android.content.Intent
import android.util.Log
import edu.aub.helpagent.AppGraph
import edu.aub.helpagent.core.events.Event
import kotlinx.coroutines.launch

/**
 * Debug builds only: drive the app from adb so the on-device agent can be tested without tapping.
 *   adb shell am start -n edu.aub.helpagent/.ui.MainActivity --ez nogps true --ez nosignal true --ez start true
 *   adb shell am start -n edu.aub.helpagent/.ui.MainActivity --es say "I am at the main gate"
 * Every journal entry is mirrored to logcat (tag HelpAgentJournal).
 */
object DebugCommands {
    @Volatile private var mirroring = false
    /** A guide topic to open on screen; consumed by the activity. */
    val guide = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    fun handle(graph: AppGraph, intent: Intent?) {
        intent ?: return
        mirrorJournal(graph)
        if (intent.hasExtra("nogps")) DebugToggles.simulateNoGps = intent.getBooleanExtra("nogps", false)
        if (intent.hasExtra("nosignal")) {
            DebugToggles.simulateNoSignal = intent.getBooleanExtra("nosignal", false)
            graph.coordinator.submit(Event.SignalChanged(!DebugToggles.simulateNoSignal))
        }
        intent.getStringExtra("mode")?.let { m ->
            graph.settingsRepo.update { it.copy(agentMode = edu.aub.helpagent.core.data.AgentMode.valueOf(m)) }
            graph.rebuild()
        }
        if (intent.getBooleanExtra("start", false)) graph.coordinator.startIncident(callNow = true)
        // "RESULT|minutes", e.g. "ACCEPTED|" or "ACCEPTED|7": the same as the call-result card's buttons.
        intent.getStringExtra("outcome")?.let { o ->
            graph.store.current.activeCall?.let { call ->
                graph.coordinator.submit(Event.CallOutcome(call.id, edu.aub.helpagent.core.model.AttemptResult.valueOf(o.substringBefore("|")), o.substringAfter("|", "").toIntOrNull()))
            }
        }
        intent.getStringExtra("button")?.let { graph.coordinator.submit(Event.Button(edu.aub.helpagent.core.events.ButtonKind.valueOf(it))) }
        // "number|text": replays an incoming helper text without the radio.
        intent.getStringExtra("sms_in")?.let { graph.helperHub.sms.onIncoming(it.substringBefore("|"), it.substringAfter("|")) }
        intent.getStringExtra("tool")?.let { t -> graph.scope.launch { graph.executor.run(edu.aub.helpagent.core.tools.ToolCall(t.substringBefore("|"), kotlinx.serialization.json.Json.parseToJsonElement(t.substringAfter("|", "{}")) as kotlinx.serialization.json.JsonObject)) } }
        intent.getStringExtra("guide")?.let { guide.value = it }
        intent.getStringExtra("photo")?.let { graph.coordinator.submit(Event.UserPhoto(it)) }
        intent.getStringExtra("say")?.let { graph.coordinator.submit(Event.UserSpeech(it)) }
    }

    private fun mirrorJournal(graph: AppGraph) {
        if (mirroring) return
        mirroring = true
        graph.scope.launch {
            var seen = graph.store.current.journal.size
            var incident = graph.store.current.incidentId
            graph.store.state.collect { s ->
                if (s.incidentId != incident) { incident = s.incidentId; seen = 0 }
                s.journal.drop(seen).forEach { Log.i("HelpAgentJournal", "[${it.type}] ${it.text}") }
                seen = s.journal.size
            }
        }
    }
}
