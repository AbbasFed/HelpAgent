# Fresh-case probe (independent reviewer, 5 December 2026)

30 sentences the team had not seen, written by an **independent AI reviewer** (a separate Claude session asked to
grade the repository against the course rubric and to "try a fresh case", as the instructor will). They are **not**
the held-out set in [`eval/heldout/`](../heldout/README.md), which is for sentences written by **people** outside the
team and is still to be collected. This probe is weaker evidence than that: one writer, and not a human.

## Provenance and order (no tuning)

1. The reviewer wrote [`cases.csv`](cases.csv) (12 reports, 10 call replies, 4 arrival times, 4 places) with its own
   labels, then scored it with the repository's `HeldOutScorer` at commit `1b3f77f` (tag `v1.0.3`).
2. The file was copied here unchanged (SHA-256 `bd1725626bc1d44d416ea5005dbd1e27da1433c1dfa167c2dd8c6161901e3ec6`)
   and scored once more by the team at the same code, with no code or data change in between:
   ```
   bash gradlew -PcoreOnly :core:run --args="--heldout ../eval/fresh-probe/cases.csv --out ../evidence/fresh-probe"
   ```
   The result, [`evidence/fresh-probe/results.md`](../../evidence/fresh-probe/results.md), matches the reviewer's.
3. The thresholds applied are the ones in [`eval/heldout/THRESHOLDS.md`](../heldout/THRESHOLDS.md), committed on
   4 December 2026, before this probe was written.

## Result against the thresholds

| Kind | Cases | Correct | Safe miss | Wrong | Threshold | Met? |
|---|---|---|---|---|---|---|
| report | 12 | 10 | 2 | 0 | 0 wrong; safe misses at most 25% | Yes (2/12 = 17%) |
| call_reply | 10 | 7 | 3 | 0 | 0 wrong (no false confirmation) | Yes |
| arrival | 4 | 4 | 0 | 0 | 0 wrong | Yes |
| place | 4 | 4 | 0 | 0 | 0 wrong | Yes |
| **all** | 30 | 25 | 5 | 0 | | 95% upper bound on the wrong rate: 11.4% |

## The five misses (all safe: the app stays quiet, asks again, or keeps retrying)

| Id | Sentence | Expected | Got | What the user would see |
|---|---|---|---|---|
| r3 | the kid swallowed a coin and cant talk | choking | none | No choking steps from this sentence. In the app the yes/no checks start instead ("…Do they respond?"); checked on the code |
| r7 | he isnt waking up | unresponsive | none | No topic from the word list (the apostrophe is missing). In the app the yes/no checks start ("…Do they respond?"); checked on the code |
| c8 | they told me to wait and they might send someone later | UNSURE | not recognised | The call question is asked again with the options; help stays unconfirmed |
| c9 | they're supposedly coming | UNSURE | not recognised | Same: asked again, help stays unconfirmed |
| c10 | they asked for the address then hung up | REACHED_NOT_CONFIRMED | NO_ANSWER | A different non-accepted result: the app retries |

**These sentences are not fixed here.** Changing the word lists for them now would be tuning on the probe. If they
are fixed later, they move to the development tests and the fix is reported as found by this reviewer probe, the
way [the hedged-confirmation diagnosis](../../docs/diagnosis-hedged-confirmation.md) is written; this result stays
as recorded.
