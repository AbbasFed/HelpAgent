# Offline animation matching experiments

These trials ran on December 3, 2026. Phone tests used a Samsung Galaxy S21 Ultra.

We tested whether HelpAgent could turn a typed dispatcher instruction into the right clip from a 14-animation catalog. The goal was a correct result within one second, with the option to return no suggestion when the wording was ambiguous or outside the catalog. The fastest trial still produced wrong suggestions on the broader evaluation. We chose an [offline animation browser](animation-library.md) with manual clip selection.

## Android app trials

| Build | What we tested | What we observed |
|---|---|---|
| **0.4 Device QA** | Exact aliases, a conservative one-word typo correction, ordered direct matches for multiple supported actions, and an optional on-device model check for a single candidate. The change included a bounded response parser for Android. | The QA sheet specified 14 actions, typo variants, and seven wording or navigation cases. The sheet records expected behavior. It has no completed scorecard for this build. |
| **0.5 AI Match Test** | Let the standard Gemma 3n model choose from the full 14-clip catalog, with tests for paraphrases, typos and conflicting requests. | The GPU model loaded in **10,537 ms**. Searches made before it was ready returned unavailable. Three logged searches took **7,591, 4,199 and 4,131 ms**. On the last two, the first model output arrived at about **2.6 s** and generation finished at about **3.3 s**. The warm app searches were still above four seconds. |
| **0.6 Speed Test** | Compared preparing the fixed numbered catalog in advance with sending it on every standard search. The model could return up to four ordered IDs under an **8 s** search budget. | Both preparation attempts logged `catalogPreparationFailed=IllegalStateException`. Standard searches took **4,278, 5,997 and 4,657 ms**, and included a wrong result. The prepared Android path produced no timing comparison. |
| **0.7 Match Test** | Returned to standard inference with named clip keys. Refined the distinction between breathing and responsiveness, requests and reports, and applied checks for negation, conditions and unsupported actions. | Four recorded results were correct. Check breathing took **5,526 ms**, check responsiveness took **4,104** and **4,022 ms** on two requests, and chest hand placement took **4,038 ms**. The wording fix helped these cases, while latency remained 4–6 s. |
| **0.8 Matcher Trial** | Added an optional text-only **Gemma 3 270M Q8** model alongside Gemma 3n. The app reported the selected backend and included a ten-case matcher benchmark with a warm-up. | The GPU benchmark stopped after two of ten cases. Both replies arrived in about **0.7–0.8 s** and emitted padding such as `<pad>`. **0/2** produced a usable, correct result. |
| **0.9 Matcher Trial** | Restricted the compact model to one catalog label or an abstention, capped its reply at ten tokens, and added early completion on a finished label. | The patch addressed reply formatting. A separate set of scored 0.9 phone results was unavailable. |
| **0.10 CPU Trial** | Forced CPU inference for the 270M model and tested a bounded parser for leading padding. Kept the single-label output. | The run stopped after six of ten cases. **3/6** were correct, **1/6** returned the wrong clip, and **2/6** were unavailable. **0/6** were correct within a second. The usable-reply median was **2,571 ms**, and the slowest usable result was **2,614 ms**. |

The early QA sheet checked search and playback separately. It covered correct labels and typos, ordered direct matches, negation, refusal of unsupported wording, clearing stale results, model availability, and backing out of the library or incident. `HelpAgentVisuals` first-draw logs measure tap-to-render time. The app search logs measure request-to-result time.

### 0.10 CPU cases

| Case | Expected clip | Reported result | App search time |
|---|---|---|---:|
| 1 | Breathing | Breathing | 2,556 ms |
| 2 | Breathing | Breathing | 2,546 ms |
| 3 | Responsiveness (`tap_shout`) | Breathing | 2,614 ms |
| 4 | Chest hand placement | Chest hand placement | 2,586 ms |
| 5 | Chest compressions | Unavailable (invalid reply `check`) | 2,474 ms |
| 6 | Bend the far knee | Unavailable (invalid reply `[knee_`) | 2,517 ms |

## Standalone Qwen benchmark

We isolated model latency with **Qwen3-1.7B Q4_K_M GGUF** and a native CPU runner using llama.cpp revision `4762ad7316dcdec20016ab5985fb46a27902204d`. The runner used six threads, greedy decoding, thinking disabled, and a grammar limited to the 14 IDs plus `none`. The cached run evaluated a fixed catalog prefix once and cleared the previous request's state between cases.

We used a four-input cache comparison and an original 74-input suite with 40 held-out, 10 regression and 24 validation fixtures. A further 20-input suite checked fresh wording. The revised prompt added contrasts such as who moves when the text mentions a knee, and check questions versus conditional commands. It was evaluated on all 94 inputs. The standalone scorer expects `none` for multiple actions, while earlier app tests allowed ordered clips for some direct multi-action requests. Results below use each run's fixture labels.

**Latency** covers request tokenization, relevant cache handling, evaluation and decoding. Model setup, one-time prefix preparation, and UI time were recorded separately or outside this runner. A `none` is correct when expected. A wrong clip is a different animation ID, and a miss is a `none` for a supported input.

| Device and run | Correct | Correct within 1 s | Median | p95 | Wrong clips / misses |
|---|---:|---:|---:|---:|---:|
| Desktop CPU, same four inputs, uncached | 4/4 | 0/4 | 5,293.5 ms | 5,841 ms | 0 / 0 |
| Desktop CPU, same four inputs, cached | 4/4 | 4/4 | 443.5 ms | 543 ms | 0 / 0 |
| Desktop CPU, baseline prompt, original suite | 68/74 | 68/74 | 432 ms | 568 ms | 3 / 3 |
| Desktop CPU, baseline prompt, fresh suite | 14/20 | 14/20 | 402.5 ms | 531 ms | 4 / 2 |
| Desktop CPU, revised prompt, fresh subset | 15/20 | 15/20 | 399.5 ms | 485 ms | 3 / 2 |
| Desktop CPU, revised prompt, full suite | 80/94 | 80/94 | 394 ms | 538 ms | 7 / 7 |
| S21 Ultra CPU, same four inputs, uncached | 4/4 | 0/4 | 51,246 ms | 52,514 ms | 0 / 0 |
| S21 Ultra CPU, same four inputs, cached | 4/4 | 0/4 | 2,631 ms | 3,062 ms | 0 / 0 |
| S21 Ultra CPU, baseline prompt, fresh suite, cached | 14/20 | 0/20 | 3,089.5 ms | 3,826 ms | 3 / 3 |

On desktop, the baseline split was **37/40 held-out, 10/10 regression, and 21/24 validation**. The revised prompt scored **36/40, 8/10, and 21/24** on those splits and **15/20** on the fresh suite. We kept the baseline as the control because the revision lost two previously correct regression cases.

Caching cut the median on the same four phone inputs from **51.25 s to 2.63 s**. The common prefix was 662 tokens. Preparing it took **49.03 s** on the paired phone run and **50.83 s** on the separate fresh run. The paired desktop cache preparation took **5.02 s**. All runs returned valid labels. On the 20 fresh phone inputs, six valid-looking outputs still disagreed with the fixture.

### Fresh phone disagreements

| Test wording | Expected | Returned |
|---|---|---|
| “flex the patient's knee on the other side of their body” | `far_knee` | `none` |
| “the knee furthest away from you needs to be bent” | `far_knee` | `kneel` |
| “bend her nearest knee” | `none` | `kneel` |
| “put the arm that's on your side into position” | `near_arm` | `none` |
| “look for any movement that shows she is breathing” | `breathing` | `none` |
| “bend their farther knee and then roll them toward you” | `none` | `far_knee` |

The saved benchmark rows include the fixture text, labels, latency and evaluated token count for each run. The original Windows runner used ADB to launch the standalone ARM64 executable and read its output. The benchmark pack contains its C++ source, the original prompts, fixtures and scorer. These are synthetic text fixtures.

- [Qwen case-level results](animation-matching-data/qwen-results.tsv)
- [Run setup and prefix preparation times](animation-matching-data/qwen-runs.tsv)

## Compact deterministic matcher

We also tried a small deterministic matcher with a rejection check after the Qwen phone errors. The reported desktop result on the same 20 fresh-suite inputs was **18/20 correct**, with a **6 ms median**. Both errors on that suite were missed matches. We had already inspected the wording in that suite and used failures to develop this candidate, so the result measures performance on known test cases.

The broader evaluation still returned **two wrong suggestions**, including one where the input described an action. The exact broader denominator was unavailable in the retrieved results. The compact candidate remained a desktop experiment. A follow-up using fresh mock dispatcher messages from teammates was proposed and no scored run was recorded.

## Decision and verification

The standard Android model exceeded the one-second target. The compact GPU trial returned unusable padding. Caching and the deterministic candidate improved speed, but both still produced wrong clip suggestions on broader wording. The final design lets the helper filter the catalog by title or topic and tap the clip they intend to open.

The standalone 18-clip preview passed the team's offline smoke check on the S21 Ultra. Search narrowed the list, and the four newly exposed clips opened offline. That check covered the preview app. The regular-app integration is in [commit `f2d62a9`](https://github.com/AbbasFed/HelpAgent/commit/f2d62a9a55f17b9406edcdd47413f4fe867de00a).

## Source record

The Qwen scores above were recalculated from `HelpAgent-Matcher-Benchmark.zip` and the December 3 phone TSVs with the bundled scorer. Android behavior comes from the `HelpAgent-Animation-QA.md` checklist, the matching-trial patches and the team's phone log excerpts. The compact matcher result comes from the recorded project summary for `HelpAgent-Compact-Matcher-Evaluation.zip`. Where a checklist, patch, or summary lacks a measured value, the result is marked unavailable.
