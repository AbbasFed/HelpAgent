# HelpAgent architecture

HelpAgent is an offline Android app that helps a bystander get help for an injured person. It records what happened, calls configured test contacts, retries when nobody answers, reads fixed first-aid guidance, and reads a handover summary to the responders.

The code has two modules.

- `core` is plain Kotlin on the JVM. It holds the incident model, the event coordinator, the controllers, the policy, the tools and the scenario runner. Source: [`core/src/main/kotlin/edu/aub/helpagent/core/`](../core/src/main/kotlin/edu/aub/helpagent/core/).
- `app` is the Android app. It implements the core ports with Android services and draws the UI. Source: [`app/src/main/kotlin/edu/aub/helpagent/`](../app/src/main/kotlin/edu/aub/helpagent/).

The objects are wired by hand in [`AppGraph.kt`](../app/src/main/kotlin/edu/aub/helpagent/AppGraph.kt). There is one graph per process. Tool contracts and other interfaces are in [API.md](API.md).

## Runtime

```mermaid
flowchart TD
    subgraph adapters["Android adapters (app)"]
        UI["MainViewModel / screens<br/>buttons, call result, topic, photo"]
        STT["SpeechInput<br/>(on-device SpeechRecognizer)"]
        CW["CallWatcher<br/>(call state + call log)"]
        GPS["GpsWatcher"]
        SIG["IncidentService<br/>(service-state listener)"]
        SCH["AndroidScheduler + AlarmReceiver"]
        SMS["HelperSmsReceiver / AndroidHelperHub<br/>(SMS + local hotspot page)"]
    end

    UI & STT & CW & GPS & SIG & SCH & SMS -->|Event| Q["IncidentCoordinator<br/>event queue, one event at a time"]
    Q --> PRE["preprocess()<br/>deterministic effects: call outcome, retry,<br/>signal, buttons, phase, helper updates"]
    PRE -->|event or null| CTRL{"Controller"}
    CTRL --> GA["GuidedAgent (app)<br/>+ RuleBasedController as sequencer"]
    CTRL -.-> RB["RuleBasedController<br/>(baseline / comparator)"]
    CTRL -.-> AL["AgentLoop ReAct<br/>(legacy scenario suite)"]
    GA -.->|optional| LLM["LlmClient<br/>MediaPipeLlmClient (Gemma 3n)"]
    PRE & GA & RB & AL -->|ToolCall| EX["ToolExecutor"]
    EX --> VAL["ActionValidator<br/>+ PolicyEngine.allowedActions"]
    VAL --> TOOLS["Tools (ToolRegistry.standard)"]
    TOOLS --> PORTS["Ports: Dialer, Speaker, LocationProvider,<br/>SignalMonitor, Scheduler, HelperHub, Clock, IdGenerator"]
    TOOLS --> STORE["IncidentStore<br/>state + journal"]
    PRE --> STORE
    STORE --> DB["SqlitePersistence<br/>(incident.db)"]
    STORE -->|StateFlow| UI
```

Order of work for one event, in [`IncidentCoordinator.process`](../core/src/main/kotlin/edu/aub/helpagent/core/coordinator/IncidentCoordinator.kt):

1. If the incident is closed (`HANDED_OVER` or `ENDED`), every event except `CallEnded` and `Start` is dropped.
2. The event is written to the journal.
3. `preprocess()` applies the safety-critical effects without any model. It returns the event for the controller, or `null` when it handled the event completely.
4. The controller (`Controller.handle`) chooses what to say and which tools to run.
5. `matchHelpers()` gives a waiting bystander job to a free helper, or tells the user once that a bystander could do it. `askPlaceDetail()` asks once for a nearby shop, building or street when the GPS fix is worse than 50 m.

Every tool call, from the coordinator or a controller, goes through `ToolExecutor.run`. The executor gets the allowed set from `PolicyEngine.allowedActions(state)`, runs `ActionValidator.validate` and then the tool. It journals rejections and tool errors and turns them into result objects. A tool error never crashes the loop.

### Controllers

| Controller | Where used | What it does |
|---|---|---|
| [`GuidedAgent`](../core/src/main/kotlin/edu/aub/helpagent/core/agent/GuidedAgent.kt) | The Android app (`AppGraph.buildController`). When the Gemma 3n file at `settings.chatModelPath` is readable it gets a `MediaPipeLlmClient`; otherwise `llm = null`. There is no separate rule-based mode in the app any more (removed in PR #14); without the model the same agent runs with fixed rules only. | Records speech as an unconfirmed observation, looks places up in the landmark list, says fixed guidance chosen by `GuidanceMatcher`, and answers status questions from the record (`StatusAnswers`). It then calls `RuleBasedController.progress()` to continue location, contacts, call. With a model, it can ask the model for a topic suggestion and asks the user to confirm. |
| [`RuleBasedController`](../core/src/main/kotlin/edu/aub/helpagent/core/baseline/RuleBasedController.kt) | Sequencer inside `GuidedAgent`; the `rules` comparator in the guided suite; the `baseline` in the legacy suite. | Fixed sequence: `get_location`, then `request_location` if still unknown, then `find_assistance_contacts`, `call_demo_contact` and `request_call_outcome`. Calls nobody before the incident is described when `explainFirst` is on. |
| [`AgentLoop`](../core/src/main/kotlin/edu/aub/helpagent/core/agent/AgentLoop.kt) | Legacy scenario suite (`ScenarioMain --suite legacy`) via the test `Harness`. Not wired in `AppGraph`. | ReAct loop: prompt, LLM, parse with one repair, validate, execute, observe. At most `maxSteps` steps (6 in the harness, from `policy.maxAgentStepsPerEvent`), then a fixed fallback sentence. |
| [`OnDeviceAgent`](../core/src/main/kotlin/edu/aub/helpagent/core/agent/OnDeviceAgent.kt) | Only in tests (`OnDeviceAgentTest`). Not wired in `AppGraph`. | Lets a small model choose between `record_observation` and `resolve_place`; the policy sequences the rest. |

## Who decides what

"The person" means the bystander using the phone, or a helper for helper tasks.

| Decision | Decided by | Where in code | What the person must do or approve |
|---|---|---|---|
| When the first call happens | Deterministic rule | Started on purpose (`Event.Start(callNow = true)`: the Start incident button, the Start now shortcut): `IncidentCoordinator.preprocess` calls `callHelpNow` at once and `askWhatHappened` when there is no signal or after the call. Otherwise (wake phrase, Automatic calls off): `RuleBasedController.progressTowardsHelp` (stops while `explainFirst && !described`); `IncidentCoordinator.interpretSpeech` sets `described` on the first report | Say what happened, or press Call help (`ButtonKind.CALL_HELP` → `callHelpNow`, which never waits for a description or location). Saying "call an ambulance" (`SpeechParsers.asksToCall`) acts like Call help. With **Settings → Automatic calls** off (`settings.automaticCalls`, checked by `PolicyEngine.canCallAutomatically`), the description starts no call; only Call help or a spoken request does. |
| Whom to call | Deterministic rule | `PolicyEngine.eligibleContacts` / `nextContact`: preference DISPATCH > AMBULANCE_SERVICE > HOSPITAL, then distance; skips contacts with `maxFailuresPerContact` failures or no number | The owner enters the test numbers in Settings. With none set, nobody can be called (`noCallReason`). |
| Whether a number may be dialled | Deterministic rule | `NumberSafety.check` in `CallDemoContactTool` and again in `AndroidDialer.dial` | Nothing at call time. Emergency and short codes are always refused. |
| Whether another call is allowed | Deterministic rule | `PolicyEngine.canCall`, `canCallAutomatically`, `retryEligibility`, `limitReached` (no limit unless `policy.json` sets `maxAttemptsTotal`) | The person can turn the agent's own calls off in Settings. |
| Retry timing | Deterministic rule | `PolicyEngine.applyOutcome` sets `scheduleRetry`; `IncidentCoordinator.applyOutcome` schedules at `policy.retry.afterS` (30 s) | The person can stop retries (`ButtonKind.CANCEL` / `Event.CancelRetries` sets `retryCancelledByUser`). |
| Result of a call | The person | `Event.CallOutcome`; spoken answers parsed by `SpeechParsers.outcome` in `interpretSpeech` | The person must report it (buttons or voice). Exception: when the call log shows 0 connected seconds, `handleCallEnded` records `NO_ANSWER` without asking. |
| Help confirmed | The person | `PolicyEngine.applyOutcome`: only `AttemptResult.ACCEPTED` sets `HelpStatus.CONFIRMED` | The person reports "accepted". The ETA is kept only with ACCEPTED and only for 1 to 600 minutes. |
| Which first-aid text is said | Deterministic rule (fixed text) | `GuidanceMatcher.match` on `cards.json` keywords, in `GuidedAgent.speech`; or `Event.TopicChosen` | None for a keyword match. No model writes or rewrites first-aid text. |
| Which guidance applies when the words don't say ("he collapsed", "what do I do?") | Deterministic rule (fixed question tree) | Guided checks: `CheckEngine` on `cards.json` `checks`, run by `GuidedAgent.startChecks` / `checkReply`. See [guided-checks.md](guided-checks.md). | Answer each question (Yes / No / Not sure, or in words). An unclear reply is asked once more, then the safer branch is taken. A model may only read a reply as no or not sure. |
| When first-aid text is said | Deterministic rule | Call first: when the description starts a call, `GuidedAgent.speech` holds the steps in `IncidentState.deferredSpeech`; `IncidentCoordinator.speakHeldSteps` reads them when an unanswered call ends, after the user says there were no instructions from an answered one, or at once when there is no signal | None. |
| Instructions from an answered call | The person, then a deterministic rule | `IncidentCoordinator.applyOutcome` asks (`QuestionKind.DISPATCH_INSTRUCTIONS`); `DispatcherInstructions.steps` repeats the user's report as numbered steps (lead-in removed, nothing added); `DispatcherInstructions.topics` picks the illustrated guide (`IncidentState.guideRequest`), never for a negated action | The person reports what was said, or answers no. A new sign said instead is handled as a report, not an instruction. |
| Topic suggestion for unmatched speech | Model suggestion | `GuidedAgent.suggest`: the model may only answer one topic id from the list | The person must answer yes (`GuidedAgent.confirmTopic`: a reply in the YES set and no `?`). "No" gives a fixed sentence; anything else is handled as new speech. |
| Photo description | Model suggestion | `GuidedAgent.photo` | Stored as an unconfirmed `SYSTEM` observation labelled "not verified". No advice is derived from it. |
| Location | Deterministic rule | `GetLocationTool` (GPS), `ResolvePlaceTool` / `PlaceResolver` (landmark list), `gpsUpdate` | When several landmarks match, the person picks one (`QuestionKind.PLACE_CLARIFY`). No GPS fix leaves the location `UNKNOWN`. |
| Responders arrived | The person | `ButtonKind.RESPONDER_ARRIVED` in `handleButton`; speech like "the ambulance is here" (`SpeechParsers.respondersHere`) only asks `RESPONDER_CONFIRM` | Press "Responders are here", or answer yes to "Are the responders with you now?". It is never inferred from the ETA. |
| Handover content | Deterministic template | `HandoverBuilder`, `BuildHandoverTool`, `SpeakHandoverTool` | The person can add a correction by voice ("correction ...", "actually ...") after responders arrive. |
| Incident closed | The person | `ButtonKind.HANDED_OVER` (phase `HANDED_OVER`) or `ButtonKind.END_INCIDENT` (phase `ENDED`) | Press the button. Both stop speech, cancel retries and timers, and stop the helper hub. |
| Task completion | The person or a helper | `ButtonKind.DONE` sets the active task `DONE` with source `user`; `Event.HelperUpdate` sets it with source `helper:<id>`; `UpdateTaskTool` refuses `DONE` without `confirmed_by`; `ShowCardTool` only creates `SUGGESTED` tasks | Confirm with Done, or the helper replies "done". |
| Helper session | The person | UI runs `create_helper_session` (`HelperScreen`, `DashboardView`) | The person opens it. Bystanders join by scanning a code and texting JOIN, or by opening the hotspot page. |
| Helper task assignment | Deterministic rule | `IncidentCoordinator.matchHelpers` with `HelperAdvice.waitingTask` / `freeHelper`; `RuleBasedController` on `HelperJoined` / `HelperLeft` | The helper accepts, finishes or declines (`1`, `2`, `3` by SMS, or the web page). |

These rules are checked by tests. [`InvariantsTest`](../core/src/test/kotlin/edu/aub/helpagent/core/InvariantsTest.kt) covers: showing a card never marks a task DONE; only user confirmation marks a task DONE; a call returns INITIATED and gets its outcome only through `request_call_outcome`; responder arrival and takeover are user-confirmed, never inferred from the ETA; no GPS means location UNKNOWN; the agent cannot set ETA or location through `say`; timer durations come from cards only. `ScenarioRunner` also checks invariants after every scenario (see [API.md](API.md#scenario-files)).

## Events

Defined in [`events/Event.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/events/Event.kt).

| Event | Source | Meaning |
|---|---|---|
| `Start(goal)` | UI, "Help me, agent" phrase or "Start now" shortcut (`QuickStart`), debug | A new incident starts. |
| `UserSpeech(text)` | Speech or typed text | Something the user said. Trimmed to 500 characters by the coordinator. |
| `UserPhoto(path)` | Camera | A photo file private to the app. |
| `TopicChosen(topicId)` | UI | The user picked a first-aid topic. |
| `GuideOpened(topicId)` | UI | The user opened illustrated steps. Journaled only. |
| `Button(kind)` | UI | One of `REPEAT`, `DONE`, `NOT_DONE`, `SOMETHING_CHANGED`, `CALL_HELP`, `PREPARE_HANDOVER`, `RESPONDER_ARRIVED`, `HANDED_OVER`, `CANCEL`, `END_INCIDENT`. |
| `CallOutcome(attemptId, result, etaMin)` | Call-result buttons or parsed speech | The user's report of how a call went. |
| `CallEnded(attemptId, totalS, connectedS)` | `CallWatcher` | The phone saw the call end. `connectedS`: 0 = never answered, null = unknown. |
| `TimerFinished(timerId)` | Scheduler | A card timer ran out. |
| `RetryDue(contactId)` | Scheduler / `AlarmReceiver` | A scheduled retry is due. |
| `SignalChanged(available)` | `IncidentService`, debug toggle | Cellular service lost or back. |
| `GpsUpdate(lat, lng, accuracyM)` | `GpsWatcher` | A better or moved GPS position. |
| `HelperJoined(helperId, name)` | SMS router, hotspot page | A helper joined. |
| `HelperUpdate(helperId, taskId, status)` | SMS router, hotspot page | A helper reports on a task. |
| `HelperLeft(helperId)` | SMS "0", heartbeat timeout (60 s) | A helper left; their open tasks go back to `PENDING` with no assignee. |
| `Restored` | `IncidentCoordinator.restore` | The process restarted during an incident. |
| `CancelRetries` | UI | The user stopped automatic calls. |

## Incident phases and help status

Defined in [`model/Model.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/model/Model.kt).

`IncidentPhase`: `ACTIVE` → `RESPONDER_ARRIVED` (button or confirmed speech) → `HANDED_OVER` (button). The `HANDED_OVER` button also works directly from `ACTIVE`. `END_INCIDENT` moves `ACTIVE` or `RESPONDER_ARRIVED` to `ENDED`. `HANDED_OVER` and `ENDED` are closed (`isClosed`): the coordinator drops further button presses there. Calls and retries need `ACTIVE`.

`HelpStatus` as implemented in `PolicyEngine.applyOutcome`, `CallDemoContactTool` and the coordinator's signal and retry handlers:

```mermaid
stateDiagram-v2
    [*] --> NOT_STARTED
    NOT_STARTED --> ATTEMPTING: call_demo_contact dials
    NOT_STARTED --> PENDING_NO_SIGNAL: signal lost / Call help with no signal
    ATTEMPTING --> CONFIRMED: outcome ACCEPTED
    ATTEMPTING --> REACHED_NOT_CONFIRMED: outcome REACHED_NOT_CONFIRMED
    ATTEMPTING --> ATTEMPTING: outcome NO_ANSWER / UNSURE (signal)
    ATTEMPTING --> PENDING_NO_SIGNAL: outcome NO_ANSWER / UNSURE (no signal), signal lost
    REACHED_NOT_CONFIRMED --> ATTEMPTING: next call dials
    REACHED_NOT_CONFIRMED --> PENDING_NO_SIGNAL: retry due with no signal / Call help with no signal
    PENDING_NO_SIGNAL --> ATTEMPTING: signal back and retry eligible, or a call dials
    PENDING_NO_SIGNAL --> NOT_STARTED: signal back, no attempts, incident not reacting
    CONFIRMED --> [*]
```

Notes:

- If the phone refuses to dial (`DialResult.Failed`), the attempt is removed and the status goes back to what it was.
- `CONFIRMED` has no way out. `canCall` is false and `call_demo_contact` keeps `CONFIRMED`.
- When signal returns while the incident is not reacting to signal (for example, before anything was described), `PENDING_NO_SIGNAL` becomes `NOT_STARTED` with no attempts, or `ATTEMPTING` otherwise.

## Persistence and restore

- [`IncidentStore`](../core/src/main/kotlin/edu/aub/helpagent/core/store/IncidentStore.kt) is the only source of truth. Every `update` saves synchronously through the `Persistence` port. The journal keeps the last 300 entries (`IncidentState.MAX_JOURNAL`).
- [`SqlitePersistence`](../app/src/main/kotlin/edu/aub/helpagent/platform/SqlitePersistence.kt) writes the whole state as one JSON row in `incident.db` (format in [`IncidentCodec`](../core/src/main/kotlin/edu/aub/helpagent/core/store/IncidentCodec.kt)). It also mirrors observations, tasks, contact attempts and helpers into tables for inspection. Each save is one transaction. Unreadable JSON decodes to `null`, and the app starts a fresh incident.
- On start, `MainViewModel` checks `store.restored`, `hasStarted` and that the phase is not closed. It then starts `IncidentService` and calls `IncidentCoordinator.restore()`. That restarts the helper hub if a session was open. It re-arms the pending retry and unfinished timers, or fires them at once if they are overdue. Then it processes `Event.Restored`.
- `AndroidScheduler` uses coroutine timers in a foreground service plus an `AlarmManager` alarm for the retry. Both only submit events and never touch the model.
- Settings (test numbers, mode, model paths, voice, own number) are stored as JSON in SharedPreferences (`SettingsRepository`). The defaults come from `settings.json`.
- Agent step records are appended as JSONL to `files/logs/agent-steps.jsonl` (`JsonlStepLogger`). The scenario runner also writes per-event traces (`events.jsonl`).

## Offline guarantees

- The app makes no internet calls. The manifest declares `INTERNET` only because Android ties every socket to it, including the helper web page served on the phone's own hotspot (NanoHTTPD on port 8080, see `AndroidHelperHub`). `usesCleartextTraffic` is `false`.
- `app/build.gradle.kts` excludes `com.google.android.datatransport` from every configuration. Its `checkNoTelemetry` task runs before `preBuild` and fails the build if `debugRuntimeClasspath` contains `datatransport`, `firebase-analytics`, `firebase-crashlytics`, `play-services-measurement` or `firebase-installations`.
- Speech recognition uses the on-device recognizer (`createOnDeviceSpeechRecognizer`, API 31+). Text-to-speech uses only offline voices (`AndroidSpeaker` filters out voices that need the network).
- Calls and SMS use the cellular network, not the internet. Calls go only to allow-listed test numbers.
- `LlamaServerLlmClient` (HTTP to a local llama-server) exists only for the desktop evaluation suite and is not used in the app.

## Optional on-device model

- Client: [`MediaPipeLlmClient`](../app/src/main/kotlin/edu/aub/helpagent/llm/MediaPipeLlmClient.kt), MediaPipe LLM Inference with a local `.task` file. It tries the GPU and falls back to the CPU. The context window is 1024 tokens, and a prompt that does not fit throws an ordinary exception.
- The app uses it whenever the file at `settings.chatModelPath` is readable (default `/data/local/tmp/llm/gemma-3n-E2B-it-int4.task`, Gemma 3n with vision). Otherwise `GuidedAgent` runs with no model.
- The model may:
  - suggest one topic id from the guidance list for a sentence the word matcher does not know (`maxTokens = 12`); the user must confirm it;
  - describe a photo in at most two sentences (`maxTokens = 80`); this is stored as an unverified observation.
- The model may not write or rephrase first-aid text, place or decide calls, set a call outcome, ETA, location or phase, or complete tasks. It produces no tool calls in `GuidedAgent`. Model errors are journaled, and the agent continues without the model.
