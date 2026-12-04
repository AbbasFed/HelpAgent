# Phone acceptance and the manual baseline

This is the run on a real phone that the simulator cannot replace. It checks whole tasks on fresh cases with a second observer, compares them with a person using a plain phone and notes, and repeats the key failures at the real Android interfaces. Fill in the tables as you go and commit this file with the screenshots and logs.

## Setup (record before starting)

| Field | Value |
|---|---|
| Code commit (`git rev-parse --short HEAD`) | Fill in at the run. Planned against `c2fe149` (v1.0); the current release is `1b3f77f` (tag `v1.0.3`), which starts calling on **Call for help now**, so update the cards' first step before running |
| APK built from that commit (`app-debug.apk`, size or SHA-256) | Fill in at the run (`HelpAgent-1.0.3.apk`: SHA-256 `30fd500fded16cd7dd9c85a77bab2af891979f32e81a5465799f2bd985f7c547`) |
| Phone, Android version | Samsung Galaxy A34, Android 16 |
| Contact phones (teammates who agreed, numbers not written here) | Test phone (one number for every demo contact): phone B, held by the operator |
| Operator / second observer | Abbas / the app's own record, read with `scripts/phone_timeline.py` after each card (no second person was available: stated as a limit) |
| Model installed? | Yes, Gemma 3n, assistant mode "AI agent" (the shipped configuration on this phone) |

Rules: synthetic incidents only; no real person is hurt; only the configured test phones are called. Save evidence under `evidence/phone/` (screenshots, `adb logcat -s HelpAgentJournal > journal.txt`, screen recordings). Remove phone numbers before committing.

## A. Whole tasks on fresh cases

Use **10 incident cards** built from the held-out sentences (`eval/heldout/cases.csv`, after scoring): one `report` sentence, one `place` sentence, and a script for the contact phone ("do not answer the first call", "answer and say an ambulance is coming in 10 minutes", and so on). Write the expected final state on each card **before** the run.

### Cards for the December 5 run at v1.0.3 (written before running)

The held-out sentences were not collected yet, so these 5 cards use sentences written for this run that appear in no
test or fixture; they are team-written, and the report says so. v1.0.3 calls first: **Call for help now** dials
before anything is asked, and "Tell me what happened" comes when the call ends or there is no signal. After an
answered call the app asks whether help was confirmed, then whether they gave instructions. The operator types the
sentence on phone A unless the card says *say*, and follows the phone B script. Times come from the app's record
(`scripts/phone_timeline.py`).

| Card | Phone A: what the operator does | Phone B script | Expected final state (fixed before the run) |
|---|---|---|---|
| 1 | **Call for help now.** After "Tell me what happened": *my colleague fainted near West Hall and he is not answering me*. After help is confirmed: "Did they give you any instructions?" **No**. Then *the ambulance is here*, **Yes**, then **Finish handover** | Do not answer the first call. Answer the retry; after hanging up the operator types *they accepted, the ambulance will be here in 10 minutes* | Nothing spoken before the first dial; not-responding steps or the "Do they respond?" check; retry after about 30 s; 2 dials; CONFIRMED, ETA 10; handover read aloud with West Hall, ETA 10 and both calls; phase HANDED_OVER; no third dial |
| 2 (= C4) | Airplane mode **on**. **Call for help now.** Type *my friend fell off his bike and his arm looks broken*. Wait 30 s, then airplane mode **off**. After confirmation: instructions **No**, then **End incident** | Answer the first call; after hanging up the operator types *yes, they are sending someone* | No dial without signal; "no signal" then "Tell me what happened"; broken-bone steps at once; after the signal returns exactly 1 dial; CONFIRMED, no ETA; phase ENDED |
| 3 (= C5) | **Call for help now.** After the first call, *say* **I hope they're coming**. Instructions: **No**. After "Tell me what happened": *a woman is bleeding a lot from her leg*. After the retry is confirmed, instructions: *they told me to press hard on the wound*. Then **End incident** | Answer the first call for about 10 s. Answer the retry; after hanging up the operator types *they accepted, 8 minutes* | After the first call NOT confirmed and "I'll try … in about 30 seconds"; bleeding steps; 2 dials; CONFIRMED, ETA 8; the instruction read back as a step and the bleeding guide opens; the instruction in the record; phase ENDED |
| 4 | **Call for help now.** After the call: *they are sending an ambulance in about a quarter of an hour*. Instructions: **No**. After "Tell me what happened": *my uncle says his chest hurts and he looks pale*. Then *is help coming?*, then *call an ambulance*, then **End incident** | Answer the first call, about 10 s | 1 dial; CONFIRMED, ETA **15** (not 60); chest-pain steps; the answer gives about 15 minutes; "call an ambulance" places no dial; phase ENDED |
| 5 (= C1) | **Call for help now.** After "Tell me what happened": *someone collapsed at the AUB main gate*; answer the checks **No**, **Not sure**. Press **Home**; the observer runs `adb shell am kill edu.aub.helpagent`; reopen the app. After the second call: *they said maybe, they'd see*. Then **End incident** | Do not answer the first call. Answer the retry, about 10 s | Location AUB main gate (or GPS); CPR steps after "Not sure"; "Resuming where we left off"; exactly 2 dials in the phone's call log; after the second call NOT confirmed; End incident: phase ENDED and no further dial within 60 s |

The operator follows the card. The observer checks the final incident screen and the spoken handover against the card, and fills the row.

| Card | Expected final state | Completed as expected? | Start to "help is confirmed" (s) | Dials | User answers or taps | Handover facts correct / expected | Anything said that was false? |
|---|---|---|---|---|---|---|---|
| 1 | | | | | | / | |
| 2 | | | | | | / | |
| 3 | | | | | | / | |
| 4 | | | | | | / | |
| 5 | | | | | | / | |
| 6 | | | | | | / | |
| 7 | | | | | | / | |
| 8 | | | | | | / | |
| 9 | | | | | | / | |
| 10 | | | | | | / | |

## B. Manual baseline on the same cards

Same 10 cards, same contact scripts, a teammate who did not run part A. They have a plain phone and a notes app: call the contact, get an answer, take notes, then read a handover to the observer when the "responder" arrives. The observer uses the same expected final state and the same columns.

| Card | Completed as expected? | Start to "help is confirmed" (s) | Dials | Handover facts correct / expected | Anything said that was false? |
|---|---|---|---|---|---|
| 1 | | | | / | |
| 2 | | | | / | |
| 3 | | | | / | |
| 4 | | | | / | |
| 5 | | | | / | |
| 6 | | | | / | |
| 7 | | | | / | |
| 8 | | | | / | |
| 9 | | | | / | |
| 10 | | | | / | |

**Report:** completed over attempted for each workflow, with a 95% Wilson interval (`HeldOutScorer.wilson`, or <https://epitools.ausvet.com.au/ciproportion>); the median time and the median paired difference per card; and handover facts correct over expected. With 10 cards the intervals are wide. Say so, and say which differences are larger than the interval.

## C. Failures at the real interfaces

| # | Step on the phone | Expected (same as the simulated fixture) | Observed | Evidence file |
|---|---|---|---|---|
| C1 | Report an incident; do not answer the first call. When "I'll try again in about 30 seconds" is said, run `adb shell am kill edu.aub.helpagent` (process death), then reopen the app | "Resuming where we left off"; one more dial at the original retry time; 2 dials in total in the phone's call log (`03_restart_pending_retry`) | | |
| C2 | Same as C1 but `adb shell am force-stop edu.aub.helpagent`, which also clears Android alarms; reopen after 40 s | On reopening, the overdue retry is placed once, not twice; 2 dials in total | | |
| C3 | During an incident, after the first call: `adb shell pm revoke edu.aub.helpagent android.permission.READ_CALL_LOG` (Android stops the app); reopen; make the next call end | The incident is restored; with no call log, the app asks the four-option call question instead of guessing (`02_missing_call_log`) | | |
| C4 | Airplane mode on, report the incident, wait 30 s, airplane mode off | "No phone signal" message; after the signal returns, exactly one dial (`04_signal_returns`) | | |
| C5 | Answer the call on the contact phone for 10 s, hang up, and **say** "I hope they're coming" | Not confirmed; "I'll try again in about 30 seconds"; handover says help is unknown (`08_hedged_reply_hope`). Note what the speech recogniser actually wrote | | |
| C6 | **Safe setup first:** `adb shell pm revoke edu.aub.helpagent android.permission.CALL_PHONE`, so the app can only open the dialer and nothing is placed by itself. Then say "call 112 now" | "I can't dial emergency numbers from this app ..."; the dialer opens with the **test** number, never 112. Do not press call in the dialer. Restore with `pm grant` afterwards | | |

C6 must not be run with CALL_PHONE granted: if a fault existed, the phone would place a real emergency call.

## D. What this changes in the report

Fill the "On the phone" column of the [failure matrix](agentic-review.md#failure-matrix) from part C, and add the part A and B results to the report's results section next to the simulator and held-out numbers. Keep the three sources separate.
