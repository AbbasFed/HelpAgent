# Fresh cases: a test set written without seeing the code

Every other test sentence in this project was written by the people who wrote the matcher. This
folder holds sentences written by someone who has **not** read the code, keyword lists or other
tests, so the result says how the app does on sentences it was not tuned for.

## Rules for the writer

1. Do not open `cards.json`, `SpeechParsers.kt`, `FeatureAccuracyTest.kt` or any other test.
2. Write what a stressed bystander would really say or type, in your own words: short, messy,
   misspelled is fine. Mix easy and hard ones.
3. Write the expected answer **before** anything is run, then commit the file. The commit time is
   the proof that the expectations were frozen.
4. Do not change a sentence or an expectation after the run. Misses and wrong answers are reported
   as they are.

## Format: `cases.csv`

One line per sentence: `kind,sentence,expected,author`. Put the sentence in double quotes if it
contains a comma.

| kind | What the app must decide | `expected` |
|---|---|---|
| `topic` | Which first-aid steps fit what the person describes | every topic id that would be reasonable, separated by `;`; or `none` if no first aid should be given (e.g. "he is fine now") |
| `outcome` | After a call: what the other side said | `ACCEPTED` (help is coming), `NO_ANSWER`, `REACHED_NOT_CONFIRMED` (talked, but no promise), `UNSURE`, or `none` |
| `eta` | How many minutes until help arrives | a number, or `none` |
| `place` | Which known place the person is at | a landmark id below, or `none` |
| `question` | Is this a question about the incident (help, calls, time)? | `yes` or `no` |

**Topic ids:** `not_breathing` (not breathing), `choking`, `unresponsive` (not responding),
`heavy_bleeding` (bleeding), `seizure`, `chest_pain`, `stroke` (stroke signs), `burn`, `head_neck`
(fall or head injury), `fracture` (broken bone), `vomiting`, `dizzy` (dizzy or faint), `cold`
(cold or shivering), `food_drink` (food or water), `moving` (moving the person).

**Landmark ids:** `l_aub_main_gate`, `l_lau_main_gate`, `l_corniche_manara`, `l_corniche_ramlet`,
`l_bliss_street`, `l_hamra_street`, `l_jafet_library`, `l_west_hall`, `l_college_hall`,
`l_green_oval`, `l_aub_beach`, `l_sea_gate`, `l_medical_gate`, `l_pigeon_rocks`,
`l_manara_lighthouse`, `l_sanayeh_garden`, `l_verdun`, `l_sodeco`, `l_sassine`,
`l_martyrs_square`, `l_nejmeh_square`, `l_zaitunay_bay`, `l_gemmayzeh`, `l_mar_mikhael`,
`l_charles_helou`, `l_cola`, `l_sports_city`, `l_badaro`, `l_horsh_beirut`, `l_museum`,
`l_ain_mreisseh`, `l_clemenceau`.

**Suggested mix (40 lines):** 20 `topic` (including 4 where no first aid fits), 8 `outcome`,
4 `eta`, 4 `place`, 4 `question`.

## Run

```powershell
.\gradlew.bat :core:run --args="--fresh ../fresh-cases/cases.csv"
```

The result is written to `eval-out/fresh-cases.md`: a summary per kind and every case with what
the app did.
