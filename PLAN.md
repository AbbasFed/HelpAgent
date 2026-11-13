# PLAN – Offline Emergency-Coordination Phone Agent

Android app (Kotlin / Jetpack Compose, minSdk 29) with a pure-Kotlin `core` module that
holds every piece of logic that matters: state model, policy engine, scheduler contract,
tools, agent loop, validator, handover builder, rule-based baseline and the scenario runner.
`app` only adds Android adapters (SQLite, GPS, dialer, TTS/STT, alarms, hotspot, HTTP server)
and the Compose UI.

## Project structure

```
settings.gradle.kts            two modules: :core (JVM) and :app (Android)
gradle/libs.versions.toml      single version catalog
core/                          pure Kotlin, no Android deps, JVM unit tests + scenario suite
  model/                       Task, Observation, Location, ContactAttempt, Helper, IncidentState …
  data/                        JSON data models (Contact, Landmark, Card, Policy) + loaders
  store/                       IncidentStore (in-memory, persisted through a Persistence port)
  policy/                      PolicyEngine: allowed actions, contact ranking, retry eligibility
  events/                      Event sealed class + EventQueue
  ports/                       Clock, Scheduler, LocationProvider, Dialer, Speaker, SignalMonitor, HelperHub …
  tools/                       Tool interface, ToolRegistry, the v1 + stretch tools, ActionValidator
  agent/                       LlmClient, FakeLlmClient, LlamaServerLlmClient (desktop eval only),
                               PromptBuilder, AgentOutputParser (+1 repair), AgentLoop (ReAct, max 6 steps),
                               StepLogger (JSONL)
  baseline/                    RuleBasedController = baseline B (no LLM)
  coordinator/                 IncidentCoordinator: event queue -> controller -> tool executor -> store
  handover/                    HandoverBuilder (template) + HandoverReader (pause/repeat/detail/correct)
  helpers/                     HelperCoordinator (stretch): sessions, assignment, reassignment
  eval/                        ScenarioRunner + metrics CSV
app/                           Android: SQLite persistence, services, Compose UI, assets
  assets/                      directory.json, landmarks.json, cards.json, policy.json
  llm/                         MediaPipeLlmClient (on-device), model file loading
  platform/                    AndroidLocationProvider, AndroidDialer, AndroidSpeaker (TTS),
                               SpeechInput (STT), AndroidScheduler (foreground service + AlarmManager),
                               AndroidSignalMonitor, SqlitePersistence
  helpers/                     LocalOnlyHotspot + NanoHTTPD/WebSocket server + QR codes (M6)
  ui/                          MainScreen, DebugDrawer, FeasibilityScreen (M1)
scenarios/                     ~20 scripted scenario JSON files for the evaluation suite
```

## On-device LLM runtime: MediaPipe LLM Inference (`com.google.mediapipe:tasks-genai`)

Options considered:

| Runtime | Pros | Cons |
|---|---|---|
| **MediaPipe LLM Inference API** (chosen) | Plain Maven dependency, no NDK/CMake, official Google support, runs Gemma 3 1B / Gemma 3n fully offline on CPU or GPU, stable Kotlin API (`LlmInference`, `LlmInferenceSession`), model is one `.task` file pushed with adb | No grammar-constrained decoding → we use strict JSON parsing + one repair attempt (spec allows this) |
| llama.cpp via JNI | GBNF grammar constraints, any GGUF model | Must vendor/build native code with NDK; big build time; no maintained Maven artifact for Android; harder for a 3-person course team to reproduce |
| LiteRT-LM (`litertlm-android`) | Newest Google engine | API still moving quickly (0.x); fewer examples; same lack of grammar support in the stable API |

Why MediaPipe: lowest integration risk, reproducible for teammates, model (Gemma 3 1B-it int4, ~0.5 GB)
has a GGUF twin so the desktop scenario runner can use a **llama.cpp server with the same weights**.
Constraint handling: the prompt forces a single JSON object, the parser is strict, and on failure
the agent sends exactly one repair request ("return only valid JSON"); after that the step is
rejected and counted as an invalid tool call.

## Hard rules baked into code

* Every LLM-proposed action passes `ActionValidator` (allowed-list from `PolicyEngine`, schema
  check, emergency-number rejection at tool level). Rejections return to the agent as observations.
* Max 6 agent steps per event, then deterministic fallback prompt.
* Only `request_call_outcome` can change a `ContactAttempt` from `INITIATED`.
* Only user confirmation changes a task to DONE / phase to RESPONDER_ARRIVED / HANDED_OVER.
* Timer durations and card text come from `cards.json` only.
* `call_demo_contact` dials only allow-listed numbers; short codes and emergency numbers are hard-rejected.
* No network: app has no `INTERNET` permission at all (the helper server listens only on the
  LocalOnlyHotspot interface, which does not require it).

## Milestones

M1 feasibility (LLM on device + test screen) → M2 deterministic core / baseline B → M3 agent loop
→ M4 handover → M5 evaluation suite → M6 helper recruitment. Each milestone ends with
`gradlew :core:test :app:testDebugUnitTest` green and a commit.
