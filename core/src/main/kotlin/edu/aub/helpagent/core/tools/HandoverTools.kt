package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.handover.HandoverBuilder
import edu.aub.helpagent.core.handover.HandoverReader
import edu.aub.helpagent.core.handover.HandoverReport
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/** Shared by both handover tools: the latest report and the reader that speaks it. */
class HandoverSession(private val builder: HandoverBuilder, val reader: HandoverReader) {
    var latest: HandoverReport? = null
        private set

    fun rebuild(ctx: ToolContext): HandoverReport {
        val r = builder.build(ctx.store.current, ctx.clock.now())
        latest = r
        return r
    }
}

class BuildHandoverTool(private val session: HandoverSession) : Tool {
    override val name = ToolNames.BUILD_HANDOVER
    override val description = "Builds the structured handover report from the incident record (template, not free text)."
    override val args = emptyList<ArgSpec>()

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val r = session.rebuild(ctx)
        ctx.store.journal("handover", "handover report built")
        return buildJsonObject {
            put("ok", JsonPrimitive(true))
            put("sections", buildJsonArray { r.sections.forEach { add(JsonPrimitive(it.id)) } })
            put("preview", JsonPrimitive(r.sections.joinToString(" ") { it.lines.first() }.take(300)))
        }
    }
}

class SpeakHandoverTool(private val session: HandoverSession) : Tool {
    override val name = ToolNames.SPEAK_HANDOVER
    override val description = "Speaks the handover (all sections, or one section by id). Builds it first if needed."
    override val args = listOf(ArgSpec("section", "string", false, "summary | location | observations | actions | changes | help | unknowns"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val report = session.rebuild(ctx)
        val section = args.str("section")
        if (section != null && report.section(section) == null) {
            throw ToolException("unknown section '$section'; known: " + report.sections.joinToString { it.id })
        }
        session.reader.load(report, section)
        val spoken = if (section != null) session.reader.speakNext() ?: "" else session.reader.speakAll()
        ctx.store.update { it.copy(lastSpoken = spoken.take(200)).withJournal(ctx.clock.now(), "handover", "spoke handover" + (section?.let { " ($it)" } ?: "")).withJournal(ctx.clock.now(), "say", spoken) }
        return buildJsonObject { put("ok", JsonPrimitive(true)); put("spoken_chars", JsonPrimitive(spoken.length)) }
    }
}
