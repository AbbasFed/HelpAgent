package edu.aub.helpagent.core.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Models for the editable JSON asset files (directory, landmarks, cards, policy, settings). */

@Serializable
enum class ContactType { DISPATCH, AMBULANCE_SERVICE, HOSPITAL }

@Serializable
data class Contact(
    val id: String,
    val name: String,
    val type: ContactType,
    /** Slot name resolved through Settings.testNumbers (e.g. "test1"). Never a real dispatch number. */
    val slot: String,
    val lat: Double,
    val lng: Double,
    val area: String,
)

@Serializable
data class Directory(val contacts: List<Contact>)

@Serializable
data class Landmark(
    val id: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    val lat: Double,
    val lng: Double,
    val area: String,
)

@Serializable
data class Landmarks(val landmarks: List<Landmark>)

@Serializable
data class TimerSpec(val id: String, val label: String, val durationS: Int)

@Serializable
data class Card(
    val id: String,
    val title: String,
    val text: String,
    val timerId: String? = null,
    /** Short title of the task the user can confirm as done after seeing this card. */
    val taskTitle: String? = null,
    /** How the assistant says this step out loud: one natural sentence or two, not the card read as an article. */
    val say: String? = null,
    /** The task is a job for a bystander, not the user (who stays with the person). */
    val forHelpers: Boolean = false,
) {
    val spoken: String get() = say ?: body
    /** The card text without the "PLACEHOLDER – to be reviewed." marker (which is shown as a tag, not read out). */
    val body: String get() = text.replace(Regex("^ *PLACEHOLDER *[–-] *to be reviewed[.]? *", RegexOption.IGNORE_CASE), "")
    val isPlaceholder: Boolean get() = body != text
}

@Serializable
data class Cards(
    val notice: String = "",
    val cards: List<Card>,
    val timers: List<TimerSpec>,
    /** Fixed first-aid guidance, in priority order. The only first-aid wording the app says. */
    val guidance: List<edu.aub.helpagent.core.guidance.GuidanceTopic> = emptyList(),
    /** The guided checks: which question decides which guidance applies. Null: no checks, guidance by words only. */
    val checks: edu.aub.helpagent.core.guidance.CheckFlow? = null,
    /** Conditions with no first-aid topic: one honest fixed line instead of a guess. */
    val noTopic: edu.aub.helpagent.core.guidance.NoTopic? = null,
) {
    fun topic(id: String) = guidance.firstOrNull { it.id == id }
    fun card(id: String): Card? = cards.firstOrNull { it.id == id }
    fun timer(id: String): TimerSpec? = timers.firstOrNull { it.id == id }
}

@Serializable
data class RetryPolicy(
    val afterS: Int = 30,
    /** Most calls per incident. Null (the default) = no limit: the app keeps trying until help is confirmed or the user stops it. */
    val maxAttemptsTotal: Int? = null,
    val maxFailuresPerContact: Int = 2,
)

@Serializable
data class CardRule(val trigger: String, val cardId: String)

@Serializable
data class Policy(
    val retry: RetryPolicy = RetryPolicy(),
    val contactPreference: List<ContactType> = listOf(ContactType.DISPATCH, ContactType.AMBULANCE_SERVICE, ContactType.HOSPITAL),
    val cardRules: List<CardRule> = emptyList(),
    val blockedNumbers: List<String> = emptyList(),
    val shortCodeMaxDigits: Int = 6,
    val maxAgentStepsPerEvent: Int = 6,
    val defaultHelpersWanted: Int = 2,
    val helperHeartbeatTimeoutS: Int = 60,
) {
    fun cardFor(trigger: String): String? = cardRules.firstOrNull { it.trigger == trigger }?.cardId
}

/** User-editable settings. The allow-list lives here (the owner's test phone numbers). */
@Serializable
data class Settings(
    /** slot -> the owner's test phone number. Directory contacts reference slots. */
    val testNumbers: Map<String, String> = emptyMap(),
    val agentMode: AgentMode = AgentMode.LLM,
    val modelPath: String = "/data/local/tmp/llm/gemma3-1b-it-int4.task",
    /** This phone's own number, so helpers can text it (shown in the "text JOIN" code). */
    val ownNumber: String = "",
    /** Larger text + photo model for free conversation (Gemma 3n class). Used when the file exists. */
    val chatModelPath: String = "/data/local/tmp/llm/gemma-3n-E2B-it-int4.task",
    /**
     * The agent places calls by itself: the first call after the description, the retries, and the call when the
     * signal returns. Off = it only calls when the user presses Call help or asks it to call.
     */
    val automaticCalls: Boolean = true,
    /** Ask what happened before calling anyone. The Call help button always calls at once. */
    val explainFirst: Boolean = true,
    /** Name of the speech voice chosen by the user; empty = best offline voice on the phone. */
    val voice: String = "",
    /** Listen for "Help me, agent" while the app is closed (off by default; costs battery). */
    val wakeWord: Boolean = false,
) {
    /** The allow-list: every configured test number. */
    val allowedNumbers: List<String> get() = testNumbers.values.filter { it.isNotBlank() }
    fun numberFor(contact: Contact): String? = testNumbers[contact.slot]?.takeIf { it.isNotBlank() }
}

@Serializable
enum class AgentMode { LLM, BASELINE }

/** All static configuration bundled together so tools and policy get one object. */
data class AppConfig(
    val directory: Directory,
    val landmarks: Landmarks,
    val cards: Cards,
    val policy: Policy,
    val settings: Settings,
)

object ConfigJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
        isLenient = true
    }

    fun parseConfig(directory: String, landmarks: String, cards: String, policy: String, settings: String): AppConfig =
        AppConfig(
            directory = json.decodeFromString(Directory.serializer(), directory),
            landmarks = json.decodeFromString(Landmarks.serializer(), landmarks),
            cards = json.decodeFromString(Cards.serializer(), cards),
            policy = json.decodeFromString(Policy.serializer(), policy),
            settings = json.decodeFromString(Settings.serializer(), settings),
        )
}
