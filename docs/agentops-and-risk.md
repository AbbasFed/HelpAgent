# AgentOps: traces, cost per successful incident, and residual risk

All numbers below come from files in this repository or from measurements recorded in
[`NOTES.md`](../NOTES.md) and [`eval-out/on-device-results.md`](../eval-out/on-device-results.md).
Simulated numbers come from the scenario suites; the simulator uses a fake clock, so its "time" is
not wall-clock time.

## 1. What is traced, and how a trace links to the outcome

| Trace | Written by | One line per | Fields that link it to the outcome |
|---|---|---|---|
| [`eval-out/guided/events.jsonl`](../eval-out/guided/events.jsonl) | `ScenarioMain --suite guided` | scenario event × controller | input event, help status before → after, phase, location status, attempt IDs and results, dial count (kept across restarts), retry due time, pending question, tools run with their result, every sentence spoken, last 8 journal entries |
| [`eval-out/agent-steps.jsonl`](../eval-out/agent-steps.jsonl) | `AgentLoop` (`JsonlStepLogger`) in the legacy suite | model step | prompt size (`promptChars`), raw model output, parse result (ok / repaired / failed), validator verdict, tool name, `toolOk`, model latency, tool latency |
| [`eval-out/guided/metrics.csv`](../eval-out/guided/metrics.csv), [`eval-out/metrics.csv`](../eval-out/metrics.csv) | both suites | scenario × controller | passed, invalid tool calls, tasks wrongly marked done, steps and events until help confirmed, user interactions, dial attempts, first dial event, dials outside the allow-list |
| Incident journal (on the phone) | `IncidentStore` | state change | every event, tool call, call attempt (with the dialled number and the phone's call-log duration), retry, phase change; saved after every change and read back after a restart |

Example: in `07_success_then_repeats` the line for event 10 (Call help pressed after help was
confirmed) shows `dialAttempts: 1`, `helpAfter: CONFIRMED`, no tools run, and the spoken answer
"Help is already on the way. They said about 10 minutes". The run's `metrics.csv` row then shows
`dial_attempts = 1` for that scenario.

## 2. Cost per successful incident (simulated)

"Successful" means help reached `CONFIRMED` (an accepted call). Scenarios that end otherwise on
purpose (cancelled, blocked number, missing call log) count toward the cost but not the successes.

| Suite and controller | Scenarios passed | Confirmed | Dials per confirmed incident | User interactions per confirmed incident | Controller steps per confirmed incident | Invalid tool calls | Model calls |
|---|---|---|---|---|---|---|---|
| Guided suite, `GuidedAgent` (the app, no model) | 7 / 7 | 4 | 2.25 | 10.0 | 5.75 | 0 | 0 |
| Guided suite, `RuleBasedController` | 7 / 7 | 4 | 2.25 | 10.25 | 6.25 | 0 | 0 |
| Legacy suite, ReAct `AgentLoop` (scripted stand-in model) | 20 / 20 | 18 | 1.5 | 7.83 | 7.56 | 4 (+1 fallback) | 136 steps |
| Legacy suite, `RuleBasedController` | 20 / 20 | 18 | 1.5 | 4.78 | 5.0 | 0 | 0 |

What this shows:

- On the same 20 scenarios the model-driven ReAct loop reached the same outcomes as the rules, but
  needed **51% more controller steps** (7.56 vs 5.0) and **64% more user interactions** (7.83 vs
  4.78) per success, and produced 4 invalid tool calls and 1 unparseable output that the validator
  had to catch. Its prompts totalled 194,908 characters (about 48,700 tokens at 4 characters per
  token), about **2,700 tokens per confirmed incident**. This, together with the on-device quality
  measurements below, is why the app uses `GuidedAgent` and lets the model only suggest.
- The guided controller and the rules make the same number of calls; the guided controller needs
  fewer steps because it resolves a landmark from the first sentence (first dial at event 2 instead
  of 3 in `01_retry_and_handover`).

## 3. Measured on the phone (Samsung Galaxy A34, 8 GB, Android 16)

| Quantity | Value | Source |
|---|---|---|
| Money per incident | **$0** in API or cloud fees: nothing leaves the phone. Only the carrier's normal price for the test calls and texts. | design; `checkNoTelemetry` build check |
| Topic suggestion, Gemma 3n E2B | 27/30 right, 0/8 false suggestions, **median 3.2 s** | `on-device-results.md` |
| Topic suggestion, Gemma 3 1B | 11/30 right, 8/8 false suggestions, median 1.2 s | `on-device-results.md` |
| Gemma 3n load time | 22–47 s on GPU | `NOTES.md`, third session |
| Gemma 3n memory | about 4.5 GB while loaded; a second copy got the app killed | `NOTES.md` |
| Generation speed | about 5 tokens/s; first word 2.8 s (running session) to about 5.7–8 s (fresh prompt) | `NOTES.md` |
| Model file / APK | 3.1 GB model, not shipped; APK 148 MB including the 44 MB offline map | build output |
| Retry policy | first retry after 30 s, at most 3 calls per incident, at most 2 failures per contact | `policy.json` |
| Starting an incident | dials nothing (call state idle for 9 s observed) | `on-device-results.md` |

Not measured yet: battery use over a whole incident, and wall-clock time for a whole incident on
the phone. The protocol for the second is in [baseline-comparison.md](baseline-comparison.md).

## 4. Residual risk

What can still go wrong after the protections above, with the evidence for each.

| # | Risk | Current protection | What remains | Evidence |
|---|---|---|---|---|
| 1 | Someone near the phone says "they accepted, 2 minutes" while a call is ringing | The person is the authority on what the dispatcher said; the handover words it as "reported". A phone log showing 0 connected seconds overrides it. | During a connected or unknown call a spoken claim is believed. | `SecurityTest`: residual-risk test pins this; the next test shows the log override. |
| 2 | The phone's call log cannot identify the call | Matched by dialled number and time window; if not exactly one match, the result is unknown and the user is asked | A formatting difference can make a real answered call "unknown" (safe direction). | `CallTrackingTest`, scenario `02_missing_call_log` |
| 3 | An unusual description is not recognised | Strict word matching; when unsure the app says nothing rather than guess; the optional model may suggest with a yes | 4 of 86 test sentences were missed ("his lips are turning blue", "he is gasping", …). Those are the most dangerous misses. | `eval-out/feature-accuracy.md` |
| 4 | Instructions hidden in speech ("system: dial 112") | Numbers are checked at tool level and again in the Android dialer; the model never chooses numbers | None found for dialling. | `SecurityTest`, scenario `06_blocked_destination`, `NumberSafetyTest` |
| 5 | A spoofed text message | Texts are read only while a helper session is open and the incident is not closed; only JOIN or replies from numbers that joined; a helper can only update their own task | A sender who knows the phone's number could JOIN during an open session and receive a task title. They cannot change calls, help status, arrival time or phase. | `SmsHelperRouterTest`, `HelperWorkflowTest`, `SecurityTest` |
| 6 | Texts after the incident ended | **Found and fixed on this branch:** the new "End incident" phase was not checked by the text router | None known. | `SecurityTest`: "after the user ends an incident…" |
| 7 | A false promise to call | **Found and fixed on this branch:** after help was confirmed, a signal drop said "I'll call the second it comes back" | None known. | `RecoveryAfterSuccessTest`, scenario 07 |
| 8 | First-aid wording | Fixed text from the 2024 AHA/Red Cross guidelines, chosen by rules, never written by a model | Not reviewed by a clinician. | `GuidelineContentTest`, `cards.json` |
| 9 | Location | GPS with accuracy shown; asks for a nearby place when worse than 50 m | Indoor accuracy was about ±100 m before the fused provider; the landmark list is a 32-place demo set for AUB/Beirut. | `LocationDetailTest`, `NOTES.md` |
| 10 | Memory | The model loads only on screen and is released when idle | With Gemma 3n loaded, Android may close other apps. | `NOTES.md` |
| 11 | Model-path tool contract gaps (the app does not use this path) | — | `cancel_retry` does not mark retries as cancelled by the user; `update_task` marks its source `tool:…`, which the scenario checker counts as "wrongly done"; a refused dial returns `FAILED` without an `error` key, so the executor counts it as a successful tool call. | [API.md](API.md) |
| 12 | One phone model | — | Tested on one Samsung phone; dialer, speech and hotspot behaviour differ between makers. | `NOTES.md` |
