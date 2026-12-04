# Call-first workflow (branch `adam/call-first-workflow`)

Agreed design for the next version of the incident flow. The dispatcher on the phone is the expert;
the app gets the call placed fast, tells the caller exactly where they are, and guides only when no
one on the phone can.

## Principles
- **Calling comes first** whenever there is signal; nobody has to describe the incident before the first
  call. (Originally "the app dials automatically"; proposed change: open the dialer with the number ready,
  as in Habib's branch, because Android needs the user's tap for emergency numbers.)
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

## Habib's `habib/red-cross-call-flow` (4 Dec 2026, not merged yet)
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

## Phases (adjusted to Habib's branch)
| # | Phase | Status |
|---|---|---|
| 1 | Location engine + location card (Plus Code, accuracy grade, street/area/landmarks from the offline map, GPS warm-up, card on home + incident screens and in the handover) | done — independent of Habib's work |
| 2 | Call first: two start options. **Adjust:** "Call for help now" opens the dialer (Habib's `openRedCrossDialer`) instead of auto-dialling; "Help me find where I am" unchanged | done on our side; re-wire after rebasing on Habib's branch |
| 3 | Call outcome + retry | **mostly done by Habib** (outcome buttons, call again). Add: location card on the "How did the call go?" screen; "No answer" offers Call again first, guidance second |
| 4 | During the call: user switches back to the app (dialer keeps the call going); app quiet; location card + animation buttons | still ours |
| 5 | After the call: **refine Habib's "show instructions"** — ask what the dispatcher said (or pick the case) → the matching steps + animation, not the whole library; fix "what should I do", general fallback steps, spelling tolerance | still ours |
| 6 | No-signal path: guide, 112 via the dialer, queued SMS with the location, bystander screen | still ours |
| 7 | "Do you see …?" location questions with the offline map screen | still ours |
| 8 | Missing animations: stroke, chest pain, head/neck, broken bone, dizzy/faint, cold, moving the person | still ours (group content work) |
