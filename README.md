# HelpAgent — offline emergency-coordination assistant

Android app for the *Agentic Systems* course (AUB). You tell it what happened; it finds where you
are, calls for help and keeps trying until someone confirms, walks you through illustrated
first-aid steps, and reads a summary to the responders. Everything runs on the phone with no
internet.

> **This is a course demo, not a medical product.** It only dials test numbers you configure, never
> real emergency services. The first-aid steps are standard basic guidance written by the
> developers and have **not** been reviewed by a medical professional.

`NOTES.md` is the engineering log: every decision, measurement and bug found on a real phone.
`PLAN.md` is the original plan.

For a review of the current Android controller, start with the [guided evaluation](docs/agentic-review.md).

## What it does

| Feature | How it works |
|---|---|
| Explain first | Starting an incident calls nobody. The app asks what happened; calling starts after the first sentence, or at once with **Call help now**. |
| Location | GPS first; otherwise you name a landmark, matched against an offline list of 32 places. Two places with the same name trigger "which one?". |
| Calling | Picks the best contact (dispatch, then ambulance, then hospital; nearest first), retries after 30 s, at most 3 attempts. |
| Calling safety | Only the allow-listed test numbers can be dialled. Emergency numbers and short codes are refused at tool level, even if typed into Settings. |
| Call awareness | When a call ends the app reads its duration and whether it was answered from the phone's call log. Unanswered: it retries by itself. Answered: it asks only whether help was confirmed. |
| First-aid guides | 14 topics, 43 steps. Each step is one instruction with an animated drawing, read aloud. CPR has a 110-per-minute beat and a push counter; burns have a ten-minute countdown. |
| Fixed guidance only | First-aid wording is fixed text chosen by strict word matching with negation handling. No model writes or rephrases it. |
| Questions | "How long will it take?", "Did anyone answer?" are answered from the incident record. Help is never said to be coming unless it was confirmed. |
| Handover | A spoken summary for responders: what happened, location, observations, actions, changes, help status, unknowns. Reported and verified facts are worded differently. |
| Helpers | Bystanders scan one QR code that sends a ready-written text; the app texts each a task and reads the one-digit reply. A Wi-Fi hotspot page is the no-signal fallback. |
| Restore | The incident is saved after every change and survives the app being killed. |
| Voice | On-device speech recognition (English) and offline text-to-speech, with a voice chooser. |

### What the AI model does, and does not do

The app works with **no model at all**. When the optional Gemma 3n model is installed it may:

- **suggest** a first-aid topic for a sentence the word matcher does not recognise; the user must
  confirm with Yes before anything is said;
- **describe** a photo, labelled "please check it yourself", with no advice derived from it.

It never chooses when to call, never writes first-aid advice, and never states a call result or
arrival time. This is narrower than the original plan (a model choosing every step). Small
on-device models proved too unreliable for that on a real phone; the measurements are in
`NOTES.md`. The full ReAct loop (`AgentLoop`) is still in the code and runs in the scenario suite.

## Layout

```
core/       pure Kotlin (JVM): incident model, policy, tools + validator, guidance matcher,
            speech parsers, agents, handover, scenario runner, data files
app/        Android: Compose UI, guide animations, SQLite store, GPS / dialer / speech adapters,
            call watcher, foreground service, MediaPipe model client, SMS and hotspot helpers
scenarios/  20 scripted evaluation scenarios (JSON)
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
.\gradlew.bat :core:test            # 91 JVM tests
.\gradlew.bat :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` must contain `sdk.dir=<path to the SDK>` (git-ignored).

## Install and set up

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

1. Open the app and grant the permissions it asks for.
2. **Settings ▸ Phones this app may call**: enter your own test phones, with country code.
3. **Settings ▸ This phone's number**: needed for the "text JOIN" helper code.
4. **Settings ▸ Assistant mode**: *Rule-based* needs no model. *AI agent* uses the model below.
5. **Settings ▸ Voice**: pick an offline voice.

Optional model, for topic suggestions and photos (about 3.1 GB, needs about 4.5 GB of memory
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

Calling (`CALL_PHONE`, `READ_PHONE_STATE`, `READ_CALL_LOG`), location, microphone, text messages
for helpers (`SEND_SMS`, `RECEIVE_SMS`, `READ_PHONE_NUMBERS`), notifications and a foreground
service for timers, and Wi-Fi for the helper hotspot. Android's `INTERNET` permission allows
the helper page to serve requests over that local hotspot. Model inference, incident storage
and local lookups run on the phone. The test calls and SMS use cellular service. Incoming texts
are read only while a helper session is open, and only JOIN and replies from people who joined
are acted on.

## Tests and measured accuracy

`.\gradlew.bat :core:test` runs 91 tests in 14 classes:

| Class | Tests | Covers |
|---|---|---|
| `GuidedAgentTest` | 19 | explain-first flow, fixed guidance, model suggestions needing confirmation, photos, step data |
| `EdgeCaseTest` | 14 | blank and oversized input, repeated taps, late and duplicate events, closed incidents, missing or dangerous numbers |
| `PolicyTest` | 9 | retry timing and limits, contact ranking, no-signal handling |
| `InvariantsTest` | 7 | only the user completes a task; a call returns "initiated" only; unknown stays unknown |
| `ValidatorAndParserTest` | 7 | tool-call validation and model output parsing |
| `OnDeviceAgentTest` | 6 | the earlier small-model agent |
| `NumberSafetyTest`, `SmsHelperProtocolTest` | 5 + 5 | numbers that may be dialled or texted; helper text protocol |
| `AgentFlowTest`, `CallTrackingTest`, `PlaceAndHandoverTest`, `ScenarioSuiteTest` | 4 each | ReAct loop, call log handling, landmarks and handover, the 20 scenarios |
| `RestoreTest` | 2 | restart mid-incident |
| `FeatureAccuracyTest` | 1 | measures the features below and writes `eval-out/feature-accuracy.md` |

Accuracy on 240 labelled sentences. *Wrong* means the app would say or do something that does
not fit; *missed* means it did not recognise the sentence and stays quiet or asks.

| Feature | Cases | Correct | Missed | Wrong |
|---|---|---|---|---|
| First-aid topic from a sentence | 84 | 80 | 4 | 0 |
| Call result from a sentence | 41 | 41 | 0 | 0 |
| Arrival time from a sentence | 26 | 26 | 0 | 0 |
| Landmark from a sentence | 44 | 44 | 0 | 0 |
| Question about the incident | 15 | 15 | 0 | 0 |
| Helper text message | 14 | 14 | 0 | 0 |
| Number safety | 16 | 16 | 0 | 0 |

These sentences were written by the developers, so the numbers describe behaviour on this set,
not accuracy with real users.

Measured on a Samsung Galaxy A34 (`eval-out/on-device-results.md`): for 30 sentences the word
matcher does not recognise, Gemma 3n suggested the right topic 27 times and never for a neutral
sentence; Gemma 3 1B was right 11 times, which is why only Gemma 3n is used.

### Scenario suite

```powershell
.\gradlew.bat :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"
```

Runs the 20 scenarios with the ReAct agent (a scripted stand-in model) and with the rule-based
baseline, and writes `eval-out/metrics.csv`. `--llm llama --url http://127.0.0.1:8080` uses a
local llama.cpp server instead.

## Trying it on a phone

1. Put the phone in airplane mode with the SIM still active, to confirm nothing needs internet.
2. Press **START**. Nothing is dialled. Say or tap what happened.
3. The app asks where you are if there is no GPS fix, then calls your first test phone.
4. Do not answer: it reports "nobody answered" with the ring time and calls again after 30 s.
5. Answer the next call for a few seconds: it asks whether help was confirmed. Tap **Yes, help is
   coming** with the minutes they gave.
6. Open a first-aid tile and step through it. **Not breathing**, step 4, starts the beat.
7. Tap **Responders are here** to hear the handover, then **Handed over, finish**.
8. Optional: **Get people to help**, scan the code with another phone, reply `1` then `2`.

## Known limits

- First-aid text is unreviewed, and the drawings are simple pictograms.
- Tested on one phone model. Hotspot behaviour and speech recognition vary between makers.
- Not yet verified on a device: an answered call, a real camera photo, a helper joining by text
  from a second phone, the Wi-Fi helper page.
- Speech recognition is English only.
- Text-message helpers cannot be detected walking away; they leave by replying `0`.
- With Gemma 3n loaded the app uses about 4.5 GB of memory, so the phone closes other apps.
- `OnDeviceAgent` and the Gemma 1B path remain in the code and tests but are no longer used by
  the app.
