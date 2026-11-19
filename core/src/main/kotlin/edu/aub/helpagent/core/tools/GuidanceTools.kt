package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.model.TimerState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Guidance = fixed cards from cards.json. The agent only picks a card id; it never writes
 * instructions. Showing a card creates a SUGGESTED task but never completes one (invariant).
 */
class ShowCardTool : Tool {
    override val name = ToolNames.SHOW_CARD
    override val description = "Shows a fixed guidance card by id (from the card list). Does not complete any task."
    override val args = listOf(ArgSpec("card_id", "string", true, "one of the known card ids"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val id = args.requireStr("card_id")
        val card = ctx.config.cards.card(id) ?: throw ToolException("unknown card_id '$id'; known: " + ctx.config.cards.cards.joinToString { it.id })
        val now = ctx.clock.now()
        ctx.store.update { s ->
            var next = s.copy(activeCardId = card.id).withJournal(now, "card", "showed card '${card.title}'")
            val taskTitle = card.taskTitle
            if (taskTitle != null && s.tasks.none { it.cardId == card.id && it.status != TaskStatus.DONE }) {
                next = next.addTask(ctx.ids.next("task"), taskTitle, now, "card:${card.id}", card.id)
            }
            next
        }
        ctx.speaker.speak(card.title + ". " + card.body)
        return buildJsonObject {
            put("ok", JsonPrimitive(true)); put("card_id", JsonPrimitive(card.id)); put("title", JsonPrimitive(card.title))
            card.timerId?.let { put("timer_id", JsonPrimitive(it)) }
            put("note", JsonPrimitive("card shown; task is SUGGESTED until the user confirms"))
        }
    }
}

class StartTimerTool : Tool {
    override val name = ToolNames.START_TIMER
    override val description = "Starts a named timer; duration comes from the card list, never from the caller."
    override val args = listOf(ArgSpec("timer_id", "string", true, "timer id from the card list"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val id = args.requireStr("timer_id")
        if (args.containsKey("duration_s") || args.containsKey("after_s")) {
            throw ToolException("timer durations are fixed by cards.json; do not pass a duration")
        }
        val spec = ctx.config.cards.timer(id) ?: throw ToolException("unknown timer_id '$id'; known: " + ctx.config.cards.timers.joinToString { it.id })
        val now = ctx.clock.now()
        val endsAt = now + spec.durationS * 1000L
        ctx.scheduler.scheduleTimer(spec.id, endsAt)
        ctx.store.update { s ->
            s.copy(timers = s.timers.filter { it.timerId != spec.id } + TimerState(spec.id, spec.label, now, spec.durationS, endsAt))
                .withJournal(now, "timer", "started ${spec.label} (${spec.durationS}s)")
        }
        return ok("timer_id" to spec.id, "duration_s" to spec.durationS, "label" to spec.label)
    }
}
