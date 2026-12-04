# Call-first workflow (branch `adam/call-first-workflow`)

Agreed design for the next version of the incident flow. The dispatcher on the phone is the expert;
the app gets the call placed fast, tells the caller exactly where they are, and guides only when no
one on the phone can.

## Principles
- **Calling comes first** whenever there is signal. The app dials automatically; nobody has to describe
  the incident before the first call.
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

## Phases
| # | Phase | Status |
|---|---|---|
| 1 | Location engine + location card (Plus Code, accuracy grade, street/area/landmarks from the offline map, GPS warm-up, card on home + incident screens and in the handover) | done |
| 2 | Call first: "Call for help now" dials at once; "Help me find where I am" reads the location card and opens the map, calling nobody until asked | done |
| 3 | Call outcome + calm retry ("Did they say help is coming?"; guidance as the main screen while waiting) | next |
| 4 | During the call: speaker, app back in front, quiet, location card + animation buttons | |
| 5 | After the call: "What did they tell you?" → steps + animations; fix "what should I do", general fallback steps, spelling tolerance | |
| 6 | No-signal path: guide, 112, queued SMS with the location, bystander screen | |
| 7 | "Do you see …?" location questions with the offline map screen | |
| 8 | Missing animations: stroke, chest pain, head/neck, broken bone, dizzy/faint, cold, moving the person | |
