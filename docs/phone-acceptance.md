# Phone acceptance and the manual baseline

This is the run on a real phone that the simulator cannot replace. It checks whole tasks on fresh cases with a second observer, compares them with a person using a plain phone and notes, and repeats the key failures at the real Android interfaces. Fill in the tables as you go and commit this file with the screenshots and logs.

## Setup (record before starting)

| Field | Value |
|---|---|
| Code commit (`git rev-parse --short HEAD`) | |
| APK built from that commit (`app-debug.apk`, size or SHA-256) | |
| Phone, Android version | |
| Contact phones (teammates who agreed, numbers not written here) | test1: , test2: |
| Operator / second observer | / |
| Model installed? | No (all runs below are with no model unless stated) |

Rules: synthetic incidents only; no real person is hurt; only the configured test phones are called. Save evidence under `evidence/phone/` (screenshots, `adb logcat -s HelpAgentJournal > journal.txt`, screen recordings). Remove phone numbers before committing.

## A. Whole tasks on fresh cases

Use **10 incident cards** built from the held-out sentences (`eval/heldout/cases.csv`, after scoring): one `report` sentence, one `place` sentence, and a script for the contact phone ("do not answer the first call", "answer and say an ambulance is coming in 10 minutes", and so on). Write the expected final state on each card **before** the run.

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
