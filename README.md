# HelpAgent — offline emergency-coordination assistant

Android app for the *Agentic Systems* course (AUB). You tell it what happened; it finds where you
are, calls for help and keeps trying until someone confirms, walks you through illustrated
first-aid steps, and reads a summary to the responders. Everything runs on the phone with no
internet.

> **This is a course demo, not a medical product.** It only dials test numbers you configure, never
> real emergency services. The first-aid steps are standard basic guidance written by the
> developers and have **not** been reviewed by a medical professional.

**What it is, and what it is not.** HelpAgent is an *emergency-coordination* agent: it decides when
to call, whom, and when to retry; it waits for signal and keeps the incident record across restarts;
and it briefs the responders. It does not diagnose and no
model writes medical advice: the first-aid steps it reads are fixed text taken from the public
2024 AHA/Red Cross First Aid Guidelines and, for nine more topics, from the Canadian Red Cross *Comprehensive Guide for First Aid & CPR* (paraphrased, with the page cited on every step).

### Where to start

| You want | Read |
|---|---|
| **Everything to install, set up and test, step by step**: downloads (APK, model), every feature, one test case covering all of them, every limitation | **[GUIDE.md](GUIDE.md)** |
| The project in 10 minutes | [docs/REPORT.md](docs/REPORT.md): problem, design, results, failures, limits |
| Each claim, the command that reproduces it, and the committed result | [docs/evidence-map.md](docs/evidence-map.md) |
| To run it on a phone | [Run it (for the grader)](#run-it-for-the-grader) below |
| Who needs it and what people do today | [docs/current-workflow.md](docs/current-workflow.md) |
| Architecture and who decides what | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/agent-decision-comparison.md](docs/agent-decision-comparison.md) |
| Each agent decision with its options and rule | [docs/decision-trace.md](docs/decision-trace.md) |
| Tool contracts, ports, protocols, file formats | [docs/API.md](docs/API.md) |
| Failure matrix and controller comparison | [docs/agentic-review.md](docs/agentic-review.md) |
| A failure traced to its cause and fixed | [docs/diagnosis-hedged-confirmation.md](docs/diagnosis-hedged-confirmation.md) |
| Cost, latency and operating limits | [docs/operating-cost.md](docs/operating-cost.md) |
| Threats, protected actions, residual risk | [docs/threat-model.md](docs/threat-model.md) |
| Sentences written outside the team, scored once | [eval/heldout/](eval/heldout/README.md) |
| The phone run and the manual baseline | [docs/phone-acceptance.md](docs/phone-acceptance.md) |
| Committed traces and results | [evidence/](evidence/) (`guided-suite/events.jsonl` has one line per event) |

`NOTES.md` is the engineering log: every decision, measurement and bug found on a real phone.
`PLAN.md` is the original plan.

## Run it (for the grader)

The complete, step-by-step instructions (downloads, setup, a 35-step test case with expected
results, limitations, troubleshooting) are in **[GUIDE.md](GUIDE.md)**. The short version:

**You need:** an Android phone with Android 10 or newer and about 200 MB free. A **second phone**
you can answer (yours or a friend's) lets you see the calling features; everything else
works with one phone.

1. **Install:** copy `HelpAgent-1.0.4.apk` (from the submission or the GitHub release `v1.0.4`) to the phone and
   open it. Android asks to allow installing from this source once: allow it, then tap **Install**.
2. **First start:** allow the permissions it asks for (calls, location, microphone,
   notifications). Each one is explained in the app; nothing is sent to the internet.
3. **Set who it may call:** ⚙ **Settings → Phone this app may call → Test phone**: enter the
   **second phone's** number with country code (e.g. +961 70 123 456). Every demo contact
   (dispatch, ambulance, hospital) rings this one phone. The app ships with **no** number, so until
   you do this it cannot call anyone. It never dials emergency numbers (112, 140, 911…); they are
   refused even if typed in. **Settings → Automatic calls** is on: switch it off and the app calls
   only when you tap **Call help now** or ask it to call.
4. **Install the AI model (required):** download `gemma-3n-E2B-it-int4.task` from
   <https://huggingface.co/google/gemma-3n-E2B-it-litert-preview> (sign in and accept the Gemma licence
   first; about 3.1 GB) and copy it to the phone with adb, as shown in [GUIDE.md section 4](GUIDE.md#4-install-the-ai-model-required).
   **Settings → AI model file (Gemma 3n)** must then say **Model file found**.
5. **Switch on airplane mode** (Wi‑Fi off too) to see it work with no network at all.

**A five-minute walkthrough**

| Do this | You should see / hear |
|---|---|
| Look under the home-screen buttons | The **location card**: Plus Code, GPS accuracy, street and area names from the offline map. Tap it (**Open map ›**) to see the offline map; nobody is called. |
| Tap **Call for help now** (airplane mode on) | It tries to call first. No signal: "There's no signal right now. I'll call the moment it's back. Tell me what happened, and I'll guide you." (With signal it rings the second phone at once, before asking anything.) |
| Type or say "my friend fell and is bleeding from his arm" | The bleeding steps are spoken at once. Tap **First aid** for the animated step-by-step guide. (A vague report such as "my friend collapsed" gets yes/no checks instead: "Do they respond?", "Are they breathing normally?") |
| Turn airplane mode off | It calls the second phone at once. Nothing is spoken during a call. |
| Don't answer the second phone | "Nobody picked up", and it tries again in 30 seconds, until someone confirms help (there is no call limit; **Stop automatic calls** ends the retries). |
| Answer, then say "they accepted, 8 minutes" (or tap **Accepted** and enter 8) | "Help is confirmed", with the arrival time. The main button becomes **Responders are here**. Then: "Did they give you any instructions?" |
| Say "they told me to press hard on the wound" | "They told you to: Press hard on the wound. I'm opening the bleeding steps with pictures…", and the illustrated bleeding guide opens. The instruction goes into the handover. |
| Tap **Call help now** again, or ask "is help coming?" | It does not call twice: "Help is already on the way", with the time. |
| **More → Open location map** (or tap the location card) | An offline street map with your position, the GPS accuracy circle, and the nearest known places. |
| Say or type "the ambulance is here", then "yes" | It reads the responders a timed summary of everything. |
| Tap **Finish handover** (or **End incident** at the top, if nobody came) | The incident closes; no more calls. |

Optional: **Settings → Start by voice** ("Help me, agent" with the app closed).

The full test case, with every step and expected result, is in [GUIDE.md section 6](GUIDE.md#6-the-full-test-case-about-25-minutes); the other start (**Help me find where I am**) reads your location and calls nobody until asked.

**No phone?** The logic is tested without one: `./gradlew :core:test` runs the 286 unit tests and both
scenario suites (18 + 13) on any computer with JDK 17 (see Build below).

## What it does

| Feature | How it works |
|---|---|
| Location card and "find where I am" | While the app is open the GPS keeps a location card ready: Plus Code, accuracy (never claimed better than 10 m), street, area and nearby landmarks from the offline map, in English and Arabic map names. **Help me find where I am** reads it aloud and opens the map without calling anyone. Tapping the card (**Open map ›**, on the home and incident screens) opens the offline map without starting an incident or calling. The handover uses the card. |
| Guided checks | For a vague report ("he collapsed", "what do I do?") the app asks a fixed yes/no question tree (responding? breathing normally? face drooping? chest pain?) and code picks the fixed guide from the answers; *not sure* takes the safer branch; replies are read by fixed words only ([docs/guided-checks.md](docs/guided-checks.md)). |
| Call first | **Call for help now** (the button or the Start now shortcut) dials at once, before anything is asked, and nothing is spoken over a call. What happened is asked straight away when there is no signal, or when the call ends (after the call result and the caller's instructions if it was answered); the first-aid steps follow at once. The wake phrase and **Automatic calls** off ask first, so a false wake rings nobody. |
| Location | GPS first; otherwise you name a landmark, matched against an offline list of 33 places. Two places with the same name trigger "which one?". When the GPS is worse than 50 m the app asks for something nearby, also once help is confirmed after the call; a place you name that matches exactly one known place ("we're at AUB Bechtel") then becomes the location, until a fix of 30 m or better arrives. |
| Calling | Picks the best contact (dispatch, then ambulance, then hospital; nearest first) and retries every 30 s until someone confirms help, the user taps **Stop automatic calls**, or the incident ends. There is no call limit by default (`policy.json` can set one). **Settings → Automatic calls** off: the agent never dials by itself; only **Call help now** or "call an ambulance" place a call. |
| Calling safety | Only the allow-listed test numbers can be dialled. Emergency numbers and short codes are refused at tool level, even if typed into Settings. |
| Call awareness | When a call ends the app reads its duration and whether it was answered from the phone's call log. Unanswered: it retries by itself. Answered: it asks whether help was confirmed, then whether they gave instructions. A yes with the time ("Yes, in ten minutes") confirms help and keeps the time; a yes with a doubt, a hedge, a refusal or a question does not. |
| Calls do not break the conversation | When an automatic retry comes due while the app is waiting for an answer (a guided check such as "Do they respond?", or a topic suggestion; not "Tell me what happened" or the place question, which are asked again after the call), the call waits for the answer and goes out right after it; while a step is read aloud it waits for the reading to end. It never waits more than 60 s, and **Stop automatic calls** still stops it. After the call the app goes back to the open question: not answered, "Nobody picked up…" then "Back to where we were." and the question; answered with no instructions, the confirmation, "Did they give you any instructions?", then the question; answered with instructions, the instructions take over. |
| Instructions from the call | After an answered call the app asks what the person on the line said, repeats it back as numbered steps in their own words (only "they told me to" is removed; nothing is added), opens the matching illustrated guide (CPR, back blows, pressure on a wound, recovery position…; never for a negated action such as "don't do CPR"), and adds it to the handover. Its own general steps wait until the user says there were no instructions. |
| First-aid guides | 24 topics, 96 steps. Each step is one instruction with an animated drawing, read aloud. CPR has a 110-per-minute beat and a push counter; choking counts five back blows; burns have a ten-minute countdown. Nine topics (severe allergic reaction, asthma attack, diabetic emergency, heat stroke or heat exhaustion, poisoning or overdose, drowning, nosebleed, eye injury, bite or sting) follow the Canadian Red Cross *Comprehensive Guide for First Aid & CPR*, with the page on every step; the other 15 follow the 2024 AHA/Red Cross guidelines. **Browse animations** lists all 31 animations by topic. |
| No steps for that | A condition the app has no topic for (infection, fever, rash, toothache, migraine...) gets one honest fixed line, "I don't have first-aid steps for that. Tell the dispatcher; I've written it down for the responders.", instead of a guessed topic; urgent signs in the same sentence still win, and a hint that they may not respond still starts the checks. |
| Fixed guidance only | First-aid wording is fixed text chosen by strict word matching with negation handling. No model writes or rephrases it. |
| Off-topic talk | Everyday talk with no sign of an emergency ("my friend is playing football") gets one line: "I can only help with a medical emergency. If someone is hurt or unwell, tell me what happened." Gemma 3n has the last word when loaded. It is not kept as what happened and not read in the handover; any sign of an emergency ("he was stung while playing football") always wins. |
| Questions | "How long will it take?", "Did anyone answer?" are answered from the incident record. Help is never said to be coming unless it was confirmed. |
| Handover | A spoken summary for responders: what happened, location, observations, actions, changes, help status, unknowns. Reported and verified facts are worded differently. |
| Restore | The incident is saved after every change and survives the app being killed. |
| Voice | On-device speech recognition (English) and offline text-to-speech, with a voice chooser. |

### What the AI model does, and does not do

Gemma 3n runs on the phone, offline, and is part of the agent. It may:

- **suggest** a first-aid topic for a sentence the word matcher does not recognise; the user must
  confirm with Yes before anything is said;
- say whether everyday talk ("my friend is playing football") is about an emergency or not.

If the model cannot be loaded (for example, not enough free memory), the app keeps working with its
fixed word rules and yes/no checks, so a person is never left without help.

It never chooses when to call, never writes first-aid advice, and never states a call result or
arrival time. This is narrower than the original plan (a model choosing every step). Small
on-device models proved too unreliable for that on a real phone; the measurements are in
`NOTES.md`. The full ReAct loop (`AgentLoop`) is still in the code and runs in the scenario suite.

## Layout

```
core/       pure Kotlin (JVM): incident model, policy, tools + validator, guidance matcher,
            speech parsers, agents, handover, scenario runner, data files
app/        Android: Compose UI, guide animations, SQLite store, GPS / dialer / speech adapters,
            call watcher, foreground service, MediaPipe model client
scenarios/  18 scripted evaluation scenarios (JSON), and guided/ with the 13 guided fixtures
eval-out/   generated reports
```

Editable content lives in `core/src/main/resources/data/`:
`directory.json` (contacts), `landmarks.json`, `cards.json` (step cards, guidance topics and
their illustrated steps), `policy.json` (retry rules, blocked numbers), `settings.json`.

## Build

Requirements: JDK 17, Android SDK (platform 36, build-tools 36). The Gradle wrapper is included.

```powershell
$env:JAVA_HOME = "C:\Users\<you>\.jdks\jdk-17.0.21+9"     # or any JDK 17
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :core:test            # 286 JVM tests
.\gradlew.bat :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` must contain `sdk.dir=<path to the SDK>` (git-ignored).

**Without the Android SDK** (for example to check the evaluation): add `-PcoreOnly`, which leaves the Android module out. Only JDK 17 is needed:

```bash
bash gradlew -PcoreOnly :core:test
bash scripts/record-evidence.sh      # regenerates everything in evidence/ and stamps the commit
```

## Install and set up

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

1. Open the app and grant the permissions it asks for.
2. **Settings ▸ Phone this app may call ▸ Test phone**: your own test phone, with country code. **Automatic calls** stays on.
3. **Settings ▸ AI model file** shows whether Gemma 3n is available. The app uses it automatically when the file can be read.
4. **Settings ▸ Voice**: pick an offline voice.

**The AI model** (required; about 3.1 GB, needs about 4.5 GB of free memory
while loaded): accept the Gemma licence at
<https://huggingface.co/google/gemma-3n-E2B-it-litert-preview>, download
`gemma-3n-E2B-it-int4.task`, then:

```
adb shell mkdir -p /data/local/tmp/llm
adb push gemma-3n-E2B-it-int4.task /data/local/tmp/llm/
```

The model file is not in this repository; the Gemma terms of use apply to it.

Offline street map (about 44 MB, OpenStreetMap data for Lebanon in Mapsforge format): before
building, download it into the app's assets. It is built into the app and drawn on the phone
with no network; without it the map screen shows a simple sketch instead.

```
mkdir -p app/src/main/assets/maps
curl -L -o app/src/main/assets/maps/lebanon.map https://download.mapsforge.org/maps/v5/asia/lebanon.map
```

The map file is not in this repository (`.gitignore`). Map data © OpenStreetMap contributors (ODbL).

### Permissions

Calling (`CALL_PHONE`, `READ_PHONE_STATE`, `READ_CALL_LOG`), location, microphone,
notifications, and a foreground service for timers. The app does not ask for `INTERNET`, so it
cannot open any network connection. Model inference, incident storage and local lookups run on
the phone. The test calls use cellular service. The app sends and reads no text messages.

## Tests and measured accuracy

`.\gradlew.bat :core:test` runs 286 tests in 41 classes (about 2 minutes). The main groups:

| Group | Classes (tests) | Covers |
|---|---|---|
| Agent behaviour | `GuidedAgentTest` (20), `RealUserCasesTest` (15), `DispatcherInstructionsTest` (12), `GuidedChecksTest` (29), `ConfirmAndOffTopicTest` (8), `AgentFlowTest` (4), `OnDeviceAgentTest` (6) | explain-first and call-first flow, fixed guidance, model suggestions needing a yes, cases found by testing as a real user on the phone, the caller's instructions repeated as steps with the right guide, a yes with the time, the off-topic line, the place question after the call, the ReAct loop |
| Calls and recovery | `PolicyTest` (9), `CallTrackingTest` (8), `HedgedCallResultTest` (4), `CallNumbersTest` (5), `CallSettingsTest` (4), `CallOnStartTest` (5), `CallFirstStartTest` (6), `CallResumeTest` (7), `RecoveryAfterSuccessTest` (1), `EdgeCaseTest` (13) | calling on start, a due call waiting for the open question and going back to it afterwards, retry timing, no limit by default and an optional limit, the Automatic calls switch, call-log matching, hedged replies never confirm help, refused dials, late and repeated events after success, blank and duplicate input |
| Safety and security | `InvariantsTest` (7), `NumberSafetyTest` (5), `SecurityTest` (4), `ValidatorAndParserTest` (7) | only a person completes a task or confirms help; emergency numbers refused; injection-style input; nothing acted on after an incident ends |
| Record and handover | `PersistenceRestoreTest` (9), `RestoreTest` (2), `HandoverAccuracyTest` (7), `PlaceAndHandoverTest` (4), `LocationDetailTest` (6), `LocationCardTest` (11), `FullIncidentTest` (2) | restart mid-incident, summary wording, landmarks and GPS accuracy |
| Content and evaluation | `GuidelineContentTest` (8), `FirstAidBatch1Test` (8), `FirstAidBatch2Test` (10), `GuideWalkthroughTest` (7), `WakePhraseTest` (2), `ScenarioSuiteTest` (6), `FeatureAccuracyTest` (1), `HeldOutScorerTest` (4), `CostSweepTest` (4) | guideline text, GUIDE.md's test case replayed with its exact sentences and expected results, the nine Canadian Red Cross guides (page cited on every step, safety points, sentences that must and must not match), wake phrase, both scenario suites with trace assertions, the accuracy table below, the held-out scorer, the cost sweep |

Accuracy on 244 labelled sentences. *Wrong* means the app would say or do something that does
not fit; *missed* means it did not recognise the sentence and stays quiet or asks.

| Feature | Cases | Correct | Missed | Wrong |
|---|---|---|---|---|
| First-aid topic from a sentence | 98 | 96 | 2 | 0 |
| Call result from a sentence | 41 | 41 | 0 | 0 |
| Arrival time from a sentence | 30 | 30 | 0 | 0 |
| Landmark from a sentence | 44 | 44 | 0 | 0 |
| Question about the incident | 15 | 15 | 0 | 0 |
| Number safety | 16 | 16 | 0 | 0 |

Two first-aid labels changed on purpose when the diabetic guide was added: "he is diabetic" and "his blood sugar is low" now expect that guide instead of none.
These sentences were written by the developers, so the numbers describe behaviour on this set,
not accuracy with real users. Sentences written by people outside the team are scored once in
[`eval/heldout/`](eval/heldout/README.md).

Measured on a Samsung Galaxy A34 (`eval-out/on-device-results.md`): for 30 sentences the word
matcher does not recognise, Gemma 3n suggested the right topic 27 times and never for a neutral
sentence; Gemma 3 1B was right 11 times, which is why only Gemma 3n is used. This was measured with 15 topics; with 24 its choice list is longer, and it has not been measured again yet.

### Evaluation commands

| Command (add `-PcoreOnly` without the Android SDK) | What it does | Committed result |
|---|---|---|
| `gradlew :core:run --args="--suite guided"` | 13 guided fixtures through three controllers: no model, scripted topic model, rules | [`evidence/guided-suite/`](evidence/guided-suite/) |
| `gradlew :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"` | 18 legacy scenarios: the ReAct loop with a scripted model against the rule-based baseline. `--llm llama --url http://127.0.0.1:8080` uses a local llama.cpp server | [`evidence/legacy-suite/`](evidence/legacy-suite/) |
| `gradlew :core:run --args="--sweep --out ../evidence/cost-sweep"` | Cost of one confirmed help as answer rate, retry interval, attempt limit and signal vary ([operating cost](docs/operating-cost.md)) | [`evidence/cost-sweep/`](evidence/cost-sweep/) |
| `gradlew :core:run --args="--heldout ../eval/heldout/cases.csv --out ../evidence/heldout"` | Scores the held-out sentences once ([protocol](eval/heldout/README.md)) | `evidence/heldout/` |
| `python scripts/decision_trace.py evidence/guided-suite/events.jsonl docs/decision-trace.md` | Lays out each agent decision: options, choice, rule or approval | [`docs/decision-trace.md`](docs/decision-trace.md) |

## Trying it on a phone

The step-by-step test case (call first, no answer, guided checks, hedged reply, confirmation, the dispatcher's
instructions and the CPR guide, handover, no signal, find where I am, Automatic calls off, "Help me, agent",
restart, the AI model), with the expected result at every step, is in
[GUIDE.md section 6](GUIDE.md#6-the-full-test-case-about-25-minutes).

## Known limits

The full list, including the wake phrase (volume, the recogniser's beep, the lock screen) and language, is in
[GUIDE.md section 7](GUIDE.md#7-limitations). In short:

- First-aid text is unreviewed, and the drawings are simple pictograms.
- Tested on one phone model. Speech recognition and background behaviour vary between makers.
- Not yet verified on a device: an answered call.
- English only: speech, word matching, the model and the voice. Arabic is not understood.
- Call results said in words are read by word lists. Hedged replies ("I hope they're coming") are
  kept unconfirmed, but unusual phrasing can still be missed; tapping the answer is the dependable path.
- Security residual risks (the record is not encrypted beyond Android's own protection; unusual phrasings of a
  call result) are in [docs/threat-model.md](docs/threat-model.md).
- A due call can wait up to 60 s for the person to answer the open question, so a retry may go out up to a minute
  after it was due.
- With Gemma 3n loaded the app uses about 4.5 GB of memory, so the phone closes other apps.
- `OnDeviceAgent` remains in the code and tests but is not used by the app; AI mode uses only Gemma 3n
  (Gemma 3 1B was measured and dropped).
