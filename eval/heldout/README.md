# Held-out sentences

Every accuracy number elsewhere in this repository comes from sentences the team wrote and then tuned against. This folder holds sentences written by people outside the team, frozen before scoring and scored once. It is the measure of how the deterministic parsers do on wording nobody optimised for.

## Order of steps

The order is the protection against tuning, so it is fixed.

1. **Code first.** All parser changes are committed before any held-out sentence is read by a team member.
2. **Collect.** Writers outside the team fill in [`TEMPLATE.csv`](TEMPLATE.csv) (columns `writer`, `kind`, `sentence`, `meaning`). One collector merges them into `cases.csv` and gives each row an `id`. The collector does not run the app on them.
3. **Label.** A team member fills the `label` column from the writer's `meaning` only, using the label rules below. Labels are not changed after this step.
4. **Freeze.** Commit `cases.csv` and fill in [`FREEZE.md`](FREEZE.md) with the commit hash and the SHA-256 of `cases.csv`.
5. **Score once.**
   ```bash
   bash gradlew :core:run --args="--heldout ../eval/heldout/cases.csv --out ../evidence/heldout"
   ```
   Commit `evidence/heldout/results.md` as produced. Check the thresholds in [`THRESHOLDS.md`](THRESHOLDS.md), which were committed before step 2.
6. **After scoring.** If a fix follows, the first results stay as the reported held-out result. The failing sentences move to a development test, and the fix is described as tested on the development set only.

## Instructions for writers

Send this to each writer. Writers are anonymised as W1, W2, W3 in the file.

> Imagine you are with someone who is hurt or unwell somewhere in Beirut, and a phone app is helping you. Write the sentences you would actually say to it, quickly and in your own words. Spelling and grammar do not matter. Please do not look at the app or its code first.
>
> For each sentence, also write in plain words what you meant (the `meaning` column).
>
> - **report** (8 sentences): what you would tell the app about the person.
>   Meaning: what is wrong with the person, or "nothing medical" if it is not about their condition.
> - **call_reply** (8 sentences): you just phoned for help; tell the app how the call went. Make about half of them cases where help was clearly promised, and the rest cases where it was not (nobody answered, they refused, they were vague, you are not sure).
>   Meaning: what actually happened on the call.
> - **arrival** (3 sentences): what you would say about when help will arrive.
>   Meaning: the number of minutes, or "no time given".
> - **place** (3 sentences): where you are.
>   Meaning: the place you meant.

## Label rules (step 3)

| kind | label |
|---|---|
| report | One or more topic ids from `core/src/main/resources/data/cards.json` (`guidance`), separated by `\|`, or `none` |
| call_reply | `ACCEPTED` (help was promised), `NO_ANSWER` (nobody answered or the call did not connect), `REACHED_NOT_CONFIRMED` (someone answered but help was not promised), `UNSURE` (the user does not know), or `NONE` (not about the call) |
| arrival | Minutes as a whole number, or `none` |
| place | Landmark ids from `core/src/main/resources/data/landmarks.json` separated by `\|`, or `none` when the place is not in the list |

When the meaning is unclear, label it from the writer's meaning, not from what the app might do, and note the doubt in the `meaning` column. Do not drop a row.
