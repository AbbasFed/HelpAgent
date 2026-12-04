package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.policy.PolicyEngine
import edu.aub.helpagent.core.ports.Clock
import edu.aub.helpagent.core.ports.Dialer
import edu.aub.helpagent.core.ports.HelperHub
import edu.aub.helpagent.core.ports.IdGenerator
import edu.aub.helpagent.core.ports.LocationProvider
import edu.aub.helpagent.core.ports.Scheduler
import edu.aub.helpagent.core.ports.SignalMonitor
import edu.aub.helpagent.core.ports.Speaker
import edu.aub.helpagent.core.store.IncidentStore
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Frozen tool names (section 4). */
object ToolNames {
    const val GET_INCIDENT_STATE = "get_incident_state"
    const val GET_ALLOWED_ACTIONS = "get_allowed_actions"
    const val RECORD_OBSERVATION = "record_observation"
    const val UPDATE_TASK = "update_task"
    const val GET_LOCATION = "get_location"
    const val REQUEST_LOCATION = "request_location"
    const val RESOLVE_PLACE = "resolve_place"
    const val FIND_ASSISTANCE_CONTACTS = "find_assistance_contacts"
    const val CALL_DEMO_CONTACT = "call_demo_contact"
    const val REQUEST_CALL_OUTCOME = "request_call_outcome"
    const val SCHEDULE_RETRY = "schedule_retry"
    const val CANCEL_RETRY = "cancel_retry"
    const val SHOW_CARD = "show_card"
    const val START_TIMER = "start_timer"
    const val BUILD_HANDOVER = "build_handover"
    const val SPEAK_HANDOVER = "speak_handover"
    const val CREATE_HELPER_SESSION = "create_helper_session"
    const val ASSIGN_TASK = "assign_task"
    const val REQUEST_MORE_HELPERS = "request_more_helpers"

    /** Tools that hand control to the user: the agent turn ends after one of these. */
    val TERMINAL = setOf(REQUEST_LOCATION, REQUEST_CALL_OUTCOME, CREATE_HELPER_SESSION)
}

/** One argument in a tool schema. Kept minimal: name, type, required, description. */
data class ArgSpec(val name: String, val type: String, val required: Boolean, val description: String, val enum: List<String>? = null)

/** Everything a tool may touch. Deterministic layers only. */
class ToolContext(
    val store: IncidentStore,
    val config: AppConfig,
    val policy: PolicyEngine,
    val clock: Clock,
    val ids: IdGenerator,
    val location: LocationProvider,
    val dialer: Dialer,
    val speaker: Speaker,
    val signal: SignalMonitor,
    val scheduler: Scheduler,
    val helperHub: HelperHub,
    /** Offline map, for street / area / landmark names around a GPS fix. Null: Plus Code and accuracy only. */
    val places: edu.aub.helpagent.core.location.PlaceLookup? = null,
) {
    /** The location card for a fix: map names when the offline map can be read, always the Plus Code. */
    fun locationCard(lat: Double, lng: Double, accuracyM: Double): edu.aub.helpagent.core.location.LocationCard =
        edu.aub.helpagent.core.location.LocationCards.make(places, lat, lng, accuracyM)
}

interface Tool {
    val name: String
    val description: String
    val args: List<ArgSpec>
    suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject
}

class ToolException(message: String) : Exception(message)

fun err(msg: String): JsonObject = buildJsonObject { put("error", JsonPrimitive(msg)) }
fun ok(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject {
    put("ok", JsonPrimitive(true))
    for ((k, v) in pairs) put(k, v.toJson())
}

internal fun Any?.toJson(): kotlinx.serialization.json.JsonElement = when (this) {
    null -> kotlinx.serialization.json.JsonNull
    is kotlinx.serialization.json.JsonElement -> this
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Enum<*> -> JsonPrimitive(this.name)
    is List<*> -> kotlinx.serialization.json.JsonArray(this.map { it.toJson() })
    is Map<*, *> -> JsonObject(this.entries.associate { (k, v) -> k.toString() to v.toJson() })
    else -> JsonPrimitive(this.toString())
}
