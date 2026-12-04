package edu.aub.helpagent.core

import edu.aub.helpagent.core.coordinator.SpeechParsers
import edu.aub.helpagent.core.model.AttemptResult
import edu.aub.helpagent.core.model.AttemptResult.ACCEPTED
import edu.aub.helpagent.core.model.AttemptResult.NO_ANSWER
import edu.aub.helpagent.core.model.AttemptResult.REACHED_NOT_CONFIRMED
import edu.aub.helpagent.core.model.AttemptResult.UNSURE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression set for the false confirmation found in the December 4 review (see
 * docs/diagnosis-hedged-confirmation.md). "They didn't say if they're coming" and "I hope they're
 * coming" were read as ACCEPTED, which stops the retries and tells the responders that help was
 * confirmed.
 *
 * This is a DEVELOPMENT set: these sentences were written after the fault was seen and were used to
 * shape the fix. They show the fix works on the cases it was built for. They are not evidence of
 * accuracy on new wording; that comes from the held-out set in eval/heldout, scored once.
 */
class HedgedCallResultTest {

    /** Hedged, conditional, reported or negated wording: never ACCEPTED. The exact non-accepted result is also pinned. */
    private val hedged: List<Pair<String, AttemptResult?>> = listOf(
        // the two review cases
        "they didn't say if they're coming" to UNSURE,
        "I hope they're coming" to UNSURE,
        "I hope, they're coming" to UNSURE,
        "They didn't say, they're coming" to UNSURE,
        // the same fault with other hedge words before the acceptance phrase
        "I don't know if they're coming" to UNSURE,
        "they didn't tell me whether they're sending someone" to UNSURE,
        "hopefully they are on the way" to UNSURE,
        "they might be coming" to null, // no acceptance phrase at all: the app re-asks
        "they may send someone" to null, // no acceptance phrase: re-asked
        "they're probably on their way" to UNSURE,
        "I think they're coming" to UNSURE,
        "I guess help is coming" to UNSURE,
        "I wish they were coming" to null,
        "they never said they're coming" to UNSURE,
        "nobody told me they're coming" to UNSURE,
        "they're supposed to be on their way" to UNSURE,
        "perhaps they will send an ambulance" to UNSURE,
        "it's unclear whether help is coming" to UNSURE,
        // a question is not an answer: left unrecognised so the app answers it from the record
        "are they coming?" to null,
        "will they send someone" to null,
        "is help coming" to null,
        // these already worked and must keep working
        "I asked if they're coming but they hung up" to NO_ANSWER,
        "not sure if they are coming" to UNSURE,
        "they said they can't send anyone" to REACHED_NOT_CONFIRMED,
    )

    /** Plain acceptances, including ones with a hedge word AFTER the promise, must still be ACCEPTED. */
    private val accepted = listOf(
        "they said they're coming",
        "they are on their way, ten minutes",
        "an ambulance is on its way",
        "they confirmed, they'll be here in 8 minutes",
        "yes they are sending someone",
        "they will send an ambulance to the main gate",
        "they're coming, they asked if he is breathing",
        "help is coming, I hope it's quick",
    )

    /**
     * Known safe misses, kept visible on purpose: "maybe" anywhere in the sentence makes the whole
     * answer UNSURE, so a real acceptance followed by an uncertain time is retried instead of accepted.
     * Costs one extra call; never a false confirmation.
     */
    private val safeMisses: List<Pair<String, AttemptResult>> = listOf(
        "they dispatched a team, maybe ten minutes" to UNSURE,
    )

    @Test
    fun `known safe misses stay on the safe side`() {
        for ((text, expected) in safeMisses) assertEquals(expected, SpeechParsers.outcome(text), "\"$text\"")
    }

    @Test
    fun `hedged or reported wording is never read as accepted`() {
        val wrong = hedged.filter { (text, _) -> SpeechParsers.outcome(text) == ACCEPTED }.map { it.first }
        assertTrue(wrong.isEmpty(), "read as ACCEPTED: $wrong")
        for ((text, expected) in hedged) assertEquals(expected, SpeechParsers.outcome(text), "\"$text\"")
    }

    @Test
    fun `plain acceptances are still accepted`() {
        val missed = accepted.filter { SpeechParsers.outcome(it) != ACCEPTED }
        assertTrue(missed.isEmpty(), "no longer ACCEPTED: ${missed.map { it to SpeechParsers.outcome(it) }}")
    }

    @Test
    fun `an arrival time is only taken from an accepted sentence`() {
        // The coordinator reads the ETA only when the result is ACCEPTED, so a hedged time never reaches the record.
        assertEquals(UNSURE, SpeechParsers.outcome("they might be here in 10 minutes"))
        assertEquals(ACCEPTED, SpeechParsers.outcome("they'll be here in 10 minutes"))
        assertEquals(10, SpeechParsers.etaMinutes("they'll be here in 10 minutes"))
    }
}
