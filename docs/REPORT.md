# HelpAgent: an offline agent that coordinates help when there is no signal

EECE 503P/798S Agentic Systems, AUB, Fall 2026-2027. Application project.
Team: Abbas Yassine, Habib Shouman, Adam. Repository: github.com/AbbasFed/HelpAgent.

## 1. In one paragraph

A bystander with someone who has collapsed must at the same time get help, look after the person,
and later tell the responders what happened, often with weak or no signal. HelpAgent is an Android
agent that takes the *coordination* off their hands. It decides when to call, whom, and when to
retry. It waits for signal and calls the moment it returns. It reads the phone's call log to know
whether a call was answered. It keeps a timed record that survives restarts, gives bystanders jobs
by text message, and reads the responders a summary. It runs entirely on the phone with no
internet, can only dial allow-listed test numbers, and never dials emergency numbers. First-aid
steps are fixed text from the public 2024 AHA/Red Cross First Aid Guidelines; no model writes
medical advice.

## 2. Who needs it, and the baseline

See [baseline-comparison.md](baseline-comparison.md). Today the bystander phones for help directly.
With no signal, no answer or a busy line, they redial by hand while trying to care for the person,
describe the place from memory, and recount events from memory when responders arrive. The
decision HelpAgent changes: the bystander no longer has to choose between redialling and looking
after the person.

## 3. What to try first (representative case)

| | |
|---|---|
| Case | `scenarios/guided/01_retry_and_handover.json`: "my friend fell near Jafet library"; the first call is not answered; the retry is answered and accepted with an 8-minute ETA; responders arrive; handover. |
| Baseline | The same input to `RuleBasedController` (`--suite guided` runs both). |
| Expected final state | `CONFIRMED`, ETA 8, location `RESOLVED`, phase `HANDED_OVER`, exactly 2 dials, no queued retry; the handover says "reported ETA 8 minutes". |
| Command | `.\gradlew.bat :core:run --args="--suite guided --only 01_retry_and_handover"` |
| Result | Both controllers pass; the guided controller dials at event 2, the rules at event 3 (it resolves the landmark from the first sentence). |
| On a phone | The 9-row walkthrough in the [README](../README.md#run-it-for-the-grader). |

## 4. Architecture and agentic decisions

Details: [ARCHITECTURE.md](ARCHITECTURE.md) (diagram, who decides what, states),
[decision-trace.md](decision-trace.md) (every decision in three scenarios: options, choice, rule) and
[API.md](API.md) (all 19 tool contracts, ports, protocols, file formats).

Every input (speech, button, call ended, signal change, GPS, helper text, timer) becomes an
`Event`. The `IncidentCoordinator` applies the deterministic effects, then hands the event to a
**controller**, which chooses the next step and acts only through **tools**. Every tool call goes
through the `ActionValidator` and the `PolicyEngine`, and every change is written to the
`IncidentStore` journal.

**Where the agent chooses its next step.** `GuidedAgent` (the app's controller) chooses, per event:
which fixed guidance to give and in what order (urgent signs first), whether to ask for the place
or call now, which contact to call next, when to retry, whether a helper is needed and which
waiting job to give a free helper, when to ask for a better location, and how to answer a question
from the record. `AgentLoop` (a ReAct loop in which a model picks every tool) is kept and evaluated
in the 20-scenario suite.

**What rules enforce.** Only allow-listed numbers; emergency numbers and short codes are refused
twice (tool and Android dialer); at most 3 calls, 30 s between them, 2 failures per contact; no
call before the user has said what happened unless they press Call help; no claim that help is
coming unless a person reported an accepted call; nothing acted on after the incident is closed.

**What a person must approve.** That help was promised (and the ETA). That responders arrived.
That a task is done (the user or the helper who holds it). Any model-suggested first-aid topic
(explicit "yes"). Closing the incident (Finish handover or End incident).

## 5. Evaluation

| Evidence | Result | Where |
|---|---|---|
| Unit and integration tests | 184 tests in 28 classes, all passing | `core/src/test`, CI workflow `.github/workflows/agentic-review.yml` |
| Legacy scenario suite (ReAct agent vs rules) | 20/20 each; agent: 4 invalid tool calls caught, 1 fallback | `eval-out/metrics.csv`, `eval-out/agent-steps.jsonl` |
| Guided scenario suite (app controller vs rules) | 7/7 each | `eval-out/guided/` |
| Feature accuracy on 246 labelled sentences | 0 wrong in every feature; 4/86 first-aid sentences missed | `eval-out/feature-accuracy.md` |
| On the phone (Galaxy A34) | Gemma 3n 27/30 topic suggestions right, 0 false; Gemma 1B 11/30, 8/8 false | `eval-out/on-device-results.md` |
| Cost per successful incident | see [agentops-and-risk.md](agentops-and-risk.md) | |

Limits of this evidence: the labelled sentences and scenarios were written by the team; the
simulator uses a fake clock; the timed human comparison is specified but not yet run.

## 6. Depth: one decision traced from failure to change

**The model's role went from "decides everything" to "may only suggest".**

1. *Plan:* a small on-device model chooses every step (ReAct, `AgentLoop`).
2. *Failure 1 (phone, Gemma 3 1B):* 11/30 topic suggestions right and a suggestion for 8 of 8
   neutral sentences. Dropped.
3. *Failure 2 (phone, Gemma 3n, free conversation):* the same question, "should I give him water",
   got "No, he might choke" in one run and "Yes, give him water right now" in another; it once
   suggested tilting the neck of a person who had fallen (`NOTES.md`, third session).
4. *Follow-up test:* 30 unmatched sentences + 8 neutral ones on the phone: Gemma 3n as a
   *suggester* was right 27/30 and never suggested for a neutral sentence.
5. *Cost check:* on the 20 scenarios the ReAct loop reached the same outcomes as the rules with
   51% more steps and 64% more user interactions per success, plus 4 invalid tool calls.
6. *Change:* `GuidedAgent` with fixed guidance; the model may only suggest a topic, which needs an
   explicit yes (`GuidedAgentTest`), and the app works with no model at all.

**What would change this conclusion:** a model that, on the same 30 + 8 sentences and the 20
scenarios, gave no contradictory or unsafe advice across repeated runs and did not raise the step
count.

## 7. Failure analysis

**Difficult case: the app is killed while a retry is pending** (`03_restart_pending_retry`). Trace
in `eval-out/guided/events.jsonl`: event 3, call ended with 0 connected seconds → `NO_ANSWER`,
retry due at +30 s, user hears "Nobody picked up … I'll try … in about 30 seconds". Event 5,
process killed and restored → "Resuming where we left off", retry still due. Event 6 → second dial
(`att-2`, a new ID, not a reuse of `att-1`). Event 8, user says "yes" → `CONFIRMED`; a late retry
timer at event 9 does nothing. Final: 2 dials, `[NO_ANSWER, ACCEPTED]`.

**The full failure matrix** (expected state, calls and retries, what the user hears, evidence) is
in [agentic-review.md](agentic-review.md#failure-matrix-and-protected-actions).

**Bugs found by testing and fixed** (each has a regression test):

| Found by | Bug | Fix |
|---|---|---|
| Phone | After the numbers were changed in Settings, Call help kept dialling the old ones; the refused calls were logged as "no answer" and nothing was said | Settings read at call time; a refused dial is not recorded and the user is told (`CallNumbersTest`) |
| Phone | Texts from helpers were lost while the app was closed | Receiver declared in the manifest; state read from the record (`SmsHelperRouterTest`) |
| Tests | "not confirmed" / "did not accept" read as ACCEPTED; "twenty five" read as 5 | Parser negation and number words (`FeatureAccuracyTest`) |
| Tests | A late or duplicate call event could undo a confirmation | Outcome only for the active attempt (`EdgeCaseTest`) |
| Review (Habib) | Call log matched the newest outgoing call, not ours | Match by dialled number and time window, else ask (`CallTrackingTest`) |
| Review (Habib) | In the simulator, call attempt IDs could repeat after a restart | One ID generator per replay; every scenario now checks for duplicate IDs |
| Shipping check | The app shipped with three placeholder numbers that could belong to strangers | Ships with none; a test keeps it so (`CallNumbersTest`) |
| This report | After help was confirmed, a signal drop said "I'll call the second it comes back" | No reaction to signal once confirmed (`RecoveryAfterSuccessTest`, scenario 07) |
| This report | Texts were still acted on after "End incident" | Router stops for every closed phase (`SecurityTest`) |
| Held-out runner, first trial | "about a quarter of an hour" was read as **60 minutes** | Quarter-hour phrases parsed (15, 45, 75); added to `FeatureAccuracyTest` |
| Held-out runner, first trial | "grabbed his chest and is sweating" gave no chest-pain steps | More chest-pain phrasings in `cards.json` |

## 8. Reliability and security

Protected actions and their tests: dialling (allow-list, emergency numbers refused even if typed
into Settings: `NumberSafetyTest`, scenario 06, `SecurityTest`); confirming help (only a person's
report: `InvariantsTest`); completing a task (only its owner: `HelperWorkflowTest`); texting (only
numbers that joined, never short codes: `SmsHelperRouterTest`); no data leaves the phone (no
analytics libraries; the build fails if Google's telemetry transport is added: `checkNoTelemetry`
in `app/build.gradle.kts`). All test data is synthetic; calls go only to the team's own phones.
Residual risks, with evidence: [agentops-and-risk.md](agentops-and-risk.md#4-residual-risk).

## 9. Operating limits: when it is worth using

Measured constraints: model latency 3.2 s median and 4.5 GB memory (Gemma 3n, optional); GPS
indoors needed the fused provider and still asks for a landmark when worse than 50 m; 3 calls
maximum per incident.

Worth using when the bystander has no signal or weak signal, when a first call is not answered,
when the place is hard to describe, and when responders need a timed account. Not worth it when a
dispatcher answers at once with good signal and the caller knows the address: phoning directly is
as fast. It is a coordination tool: it does not diagnose, and its first-aid wording, although taken
from the 2024 guidelines, has not been reviewed by a clinician.

## 10. Contributions

| Member | Main contributions (see `git log`) |
|---|---|
| Abbas Yassine | Core architecture (coordinator, policy, tools, validator, store), guided agent, calling and call-log handling, helpers by SMS, handover, location and offline map, wake phrase, guidelines update, phone testing, most tests |
| Habib Shouman | Offline first-aid animation library and matching experiments (`docs/animation-*.md`), guided evaluation suite and failure matrix, call-log correlation and restart fixes, the streamlined incident screen, CI |
| Adam | *To be completed by Adam* |

## 11. Reproduce

```powershell
.\gradlew.bat :core:test                                   # 184 tests
.\gradlew.bat :core:run --args="--suite guided"            # 7 guided scenarios, traces in eval-out/guided
.\gradlew.bat :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"   # 20 scenarios
.\gradlew.bat :app:assembleRelease                         # the APK
```
