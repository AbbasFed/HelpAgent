# Operating constraints and cost

HelpAgent has no per-request bill: no cloud model, no API. The real costs are time until help is confirmed, phone calls (including failed ones), the user's attention during an emergency, and phone memory and latency when the optional model is installed. This page measures each one and says where it changes the recommendation.

## 1. Cost of one confirmed help, by how often contacts answer

[`evidence/cost-sweep/results.md`](../evidence/cost-sweep/results.md), produced by `CostSweep`, runs the real coordinator, `GuidedAgent` and policy through 1,000 seeded simulated incidents per condition:

```bash
bash gradlew :core:run --args="--sweep --out ../evidence/cost-sweep"
```

Assumptions: an unanswered call rings 30 s, an answered call lasts 45 s, the user replies 5 s after the question, and 80% of answered calls end with help promised. Times are simulated, not phone times. The output is identical on every run.

**The shipped policy:** retry after 30 s, **no call limit**. Each incident is followed for 10 simulated minutes; help not confirmed by then counts as not confirmed, and every dial in that time counts in the cost.

| Contacts answer | Incidents with help confirmed within 10 min | Median time to confirmed | 90th percentile | Dials per confirmed help, failed ones included | User answers per confirmed help |
|---|---|---|---|---|---|
| 90% | 100.0% | 50 s | 130 s | 1.42 | 2.26 |
| 70% | 100.0% | 50 s | 190 s | 1.80 | 2.24 |
| 50% | 99.0% | 110 s | 310 s | 2.65 | 2.29 |
| 30% | 92.7% | 170 s | 430 s | 4.33 | 2.33 |

**Against a limit of 3 attempts** (the policy until December 4, 2026), on the same seeds:


| Contacts answer | Incidents with help confirmed | Median time to confirmed | 90th percentile | Dials per confirmed help, failed ones included | User answers per confirmed help |
|---|---|---|---|---|---|
| 90% | 97.5% | 50 s | 130 s | 1.41 | 2.29 |
| 70% | 90.7% | 50 s | 170 s | 1.82 | 2.36 |
| 50% | 79.7% | 50 s | 170 s | 2.42 | 2.47 |
| 30% | 55.9% | 110 s | 170 s | 4.22 | 3.02 |

**What this changes in the recommendation.** When contacts answer often (70% or more), the limit hardly matters: both policies confirm almost every incident with under 2 dials each. When they rarely answer (30%), the limit decides the outcome: 3 attempts confirm 55.9% of incidents, no limit confirms 92.7% within 10 minutes, for about the same dials per confirmed help (4.33 against 4.22). The price is time and calls to the contact line: the 90th percentile rises from 170 s to 430 s, and an incident that never gets an answer dials about once a minute until the person stops it (`CostSweepTest`). That is why the shipped app has no limit but has **Stop automatic calls** and **Settings → Automatic calls** (threat T12). The sweep starts calling after the description, as in the explain-first flow; with call on start the first dial comes earlier by however long the person takes to start talking.

The harness checks itself: in the limited conditions every simulated share sits inside its 95% interval around the closed form 1 − (1 − 0.8 × answer rate)^attempts, so the policy neither stops early nor calls extra.

## 2. Varying the limiting conditions

| Change (from 50% answer, 30 s, 3 attempts) | Confirmed | 90th percentile time | Dials per confirmed help |
|---|---|---|---|
| Baseline | 79.7% | 170 s | 2.42 |
| Retry after 15 s | 79.1% | 140 s | 2.46 |
| Retry after 60 s | 77.7% | 230 s | 2.51 |
| Retry after 120 s | 78.2% | 350 s | 2.51 |
| At most 2 attempts | 63.6% | 110 s | 2.49 |
| At most 5 attempts | 91.1% | 250 s | 2.58 |
| 30% answer, at most 5 attempts | 72.9% (from 55.9%) | 290 s | 4.38 |
| 70% answer, no signal for the first 120 s | 90.8% | 390 s (from 170 s) | 1.78 |

## 3. Where this changes the recommendation

- **The attempt limit is the setting that decides outcomes.** With contacts that answer 70% of the time or more, 3 attempts confirm help in about 9 of 10 incidents. At 50% or less, 3 attempts leave 1 in 5 to almost half of incidents with no confirmed help when the app stops. Going to 5 attempts adds 11 to 17 points for about 0.4 to 0.8 extra dials per incident. **Decision (December 4, 2026):** the app ships with **no limit**. With a limit, a hard-to-reach line ends the search for help while the person still needs it; with no limit, section 1 shows 92.7% confirmed within 10 minutes at a 30% answer rate against 55.9% with 3 attempts, for about the same dials per confirmed help. The cost is repeated calls (about one a minute while nobody answers), which the user can stop (**Stop automatic calls**) or prevent (**Settings → Automatic calls**); see threat T12. A deployment that must cap calls can set `maxAttemptsTotal` in `policy.json`, and `CallNumbersTest` checks that with a limit the app never claims Call help will try again after the last allowed call.
- **The retry interval moves time, not success.** From 15 s to 120 s, the confirmed share stays between 77.7% and 79.7%, within sampling noise, but the 90th percentile time grows from 140 s to 350 s. In this model a shorter interval is simply faster. The 30 s default is a judgment that a real dispatch line may still be busy right after a missed call, which this model does not capture. It is not a measured optimum.
- **A signal outage costs its own length, plus the wait for an open check in this model.** Two minutes without service do not change the confirmed share, because the pending attempt starts once when service returns (`04_signal_returns`). The median goes from 50 s to 230 s (90th percentile 390 s). About 120 s of that is the outage. The rest is because the simulated person describes what happened, gets a yes/no check, and never answers it, so the call that comes due waits the full 60 s cap for the answer (`CallResumeTest`). With the wait turned off the median is 170 s. A person who answers the check within a few seconds gets the call right after the answer, so 230 s is the worst case.

## 4. Constraints of the optional on-device model

Measured on a Samsung Galaxy A34 with 8 GB (from `NOTES.md` and [`eval-out/on-device-results.md`](../eval-out/on-device-results.md)):

| Model | Load time | Memory while loaded | Topic suggestion | Right topic on 30 unmatched sentences |
|---|---|---|---|---|
| Gemma 3n E2B int4 | 22 to 47 s on GPU | about 4.5 GB | median 3.2 s | 27/30, none for 8 neutral sentences |
| Gemma 3 1B int4 | about 7 s on GPU | about 1.5 GB | median 1.2 s | 11/30, a topic for all 8 neutral sentences |

Loading a second copy of Gemma 3n exhausted memory, and Android killed the app and several background processes. Matching a dispatcher instruction to an animation needed under 1 s; no model met that on the phones tried (best usable median 2.6 s; [`animation-matching-experiments.md`](animation-matching-experiments.md)).

**Where this changes the recommendation:**

- The model is optional. All 13 guided fixtures pass with no model, and only unmatched sentences lose anything (fixture 09, [`agent-decision-comparison.md`](agent-decision-comparison.md)).
- On phones with less than about 8 GB, or when the 22 to 47 s load would land during an incident, run without the model.
- Gemma 3 1B is faster and smaller but not acceptable: it proposed a topic for every neutral sentence.
- For animations, latency ruled out every model, so the final design is a manual browser.

## 5. A model choosing every step, against rules: cost per success

The original design let a model choose every tool (ReAct, `AgentLoop`). On the 18 legacy scenarios
([`evidence/legacy-suite/`](../evidence/legacy-suite/), scripted stand-in model) both controllers
reach the same outcomes, so the difference is pure cost:

| Per confirmed incident (16 of 18 scenarios confirm) | ReAct loop | Rule-based baseline |
|---|---|---|
| Controller steps | 7.25 | 5.0 (the loop needs 45% more) |
| User interactions | 7.75 | 4.88 (59% more) |
| Dials | 1.56 | 1.56 |
| Invalid tool calls caught by the validator (whole suite) | 4, plus 1 unparseable output | 0 |
| Prompt size | about 2,400 tokens per confirmed incident (156,018 characters in 116 steps) | none |

At the measured 5 tokens/s of Gemma 3n on the phone, re-reading prompts of that size at every step
would add minutes per incident. Together with the quality results in section 4, this is why the app
uses `GuidedAgent` and gives the model one bounded decision ([`agent-decision-comparison.md`](agent-decision-comparison.md)).

## 6. Phone and network cost

Each dial is a normal cellular call to a configured test number. The app sends no text messages and has no `INTERNET` permission, so it uses no data. Dials per confirmed help (section 1) is therefore also the number of billed calls per confirmed help.
