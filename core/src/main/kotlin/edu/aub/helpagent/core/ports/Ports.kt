package edu.aub.helpagent.core.ports

import edu.aub.helpagent.core.model.IncidentState

/**
 * Ports = the only places where `core` touches the outside world.
 * Android implementations live in :app, fakes live in core tests.
 */

interface Clock {
    /** Epoch millis. */
    fun now(): Long
}

class SystemClock : Clock {
    override fun now(): Long = System.currentTimeMillis()
}

data class LocationFix(val lat: Double, val lng: Double, val accuracyM: Double, val fixAgeS: Long)

interface LocationProvider {
    /** Returns the last known / current fix, or null when there is none (no GPS, permission denied, simulated). */
    suspend fun currentFix(): LocationFix?
}

sealed class DialResult {
    data object Initiated : DialResult()
    data class Failed(val reason: String) : DialResult()
}

interface Dialer {
    /** Places a call. Number has already passed the allow-list check in the tool; the dialer may re-check. */
    fun dial(number: String): DialResult
}

interface Speaker {
    fun speak(text: String)
    fun stop()
    /** True while a sentence is being read aloud (a guide step, an answer). A due retry waits for it to finish. */
    fun isSpeaking(): Boolean = false
}

interface SignalMonitor {
    fun cellularAvailable(): Boolean
}

/** Fires events back into the coordinator when due. Must survive LLM stalls (runs outside the agent). */
interface Scheduler {
    fun scheduleRetry(dueAtMillis: Long, contactId: String?)
    fun cancelRetry()
    fun scheduleTimer(timerId: String, endsAtMillis: Long)
    fun cancelTimer(timerId: String)
    fun cancelAll()
}

interface Persistence {
    fun load(): IncidentState?
    fun save(state: IncidentState)
    fun clear()
}

class InMemoryPersistence : Persistence {
    private var snapshot: IncidentState? = null
    override fun load(): IncidentState? = snapshot
    override fun save(state: IncidentState) { snapshot = state }
    override fun clear() { snapshot = null }
}

interface IdGenerator { fun next(prefix: String): String }

class CounterIdGenerator : IdGenerator {
    private val counters = mutableMapOf<String, Int>()
    override fun next(prefix: String): String = "$prefix-${counters.merge(prefix, 1, Int::plus)}"
}

class UuidIdGenerator : IdGenerator {
    override fun next(prefix: String): String = prefix + "-" + java.util.UUID.randomUUID().toString().take(8)
}
