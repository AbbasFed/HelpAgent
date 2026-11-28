package edu.aub.helpagent.core.store

import edu.aub.helpagent.core.data.ConfigJson
import edu.aub.helpagent.core.model.IncidentState

/**
 * How an incident is written to and read back from storage (the app keeps it as one JSON row in
 * SQLite). Kept in core so the exact format is covered by the JVM tests.
 */
object IncidentCodec {
    fun encode(state: IncidentState): String = ConfigJson.json.encodeToString(IncidentState.serializer(), state)

    /** Unreadable data (cut-off write, older incompatible format) gives null: the app starts fresh instead of crashing. */
    fun decode(json: String?): IncidentState? =
        json?.let { runCatching { ConfigJson.json.decodeFromString(IncidentState.serializer(), it) }.getOrNull() }
}
