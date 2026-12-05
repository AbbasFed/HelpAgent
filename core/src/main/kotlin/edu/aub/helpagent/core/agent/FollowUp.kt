package edu.aub.helpagent.core.agent

import edu.aub.helpagent.core.guidance.GuidanceTopic

/**
 * After a guide has been given, what the person says next is usually about THAT situation, not a new one:
 * "he's better", "what now?", "there's no help, it's just me", "the ambulance is here". The decision model
 * rightly reads these as "not a new case"; this answers them from the incident record (which guides were given,
 * whether a call was made) with fixed text that follows the guides. Nothing here is generated.
 *
 * Scope, on purpose: the description, a few yes/no checks, the steps until help arrives, then these updates
 * and a clear wrap-up. It is not an open-ended chat.
 */
object FollowUp {
    enum class Kind { ARRIVED, WORSE, BETTER, ALONE, NEXT }

    private val ARRIVED = listOf("ambulance is here", "ambulance arrived", "ambulance came", "paramedics are here", "paramedics arrived",
        "help is here", "help arrived", "help came", "they arrived", "they are here", "they're here", "doctor is here", "responders are here")
    private val WORSE = listOf("worse", "not better", "isnt better", "isn't better", "no better", "not improving", "still not breathing",
        "still not responding", "still unconscious", "turning blue", "getting weaker")
    private val BETTER = listOf("better", "breathing now", "is breathing", "started breathing", "breathing again", "breathes again",
        "woke up", "waking up", "awake now", "is awake", "opened his eyes", "opened her eyes", "opened their eyes", "is talking",
        "talking now", "came to", "coming round", "coming around", "okay now", "ok now", "fine now", "alright now", "all right now",
        "moving now", "responding now", "conscious now", "it came out", "came out", "stopped shaking", "stopped bleeding", "calmer")
    private val ALONE = listOf("no help", "nobody", "no one", "noone", "alone", "by myself", "on my own", "reliant on you",
        "only you", "no ambulance", "cant call", "can't call", "cannot call", "no signal", "no one is coming", "nobody is coming")
    private val NEXT = listOf("what should i do", "what do i do", "what can i do", "what do we do", "what should we do", "what now",
        "now what", "what next", "whats next", "what's next", "what is next", "whats now", "what's now", "what else", "anything else", "then what", "and now", "next step", "help me", "how do i help", "how can i help")

    private fun norm(text: String) = " " + text.lowercase().replace('’', '\'').replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim() + " "
    private fun String.hasAny(ps: List<String>) = ps.any { " $it " in this }

    /** Whole replies that only mean "go on" (after a list of several emergencies: "tell me next"). */
    private val GO_ON = setOf("next", "next one", "ok next", "okay next", "done", "its done", "it's done", "done next", "ok done", "okay done", "finished")

    fun kind(text: String): Kind? {
        val t = norm(text)
        return when {
            t.trim() in GO_ON -> Kind.NEXT
            t.hasAny(ARRIVED) -> Kind.ARRIVED
            t.hasAny(WORSE) -> Kind.WORSE
            t.hasAny(BETTER) -> Kind.BETTER
            t.hasAny(ALONE) -> Kind.ALONE
            t.hasAny(NEXT) -> Kind.NEXT
            else -> null
        }
    }

    /**
     * Several emergencies were listed, most urgent first, and [next] is the first one not yet given. "Better" or
     * "next" moves on to it; worse, alone or arrived are answered as usual. [more]: another one comes after it.
     */
    fun nextInPlan(kind: Kind, next: GuidanceTopic, more: Boolean): String? = when (kind) {
        Kind.BETTER, Kind.NEXT -> ((if (kind == Kind.BETTER) "That's good. " else "") + "Next, ${next.title.lowercase()}: ${next.say} " +
            (if (more) "Tell me \"next\" when that is done." else "Tell me when that is done, or if anything changes.")).replace(Regex("\\s+"), " ").trim()
        else -> null
    }

    private val REVIVED = setOf("not_breathing", "unresponsive", "drowning")

    /** Said when the situation is under control, so the person knows the app has done its part. */
    const val CLOSE = "This case is handled for now. Stay with them until help takes over and tell me if anything changes. " +
        "For a different person or a new emergency, tap End incident and start a new one, so the steps and the report stay clear."

    /**
     * [given]: guides given in this incident, oldest first (the last is the current one).
     * [mayMentionCall]: no call has been made and the app has not already told them about the Call help button.
     */
    fun reply(kind: Kind, given: List<GuidanceTopic>, mayMentionCall: Boolean): String {
        val current = given.lastOrNull()
        val ids = given.map { it.id }.toSet()
        val neck = "head_neck" in ids
        val call = if (mayMentionCall) " If you can, tap Call help once so someone is on the way." else ""
        val watch = "Tell me at once if anything changes."
        return when (kind) {
            Kind.ARRIVED -> "Good. Tell them what happened and what you did. The summary for them is ready in the app. " +
                "When they have taken over, tap End incident. For a new emergency, start a new one."
            Kind.WORSE -> "Stay with them. Check now: do they respond, and are they breathing normally? " +
                "If they are not breathing, start chest compressions: push hard and fast in the centre of the chest, about two pushes every second.$call $watch"
            Kind.BETTER -> when {
                ids.any { it in REVIVED } -> "That's good, you're doing the right thing. If they're breathing but not awake, " +
                    (if (neck) "keep them still on their back with the head and neck in line. Only roll them onto their side if they vomit, keeping the head in line with the body. "
                    else "roll them onto their side and tilt the head back a little so they can breathe. ") +
                    "If they're awake, keep them still and calm. Keep watching their breathing: if it stops, start chest compressions again. " +
                    "They still need to be checked by a doctor. $CLOSE"
                current?.id == "choking" -> "That's good. Stay with them and watch their breathing. Even if it came out, they should be checked by a doctor, " +
                    "especially after thrusts to the belly. $CLOSE"
                else -> "That's good, you're doing the right thing. Stay with them and keep them comfortable" +
                    (if (neck) ", with their head and neck still" else "") +
                    ". Keep watching how they breathe and how alert they are. They should still be checked by a doctor. $CLOSE"
            }
            Kind.ALONE -> "I'm staying with you, and you're doing the right thing.$call" +
                (current?.let { " Keep going: ${it.say}" } ?: " Tell me what you see.")
            Kind.NEXT -> (current?.let { "Keep going: ${it.say} You can open the steps on the screen to go one action at a time." } ?: "Tell me what you see.") +
                "$call $watch"
        }.replace(Regex("\\s+"), " ").trim()
    }
}
