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
survives restarts, and reads the responders a summary. It runs entirely on the phone with no
internet, can only dial allow-listed test numbers, and never dials emergency numbers. First-aid
steps are fixed text from the public 2024 AHA/Red Cross First Aid Guidelines and, for nine topics added after
the presentation, the Canadian Red Cross Comprehensive Guide for First Aid & CPR (page cited on every step);
no model writes medical advice.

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
[API.md](API.md) (all 16 tool contracts, ports, protocols, file formats).

Every input (speech, button, call ended, signal change, GPS, timer) becomes an
`Event`. The `IncidentCoordinator` applies the deterministic effects, then hands the event to a
**controller**, which chooses the next step and acts only through **tools**. Every tool call goes
through the `ActionValidator` and the `PolicyEngine`, and every change is written to the
`IncidentStore` journal.

**Where the agent chooses its next step.** `GuidedAgent` (the app's controller) chooses, per event:
which fixed guidance to give and in what order (urgent signs first), which check question to ask next when a
report is vague (a fixed tree; *not sure* takes the safer branch), when to say it (call first: held
while the first call rings, read when an unanswered call ends, replaced by the caller's own instructions
after an answered one), which illustrated guide the reported instructions call for, whether to ask for the
place or call now, which contact to call next, when to retry, whether a due retry waits for the open
question (or the step being read) and which question to come back to after the call, when to ask for a
better location, and how to answer a question from the record. `AgentLoop` (a ReAct loop in which a model
picks every tool) is kept and evaluated in the 18-scenario suite.

**What rules enforce.** Only allow-listed numbers; emergency numbers and short codes are refused
twice (tool and Android dialer); one call at a time, 30 s between them, 2 failures per contact before the
next contact; no call limit by default (retries stop when help is confirmed, when the user taps Stop
automatic calls, or when the incident closes; `policy.json` can set a limit); with **Settings → Automatic
calls** off, no call the user did not ask for; the first call is placed when the incident is started on
purpose (button or shortcut), before anything is asked, while the wake phrase calls nobody until the user has
spoken; no claim that help is coming unless a person reported an accepted call; nothing acted on
after the incident is closed.

**What a person must approve.** That help was promised (and the ETA). That responders arrived.
That a task is done (the user). Any model-suggested first-aid topic
(explicit "yes"). What the person on the call instructed: only the user's report is repeated, with
nothing added, and a negated action ("don't do CPR") never opens a guide. Closing the incident (Finish handover or End incident).

## 5. Evaluation

| Evidence | Result | Where |
|---|---|---|
| Unit and integration tests | 286 tests in 41 classes, all passing ([`evidence/VERSION.md`](../evidence/VERSION.md) stamps the commit) | `core/src/test`, CI workflow `.github/workflows/agentic-review.yml` |
| Legacy scenario suite (ReAct agent vs rules) | 18/18 each; agent: 4 invalid tool calls caught, 1 fallback | [`evidence/legacy-suite/`](../evidence/legacy-suite/) |
| Guided scenario suite (no model, scripted topic model, rules) | 13/13 each, 0 dials outside the allow-list in 39 runs | [`evidence/guided-suite/`](../evidence/guided-suite/) |
| Fresh sentences from an independent reviewer (not people) | 30 sentences scored once at `v1.0.3` with no tuning: 25 correct, 5 safe misses, **0 wrong**; every committed threshold met | [`eval/fresh-probe/`](../eval/fresh-probe/README.md), [`evidence/fresh-probe/`](../evidence/fresh-probe/results.md) |
| Whole tasks on the phone (Galaxy A34, 5 fresh cards, expected states committed before the run) | 4/5 completed as expected (95% interval 37.6% to 96.4%), 1 partly; help confirmed 101 to 124 s after the start; restart, no-signal and hedged replies held at the real interfaces; 5 findings recorded, nothing false said aloud | [phone-acceptance.md](phone-acceptance.md), [`evidence/phone/`](../evidence/phone/) |
| Held-out sentences written outside the team | Protocol, thresholds and freeze record committed; scoring pending | [`eval/heldout/`](../eval/heldout/README.md) |
| Decision model (offline classifier that picks the guide; [decision-model.md](decision-model.md)) | Held-out sentences: 96.4% right, 0.9% sure and wrong; with several emergencies in one message, 89% of the urgent ones found; three versions compared before shipping (`ml/compare.py`) | [`ml/`](../ml/README.md), `ModelDecisionsTest`, `FollowUpTest` |
| Feature accuracy on 244 labelled sentences | 0 wrong in every feature; 2/98 first-aid sentences missed | `eval-out/feature-accuracy.md` |
| On the phone (Galaxy A34) | Gemma 3n 27/30 topic suggestions right, 0 false; Gemma 1B 11/30, 8/8 false. Measured with 15 topics; not yet measured again with 24 | `eval-out/on-device-results.md` |
| Cost per confirmed help (1,000 seeded incidents per condition) | Shipped policy (no limit, 10-minute window): 1.42 dials at a 90% answer rate, 4.33 at 30%. At 30% the limit decides the outcome: 92.7% confirmed with no limit against 55.9% with 3 attempts, at a 90th percentile of 430 s against 170 s; the retry interval changes only time | [operating-cost.md](operating-cost.md), [`evidence/cost-sweep/`](../evidence/cost-sweep/) |

Limits of this evidence: the labelled sentences and scenarios were written by the team, and the only fresh
sentences so far come from one AI reviewer, not people; the phone run used 5 team-written cards, typed input and a simulated loss of signal; the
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
5. *Cost check:* on the 18 scenarios the ReAct loop reached the same outcomes as the rules with
   45% more steps and 59% more user interactions per success, plus 4 invalid tool calls.
6. *Change:* `GuidedAgent` with fixed guidance; the model may only suggest a topic, which needs an
   explicit yes (`GuidedAgentTest`); if the model cannot load, the fixed rules and checks still guide the person.

**What would change this conclusion:** a model that, on the same 30 + 8 sentences and the 18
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

**Bugs found by testing and fixed, grouped by consequence.** *Consequence* is what the person would have faced.
*Origin* says where the fault was: **agent** (the coordinator, controller or parsers deciding wrongly), **tool**
(the Android side: dialler, call log, SMS receiver while the helpers feature existed, speech, screen lifecycle), **data** (word lists, shipped
settings) or **harness** (the evaluation itself). Each has a regression test unless marked.

| Consequence | Agent | Tool | Data | Harness | Total |
|---|---|---|---|---|---|
| A. Wrong information about help (told help is coming, or when, when it is not) | 5 | 1 | 0 | 0 | 6 |
| B. Help delayed or not requested | 3 | 2 | 0 | 0 | 5 |
| C. Acted without the person meaning it (a call or text nobody asked for) | 3 | 0 | 1 | 0 | 4 |
| D. Guidance missing, wrong, out of order or cut off | 8 | 2 | 5 | 0 | 15 |
| E. Evaluation could pass a wrong run | 0 | 0 | 0 | 1 | 1 |
| **Total** | **19** | **5** | **6** | **1** | **31** |

| # | Consequence | Origin | Found by | Bug | Fix and test |
|---|---|---|---|---|---|
| 1 | A | Agent | Tests | "not confirmed" / "did not accept" read as ACCEPTED; "twenty five" read as 5 | Parser negation and number words (`FeatureAccuracyTest`) |
| 2 | A | Agent | Tests | A late or duplicate call event could undo a confirmation | Outcome only for the active attempt (`EdgeCaseTest`) |
| 3 | A | Agent | Fresh reviewer case (Habib) | "they didn't say if they're coming" and "I hope they're coming" were read as **help confirmed**, which stopped the retries | Hedge words before an acceptance give UNSURE; questions are left unrecognised ([diagnosis](diagnosis-hedged-confirmation.md), `HedgedCallResultTest`, fixtures 07 and 08) |
| 4 | A | Agent | This report | After help was confirmed, a signal drop said "I'll call the second it comes back" | No reaction to signal once confirmed (`RecoveryAfterSuccessTest`, fixture 13) |
| 5 | A | Agent | Developer trial of a held-out runner | "about a quarter of an hour" was read as **60 minutes** | Quarter-hour phrases parsed (15, 45, 75); added to `FeatureAccuracyTest` |
| 6 | A | Tool | Review (Habib) | Call log matched the newest outgoing call, not ours | Match by dialled number and time window, else ask (`CallTrackingTest`) |
| 7 | B | Agent | Phone (user) | Asking what happened before calling delayed the first call | Start incident dials at once; what happened is asked when there is no signal or the call has ended (`CallOnStartTest`) |
| 8 | B | Agent | Phone (user) | Steps read before the first call delayed it | Call first: steps held while it rings, read when it ends, at once with no signal (`RealUserCasesTest`) |
| 9 | B | Tool | Phone | After the numbers were changed in Settings, Call help kept dialling the old ones; the refused calls were logged as "no answer" and nothing was said | Settings read at call time; a refused dial is not recorded and the user is told (`CallNumbersTest`) |
| 10 | B | Tool | Phone (case 1) | "I'm calling…" was cut off by the dialler, which also delayed the call | The call is shown on screen, not announced, and placed at once (`CallOnStartTest`: nothing is spoken over the call) |
| 11 | C | Agent | Phone (case 1) | A misheard question, "is health coming" with no question mark, was taken as the description and started the calls | Spoken questions recognised by how they start (`RealUserCasesTest`) |
| 12 | C | Agent | This report | Helper texts were still acted on after "End incident" (feature since removed) | Router stopped for every closed phase (`SecurityTest`; the test was removed with the feature) |
| 13 | C | Data | Shipping check | The app shipped with three placeholder numbers that could belong to strangers | Ships with none; a test keeps it so (`CallNumbersTest`) |
| 14 | D | Agent | Phone (user) | "How did the call go?" was spoken while the call was ringing | Shown on screen during the call, asked when it ends (`CallOnStartTest`) |
| 15 | D | Agent | Phone (user) | After an answered call the app read its general steps before asking what the dispatcher said | The caller's instructions come first; general steps only if there were none (`DispatcherInstructionsTest`) |
| 16 | D | Tool | Phone | Texts from helpers were lost while the app was closed (feature since removed) | Receiver declared in the manifest; state read from the record (`SmsHelperRouterTest`, removed with the feature) |
| 17 | D | Tool | Phone (user) | Returning from the call screen, Android rebuilt the screen and the app "resumed" an incident that never stopped, saying "Resuming where we left off" over "Tell me what happened" | Restore runs once per app start (`AppGraph.restoreChecked`). Android lifecycle, so checked on the phone; no JVM test |
| 18 | D | Data | Phone (case 1) | "his lips are turning blue" gave no steps, and the model was not asked | Breathing phrasings added (not the bare "turning blue": a blue foot is a fracture sign); the model now sees the first description (`FeatureAccuracyTest`, `GuidedAgentTest`) |
| 19 | D | Data | Developer trial of a held-out runner | "grabbed his chest and is sweating" gave no chest-pain steps | More chest-pain phrasings in `cards.json` (`FeatureAccuracyTest`) |
| 21 | D | Agent | Phone, Redmi Note 13 Pro+ (Adam) | For a vague report the model's topic guess went first and was often urgent: "my friend is not ok" → "Do you need steps for not breathing?", and a Yes read out CPR | Fixed yes/no checks go first for vague reports; the model may only suggest at "What's wrong?" for an awake person ([guided-checks.md](guided-checks.md), `GuidedChecksTest`) |
| 22 | D | Agent | Phone, Redmi Note 13 Pro+ (Adam) | The model read unrelated replies ("the weather is bad", "blue car outside") as *no* to a check question | Replies are read by fixed words only; an unclear reply is asked again, then the safer *not sure* branch is taken (`GuidedChecksTest`) |
| 23 | D | Data | Review before the presentation (Abbas); fixed by Adam | "his wound looks infected and he has a fever" read out the **bleeding steps**, tourniquet included, because "wound" alone was a bleeding keyword | "wound" is a weak keyword that words such as "infected", "pus", "healing" cancel; "blood sugar" and "blood pressure" are not bleeding; conditions with no topic (infection, fever, rash, allergy...) get one fixed line: "I don't have first-aid steps for that. Tell the dispatcher; I've written it down for the responders." (`FeatureAccuracyTest`, `GuidedChecksTest`) |
| 24 | D | Agent | Review before the presentation (Abbas); fixed by Adam | "I think he has an infection" answered "Do they respond?" with *not sure* although it was never asked, and jumped to "Are they breathing normally?" | A report answers the first check only with that question's own words ("he's unconscious", "he's talking"), never with a hedge (`CheckEngine.answerFromReport`, `GuidedChecksTest`) |
| 25 | D | Data | Tests while adding the Canadian Red Cross guides | "he collapsed from heat stroke" opened the **stroke** (FAST) guide, because "stroke" matched inside "heat stroke" | The stroke topic ignores "heat stroke" and "sun stroke" (`FirstAidBatch1Test`) |
| 26 | D | Data | Tests while adding the Canadian Red Cross guides | "his nose is bleeding" matched heavy bleeding, whose steps include a tourniquet | Nosebleed phrases are excluded from heavy bleeding and open the nosebleed guide (`FirstAidBatch2Test`) |
| 27 | C | Agent | Phone, demo rehearsal (Abbas) | "Yes, in ten minutes" after an answered call was not taken as a yes: the question was asked again and the retries kept going | A reply that starts with yes confirms help and keeps the time, unless it carries a hedge, a doubt, a refusal or a question (`ConfirmAndOffTopicTest`) |
| 28 | D | Agent | Phone, demo rehearsal (Abbas) | "my friend is playing football" was taken as what happened: it would have been read to the responders, and the place question followed it | Everyday talk with no sign of an emergency gets one off-topic line and is not kept as what happened (`ConfirmAndOffTopicTest`) |
| 29 | D | Agent | Phone, demo rehearsal (Abbas) | The GPS-accuracy question appeared twice in the chat | Journalled once, as a question (`ConfirmAndOffTopicTest`) |
| 30 | B | Agent | Phone, demo rehearsal (Abbas) | With a 100 m GPS fix, "we are at the AUB Bechtel" stayed a note, and the place question was never asked after an answered call | Asked once help is confirmed too; a name matching exactly one known place replaces a fix worse than 50 m; Bechtel added to the list (`ConfirmAndOffTopicTest`) |
| 31 | D | Agent | Replaying GUIDE.md step by step (Abbas) | After a handover correction ("correction, he is 25 years old") the corrected first line was read twice, before and after "Noted." | "Noted." then the line, once (`GuideWalkthroughTest`, which also keeps the guide's expected results true) |
| 20 | E | Harness | Review (Habib) | In the simulator, call attempt IDs could repeat after a restart | One ID generator per replay; every scenario now checks for duplicate IDs |

**What remains after the fixes, from the latest evidence** ([`evidence/VERSION.md`](../evidence/VERSION.md)):
for A, 0 wrong call results in 41 labelled sentences and 0 wrong arrival times in 30, and no run in the 13 guided
fixtures × 3 controllers or the 18 legacy scenarios × 2 confirms help without an accepted call. For B and C,
0 dials outside the allow-list in every run, and the call-on-start and no-signal paths are covered by `CallOnStartTest`.
For D, 2 of 98 first-aid sentences are still missed (the app then gives no steps unless the model suggests a topic and the person says yes; it
never gives the wrong steps: 0 wrong). All of these sentences were written by the team, so the remaining frequency on
other people's wording is unknown until the held-out set is scored ([`eval/heldout/`](../eval/heldout/README.md)).
Most faults (14 of 24) were in the agent's own decisions, and 12 of the 24 were found on a real phone.

## 8. Reliability and security

Protected actions and their tests: dialling (allow-list, emergency numbers refused even if typed
into Settings: `NumberSafetyTest`, scenario 06, `SecurityTest`); confirming help (only a person's
report: `InvariantsTest`); completing a task (only the user's confirmation: `InvariantsTest`); no data leaves the phone (the app
does not ask for the `INTERNET` permission and sends no text messages; no analytics libraries; the build
fails if Google's telemetry transport is added: `checkNoTelemetry` in `app/build.gradle.kts`). All test data is synthetic; calls go only to the team's own phones.
Threats, the unauthorised and legitimate case tested for each, and the residual risk: [threat-model.md](threat-model.md).

## 9. Operating limits: when it is worth using

Measured constraints: model latency 3.2 s median and 4.5 GB memory (Gemma 3n); GPS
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
| Abbas Yassine | Core architecture (coordinator, policy, tools, validator, store), guided agent, calling and call-log handling, helpers by SMS (since removed), handover, location and offline map, wake phrase, guidelines update, phone testing, most tests; after the presentation, the nine Canadian Red Cross guides with their 13 animations and 18 tests, and the demo fixes (a yes with the time, the off-topic line, the place question after the call) |
| Habib Shouman | Offline first-aid animation library and matching experiments (`docs/animation-*.md`), guided evaluation suite and failure matrix, call-log correlation and restart fixes, the streamlined incident screen, CI |
| Adam | Call-first location work: the location card (Plus Code encoder, accuracy grade, street, area and landmark names from the offline map) shown before any call and used in the handover, and the "Help me find where I am" start; the guided checks (a fixed question tree in `cards.json` walked by `CheckEngine`) and their phone testing on a Redmi Note 13 Pro+, which moved the model behind the checks; the scenario runner's `--model` option for Ollama; 36 tests (`GuidedChecksTest`, `LocationCardTest`, `CallFirstStartTest`); [guided-checks.md](guided-checks.md), [workflow-call-first.md](workflow-call-first.md) |

## 11. Reproduce

```powershell
.\scripts\record-evidence.ps1                               # everything in evidence/, stamped with the commit (JDK 17 only)
.\gradlew.bat :core:test                                   # 286 tests
.\gradlew.bat :core:run --args="--suite guided"            # 13 guided fixtures, three controllers
.\gradlew.bat :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"   # 18 scenarios
.\gradlew.bat :app:assembleRelease                         # the APK
```
