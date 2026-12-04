package edu.aub.helpagent.core.handover

import edu.aub.helpagent.core.data.AppConfig
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.IncidentState
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.ObservationSource
import edu.aub.helpagent.core.model.TaskStatus
import kotlinx.serialization.Serializable

@Serializable
data class HandoverSection(val id: String, val title: String, val lines: List<String>, val detail: List<String> = emptyList()) {
    /** What is read aloud. The title is only a label: every line says what it is about by itself. */
    fun spoken(moreDetail: Boolean): String =
        (lines + (if (moreDetail) detail else emptyList())).joinToString(" ")
}

@Serializable
data class HandoverReport(val builtAt: Long, val sections: List<HandoverSection>) {
    fun section(id: String?): HandoverSection? = if (id == null) null else sections.firstOrNull { it.id == id }
    fun fullText(moreDetail: Boolean = false): String = sections.joinToString("\n") { it.spoken(moreDetail) }
}

/**
 * Template-driven handover (M4). Pure function of the incident record. Strict wording:
 * "verified" only for confirmed observations / user-confirmed actions, "reported" otherwise.
 * Unknowns are listed as unknown; nothing is inferred.
 */
class HandoverBuilder(private val config: AppConfig) {

    fun build(s: IncidentState, now: Long): HandoverReport {
        val sections = mutableListOf<HandoverSection>()
        val elapsedMin = ((now - s.startedAt) / 60000L).toInt()

        // 1. What happened
        // The first description is stored as the "report" field (older records: no field).
        val firstUser = s.observations.firstOrNull { it.source == ObservationSource.USER && (it.field == null || it.field == REPORT) }
        sections += HandoverSection(
            "summary", "What happened",
            listOf(
                "Incident started ${ago(now, s.startedAt)}, " + when (elapsedMin) { 0 -> "less than a minute ago."; 1 -> "about 1 minute ago."; else -> "about $elapsedMin minutes ago." },
                firstUser?.let { "First report: ${it.text} (${wording(it.confirmed)})." } ?: "No description of the event was recorded.",
            ),
            detail = s.journal.filter { it.type in setOf("observation", "call", "card") }.takeLast(8).map { "${clock(it.timestamp)}: ${it.text}" },
        )

        // 2. Location
        val loc = s.location
        val locLine = when (loc.status) {
            LocationStatus.GPS_FIX -> loc.card?.let { "Location verified by GPS: ${it.text()}" }
                ?: "Location verified by GPS: ${fmt(loc.lat)}, ${fmt(loc.lng)}, accuracy ${loc.accuracyM?.toInt() ?: "?"} meters."
            LocationStatus.RESOLVED -> "Location reported by the user and matched to ${loc.label ?: loc.placeId}."
            LocationStatus.USER_REPORTED -> "Location reported by the user as '${loc.label}', not matched to a known place."
            LocationStatus.AMBIGUOUS -> "Location unclear: user said '${loc.label}', which matches several places."
            LocationStatus.UNKNOWN -> "Location unknown."
        }
        val noteLine = loc.userNote?.takeIf { loc.status != LocationStatus.USER_REPORTED || it != loc.label }?.let { "The user says: $it (reported)." }
        sections += HandoverSection("location", "Location", listOfNotNull(locLine, noteLine))

        // 3. Latest observations with times (the first report was already said above; not repeated)
        // Changes made through "Something changed" are read in their own section, not here as well.
        val allObs = s.observations.filter { it.source != ObservationSource.GPS && it !== firstUser && it.field != "change" }
        val obs = allObs.takeLast(6)
        sections += HandoverSection(
            "observations", "Latest observations",
            if (obs.isEmpty()) listOf("No other observations recorded.")
            else obs.map { o -> "At ${clock(o.timestamp)}: ${o.field?.takeIf { it != REPORT }?.let { f -> "$f ${o.value ?: o.text}" } ?: o.text} (${wording(o.confirmed)} by ${o.source.name.lowercase()})." },
            detail = allObs.dropLast(6).takeLast(6).map { o -> "At ${clock(o.timestamp)}: ${o.text} (${wording(o.confirmed)})." },
        )

        // 4. Confirmed actions (DONE = confirmed by user/helper) and open tasks
        val done = s.tasks.filter { it.status == TaskStatus.DONE }
        val open = s.tasks.filter { it.status != TaskStatus.DONE }
        sections += HandoverSection(
            "actions", "Actions",
            buildList {
                // Helpers are named, never identified by their phone number.
                fun who(id: String?) = when (id) { null, "user" -> "the user"; else -> s.helpers.firstOrNull { it.id == id }?.name?.let { if (it.startsWith("Helper ")) "helper ${it.removePrefix("Helper ")}" else "helper $it" } ?: "a helper" }
                if (done.isEmpty()) add("No actions were confirmed as done.")
                else add("Confirmed done: " + done.joinToString(", ") { "${it.title} at ${clock(it.updatedAt)} by ${who(it.assignee)}" } + ".")
                if (open.isNotEmpty()) add("Not confirmed: " + open.joinToString(", ") { "${it.title} (${it.status.name.lowercase().replace('_', ' ')})" } + ".")
                // Which first-aid steps the helper looked at. Shown is not the same as done, and is said so.
                val guides = s.journal.filter { it.type == "guide" }.map { it.text }.distinct()
                if (guides.isNotEmpty()) add("First-aid steps shown on the phone (not confirmed as done): " + guides.joinToString(", ") + ".")
            },
        )

        // 5. Changes over time: fields reported more than once
        // (the "change" field holds what the user reported through "Something changed": each one is a change by itself)
        val reported = s.observations.filter { it.field == "change" }.map { "Change at ${clock(it.timestamp)}: ${it.value ?: it.text} (reported by user)." }
        val changes = reported + s.observations.filter { it.field != null && it.field != "change" }.groupBy { it.field!! }.filter { it.value.size > 1 }
            .map { (f, list) -> "$f changed: " + list.joinToString(" then ") { "${it.value ?: it.text} at ${clock(it.timestamp)}" } + "." }
        sections += HandoverSection("changes", "Changes", if (changes.isEmpty()) listOf("No changes recorded.") else changes)

        // 6. Help status + ETA
        val contactName = s.confirmedContactId?.let { id -> config.directory.contacts.firstOrNull { it.id == id }?.name }
        val helpLine = when (s.helpStatus) {
            HelpStatus.CONFIRMED -> "Help confirmed by ${contactName ?: "a contact"}" +
                (s.etaMin?.let { ", reported ETA $it minutes" } ?: ", ETA unknown") + "."
            HelpStatus.REACHED_NOT_CONFIRMED -> "A contact was reached but did not confirm help."
            HelpStatus.PENDING_NO_SIGNAL -> "No cellular signal; help request pending."
            HelpStatus.ATTEMPTING -> "Still attempting to reach help; ${s.contactAttempts.size} call attempt${if (s.contactAttempts.size == 1) "" else "s"} so far."
            HelpStatus.NOT_STARTED -> "No help has been requested yet."
        }
        sections += HandoverSection(
            "help", "Help status", listOf(helpLine),
            detail = s.contactAttempts.map { a ->
                val n = config.directory.contacts.firstOrNull { it.id == a.contactId }?.name ?: a.contactId
                "${clock(a.startedAt)}: called $n, result ${a.result.name.lowercase().replace('_', ' ')}."
            },
        )

        // 6b. What the person on the call told the user to do
        if (s.dispatcherInstructions.isNotEmpty()) sections += HandoverSection(
            "instructions", "Instructions from the call",
            listOf("On the call they were told to: " + s.dispatcherInstructions.joinToString("; ") { it.replaceFirstChar(Char::lowercase) } + "."),
        )

        // 7. Unknowns
        val unknowns = buildList {
            if (loc.status == LocationStatus.UNKNOWN) add("exact location")
            if (s.helpStatus != HelpStatus.CONFIRMED) add("whether help is coming")
            if (s.helpStatus == HelpStatus.CONFIRMED && s.etaMin == null) add("ETA")
            if (s.observations.none { it.source == ObservationSource.USER }) add("what happened to the person")
            if (s.tasks.any { it.status == TaskStatus.UNKNOWN }) add("status of " + s.tasks.filter { it.status == TaskStatus.UNKNOWN }.joinToString { it.title })
        }
        sections += HandoverSection("unknowns", "Unknowns", if (unknowns.isEmpty()) listOf("Nothing marked unknown.") else listOf("Unknown: " + unknowns.joinToString(", ") + "."))

        return HandoverReport(now, sections)
    }

    private fun wording(confirmed: Boolean) = if (confirmed) "verified" else "reported"
    private fun fmt(d: Double?) = d?.let { "%.4f".format(it) } ?: "?"
    private fun ago(now: Long, ts: Long): String = "at ${clock(ts)}"

    companion object {
        private const val REPORT = "report"

        fun clock(ts: Long): String {
            val z = java.time.Instant.ofEpochMilli(ts).atZone(java.time.ZoneId.systemDefault())
            return "%02d:%02d".format(z.hour, z.minute)
        }
    }
}
