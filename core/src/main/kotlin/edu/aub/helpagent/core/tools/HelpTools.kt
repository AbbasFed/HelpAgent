package edu.aub.helpagent.core.tools

import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.ContactAttempt
import edu.aub.helpagent.core.model.HelpStatus
import edu.aub.helpagent.core.model.PendingQuestion
import edu.aub.helpagent.core.model.QuestionKind
import edu.aub.helpagent.core.model.RetryPlan
import edu.aub.helpagent.core.policy.PolicyEngine
import edu.aub.helpagent.core.ports.DialResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

class FindAssistanceContactsTool : Tool {
    override val name = ToolNames.FIND_ASSISTANCE_CONTACTS
    override val description = "Lists eligible contacts from the offline directory, best first (DISPATCH > AMBULANCE_SERVICE > HOSPITAL, nearest first)."
    override val args = listOf(
        ArgSpec("need", "string", true, "short description of what is needed, e.g. 'ambulance'"),
        ArgSpec("location", "string", false, "ignored; the stored location is used"),
    )

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val s = ctx.store.current
        val contacts = ctx.policy.eligibleContacts(s, args.str("need"))
        return buildJsonObject {
            put("contacts", buildJsonArray {
                contacts.forEach { c ->
                    add(buildJsonObject {
                        put("contact_id", JsonPrimitive(c.id)); put("name", JsonPrimitive(c.name))
                        put("type", JsonPrimitive(c.type.name)); put("area", JsonPrimitive(c.area))
                        if (s.location.lat != null && s.location.lng != null) {
                            put("distance_km", JsonPrimitive("%.1f".format(PolicyEngine.distanceKm(s.location.lat, s.location.lng, c.lat, c.lng))))
                        }
                        put("failed_before", JsonPrimitive(s.failuresFor(c.id)))
                    })
                }
            })
            if (contacts.isEmpty()) put("note", JsonPrimitive("no eligible contacts left"))
        }
    }
}

class CallDemoContactTool : Tool {
    override val name = ToolNames.CALL_DEMO_CONTACT
    override val description = "Dials a contact from the directory (test numbers only). Returns INITIATED; the outcome is unknown until request_call_outcome."
    override val args = listOf(ArgSpec("contact_id", "string", true, "contact_id from find_assistance_contacts"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val contactId = args.requireStr("contact_id")
        val contact = ctx.config.directory.contacts.firstOrNull { it.id == contactId }
            ?: throw ToolException("unknown contact $contactId")
        val s = ctx.store.current
        if (s.activeCall != null) throw ToolException("a call is already active (${s.activeCall!!.id}); ask for its outcome first")
        if (!ctx.policy.canCall(s)) throw ToolException("calling not allowed now: " + reasonNoCall(ctx, s))
        val number = ctx.config.settings.numberFor(contact)
            ?: throw ToolException("refused to dial: no test number configured for slot '${contact.slot}'")
        when (val v = NumberSafety.check(number, ctx.config.settings.allowedNumbers, ctx.config.policy)) {
            is NumberSafety.Verdict.Rejected -> throw ToolException("refused to dial: ${v.reason}")
            NumberSafety.Verdict.Allowed -> Unit
        }
        val now = ctx.clock.now()
        val attempt = ContactAttempt(
            id = ctx.ids.next("att"),
            contactId = contactId,
            startedAt = now,
            dialedNumber = NumberSafety.normalize(number),
        )
        // Cancel any pending retry: a call is being placed right now.
        ctx.scheduler.cancelRetry()
        ctx.store.update {
            it.copy(
                contactAttempts = it.contactAttempts + attempt,
                helpStatus = if (it.helpStatus == HelpStatus.CONFIRMED) it.helpStatus else HelpStatus.ATTEMPTING,
                retry = null,
            ).withJournal(now, "call", "calling ${contact.name} ($number)")
        }
        // Shown, not spoken. Found on the phone: cutting the speech to say "I'm calling X now" meant the
        // first-aid steps for the first description were never heard, and the call itself cut the
        // announcement after "I'm". The dialer lets the current sentence finish, then calls.
        ctx.store.update { it.copy(lastSpoken = "Calling ${contact.name.removeSuffix(" (demo)")} now.") }
        return when (val r = ctx.dialer.dial(number)) {
            DialResult.Initiated -> buildJsonObject {
                put("result", JsonPrimitive("INITIATED")); put("attempt_id", JsonPrimitive(attempt.id))
                put("contact", JsonPrimitive(contact.name))
                put("next", JsonPrimitive("call request_call_outcome with this attempt_id"))
            }
            is DialResult.Failed -> {
                // The phone refused to dial: nobody was called, so no call is recorded (it must
                // never appear as "no answer" in the summary) and the user is told.
                ctx.store.update { st ->
                    st.copy(contactAttempts = st.contactAttempts.filterNot { it.id == attempt.id }, helpStatus = s.helpStatus)
                        .withJournal(ctx.clock.now(), "call", "call not placed: ${r.reason}")
                }
                ctx.speaker.speak(notPlaced(contact.name))
                buildJsonObject { put("result", JsonPrimitive("FAILED")); put("reason", JsonPrimitive(r.reason)) }
            }
        }
    }

    companion object {
        fun notPlaced(contactName: String) =
            "I couldn't place the call to ${contactName.removeSuffix(" (demo)")}, so nobody was called. Check the phone numbers in Settings."
    }

    private fun reasonNoCall(ctx: ToolContext, s: edu.aub.helpagent.core.model.IncidentState): String = when {
        s.helpStatus == HelpStatus.CONFIRMED -> "help already confirmed"
        !s.signalAvailable -> "no cellular signal"
        ctx.policy.limitReached(s) -> "max attempts reached"
        else -> "phase ${s.phase}"
    }
}

class RequestCallOutcomeTool : Tool {
    override val name = ToolNames.REQUEST_CALL_OUTCOME
    override val description = "Asks the user how the call went (4 buttons + voice). The only way an attempt gets a result. Ends the agent turn."
    override val args = listOf(ArgSpec("attempt_id", "string", true, "attempt id returned by call_demo_contact"))

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val attemptId = args.requireStr("attempt_id")
        val s = ctx.store.current
        val attempt = s.contactAttempts.firstOrNull { it.id == attemptId } ?: throw ToolException("unknown attempt $attemptId")
        if (!attempt.isActive) return buildJsonObject {
            put("result", JsonPrimitive(attempt.result.name)); attempt.etaMin?.let { put("eta_min", JsonPrimitive(it)) }
        }
        val contact = ctx.config.directory.contacts.firstOrNull { it.id == attempt.contactId }?.name ?: attempt.contactId
        val q = "How did the call with ${contact.removeSuffix(" (demo)")} go?"
        ctx.store.update {
            it.copy(pendingQuestion = PendingQuestion(QuestionKind.CALL_OUTCOME, q, OUTCOME_OPTIONS))
                .withJournal(ctx.clock.now(), "ask", q)
        }
        // Shown, not said: the call is ringing or connected now, and nothing is spoken over it. The question is
        // said when the phone reports the call ended (IncidentCoordinator.handleCallEnded).
        return ok("asked" to q, "waiting_for" to "user", "attempt_id" to attemptId)
    }

    companion object {
        val OUTCOME_OPTIONS = listOf("No answer", "Accepted", "Reached, not confirmed", "Not sure")
    }
}

class ScheduleRetryTool : Tool {
    override val name = ToolNames.SCHEDULE_RETRY
    override val description = "Schedules an automatic retry call. Policy decides eligibility; after_s is clamped to policy."
    override val args = listOf(
        ArgSpec("after_s", "integer", false, "seconds until retry (policy default 30)"),
        ArgSpec("contact_id", "string", false, "contact to retry; default = next eligible contact"),
    )

    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        val s = ctx.store.current
        when (val d = ctx.policy.retryEligibility(s)) {
            is PolicyEngine.RetryDecision.NotEligible -> throw ToolException("retry not eligible: ${d.reason}")
            PolicyEngine.RetryDecision.Eligible -> Unit
        }
        val after = (args.int("after_s") ?: ctx.config.policy.retry.afterS).coerceIn(5, 600)
        val contact = ctx.policy.nextContact(s, args.str("contact_id")) ?: throw ToolException("no eligible contact")
        val due = ctx.clock.now() + after * 1000L
        ctx.scheduler.scheduleRetry(due, contact.id)
        ctx.store.update {
            it.copy(retry = RetryPlan(due, contact.id)).withJournal(ctx.clock.now(), "retry", "retry ${contact.name} in ${after}s")
        }
        return ok("due_in_s" to after, "contact_id" to contact.id, "contact" to contact.name)
    }
}

class CancelRetryTool : Tool {
    override val name = ToolNames.CANCEL_RETRY
    override val description = "Cancels the pending retry."
    override val args = emptyList<ArgSpec>()
    override suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject {
        ctx.scheduler.cancelRetry()
        ctx.store.update { it.copy(retry = null).withJournal(ctx.clock.now(), "retry", "retry cancelled") }
        return ok()
    }
}
