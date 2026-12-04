# Call-first workflow (branch `adam/call-first-workflow`)

Agreed design for the next version of the incident flow. The dispatcher on the phone is the expert;
the app gets the call placed fast, tells the caller exactly where they are, and guides only when no
one on the phone can.

## Principles
- **Calling comes first** whenever there is signal; nobody has to describe the incident before the first
  call. Main now does this (`Start(callNow = true)`). Open point: the dialer for emergency numbers, because
  Android needs the user's tap for 140/112 (see "Contradictions to settle").
- **The location is ready before the call connects**: computed in the background from the moment the app opens.
- **During a call the app is quiet**: it shows, it does not talk over the dispatcher.
- **When no call gets through, the app is the guide.**
- First-aid content stays fixed and reviewed. A model may only pick a topic from the list; the user confirms.
- English only for now. Test contacts only while developing; 140 (Lebanese Red Cross) for the real flow, 112 as backup.

## Flow
```
App opened ──► GPS warms up, location card kept ready (street, area, landmarks, Plus Code, accuracy)
   │
START ──► [Call for help now]  (default, biggest)      [Help me find where I am]
   │                                                      │ offline map + "do you see …?" questions
   │                                                      │ (call button always visible)
   ▼                                                      ▼
 Dial automatically ◄─────────────────────────────────────┘
   │
   ├─ Path A: call connects
   │     • speaker on, app comes back to the front, stays quiet
   │     • shows the location card to read out + first-aid animation buttons
   │     • after the call: "Did they say help is coming?"  yes → stop calling
   │                                                       no  → retry in 30 s (quietly), guide meanwhile
   │     • "What did they tell you?" → topic → steps + animations, follow-up questions
   │
   └─ Path B: no signal / no answer / call fails
         • the app guides: responding? breathing? → topic → steps + animations
         • retries quietly in the background ("calling again in 25 s"), 112 through any network
         • SMS with the location card queued, sent as soon as signal returns
         • big "show this to someone" location screen
         • when a call connects later → Path A
```

## Facts that shaped it
- Android 10+ gives ordinary apps silence from the microphone during a phone call, so the app cannot
  hear or transcribe the dispatcher. The caller tells the app afterwards (voice or a tap).
- An unanswered call is detected from the call log (0 s talked). An answered call does not mean help
  is coming, so the app asks.
- GPS works with no signal; without internet the first fix can take 30 s to minutes, hence the warm-up.
- The offline Lebanon map (OpenStreetMap, Mapsforge) has street names and many landmarks (pharmacies,
  mosques, schools, banks, fuel stations) but few neighbourhood names (no "Hamra" or "Tariq el Jdideh").

## What main now has (Abbas's PRs #9 and #10, `fafb7f2`, 4 Dec 2026)
Main already does a large part of this plan, in its own way:

| Main now | Our plan | Fit |
|---|---|---|
| "Start incident" (button and app-icon shortcut) **calls at once** (`Event.Start(callNow = true)`), then asks "Tell me what happened" once the call ends, there is no signal or there is nobody to call. The wake phrase still asks first | Phase 2 "Call for help now" (`StartMode.CALL_NOW`) | **Same idea, two versions.** Use main's `callNow`; drop our `CALL_NOW`, including our spoken "Calling for help now…" (main shows the call without announcing it, which matches "quiet during the call") |
| A description given while the phone rings: the steps are **held back** (`deferredSpeech`) and said when the call ends | Phase 4 "the app stays quiet during the call" | Done for speech. Still ours: bringing the app back to the front and showing the location card and animation buttons during the call |
| After an answered call: **"Did they give you any instructions?"** (`DISPATCH_INSTRUCTIONS`). The answer is repeated as numbered steps (`DispatcherInstructions`), the matching guide with pictures opens ("do CPR" opens CPR), and the instructions go into the handover. The app's own steps come only if the dispatcher gave none | Phase 5 "What did they tell you?" → steps + animation | **Core of Phase 5 done.** Still ours: what happens with no instructions (our guided checks), "what should I do", spelling tolerance |
| **Automatic calls switch** in Settings (on by default; off means only Call help dials). **No call limit**: the app keeps retrying until help is confirmed or the user stops it. **One test phone** for all demo contacts | Phase 3 retry; "retry quietly every 30 s" | Compatible |
| Calls are still placed by the app (`ACTION_CALL`) | Habib: open the dialer (`ACTION_DIAL`) | **Open contradiction, see below** |

Habib's `habib/red-cross-call-flow` is **not** in main. No `openRedCrossDialer` or `automatedCallsEnabled` code was merged. His outcome buttons and the dialer only exist on his branch.

### Contradictions to settle
1. **Dialer or automatic calls.** Main dials by itself. That works for the test phone, but Android will not let an app place a call to 140 or 112 by itself. Main's "Automatic calls off" switch is not Habib's dialer: with it off, Call help still dials directly. **Proposal:** keep automatic calls for ordinary numbers (the test phone, family) and open the dialer with the number filled in for emergency numbers (140, 112). After a dialer call the outcome comes from the call log as now, or from Habib's outcome buttons when the log can't be read. This needs a team decision, together with Habib.
2. **Who speaks during the call.** Our guided checks (`adam/guided-checks`) start whenever no question is open. While the phone rings, main's flow leaves no question open, so a check question could be spoken over the call. When merging, the checks must wait while `activeCall != null`, like main's held steps. They already step aside for `DISPATCH_INSTRUCTIONS`, because that is an open question.
3. **One start button or two.** Main has one "Start incident" button that calls. Our home screen has "Call for help now" and "Help me find where I am". Keep both: the first is main's `startIncident(callNow = true)`, and the second starts without calling and opens the location card or map.

### Merging our branches onto the new main
- `adam/call-first-workflow` conflicts in 4 files: `Event.kt`, `IncidentCoordinator.kt`, `MainScreen.kt` and `MainViewModel.kt`. All four conflicts are the two versions of "call first". The location card, Plus Code, map lookup, GPS warm-up and handover merge cleanly.
- `adam/guided-checks` (built on top of the first branch) additionally conflicts in `GuidedAgent.kt`, `Model.kt`, `GuidedAgentTest.kt` and `ARCHITECTURE.md`. Both sides add fields and question kinds, and both change step 4/5 of `GuidedAgent.handleSpeech`.
- **Done (merge of `origin/main` into `adam/guided-checks`):** main's `Start(callNow)` is kept and our `StartMode` is removed;
  "Help me find where I am" is now `Start(findLocation = true)`. While a call is ringing the guided checks stay quiet: a
  checked topic's text, or the first check question, is added to main's held speech (`deferredSpeech`) and said when the
  call ends; the user's answer then starts the checks. Main's test "the first description gets a model suggestion" now
  runs with the checks off, because with them on a vague report goes to the checks first (our rule: the small model's
  guesses for vague reports were often wrong). 252 core tests pass; the app builds.
- Still open: contradiction 1 (dialer for 140/112), a team decision.

## Habib's `habib/red-cross-call-flow` (4 Dec 2026, not merged)
Builds on the same main (v1.0) and already does part of this plan, with one different decision:
- **Calls go through Android's dialer** (`ACTION_DIAL`): "Call Red Cross · 140" opens the phone app with the
  number filled in and the user presses call. Debug builds dial one configurable demo number instead.
  Automatic dialling, automatic retries, the call log and the `CALL_PHONE` / `READ_CALL_LOG` permissions are
  turned off (`PolicyEngine(automatedCallsEnabled = false)`).
- **After the call the user reports the outcome**: "Answered — show instructions" opens the animation library;
  "Answered, but no help" and "No answer" go to chat. "Call for help again" reopens the dialer.
- Camera button next to the message field (photo model).

Why the dialer is the right call for 140: Android does not let an app place a call to an emergency number by
itself (`ACTION_CALL` to an emergency number only opens the dialer), so a real 140 / 112 call always needs the
user's tap. Automatic dialling only ever worked for personal test contacts.

Merging our branch with his: 3 files conflict (`Event.kt`, `MainScreen.kt`, `DashboardView.kt`); the
location card, Plus Code and map lookup do not conflict.

## Phases (adjusted to main `fafb7f2`)
| # | Phase | Status |
|---|---|---|
| 1 | Location engine + location card (Plus Code, accuracy grade, street/area/landmarks from the offline map, GPS warm-up, card on home + incident screens and in the handover) | **done, ours.** Nothing in main does this; merges cleanly |
| 2 | Call first: two start options | **Calling is done in main** (`callNow`). Ours shrinks to the second button, "Help me find where I am" (`FIND_LOCATION`) |
| 3 | Call outcome + retry | **Mostly in main**: call-log outcome, unlimited retries, Automatic calls switch. Still open: the dialer for 140/112 (contradiction 1); the location card on the "How did the call go?" screen |
| 4 | During the call: app quiet, back in front, location card + animation buttons | **Quiet: done in main** (held steps). Ours: bring the app to the front, card and buttons on screen, guided checks wait during the call |
| 5 | After the call: what the dispatcher said → steps + animation | **Core done in main** (`DispatcherInstructions`). Ours: guided checks when there were no instructions or nothing was described, "what should I do", spelling tolerance |
| 6 | No-signal path: guide, 112 via the dialer, queued SMS with the location, bystander screen | Main asks what happened when there is no signal; our guided checks do the guiding. Still ours: 112 dialer, SMS queue, bystander screen |
| 7 | "Do you see …?" location questions with the offline map screen | still ours |
| 8 | Missing animations: stroke, chest pain, head/neck, broken bone, dizzy/faint, cold, moving the person (the text topics exist in `cards.json`; the pictures do not) | still ours (group content work) |
