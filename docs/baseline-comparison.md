# Who needs this, and HelpAgent compared with phoning directly

## Who needs it

**The user:** a bystander (a student, a colleague, a passer-by) who is with someone who has
collapsed, fallen or is bleeding. They are not trained, they are stressed, and they have one phone.

**Current practice:** they phone for help themselves (in Lebanon 140 for the Red Cross, 125 for
Civil Defence, 112 for the police) and follow whatever the dispatcher says.

**What that costs, in the situations this project targets:**

| Situation | Phoning directly | What it costs the bystander |
|---|---|---|
| No cellular signal (basement, mountain road, network outage) | The call fails. They must notice the signal coming back and redial by hand. | Their attention is on the phone, not on the person. |
| Nobody answers, or the line is busy | They redial by hand, guessing how long to wait. | Same; and nothing records how many tries were made or when. |
| They do not know the exact address | They describe it from memory under stress. | Delay; possible wrong location. |
| While waiting, with nobody on the line | No guidance unless a dispatcher is connected. | They guess what to do. |
| Responders arrive | They recount from memory what happened and when. | Times and actions get lost. |
| Other people are standing around | They have to organise them while doing everything else. | Help nearby goes unused. |

**The decision HelpAgent changes:** the bystander no longer has to choose between keeping the
phone at their ear (redialling, waiting for signal) and looking after the person. The agent takes
over the calling loop (when, whom, when to retry, waiting for signal), keeps a timed record, and
gives one fixed first-aid step at a time.

**What it does not replace:** the dispatcher. When a call connects, the bystander talks to a person;
the app only asks afterwards what was promised.

## Comparison by condition (from the tested scenarios)

"Phoning directly" describes what the phone itself does; "HelpAgent" is the behaviour checked by the
scenario or test named in the last column.

| Condition | Phoning directly | HelpAgent | Evidence |
|---|---|---|---|
| Start, no signal | Call fails; bystander must redial later | Waits as `PENDING_NO_SIGNAL`; calls exactly once when the signal returns, even if Android reports it twice | `04_signal_returns` |
| Call not answered | Bystander redials by hand | Reads the phone's call log, says how long it rang, retries after 30 s, at most 3 calls | `01_retry_and_handover`, `03_restart_pending_retry` |
| App or phone restarts mid-incident | Nothing to restore | Incident, pending retry and dial count restored | `03_restart_pending_retry`, `PersistenceRestoreTest` |
| Help confirmed, then more taps or signal changes | A second call to the same service is possible | Exactly one call; "Help is already on the way", with the time | `07_success_then_repeats` |
| Location | Described from memory | GPS with its accuracy; asks for a nearby shop or street when worse than 50 m; landmark list offline | `LocationDetailTest`, `PlaceAndHandoverTest` |
| Responders arrive | Recounted from memory | A timed summary read aloud: what happened, place, observations, actions, changes, calls, unknowns | `HandoverAccuracyTest` |
| Bystanders nearby | Organised by voice | Join by text; each gets one job; they can only update their own job | `HelperWorkflowTest` |

## Timed comparison on a phone (protocol; not yet run)

This measures the one thing the table above cannot: wall-clock time and effort for a person.

**Setup.** Phone A runs HelpAgent; phone B is the only number in Settings (it plays the
"dispatcher"). Airplane mode is on at the start in both runs. The same script for both runs:
"My friend fell down the stairs near the Jafet library and is bleeding from the arm." Phone B
ignores the first call and answers the second, saying "an ambulance is coming in 8 minutes".
Airplane mode is turned off 20 s after the start.

**Run 1, phoning directly:** dial phone B from the normal dialer whenever possible, redial by hand.
**Run 2, HelpAgent:** press Start incident, say the sentence, then only answer the app's questions.

Record, with a stopwatch:

| Measure | Phoning directly | HelpAgent |
|---|---|---|
| Seconds from start until the first call rings on phone B | | |
| Seconds until help is confirmed | | |
| Times the user had to touch the phone | | |
| Seconds the user's hands were on the phone | | |
| Location given to the "dispatcher" (and how exact) | | |
| Facts in the summary for the responders (time of fall, calls, actions) | | |
| Calls that should not have happened | | |

**What would change our conclusion:** if HelpAgent takes longer to the first ring than phoning
directly *with signal*, its value is limited to the no-signal, no-answer and handover cases, and
it should offer a direct-call shortcut first.
