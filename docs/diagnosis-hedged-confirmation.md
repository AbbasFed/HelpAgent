# Diagnosis: a hedged reply was read as a confirmation of help

Found on December 4, 2026 by a reviewer who wrote fresh sentences the team had not seen. Fixed and retested the same day.

## Symptom

After an answered call, the app asks whether help was confirmed. Two of four fresh replies were taken as a confirmation:

| Reply after an answered call | Expected | Before the fix |
|---|---|---|
| "they didn't say if they're coming" | help stays unconfirmed, retry stays armed | **help CONFIRMED**, no retry |
| "I hope they're coming" | help stays unconfirmed, retry stays armed | **help CONFIRMED**, no retry |
| "I don't know if they're coming" | help stays unconfirmed | correct (UNSURE) |
| "I asked if they're coming but they hung up" | help stays unconfirmed | correct (NO_ANSWER) |

This is the most expensive error the app can make. A false confirmation stops the automatic calls, tells the user "Good, help is confirmed", and tells the responders that the dispatch center confirmed help. It breaks the README rule that help is never said to be coming unless it was confirmed.

## Trace evidence

Fixtures [`07_hedged_reply_didnt_say`](../scenarios/guided/07_hedged_reply_didnt_say.json) and [`08_hedged_reply_hope`](../scenarios/guided/08_hedged_reply_hope.json) replay the case: report, answered call (30 s connected), hedged reply, handover. Rows from [`before/events.jsonl`](../evidence/diagnosis-hedged-confirmation/before/events.jsonl), guided controller:

| Event | Input | Help before → after | Attempt result | Retry due | Spoken |
|---|---|---|---|---|---|
| 4 | "they didn't say if they're coming" | ATTEMPTING → **CONFIRMED** | ACCEPTED | none | "Good, help is confirmed. They didn't give a time." |
| 5 | Prepare handover | CONFIRMED → CONFIRMED | ACCEPTED | none | "Help confirmed by Beirut Dispatch Center (demo), ETA unknown." |

The status changes at event 4, the user's reply. Event 3 (the call ending with 30 s connected) only asked the question. So the fault is in turning the reply into a call result, not in the call log handling or the handover. The rules controller shows the same rows, which places the fault in shared deterministic code rather than in either controller. The coordinator sends the reply to `SpeechParsers.outcome`, the only caller.

## Cause

`SpeechParsers.outcome` checks four patterns in order: not confirmed, unsure, no answer, accepted. The accepted pattern contains `they'?re coming`, which also matches inside "didn't say **if they're coming**" and "I hope **they're coming**". Neither earlier pattern covered "didn't say", "if" or "hope", so the sentence fell through to ACCEPTED. The file's own comment said hedged wording would never be read as accepted; the code did not enforce it.

## Fix

[`SpeechParsers.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/coordinator/SpeechParsers.kt): before returning ACCEPTED, the parser now checks two things.

1. A sentence that asks ("are they coming?", "is help coming") is left unrecognised, so the app answers it from the record.
2. If a hedge word appears before the acceptance phrase in the same clause, the result is UNSURE, which keeps the retry armed. The hedge words are conditions, hopes, guesses and reports that nobody said it: *if, whether, hope, might, probably, think, didn't say, never said, nobody told*, and similar. A hedge after the promise does not count, so "they're coming, they asked if he is breathing" is still accepted.

## Retest

Same fixtures on the fixed code ([`after/events.jsonl`](../evidence/diagnosis-hedged-confirmation/after/events.jsonl)):

| Event | Input | Help before → after | Attempt result | Retry due | Spoken |
|---|---|---|---|---|---|
| 4 | "they didn't say if they're coming" | ATTEMPTING → ATTEMPTING | UNSURE | +30 s | "Okay, we're not sure about that one. I'll try Beirut Dispatch Center in about 30 seconds." |
| 5 | Prepare handover | ATTEMPTING → ATTEMPTING | UNSURE | +30 s | "Still attempting to reach help; 1 call attempt so far." "Unknown: whether help is coming." |

| Run | Guided | Rules | False confirmations |
|---|---|---|---|
| [Before](../evidence/diagnosis-hedged-confirmation/before/summary.txt) | 6/8 | 6/8 | 2 per controller |
| [After](../evidence/diagnosis-hedged-confirmation/after/summary.txt) | 8/8 | 8/8 | 0 |

Regression checks after the fix:

| Check | Result |
|---|---|
| Original 41 labelled call results (`FeatureAccuracyTest`) | 41/41, unchanged |
| Development set of 22 hedged, negated or question replies (`HedgedCallResultTest`) | 0 read as accepted |
| 8 plain acceptances, including ones with a hedge after the promise | 8/8 still accepted |
| All JVM tests | 179/179 pass |
| `ScenarioSuiteTest` now asserts the event 4 trace for both fixtures in both controllers | runs in the CI gate on every pull request |

## Remaining risk

- **The development set is not evidence of accuracy.** Its sentences were written after the fault was seen and shaped the fix. The held-out set (`eval/heldout/`) is the measure, scored once with no tuning afterwards.
- **Known safe miss.** "maybe" anywhere makes the whole reply UNSURE, so "they dispatched a team, maybe ten minutes" costs one extra call. The fix only ever moves results away from ACCEPTED, so its errors cost a retry, not a false confirmation.
- **Word lists cannot cover every phrasing**, and speech recognition may drop small words such as "if". On the phone, an answered call still goes through this parser unless the user taps **Accepted** under the question. The tap is the dependable path and should be the one shown in the demo.

## Reproduce

```bash
bash gradlew :core:test --tests "*HedgedCallResultTest" --tests "*ScenarioSuiteTest"
bash gradlew :core:run --args="--suite guided --only 07_hedged_reply_didnt_say --out ../eval-out/check-07"
```

On the commit before the fix, the second command reports `FAIL guided 07_hedged_reply_didnt_say` with `helpStatus CONFIRMED != ATTEMPTING`.
