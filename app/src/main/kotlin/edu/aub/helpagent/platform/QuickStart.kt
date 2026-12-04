package edu.aub.helpagent.platform

import android.content.Context
import edu.aub.helpagent.AppGraph

/**
 * Starting an incident without going through the home screen: the "Help me, agent" phrase and the
 * long-press "Start now" shortcut. An incident that is already running is never wiped: it is
 * resumed instead. The shortcut calls for help at once, like the Start incident button; the wake phrase
 * calls nobody until the user has said what happened (a false wake must not ring anyone).
 */
object QuickStart {
    /** An incident untouched for this long is treated as finished and a new one is started. */
    private const val STALE_MS = 2 * 60 * 60 * 1000L

    /**
     * An incident is under way: not handed over, and something really happened in it recently. Only
     * real activity counts (reports, calls, tasks, helpers); the app reopening or the signal coming back
     * also write to the record, and would otherwise keep an old incident "running" forever.
     */
    fun inProgress(graph: AppGraph): Boolean {
        val s = graph.store.current
        if (s.phase.isClosed || !s.hasStarted) return false
        val last = listOfNotNull(
            s.startedAt,
            s.observations.maxOfOrNull { it.timestamp },
            s.contactAttempts.maxOfOrNull { it.endedAt ?: it.startedAt },
            s.tasks.maxOfOrNull { it.updatedAt },
            s.helpers.maxOfOrNull { it.lastHeartbeat },
        ).max()
        return graph.clock.now() - last < STALE_MS
    }

    /** Returns true when a new incident was started, false when a running one was kept. */
    fun startOrResume(context: Context, callNow: Boolean = false): Boolean {
        val graph = AppGraph.get(context)
        val running = inProgress(graph)
        // Keeps timers and retries alive; may be refused while the app is in the background, which is fine.
        runCatching { IncidentService.ensureRunning(context) }
        if (running) return false
        graph.coordinator.startIncident(callNow = callNow)
        return true
    }
}
