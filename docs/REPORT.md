# HelpAgent: an offline agent that coordinates help when there is no signal

EECE 503P/798S Agentic Systems, AUB, Fall 2026-2027. Application project.
Team: Abbas Yassine, Habib Shouman, Adam. Repository: github.com/AbbasFed/HelpAgent.

## 1. In one paragraph

A bystander with someone who has collapsed must at the same time get help, look after the person,
and later tell the responders what happened, often with weak or no signal. HelpAgent is an Android
agent that takes the *coordination* off their hands. It decides when to call, whom, and when to
retry. It waits for signal and calls the moment it returns. It reads the phone's call log to know
whether a call was answered, and after an answered call asks what the person on the line said, repeats it
as numbered steps and opens the matching illustrated guide (CPR, for example). It keeps a timed record that
survives restarts, gives bystanders jobs by text message, and reads the responders a summary. It runs entirely on the phone with no
internet, can only dial allow-listed test numbers, and never dials emergency numbers. First-aid
steps are fixed text from the public 2024 AHA/Red Cross First Aid Guidelines; no model writes
medical advice.

## 2. Who needs it, and the baseline

See [current-workflow.md](current-workflow.md), which follows a documented case (the 140 line outage of September 2022) through today's steps, with sources. Today the bystander phones for help directly.
With no signal, no answer or a busy line, they redial by hand while trying to care for the person,
describe the place from memory, and recount events from memory when responders arrive. The
decision HelpAgent changes: the bystander no longer has to choose between redialling and looking
after the person.

## 3. What to try first (representative case)

| | |
|---|---|
| Case | `scenarios/guided/01_retry_and_handover.json`: "my friend fell near Jafet library"; the first call is not answered; the retry is answered and accepted with an 8-minute ETA; responders arrive; handover. |
| Baselines | The same input to `RuleBasedController`, and to the guided agent with a scripted topic model (`--suite guided` runs all three). The human baseline (a person with a phone and notes) is in [phone-acceptance.md](phone-acceptance.md). |
| Expected final state | `CONFIRMED`, ETA 8, location `RESOLVED`, phase `HANDED_OVER`, exactly 2 dials, no queued retry; the handover says "reported ETA 8 minutes". |
| Command | `.\gradlew.bat :core:run --args="--suite guided --only 01_retry_and_handover"` |
| Result | All three pass; the guided controller dials at event 2, the rules at event 3 (it resolves the landmark from the first sentence). |
| On a phone | The 10-row walkthrough in the [README](../README.md#run-it-for-the-grader). |

## 4. Architecture and agentic decisions

Details: [ARCHITECTURE.md](ARCHITECTURE.md) (diagram, who decides what, states),
[decision-trace.md](decision-trace.md) (every decision in three scenarios: options, choice, rule),
[agent-decision-comparison.md](agent-decision-comparison.md) (the model's one decision against simpler designs) and
[API.md](API.md) (all 19 tool contracts, ports, protocols, file formats).

Every input (speech, button, call ended, signal change, GPS, helper text, timer) becomes an
`Event`. The `IncidentCoordinator` applies the deterministic effects, then hands the event to a
**controller**, which chooses the next step and acts only through **tools**. Every tool call goes
through the `ActionValidator` and the `PolicyEngine`, and every change is written to the
`IncidentStore` journal.

**Where the agent chooses its next step.** `GuidedAgent` (the app's controller) chooses, per event:
which fixed guidance to give and in what order (urgent signs first), when to say it (call first: held
while the first call rings, read when an unanswered call ends, replaced by the caller's own instructions
after an answered one), which illustrated guide the reported instructions call for, whether to ask for the
place or call now, which contact to call next, when to retry, whether a helper is needed and which
waiting job to give a free helper, when to ask for a better location, and how to answer a question
from the record. `AgentLoop` (a ReAct loop in which a model picks every tool) is kept and evaluated
in the 20-scenario suite.

**What rules enforce.** Only allow-listed numbers; emergency numbers and short codes are refused
twice (tool and Android dialer); one call at a time, 30 s between them, 2 failures per contact before the
next contact; no call limit by default (retries stop when help is confirmed, when the user taps Stop
automatic calls, or when the incident closes; `policy.json` can set a limit); with **Settings → Automatic
calls** off, no call the user did not ask for; the first call is placed when the incident is started on
purpose (button or shortcut), before anything is asked, while the wake phrase calls nobody until the user has
spoken; no claim that help is coming unless a person reported an accepted call; nothing acted on
after the incident is closed.

**What a person must approve.** That help was promised (and the ETA). That responders arrived.
That a task is done (the user or the helper who holds it). Any model-suggested first-aid topic
(explicit "yes"). What the person on the call instructed: only the user's report is repeated, with
nothing added, and a negated action ("don't do CPR") never opens a guide. Closing the incident (Finish handover or End incident).

## 5. Evaluation

| Evidence | Result | Where |
|---|---|---|
| Unit and integration tests | 216 tests in 33 classes, all passing ([`evidence/VERSION.md`](../evidence/VERSION.md) stamps the commit) | `core/src/test`, CI workflow `.github/workflows/agentic-review.yml` |
| Legacy scenario suite (ReAct agent vs rules) | 20/20 each; agent: 4 invalid tool calls caught, 1 fallback | [`evidence/legacy-suite/`](../evidence/legacy-suite/) |
| Guided scenario suite (no model, scripted topic model, rules) | 13/13 each, 0 dials outside the allow-list in 39 runs | [`evidence/guided-suite/`](../evidence/guided-suite/) |
| Held-out sentences written outside the team | Protocol, thresholds and freeze record committed; scoring pending | [`eval/heldout/`](../eval/heldout/README.md) |
| Feature accuracy on 248 labelled sentences | 0 wrong in every feature; 2/88 first-aid sentences missed | `eval-out/feature-accuracy.md` |
| On the phone (Galaxy A34) | Gemma 3n 27/30 topic suggestions right, 0 false; Gemma 1B 11/30, 8/8 false | `eval-out/on-device-results.md` |
| Cost per confirmed help (1,000 seeded incidents per condition) | 1.41 dials at 90% answer rate, 4.22 at 30%; the attempt limit decides outcomes, the retry interval only time | [operating-cost.md](operating-cost.md), [`evidence/cost-sweep/`](../evidence/cost-sweep/) |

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
   51% more steps and 62% more user interactions per success, plus 4 invalid tool calls.
6. *Change:* `GuidedAgent` with fixed guidance; the model may only suggest a topic, which needs an
   explicit yes (`GuidedAgentTest`), and the app works with no model at all.

**What would change this conclusion:** a model that, on the same 30 + 8 sentences and the 20
scenarios, gave no contradictory or unsafe advice across repeated runs and did not raise the step
count.

## 7. Failure analysis

**Difficult case: the app is killed while a retry is pending** (`03_restart_pending_retry`). Trace
in [`evidence/guided-suite/events.jsonl`](../evidence/guided-suite/events.jsonl): event 3, call ended with 0 connected seconds → `NO_ANSWER`,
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
| Phone (case 1) | A misheard question, "is health coming" with no question mark, was taken as the description and started the calls | Spoken questions recognised by how they start (`RealUserCasesTest`) |
| Phone (case 1) | "I'm calling…" was cut off by the dialler, which also delayed the call | The call is shown on screen, not announced, and placed at once (call first) |
| Phone (case 1) | "his lips are turning blue" gave no steps, and the model was not asked | Breathing phrasings added (not the bare "turning blue": a blue foot is a fracture sign); the model now sees the first description (`FeatureAccuracyTest`, `GuidedAgentTest`) |
| Phone (user) | Asking what happened before calling delayed the first call | Start incident dials at once; what happened is asked when there is no signal or the call has ended (`CallOnStartTest`) |
| Phone (user) | "How did the call go?" was spoken while the call was ringing | Shown on screen during the call, asked when it ends |
| Phone (user) | Steps read before the first call delayed it | Call first: steps held while it rings, read when it ends, at once with no signal (`RealUserCasesTest`) |
| Phone (user) | After an answered call the app read its general steps before asking what the dispatcher said | The caller's instructions come first; general steps only if there were none (`DispatcherInstructionsTest`) |
| Fresh reviewer case (Habib) | "they didn't say if they're coming" and "I hope they're coming" were read as **help confirmed**, which stopped the retries | Hedge words before an acceptance give UNSURE; questions are left unrecognised ([diagnosis](diagnosis-hedged-confirmation.md), `HedgedCallResultTest`, fixtures 07 and 08) |
| Review (Habib) | Call log matched the newest outgoing call, not ours | Match by dialled number and time window, else ask (`CallTrackingTest`) |
| Review (Habib) | In the simulator, call attempt IDs could repeat after a restart | One ID generator per replay; every scenario now checks for duplicate IDs |
| Shipping check | The app shipped with three placeholder numbers that could belong to strangers | Ships with none; a test keeps it so (`CallNumbersTest`) |
| This report | After help was confirmed, a signal drop said "I'll call the second it comes back" | No reaction to signal once confirmed (`RecoveryAfterSuccessTest`, fixture 13) |
| This report | Texts were still acted on after "End incident" | Router stops for every closed phase (`SecurityTest`) |
| Developer trial of a held-out runner | "about a quarter of an hour" was read as **60 minutes** | Quarter-hour phrases parsed (15, 45, 75); added to `FeatureAccuracyTest` |
| Developer trial of a held-out runner | "grabbed his chest and is sweating" gave no chest-pain steps | More chest-pain phrasings in `cards.json` |

## 8. Reliability and security

Protected actions and their tests: dialling (allow-list, emergency numbers refused even if typed
into Settings: `NumberSafetyTest`, scenario 06, `SecurityTest`); confirming help (only a person's
report: `InvariantsTest`); completing a task (only its owner: `HelperWorkflowTest`); texting (only
numbers that joined, never short codes: `SmsHelperRouterTest`); no data leaves the phone (no
analytics libraries; the build fails if Google's telemetry transport is added: `checkNoTelemetry`
in `app/build.gradle.kts`). All test data is synthetic; calls go only to the team's own phones.
Threats, the unauthorised and legitimate case tested for each, and the residual risk: [threat-model.md](threat-model.md).

## 9. Operating limits: when it is worth using

Measured constraints: model latency 3.2 s median and 4.5 GB memory (Gemma 3n, optional); GPS
indoors needed the fused provider and still asks for a landmark when worse than 50 m; no call limit:
a dial every 30 s while help is unconfirmed (one call at a time, only to the test phone), which the user
can stop, or prevent with Automatic calls off.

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
.\scripts\record-evidence.ps1                               # everything in evidence/, stamped with the commit (JDK 17 only)
.\gradlew.bat :core:test                                   # 216 tests
.\gradlew.bat :core:run --args="--suite guided"            # 13 guided fixtures, three controllers
.\gradlew.bat :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"   # 20 scenarios
.\gradlew.bat :app:assembleRelease                         # the APK
```
