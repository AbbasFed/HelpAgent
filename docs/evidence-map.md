# Evidence map

Each claim the project makes, the command that reproduces it, and the committed result. All commands run from the repository root with JDK 17 alone (`-PcoreOnly`); `bash scripts/record-evidence.sh` runs all of the simulator rows at once and stamps [`evidence/VERSION.md`](../evidence/VERSION.md) with the commit. Simulated results are deterministic, so a rerun should match exactly.

## Main claim

A bystander can use the app offline to get help confirmed by a configured contact and read a correct handover. The app never says help is coming unless the user reported that it was promised, and it never dials a number outside the test allow-list.

| Part of the claim | Status |
|---|---|
| On simulated ports, including restarts, signal loss, missing call logs and hedged replies | Supported: rows 1 to 6 |
| On wording nobody on the team wrote | Partly: row 8b, 30 fresh sentences from an independent AI reviewer, 0 wrong, every threshold met. Sentences from people outside the team: pending, row 8 |
| On a real phone, whole task, compared with a phone and notes | Partly: row 10, 5 fresh cards on the phone (4/5 as expected); the comparison with a person using a phone and notes is still pending |

## Claims, commands and results

| # | Claim | Command | Result | Status |
|---|---|---|---|---|
| 1 | All JVM tests pass | `bash gradlew -PcoreOnly :core:test` | [`evidence/tests/`](../evidence/tests/) after the script; 262 run, 0 failed in [`VERSION.md`](../evidence/VERSION.md) | Reproduced by an outside reviewer, December 4 |
| 2 | On 244 developer-written sentences, no feature produced a wrong result; 2 topic sentences were not recognised | same as row 1 (`FeatureAccuracyTest`) | [`evidence/feature-accuracy.md`](../evidence/feature-accuracy.md) | Reproduced exactly. Developer-written and tuned against, so not evidence for new wording |
| 3 | The Android controller completes the 13 guided fixtures with the expected final state, with and without the topic model, as does the rules comparator; 0 dials outside the allow-list in 39 runs | `bash gradlew -PcoreOnly :core:run --args="--suite guided"` | [`evidence/guided-suite/`](../evidence/guided-suite/): `summary.txt`, per-run `metrics.csv`, per-event traces in `events.jsonl` | Reproduced |
| 4 | A fresh reviewer case found a false confirmation; the trace located it, and the fix removed it without changing the 41 labelled call results | `--suite guided --only 07_hedged_reply_didnt_say`; `:core:test --tests "*HedgedCallResultTest"` | [diagnosis](diagnosis-hedged-confirmation.md); [`before/`](../evidence/diagnosis-hedged-confirmation/before/) 6/8, [`after/`](../evidence/diagnosis-hedged-confirmation/after/) 8/8 | Reproduced |
| 5 | The model's only decision (a topic for an unmatched sentence) changes the outcome only after the user's Yes. A wrong or malformed proposal reads nothing | `--suite guided` (fixtures 09 to 12); `ScenarioSuiteTest` | [agent-decision-comparison.md](agent-decision-comparison.md); `evidence/guided-suite/events.jsonl` | Reproduced with a scripted model. Model quality: row 9 |
| 6 | The earlier ReAct loop (scripted model) completes the 18 legacy scenarios but needs more interactions than the rule-based baseline (6.9 against 4.3) and makes 4 invalid tool calls | `bash gradlew -PcoreOnly :core:run --args="--suite legacy --scenarios ../scenarios --out ../evidence/legacy-suite --llm fake"` | [`evidence/legacy-suite/summary.txt`](../evidence/legacy-suite/summary.txt) | Reproduced |
| 7 | Cost of one confirmed help, failed dials included, and where the attempt limit, retry interval and signal change the recommendation | `bash gradlew -PcoreOnly :core:run --args="--sweep --out ../evidence/cost-sweep"` | [`evidence/cost-sweep/results.md`](../evidence/cost-sweep/results.md); [operating-cost.md](operating-cost.md) | Reproduced exactly (seeded); simulated times |
| 8 | Parsers on sentences written outside the team meet the thresholds committed beforehand | `bash gradlew -PcoreOnly :core:run --args="--heldout ../eval/heldout/cases.csv --out ../evidence/heldout"` | `evidence/heldout/results.md`; [thresholds](../eval/heldout/THRESHOLDS.md); [freeze record](../eval/heldout/FREEZE.md) | **Pending** |
| 8b | Fresh sentences from an independent AI reviewer (not people), scored once with no tuning, meet the same committed thresholds | `bash gradlew -PcoreOnly :core:run --args="--heldout ../eval/fresh-probe/cases.csv --out ../evidence/fresh-probe"` | [`evidence/fresh-probe/results.md`](../evidence/fresh-probe/results.md): 30 cases, 25 correct, 5 safe misses, 0 wrong; provenance in [`eval/fresh-probe/`](../eval/fresh-probe/README.md) | Supported (one non-human writer) |
| 9 | Gemma 3n proposes the right topic for 27 of 30 unmatched sentences and none for 8 neutral ones; Gemma 3 1B 11 of 30 (measured with 15 topics, before the list grew to 24) | Debug build, `LlmBench` on a Galaxy A34 | [`eval-out/on-device-results.md`](../eval-out/on-device-results.md) | **Not reproducible from the repository yet**: the 30 sentences and raw replies must be committed |
| 10 | Whole tasks on a phone, against a person with a phone and notes | [phone-acceptance.md](phone-acceptance.md) | [`evidence/phone/`](../evidence/phone/): 5 cards at `dca3e54`, 4 completed as expected and 1 partly; restart (C2), no signal (C4) and hedged replies (C5) at the real interfaces; 5 findings recorded | **Partly**: app side done; the human baseline (part B) not run |
| 11 | No model met the 1 s target for animation matching on the phones tried, so the browser is manual | Recorded trials | [animation-matching-experiments.md](animation-matching-experiments.md), [`animation-matching-data/`](animation-matching-data/) | Case-level Qwen results committed; the benchmark runner is not in this repository |
| 12 | Protected actions stay blocked; legitimate use still works | rows 1 and 3 | [threat-model.md](threat-model.md) | Reproduced on simulated ports |
| 13 | After help is confirmed, a stale timer, signal changes, a restart and repeated Call help leave exactly one call, and the user can confirm the status | `--suite guided --only 13_success_then_repeats`; `:core:test --tests "*RecoveryAfterSuccessTest"` | `evidence/guided-suite/events.jsonl`; each decision with its options and rule in [decision-trace.md](decision-trace.md) | Reproduced |
| 14 | A call that comes due while a question is open waits for the answer (never more than 60 s), and after the call the app asks that question again unless the caller gave instructions | `bash gradlew -PcoreOnly :core:test --tests "*CallResumeTest"` | `evidence/tests/` after the script (6 tests) | Simulated ports; the phone check is [GUIDE.md](../GUIDE.md) step 30 |

## Where each rubric area is answered

| Area | Document |
|---|---|
| User and current workflow | [current-workflow.md](current-workflow.md) |
| Success, thresholds, when to trust a result | [`eval/heldout/THRESHOLDS.md`](../eval/heldout/THRESHOLDS.md) |
| Agent decisions, simpler designs, boundary | [agent-decision-comparison.md](agent-decision-comparison.md) |
| Baseline and test design | [agentic-review.md](agentic-review.md), [`eval/heldout/README.md`](../eval/heldout/README.md) |
| Failure matrix | [agentic-review.md#failure-matrix](agentic-review.md#failure-matrix) |
| Traces and a diagnosed fault | [diagnosis-hedged-confirmation.md](diagnosis-hedged-confirmation.md) |
| Operating constraints and cost | [operating-cost.md](operating-cost.md) |
| Security and human control | [threat-model.md](threat-model.md) |
| Engineering log and design history | [`NOTES.md`](../NOTES.md) |
