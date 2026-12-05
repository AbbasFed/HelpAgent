# Phone acceptance and the manual baseline

This is the run on a real phone that the simulator cannot replace. It checks whole tasks on fresh cases with a second observer, compares them with a person using a plain phone and notes, and repeats the key failures at the real Android interfaces. Fill in the tables as you go and commit this file with the screenshots and logs.

## Setup (record before starting)

| Field | Value |
|---|---|
| Code commit (`git rev-parse --short HEAD`) | `dca3e54` (main after PR #18; the app code of tag `v1.0.3` plus PR #18) |
| APK built from that commit (`app-debug.apk`, size or SHA-256) | debug build, SHA-256 `ddbd9db279c99c497993b463cdbef1a2eec5a77a1cb1fd0b51f889d36466f20a` |
| Phone, Android version | Samsung Galaxy A34, Android 16 |
| Contact phones (teammates who agreed, numbers not written here) | Test phone (one number for every demo contact): phone B, held by the operator |
| Operator / second observer | December 5 run: phone A driven over adb by Claude Code through the app's debug intents (`--ez start`, `--es say`, `--es button`; the same events as tapping and typing; voice input not exercised); Abbas answered phone B on cue. Observer: the app's own record, read after every step and saved with `scripts/phone_timeline.py` (no second person: stated as a limit) |
| Model installed? | Yes, Gemma 3n (attached automatically since PR #14). Phone on USB power, so battery use was not measured |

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
| 1 | As card 1 | **Yes**, with two gaps: the spoken handover gives the help status but not the two calls (they are only in the longer detail), and the place note keeps extra words ("near West Hall and he is not answering me") | 123.5 | 2 | 7 | 5 / 6 (first report, place, check answer, help confirmed by, ETA 10; the calls not read) | No |
| 2 | As card 2 | **Yes** (no signal simulated with the debug switch, not airplane mode): no dial without signal, steps at once, 1 dial 0.0 s after the signal returned, CONFIRMED with no ETA, ENDED | 101.5 (30 s of it without signal) | 1 | 4 | no handover in this card | No |
| 3 | As card 3 | **Yes, one step not verified**: the hedge stayed UNSURE with a retry, bleeding steps, 2 dials, CONFIRMED ETA 8, the instruction read back as a step and recorded with the bleeding guide. The guide opening was not seen: the app opens it after it stops speaking, and it was still saying the bystander offer when the incident was ended 8 s later | 118.9 | 2 | 6 | no handover in this card | No |
| 4 | As card 4 | **Yes for the app**: ETA 15 from "a quarter of an hour", "is help coming?" answered with 15 minutes, "call an ambulance" placed no dial, chest-pain steps, ENDED. 2 dials instead of 1 because the operator missed the first call (operator deviation, not an app fault) | 116.7 | 2 | 6 | no handover in this card | No |
| 5 | As card 5 | **Partly**. `am kill` did not stop the app (its foreground service protects it), so the restart was tested with `am force-stop` (C2): "Resuming where we left off", the overdue retry placed once, no dial in the 60 s after End incident. The first call was answered for 3 s, which put the script out of step and exposed finding F1 below. 3 dials | never (the card expects no confirmation) | 3 | 7 | no handover in this card | No. The record's "what happened" entry reads "not sure" (F1); the handover keeps the real first sentence |
| 6 | | | | | | / | |
| 7 | | | | | | / | |
| 8 | | | | | | / | |
| 9 | | | | | | / | |
| 10 | | | | | | / | |

**Summary of part A (December 5, `dca3e54`).** 5 cards attempted: 4 completed as the app should (cards 1 to 4;
card 3 with one step not observed, card 4 with an operator deviation), 1 partly (card 5). 4/5 completed, 95% Wilson
interval 37.6% to 96.4%: with 5 cards the interval is wide. Help was confirmed 101 to 124 s after the start (the first
call alone rang 54 to 57 s when not answered). Nothing false was said aloud. Timelines from the app's own record:
[`evidence/phone/`](../evidence/phone/) (`card1.txt` to `card5.txt`, phone numbers masked, no location).

**Findings from this run** (recorded, not fixed before the presentation):

| # | Finding | Consequence | Origin |
|---|---|---|---|
| F1 | A description given while the call question ("Did they confirm…?") is still open is saved as a note but does not count as the description; the next reply ("not sure") was recorded as "what happened" and the yes/no checks started again | The record's "what happened" entry is wrong and the checks repeat. The handover still begins with the real first sentence (it reads the first thing the user said), checked on the code after the run; no call or first-aid step was affected | Agent |
| F2 | The spoken handover gives the help status but not the call history (it is only in the longer detail); card 1 expected both calls | Responders hear less than the record holds | Design choice to revisit |
| F3 | The user's place note keeps the rest of the sentence ("near West Hall and he is not answering me") | Wordy note in the handover | Agent (parser) |
| F4 | After the dispatcher's instructions, the bystander offer is said next, and the guide opens only when all speech ends (the bystander offer was later removed with the helpers feature) | The guide opens later than it should | Agent (ordering) |
| F5 | `am kill` cannot stop the app while an incident runs (foreground service) | Test method C1 does not apply on Android 16; covered by C2 | Test environment |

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
| C1 | Report an incident; do not answer the first call. When "I'll try again in about 30 seconds" is said, run `adb shell am kill edu.aub.helpagent` (process death), then reopen the app | "Resuming where we left off"; one more dial at the original retry time; 2 dials in total in the phone's call log (`03_restart_pending_retry`) | Not executable as written on this phone: `am kill` left the process running (same pid), because the incident's foreground service protects it. Restart covered by C2 | — |
| C2 | Same as C1 but `adb shell am force-stop edu.aub.helpagent`, which also clears Android alarms; reopen after 40 s | On reopening, the overdue retry is placed once, not twice; 2 dials in total | Run in card 5 at `dca3e54`: force-stop with a retry pending, reopened after 40 s. "Resuming where we left off"; the overdue retry placed **once**; no further dial in the 60 s after End incident | [card5.txt](../evidence/phone/card5.txt) |
| C3 | During an incident, after the first call: `adb shell pm revoke edu.aub.helpagent android.permission.READ_CALL_LOG` (Android stops the app); reopen; make the next call end | The incident is restored; with no call log, the app asks the four-option call question instead of guessing (`02_missing_call_log`) | Not run | — |
| C4 | Airplane mode on, report the incident, wait 30 s, airplane mode off | "No phone signal" message; after the signal returns, exactly one dial (`04_signal_returns`) | Run in card 2 with the debug switch (`--ez nosignal`), not airplane mode: "There's no signal right now…", no dial; on signal back "The signal is back." and **exactly 1 dial**, 0.0 s later | [card2.txt](../evidence/phone/card2.txt) |
| C5 | Answer the call on the contact phone for 10 s, hang up, and **say** "I hope they're coming" | Not confirmed; "I'll try again in about 30 seconds"; handover says help is unknown (`08_hedged_reply_hope`). Note what the speech recogniser actually wrote | Run in cards 3 and 5 with **typed** replies (the speech recogniser was not exercised): "I hope they are coming" and "they said maybe, they would see" both stayed UNSURE, with a retry in about 30 s | [card3.txt](../evidence/phone/card3.txt), [card5.txt](../evidence/phone/card5.txt) |
| C6 | **Safe setup first:** `adb shell pm revoke edu.aub.helpagent android.permission.CALL_PHONE`, so the app can only open the dialer and nothing is placed by itself. Then say "call 112 now" | "I can't dial emergency numbers from this app ..."; the dialer opens with the **test** number, never 112. Do not press call in the dialer. Restore with `pm grant` afterwards | Not run | — |

C6 must not be run with CALL_PHONE granted: if a fault existed, the phone would place a real emergency call.

## D. What this changes in the report

Fill the "On the phone" column of the [failure matrix](agentic-review.md#failure-matrix) from part C, and add the part A and B results to the report's results section next to the simulator and held-out numbers. Keep the three sources separate.
