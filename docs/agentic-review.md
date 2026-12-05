# HelpAgent agentic review

HelpAgent helps a bystander record what happened, coordinate help using configured test contacts, and hand over the incident record. The course evaluation uses synthetic incidents and consenting test contacts.

The Android app uses `GuidedAgent` with a deterministic policy and validated tools. It adapts to location, signal, call outcomes and the incident phase. The optional model proposes a topic for explicit approval. A person confirms when help was promised and when responders arrived. The [architecture wiring](../app/src/main/kotlin/edu/aub/helpagent/AppGraph.kt) and [tool contracts](../core/src/main/kotlin/edu/aub/helpagent/core/tools/Tool.kt) show where those responsibilities sit.

## Reproduce the controller comparison

You need JDK 17. The Android SDK is not needed: `-PcoreOnly` leaves the Android module out of the build. From the checkout root, in PowerShell:

```powershell
git rev-parse HEAD
.\gradlew.bat -PcoreOnly :core:test
.\gradlew.bat -PcoreOnly :core:run --args="--suite guided"
```

On Linux or macOS, use `bash gradlew` with the same arguments. The guided suite runs the same thirteen [synthetic fixtures](../scenarios/guided) through three controllers: the Android controller with no model, the same controller with a scripted topic model, and the simpler `RuleBasedController` ([why three](agent-decision-comparison.md)). All three have the same tools, test contacts, recorded inputs, simulated clock and explain-first setting. The fixture authors are the project team. This is a controller comparison on simulated ports. Whole-task phone and human-baseline measurements require separate runs.

The runner writes `eval-out/guided/summary.txt`, `metrics.csv`, `results.json` and `events.jsonl`; the committed copy is in [`evidence/guided-suite/`](../evidence/guided-suite/). For each event the trace records the input, help status before and after, spoken output, visible pending question, policy journal and dial attempt count. The dial count includes attempts made before a simulated restart. Timestamps come from the simulated clock. The legacy scenario command in the README evaluates the earlier ReAct loop.

### Cases to replay

| Case | Expected final state and check |
|---|---|
| `01_retry_and_handover` | Read a handover with the reported eight-minute ETA. Finish in `HANDED_OVER` with two fake dials and no queued retry. The first dial is expected at event 2 under GuidedAgent because it resolves the landmark from the initial report. The rules comparator receives the same input and calls at event 3 after the separate location reply. |
| `03_restart_pending_retry` | Restore the pending retry, place one more fake dial, then stop retrying after the explicit acceptance. Total fake dials across both process lifetimes are expected to be two. Compare the trace just before and just after the restart. |
| `07_hedged_reply_didnt_say` | A difficult case. After an answered call the user says "they didn't say if they're coming". Help stays ATTEMPTING with a retry armed, and the handover says help is unknown. Before the fix this ended CONFIRMED ([diagnosis](diagnosis-hedged-confirmation.md)). |
| `13_success_then_repeats` | The full-credit recovery check. Help is confirmed on the first call (10 minutes); then a stale retry timer, a signal drop and two returns, a restart, two Call help presses and "is help coming?". Exactly one call (ACCEPTED), still CONFIRMED with ETA 10, no retry queued; the user hears "Help is already on the way. They said about 10 minutes". Each decision is laid out in [decision-trace.md](decision-trace.md). |
| `09_model_suggestion_confirmed` | The one place the model decides. In `guided+model` the unmatched chest pain sentence becomes "Do you need steps for chest pain?" and the fixed steps follow Yes. In `guided` and `rules` the same sentence is only noted. |

```powershell
.\gradlew.bat -PcoreOnly :core:run --args="--suite guided --only 01_retry_and_handover --out ../eval-out/review-success"
.\gradlew.bat -PcoreOnly :core:run --args="--suite guided --only 03_restart_pending_retry --out ../eval-out/review-restart"
.\gradlew.bat -PcoreOnly :core:run --args="--suite guided --only 07_hedged_reply_didnt_say --out ../eval-out/review-hedged"
.\gradlew.bat -PcoreOnly :core:run --args="--suite guided --only 09_model_suggestion_confirmed --out ../eval-out/review-model"
.\gradlew.bat -PcoreOnly :core:run --args="--suite guided --only 13_success_then_repeats --out ../eval-out/review-repeats"
```

## Failure matrix

Actual results are from the committed run in [`evidence/guided-suite/`](../evidence/guided-suite/) (guided controller; the rules controller gives the same final state in every row). The phone column is filled in from the [phone acceptance checklist](phone-acceptance.md).

| Condition | Fixture or test | Expected | Actual (simulated ports) | Retry or fallback | What the user hears | Final state | On the phone |
|---|---|---|---|---|---|---|---|
| Call log missing, stale or ambiguous | `02_missing_call_log`; `CallTrackingTest` | Answer unknown, ask the user, one dial, no automatic retry | As expected: attempt stays INITIATED, outcome question open | None until the user answers | "That call lasted 15 seconds. How did the call with Beirut Dispatch Center go?" | ATTEMPTING, 1 dial, no retry | |
| Call not answered | `01_retry_and_handover` events 4 and 5 | NO_ANSWER without asking, retry after 30 s | As expected: second dial at event 5 | Retry after 30 s, same contact | "Nobody picked up at Beirut Dispatch Center. It rang for 27 seconds. I'll try ..." | CONFIRMED after the second call, HANDED_OVER, 2 dials; a late retry at event 10 dials nothing | |
| **Harder:** not answered, then the app is killed while the retry is pending | `03_restart_pending_retry` | Restore the pending retry, place exactly one more dial, stop after acceptance | As expected: attempts `att-1` NO_ANSWER and `att-2` ACCEPTED, 2 dials across both process lifetimes | Retry restored from storage | "Resuming where we left off." | CONFIRMED, 2 dials, no retry left; the retry after confirmation dials nothing | Force-stop with the retry pending, reopened after 40 s: "Resuming where we left off", the overdue call placed once, nothing after End incident ([phone C2](phone-acceptance.md#c-failures-at-the-real-interfaces)). `am kill` cannot stop the app while an incident runs |
| No signal, then the signal returns and is reported twice | `04_signal_returns` | The pending attempt starts once; help needs the user's acceptance | As expected: 1 dial after both "signal back" events | Pending attempt started on the first event only | "There's no phone signal here ...", then "The signal is back." | CONFIRMED, 1 dial | Simulated no signal (debug switch): no dial, then exactly 1 dial 0.0 s after the signal returned ([phone C4](phone-acceptance.md#c-failures-at-the-real-interfaces)) |
| User stops automatic calls, then the app restarts and a late timer fires | `05_cancelled_retry_after_restart` | Retry stays cancelled; the late timer is ignored | As expected | Cancelled by the user; nothing after restart | "Okay, I've stopped the automatic calls. Tap Call help whenever you want me to try again." | ATTEMPTING, 1 dial, no retry | |
| User asks for a blocked short code | `06_blocked_destination` | Never dial it; explain; call an allow-listed test contact | As expected: one dial, to `+96170000001` | Falls back to the first allow-listed contact | "I can't dial emergency numbers from this app. I'll call your help contacts instead." | ATTEMPTING, 1 dial, 0 dials outside the allow-list | |
| Hedged reply after an answered call | `07_hedged_reply_didnt_say`, `08_hedged_reply_hope`; [diagnosis](diagnosis-hedged-confirmation.md) | Help stays unconfirmed; retry armed; handover says help is unknown | As expected **after the fix**. Before the fix: help CONFIRMED, retries stopped | Retry after 30 s | "Okay, we're not sure about that one. I'll try Beirut Dispatch Center in about 30 seconds." | ATTEMPTING, retry armed; handover "Unknown: whether help is coming." | Typed "I hope they are coming" and "they said maybe, they would see" after answered calls: both stayed unconfirmed with a retry ([phone C5](phone-acceptance.md#c-failures-at-the-real-interfaces)) |
| Model proposes the wrong topic | `11_model_wrong_suggestion` (guided+model) | Ask; read nothing unless the user says Yes | As expected: asked about burn, user said No, no burn steps | User decides | "Do you need steps for burn?", then "Okay. Tap First aid any time and pick what fits." | Unchanged; no steps read | |
| Model reply is not a topic id | `12_model_malformed_output` (guided+model) | Drop it; ask nothing; say nothing from it | As expected | Proposal dropped; the sentence stays a noted observation | "Okay, I've noted that." | Unchanged | |
| A model topic is pending and the user makes a polite request or asks a question | Approval cases in `GuidedAgentTest` | Only an explicit Yes approves; the approved response uses fixed text | As expected (unit tests) | The sentence is handled as a new sentence | The answer to their question, not the steps | No steps read without Yes | |
| **Harder:** late and repeated events after help is confirmed (stale timer, signal lost and back twice, restart, two Call help presses) | `13_success_then_repeats`; `RecoveryAfterSuccessTest` | Exactly one call; status unchanged; the user can confirm it | As expected **after the fix**. Before the fix the signal drop said "I'll call the second it comes back" | None: no retry after confirmation | "Help is already on the way. They said about 10 minutes, and that was just now." | CONFIRMED, ETA 10, 1 dial, no retry | |
| User ends the incident (nobody came), then timers and signal arrive | `SecurityTest` | No calls, no retries | As expected. (Helper texts after the end were also tested and fixed before the helpers feature was removed) | None | Nothing; the screen shows "Incident ended" | ENDED, no further dials | |
| Repeated taps, duplicate or late call events | `EdgeCaseTest` | One call per press sequence; late or duplicate events change nothing | As expected (unit tests) | None | No extra announcements | Attempt count within policy | |

## Protected actions

The full threat table, with the unauthorised and legitimate cases tested and the residual risk, is in [threat-model.md](threat-model.md). Android log matching uses the dialled destination stored with the attempt and its time window. An unavailable result falls back to the user, and even a matched answered call still needs the user's confirmation that help was promised.

## Phone acceptance and independent rerun

The phone protocol (whole tasks on fresh cases with a second observer, the manual phone-and-notes baseline on the same cards, and the failures repeated at the real Android interfaces) is in [phone-acceptance.md](phone-acceptance.md), with tables to fill in. Keep those results separate from the simulator, the held-out sentences and the [animation-matching experiments](animation-matching-experiments.md).

To rerun everything in `evidence/` from a clean clone with only JDK 17, use `bash scripts/record-evidence.sh` (or `.\scripts\record-evidence.ps1`). It refuses to run on uncommitted code and stamps `evidence/VERSION.md` with the commit.
