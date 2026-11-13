package edu.aub.helpagent.core.store

import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.ports.Clock
import edu.aub.helpagent.core.ports.IdGenerator
import edu.aub.helpagent.core.ports.Persistence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single source of truth for the incident. Every mutation goes through [update] and is persisted
 * synchronously so the record survives process death.
 */
class IncidentStore(
    private val persistence: Persistence,
    private val clock: Clock,
    private val ids: IdGenerator,
) {
    private val _state = MutableStateFlow(persistence.load() ?: newIncident())
    val state: StateFlow<IncidentState> = _state.asStateFlow()
    val current: IncidentState get() = _state.value

    /** True when the loaded state came from persistence (process restart mid-incident). */
    val restored: Boolean = persistence.load() != null

    private fun newIncident(): IncidentState =
        IncidentState(incidentId = ids.next("inc"), startedAt = clock.now())

    @Synchronized
    fun update(f: (IncidentState) -> IncidentState): IncidentState {
        val next = f(_state.value)
        _state.value = next
        persistence.save(next)
        return next
    }

    fun journal(type: String, text: String) {
        update { it.withJournal(clock.now(), type, text) }
    }

    /** Starts a brand new incident (drops the old one). */
    @Synchronized
    fun reset(goal: String? = null) {
        persistence.clear()
        val fresh = newIncident().let { if (goal != null) it.copy(goal = goal) else it }
        _state.value = fresh
        persistence.save(fresh)
    }
}
