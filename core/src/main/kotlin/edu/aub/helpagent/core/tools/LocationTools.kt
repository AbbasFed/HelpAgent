package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.data.Landmark
import edu.aub.helpagent.core.model.Location
import edu.aub.helpagent.core.model.LocationStatus
import edu.aub.helpagent.core.model.Observation
import edu.aub.helpagent.core.model.ObservationSource
import edu.aub.helpagent.core.model.PendingQuestion
import edu.aub.helpagent.core.model.QuestionKind
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

class GetLocationTool : Tool {
    override val name = ToolNames.GET_LOCATION
    override val description = "Reads GPS. Returns status UNKNOWN when there is no fix; never guesses."
    override val args = emptyList<ArgSpec>()

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val fix = ctx.location.currentFix()
        val now = ctx.clock.now()
        if (fix == null) {
            // Keep any user-reported / resolved location; only mark UNKNOWN if we had nothing.
            ctx.store.update { s ->
                if (s.location.status == LocationStatus.UNKNOWN) s.withJournal(now, "location", "GPS: no fix") else s
            }
            val s = ctx.store.current
            return buildJsonObject {
                put("status", JsonPrimitive(if (s.location.status == LocationStatus.UNKNOWN) "UNKNOWN" else s.location.status.name))
                put("gps", JsonPrimitive("no fix"))
                s.location.label?.let { put("label", JsonPrimitive(it)) }
            }
        }
        ctx.store.update { s ->
            s.copy(
                location = Location(LocationStatus.GPS_FIX, fix.lat, fix.lng, fix.accuracyM, fix.fixAgeS, label = s.location.label, card = ctx.locationCard(fix.lat, fix.lng, fix.accuracyM)),
                observations = s.observations + Observation(
                    ctx.ids.next("obs"), "GPS fix ${"%.5f".format(fix.lat)}, ${"%.5f".format(fix.lng)} (±${fix.accuracyM.toInt()} m)",
                    "location", "${fix.lat},${fix.lng}", ObservationSource.GPS, confirmed = true, timestamp = now,
                ),
            ).withJournal(now, "location", "GPS fix ±${fix.accuracyM.toInt()} m")
        }
        return buildJsonObject {
            put("status", JsonPrimitive("GPS_FIX"))
            put("lat", JsonPrimitive(fix.lat)); put("lng", JsonPrimitive(fix.lng))
            put("accuracyM", JsonPrimitive(fix.accuracyM)); put("fixAgeS", JsonPrimitive(fix.fixAgeS))
        }
    }
}

class RequestLocationTool : Tool {
    override val name = ToolNames.REQUEST_LOCATION
    override val description = "Asks the user where they are (a landmark, street or building). Ends the agent turn."
    override val args = listOf(ArgSpec("prompt", "string", true, "short question to ask the user (max 20 words)"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val prompt = args.str("prompt") ?: "Where are you? Name a nearby landmark or street."
        ctx.store.update { s ->
            s.copy(pendingQuestion = PendingQuestion(QuestionKind.LOCATION, prompt))
                .withJournal(ctx.clock.now(), "ask", prompt)
        }
        ctx.speaker.speak(prompt)
        return ok("asked" to prompt, "waiting_for" to "user")
    }
}

class ResolvePlaceTool : Tool {
    override val name = ToolNames.RESOLVE_PLACE
    override val description = "Looks a landmark/place name up in the offline landmark list. May return 0, 1 or several matches."
    override val args = listOf(ArgSpec("query", "string", true, "the place name as the user said it"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val query = args.requireStr("query")
        val matches = PlaceResolver.resolve(query, ctx.config.landmarks.landmarks)
        val now = ctx.clock.now()
        ctx.store.update { s ->
            val base = s.copy(
                observations = s.observations + Observation(
                    ctx.ids.next("obs"), "user reported location: $query", "location_report", query,
                    ObservationSource.USER, confirmed = false, timestamp = now,
                ),
            )
            when (matches.size) {
                0 -> base.copy(location = base.location.copy(status = LocationStatus.USER_REPORTED, label = query, candidates = emptyList()))
                    .withJournal(now, "location", "no landmark match for '$query'")
                1 -> {
                    val m = matches.first()
                    base.copy(
                        location = Location(LocationStatus.RESOLVED, m.lat, m.lng, null, null, m.id, m.name),
                        pendingQuestion = if (base.pendingQuestion?.kind in setOf(QuestionKind.LOCATION, QuestionKind.PLACE_CLARIFY)) null else base.pendingQuestion,
                    ).withJournal(now, "location", "resolved '$query' -> ${m.name}")
                }
                else -> base.copy(
                    location = base.location.copy(status = LocationStatus.AMBIGUOUS, label = query, candidates = matches.map { it.id }),
                    pendingQuestion = PendingQuestion(
                        QuestionKind.PLACE_CLARIFY,
                        "Which one: " + matches.joinToString(" or ") { "${it.name} in ${it.area}" } + "?",
                        matches.map { it.name + " (" + it.area + ")" },
                    ),
                ).withJournal(now, "location", "ambiguous '$query': " + matches.joinToString { it.name })
            }
        }
        if (matches.size > 1) {
            val q = ctx.store.current.pendingQuestion?.text ?: "Which one?"
            ctx.store.journal("ask", q)
            ctx.speaker.speak(q)
        }
        return buildJsonObject {
            put("status", JsonPrimitive(when (matches.size) { 0 -> "NO_MATCH"; 1 -> "RESOLVED"; else -> "AMBIGUOUS" }))
            put("matches", buildJsonArray {
                matches.forEach { m ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(m.id)); put("name", JsonPrimitive(m.name)); put("area", JsonPrimitive(m.area))
                    })
                }
            })
            if (matches.size > 1) put("asked_user", JsonPrimitive(ctx.store.current.pendingQuestion?.text ?: ""))
        }
    }
}

object PlaceResolver {
    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    private val STOP = setOf("the", "near", "at", "by", "in", "on", "next", "to", "a", "of", "im", "i", "am", "we", "are", "here", "and")

    fun resolve(query: String, landmarks: List<Landmark>): List<Landmark> {
        val q = norm(query)
        if (q.isBlank()) return emptyList()
        // 1. exact name / alias match
        val exact = landmarks.filter { l -> (listOf(l.name) + l.aliases).any { norm(it) == q } }
        if (exact.isNotEmpty()) return exact
        // 2. the query contains a full name/alias (e.g. "I'm near the main gate")
        //    When several names are contained, the longest one wins: "Bliss gate" is the gate, not Bliss Street.
        val contained = landmarks.mapNotNull { l ->
            (listOf(l.name) + l.aliases).map(::norm).filter { it.isNotBlank() && " $q ".contains(" $it ") }.maxOfOrNull { it.length }?.let { l to it }
        }
        if (contained.isNotEmpty()) return contained.maxOf { it.second }.let { longest -> contained.filter { it.second == longest }.map { it.first } }
        // 3. token overlap: all significant query tokens appear in a name/alias
        val qTokens = q.split(" ").filter { it !in STOP && it.length > 1 }
        if (qTokens.isEmpty()) return emptyList()
        val scored = landmarks.map { l ->
            val best = (listOf(l.name) + l.aliases).maxOf { a ->
                val t = norm(a).split(" ").toSet()
                qTokens.count { it in t }
            }
            l to best
        }.filter { it.second > 0 }
        val max = scored.maxOfOrNull { it.second } ?: return emptyList()
        if (max < qTokens.size.coerceAtMost(2)) return emptyList()
        return scored.filter { it.second == max }.map { it.first }
    }
}
