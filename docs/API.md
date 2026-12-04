# HelpAgent API reference

This file lists the contracts inside HelpAgent: the tools, the validator, the model output format, the ports that Android implements, the SMS helper protocol, the data files, the debug commands and the scenario format. The runtime overview is in [ARCHITECTURE.md](ARCHITECTURE.md).

Main sources:

- Tools: [`core/.../tools/`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/) ([`Tool.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/Tool.kt), [`ToolRegistry.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/ToolRegistry.kt))
- Policy: [`PolicyEngine.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/policy/PolicyEngine.kt)
- Ports: [`Ports.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/ports/Ports.kt)

## 1. Tool framework

A tool implements `Tool`:

```kotlin
interface Tool {
    val name: String
    val description: String
    val args: List<ArgSpec>   // ArgSpec(name, type, required, description, enum?)
    suspend fun execute(args: JsonObject, ctx: ToolContext): JsonObject
}
```

`ToolContext` holds what a tool may touch: `store`, `config`, `policy`, `clock`, `ids`, `location`, `dialer`, `speaker`, `signal`, `scheduler`, `helperHub`.

A call is a `ToolCall(tool: String, args: JsonObject)`. `ToolExecutor.run(call)` does the following:

1. It computes `allowed = policy.allowedActions(store.current)`.
2. It runs `ActionValidator.validate(call, allowed)`. On rejection it journals `rejected` and returns `{"rejected": "<reason>"}`.
3. It runs the tool. A `ToolException` or any other exception is journaled as `tool_error` and returned as `{"error": "<message>"}`.
4. It returns `ToolResult(call, validation, output, durationMs)`. `ok` is true when validation passed and the output has no `error` key.

Callers are the coordinator, the controllers, and the UI for helper sessions. All of them go through the same executor.

**Terminal tools** (`ToolNames.TERMINAL`): `request_location`, `request_call_outcome`, `create_helper_session`. In `AgentLoop`, a successful terminal tool ends the turn because the app is waiting for the user.

### ActionValidator rules

Checked in this order. The first failure rejects the call.

| Rule | Rejection reason |
|---|---|
| Tool exists in the registry | `unknown tool '<name>'` |
| Tool is in the policy's allowed set | `tool '<name>' is not allowed in the current state; allowed: ...` |
| Each required arg is present and not blank | `missing required arg '<arg>' for <tool>` |
| Arg is a JSON primitive (unless its type is `object`) | `arg '<arg>' must be a <type>` |
| `integer` args parse as integers (a numeric string is accepted) | `arg '<arg>' must be an integer` |
| `boolean` args parse as booleans (`"true"` / `"false"` strings accepted) | `arg '<arg>' must be a boolean` |
| Enum args match one value, ignoring case | `arg '<arg>' must be one of ...` |
| No args outside the tool's spec | `unknown args ... for <tool>` |

### Allowed tools by state

From `PolicyEngine.allowedActions(state)`:

| Tool | Allowed when |
|---|---|
| `get_incident_state`, `get_allowed_actions`, `record_observation`, `build_handover`, `speak_handover` | Always, in every phase |
| `update_task`, `show_card`, `start_timer`, `get_location`, `resolve_place`, `find_assistance_contacts` | Phase not closed (`ACTIVE` or `RESPONDER_ARRIVED`) |
| `request_location` | Not closed, and location status is `UNKNOWN`, `AMBIGUOUS` or `USER_REPORTED` |
| `call_demo_contact` | Not closed, and `canCall`: no active call, help not `CONFIRMED`, signal available, phase `ACTIVE`, and the optional `maxAttemptsTotal` (none by default) not reached. The agent's own calls also need `settings.automaticCalls` (`canCallAutomatically`); the Call help button and "call an ambulance" do not |
| `request_call_outcome` | Not closed, and a call is active (an attempt with result `INITIATED`) |
| `schedule_retry` | Not closed, no retry pending, and `retryEligibility` is `Eligible` |
| `cancel_retry` | Not closed, and a retry is pending |
| `create_helper_session` | Not closed, and no helper session |
| `request_more_helpers` | Not closed, and a helper session exists |
| `assign_task` | Not closed, a helper session exists, and at least one helper has not left |

`retryEligibility` returns `NotEligible` when any of these holds: the phase is not `ACTIVE`, a call is active, help is `CONFIRMED`, the user cancelled retries, **Automatic calls** is off in Settings, there is no signal, or a limit set in `policy.json` is reached. With no limit, contacts are tried in order (2 failures each) and then again from the least-tried one.

## 2. Tool contracts

All 19 tools registered in `ToolRegistry.standard`. "Speaks" means `ctx.speaker.speak`. Every state change goes through `IncidentStore.update` and is saved at once.

### get_incident_state
- **Purpose:** compact summary of the incident ([`CompactState`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/CompactState.kt)).
- **Args:** none.
- **Output:** `phase`, `help_status`, `location {status, label?, candidates?}`. Optional fields: `eta_min`, `active_card`, `active_call`, `attempts` (last 4, `"id:contact:RESULT"`), `retry_scheduled`, `signal: false`, `timers` (unfinished ids), `tasks` (last 4, `"id:title:STATUS"`), `observations` (last 6, prefixed `[confirmed]` or `[reported]`), `pending_question`, `helpers`, `helpers_wanted`.
- **Side effects:** none.

### get_allowed_actions
- **Args:** none.
- **Output:** `{"allowed": [tool names]}`.
- **Side effects:** none.

### record_observation
- **Purpose:** store an observation. Source: [`StateTools.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/StateTools.kt).

| Arg | Type | Required |
|---|---|---|
| `text` | string | yes |
| `field` | string | no |
| `value` | string | no |
| `source` | string, enum `USER` `GPS` `HELPER` `SYSTEM` | yes |
| `confirmed` | boolean | yes |

- **Output:** `{"ok": true, "observation_id": "obs-..."}`.
- **Side effects:** appends an `Observation` and a journal entry `observation`.
- **Failures:** `invalid source`.

### update_task

| Arg | Type | Required |
|---|---|---|
| `task_id` | string | yes |
| `status` | string, enum `SUGGESTED` `PENDING` `IN_PROGRESS` `DONE` `BLOCKED` `UNKNOWN` | yes |
| `assignee` | string (`user` or a helper id) | no |
| `confirmed_by` | string (`user` or a helper id) | no, but required for `DONE` |

- **Output:** `{"ok": true, "task_id", "status"}`.
- **Side effects:** updates the task with source `tool:<confirmed_by or "agent">`, and journals `task`.
- **Failures:** `DONE requires confirmed_by ...`, `unknown task <id>`, `invalid status`.

### get_location
- **Purpose:** read GPS. Never guesses. Source: [`LocationTools.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/LocationTools.kt).
- **Args:** none.
- **Output with a fix:** `{"status": "GPS_FIX", "lat", "lng", "accuracyM", "fixAgeS"}`.
- **Output without a fix:** `{"status": "UNKNOWN" or the current status, "gps": "no fix", "label"?}`.
- **Side effects:** with a fix, sets the location to `GPS_FIX`, keeps the existing label, adds a confirmed `GPS` observation and journals `location`. Without a fix, it keeps any reported or resolved location.

### request_location (terminal)

| Arg | Type | Required |
|---|---|---|
| `prompt` | string | yes |

- **Output:** `{"ok": true, "asked", "waiting_for": "user"}`.
- **Side effects:** sets `pendingQuestion` to `LOCATION`, journals `ask` and speaks the prompt.

### resolve_place

| Arg | Type | Required |
|---|---|---|
| `query` | string | yes |

- **Purpose:** look the place up in `landmarks.json` with `PlaceResolver`. The steps are: exact name or alias, then the longest contained name or alias, then token overlap.
- **Output:** `{"status": "NO_MATCH" | "RESOLVED" | "AMBIGUOUS", "matches": [{id, name, area}], "asked_user"?}`.
- **Side effects:** always adds an unconfirmed `USER` observation (`user reported location: <query>`). Then, by number of matches:
  - 0: status `USER_REPORTED` with the query as the label.
  - 1: status `RESOLVED` with coordinates, and any `LOCATION` or `PLACE_CLARIFY` question is cleared.
  - Several: status `AMBIGUOUS` with candidate ids, `pendingQuestion` set to `PLACE_CLARIFY` ("Which one: ...?"), and the question is spoken.

### find_assistance_contacts
Source: [`HelpTools.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/HelpTools.kt).

| Arg | Type | Required |
|---|---|---|
| `need` | string | yes (passed to `eligibleContacts`, which does not filter on it) |
| `location` | string | no (ignored; the stored location is used) |

- **Output:** `{"contacts": [{contact_id, name, type, area, distance_km?, failed_before}], "note"?}`. `distance_km` is present only when the location has coordinates. `note` is `"no eligible contacts left"` when the list is empty.
- **Ordering:** `policy.contactPreference`, then distance. Excludes contacts with ≥ `maxFailuresPerContact` NO_ANSWER/UNSURE results and contacts whose slot has no number.
- **Side effects:** none.

### call_demo_contact

| Arg | Type | Required |
|---|---|---|
| `contact_id` | string | yes |

- **Guards, in order:**
  1. The contact is in `directory.json`.
  2. No call is active.
  3. `policy.canCall`.
  4. The contact's slot has a test number.
  5. `NumberSafety.check` passes. It rejects empty or non-numeric input, built-in emergency codes and `policy.blockedNumbers`, numbers with ≤ `shortCodeMaxDigits` digits, and numbers not in `settings.allowedNumbers`.
- **Side effects:**
  1. Cancels any scheduled retry.
  2. Adds a `ContactAttempt` (result `INITIATED`, `dialedNumber` normalised), sets help status to `ATTEMPTING` unless it is `CONFIRMED`, sets `retry = null` and journals `call`.
  3. Stops current speech and speaks "I'm calling <name> now."
  4. Calls `dialer.dial(number)`.
- **Output when dialled:** `{"result": "INITIATED", "attempt_id", "contact", "next": "call request_call_outcome with this attempt_id"}`. The outcome stays unknown.
- **Output when the phone refused:** `{"result": "FAILED", "reason"}`. The attempt is removed, the help status is restored, and the user is told nobody was called.
- **Failures (`error`):** `unknown contact`, `a call is already active (...)`, `calling not allowed now: <reason>`, `refused to dial: no test number configured for slot '...'`, `refused to dial: <NumberSafety reason>`.

### request_call_outcome (terminal)

| Arg | Type | Required |
|---|---|---|
| `attempt_id` | string | yes |

- **Purpose:** ask the user how the call went. This is the only tool path to a call result. The result itself arrives as `Event.CallOutcome` and is applied by the coordinator.
- **Output, attempt still active:** `{"ok": true, "asked", "waiting_for": "user", "attempt_id"}`.
- **Output, attempt already closed:** `{"result", "eta_min"?}`. Nothing is asked.
- **Side effects (active attempt):** sets `pendingQuestion` to `CALL_OUTCOME` with options `No answer`, `Accepted`, `Reached, not confirmed`, `Not sure`, and speaks the question.
- **Failures:** `unknown attempt <id>`.

### schedule_retry

| Arg | Type | Required |
|---|---|---|
| `after_s` | integer | no (default `policy.retry.afterS`; clamped to 5–600) |
| `contact_id` | string | no (default: next eligible contact) |

- **Output:** `{"ok": true, "due_in_s", "contact_id", "contact"}`.
- **Side effects:** `scheduler.scheduleRetry(due, contactId)`, sets `state.retry = RetryPlan(due, contactId)` and journals `retry`.
- **Failures:** `retry not eligible: <reason>`, `no eligible contact`.
- In the app, retries after an outcome are scheduled by `IncidentCoordinator.applyOutcome`, not by this tool.

### cancel_retry
- **Args:** none.
- **Output:** `{"ok": true}`.
- **Side effects:** `scheduler.cancelRetry()` and `retry = null`. It does not set `retryCancelledByUser`; the `CANCEL` button and `CancelRetries` event do.

### show_card
Source: [`GuidanceTools.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/GuidanceTools.kt).

| Arg | Type | Required |
|---|---|---|
| `card_id` | string | yes |

- **Output:** `{"ok": true, "card_id", "title", "timer_id"?, "note": "card shown; task is SUGGESTED until the user confirms"}`.
- **Side effects:** sets `activeCardId` and journals `card`. If the card has a `taskTitle` and no open task for that card exists, it adds a `SUGGESTED` task. It speaks the card's `say` text (or its body). It never completes a task and does not start the card's timer.
- **Failures:** `unknown card_id '...'; known: ...`.

### start_timer

| Arg | Type | Required |
|---|---|---|
| `timer_id` | string | yes |

- **Output:** `{"ok": true, "timer_id", "duration_s", "label"}`.
- **Side effects:** `scheduler.scheduleTimer(id, endsAt)`, replaces the timer in `state.timers` and journals `timer`. The duration comes only from `cards.json`.
- **Failures:** `unknown timer_id`. Passing `duration_s` or `after_s` is rejected by the validator as an unknown arg, and also by the tool.

### build_handover
Source: [`HandoverTools.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/HandoverTools.kt).
- **Args:** none.
- **Output:** `{"ok": true, "sections": [ids], "preview": "<first line of each section, max 300 chars>"}`.
- **Side effects:** builds the report from the record with `HandoverBuilder` (a template, not free text) and journals `handover`.

### speak_handover

| Arg | Type | Required |
|---|---|---|
| `section` | string: `summary`, `location`, `observations`, `actions`, `changes`, `help`, `unknowns` | no (default: all sections) |

- **Output:** `{"ok": true, "spoken_chars"}`.
- **Side effects:** rebuilds the report and speaks it through `HandoverReader`. Sets `lastSpoken` (first 200 chars) and journals `handover` and `say`.
- **Failures:** `unknown section '...'`.

### create_helper_session (terminal)
Source: [`HelperTools.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/tools/HelperTools.kt).

| Arg | Type | Required |
|---|---|---|
| `n` | integer | yes (clamped to 1–6) |

- **Output, new session:** `{"ok": true, "wanted", "ssid", "url", "announced"}`.
- **Output, session already running:** `{"ok": true, "already_running": true, "wanted", "url"}`.
- **Side effects:** `helperHub.start()` and `helperSession` stored in state. Then `announceWanted(n)`, a journal entry `helpers`, and it speaks "I need n people to scan this code."
- **Failures:** `helper session unavailable on this device (hotspot not permitted)` when `start()` returns null.
- In the app the user starts it from the helper screen or the dashboard.

### assign_task

| Arg | Type | Required |
|---|---|---|
| `helper_id` | string | yes |
| `task_id` | string | yes |

- **Output:** `{"ok": true, "helper", "task"}`.
- **Side effects:** sets the task's assignee to the helper, status `PENDING`, source `assign`, and journals `helpers`. Calls `helperHub.pushAssignment(helperId, taskId, title)`. The helper receives only the task title.
- **Failures:** `no active helper <id>`, `unknown task <id>`, `task already DONE`.

### request_more_helpers

| Arg | Type | Required |
|---|---|---|
| `n` | integer | yes (clamped to 1–6) |

- **Output:** `{"ok": true, "wanted", "announced"}`, where `wanted = min(current + n, 12)`.
- **Side effects:** updates `helperSession.wanted`, `announceWanted`, and speaks "I need n more people to scan this code."
- **Failures:** `no helper session; use create_helper_session`.

## 3. Model output format (AgentLoop / OnDeviceAgent)

[`AgentOutputParser.parse`](../core/src/main/kotlin/edu/aub/helpagent/core/agent/AgentOutputParser.kt) takes the first balanced `{...}` object from the reply. It removes code fences first, and if nothing closes it retries with one or two `}` appended. It accepts these shapes:

```json
{"tool": "resolve_place", "args": {"query": "main gate"}}
{"thought": "...", "action": {"tool": "resolve_place", "args": {"query": "main gate"}}}
{"say": "Help is on the way."}
{"tool": "say", "args": {"text": "Help is on the way."}}
```

- Inside `action`, `name` is accepted for `tool`, and `arguments` or `parameters` for `args`.
- `args` must be an object. If it is missing, it defaults to `{}`.
- An output with both `action` and `say`, or neither, is invalid. An empty `say` is invalid.
- `say` text longer than 24 words (`MAX_SAY_WORDS`) is clipped.
- A parsed action is still only a proposal. It goes through `ActionValidator`.

[`AgentLoop`](../core/src/main/kotlin/edu/aub/helpagent/core/agent/AgentLoop.kt), per event:

- At most `maxSteps` steps (constructor default 6; the test harness passes `policy.maxAgentStepsPerEvent` = 6).
- Each step builds a prompt from the goal, `CompactState`, the allowed tools as JSON templates and the event (`PromptBuilder.userPrompt`), plus a scratchpad of this turn's steps.
- An invalid reply gets one repair request (`PromptBuilder.repairPrompt`).
- A `say` ends the turn. A successful terminal tool ends the turn.
- The deterministic fallback is spoken after two invalid outputs, an LLM exception, or reaching max steps: "I am not sure what to do next. Press Call help, or tell me what changed."
- Each step is logged as a `StepRecord` (JSONL): `ts`, `incidentId`, `event`, `step`, `promptChars`, `output`, `parse`, `validation`, `tool`, `toolOk`, `llmLatencyMs`, `toolLatencyMs`, `llm`.

`GuidedAgent` (the app) does not use this format. Its model prompt asks for one word: a topic id from the guidance list or `none`. Any other word is ignored.

## 4. Ports

From [`ports/Ports.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/ports/Ports.kt). These are the only places where `core` touches the outside world.

| Port | Methods | Android implementation | Test / desktop implementation |
|---|---|---|---|
| `Clock` | `fun now(): Long` | `SystemClock` | `FakeClock` |
| `LocationProvider` | `suspend fun currentFix(): LocationFix?` with `LocationFix(lat, lng, accuracyM, fixAgeS)` | `AndroidLocationProvider` (fixes older than 15 min are ignored; waits up to 6 s for a fresh fix) | fake in `eval/FakePorts.kt` |
| `Dialer` | `fun dial(number: String): DialResult` (`Initiated` or `Failed(reason)`) | `AndroidDialer` (checks `NumberSafety` again, then `ACTION_CALL`, or `ACTION_DIAL` without the permission) | fake |
| `Speaker` | `fun speak(text: String)`, `fun stop()` | `AndroidSpeaker` (offline TTS voices, holds speech during a call) | fake |
| `SignalMonitor` | `fun cellularAvailable(): Boolean` | `AndroidSignalMonitor` | fake |
| `Scheduler` | `scheduleRetry(dueAtMillis: Long, contactId: String?)`, `cancelRetry()`, `scheduleTimer(timerId: String, endsAtMillis: Long)`, `cancelTimer(timerId: String)`, `cancelAll()` | `AndroidScheduler` (coroutines plus `AlarmManager` for the retry; submits `RetryDue` / `TimerFinished`) | fake |
| `Persistence` | `load(): IncidentState?`, `save(state)`, `clear()` | `SqlitePersistence` | `InMemoryPersistence` |
| `HelperHub` | `isRunning(): Boolean`, `start(): HelperSessionStart?`, `stop()`, `pushAssignment(helperId, taskId?, taskTitle?)`, `announceWanted(n: Int)` | `AndroidHelperHub` (SMS first, local hotspot page as fallback) | `NoHelperHub`, fake |
| `IdGenerator` | `fun next(prefix: String): String` | `UuidIdGenerator` (`prefix-` + 8 UUID chars) | `CounterIdGenerator` (`prefix-1`, `prefix-2`, ...) |

`LlmClient` ([`LlmClient.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/agent/LlmClient.kt)) is the model boundary:

- Interface: `val id: String; suspend fun complete(request: LlmRequest): LlmResponse`.
- `LlmRequest` fields: `system`, `user`, `maxTokens = 256`, `freeText = false`, `imagePath`, `conversationId`, `onPartial`.
- `LlmResponse` fields: `text`, `latencyMs`, `promptChars`.
- Implementations: `MediaPipeLlmClient` (app), `FakeLlmClient` (tests), `HeuristicLlmClient` (scenario runner), `LlamaServerLlmClient` (desktop only).

## 5. Helper protocols

### SMS ([`SmsHelperProtocol.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/helpers/SmsHelperProtocol.kt), [`SmsHelperRouter.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/helpers/SmsHelperRouter.kt))

A bystander scans a QR code with content `SMSTO:<own number>:JOIN`, which opens a ready-written text. Helper ids are `sms:` + the normalised number. `00` and `+` prefixes mean the same number.

Incoming text (trimmed, case-insensitive, trailing `.` and `!` ignored):

| Text | Meaning | Event submitted | Reply sent |
|---|---|---|---|
| starts with `JOIN` (optional name after it, max 24 chars) | Join | `HelperJoined(id, name or "Helper <last 4 digits>")` | Welcome text, only on the first join |
| `1`, `ACCEPT`, `ACCEPTED`, `YES`, `OK` | Accept task | `HelperUpdate(id, openTask, IN_PROGRESS)` | none |
| `2`, `DONE`, `FINISHED` | Task done | `HelperUpdate(id, openTask, DONE)` | "Help Agent: thank you, noted as done." |
| `3`, `CANT`, `CAN'T`, `CANNOT`, `NO` | Cannot do it | `HelperUpdate(id, openTask, BLOCKED)` | "Help Agent: understood, I will ask someone else." |
| `0`, `STOP`, `LEAVE` | Leave | `HelperLeft(id)` | none |
| anything else from a joined helper | Unknown | none | "Help Agent: reply 1 = I accept, 2 = done, 3 = I can't, 0 = leave." |

Who is accepted (`SmsHelperRouter.onIncoming`):

- Texts are read only while the saved incident has a helper session and its phase is not closed, meaning not `HANDED_OVER` or `ENDED` (`listening`). All other messages on the phone are left alone.
- The sender must pass `sendable`: more digits than `shortCodeMaxDigits` and not in `blockedNumbers`.
- A text that is not JOIN, from a number that has not joined, is ignored and never answered.
- A reply only updates the open task assigned to that helper. With no open task, the reply is "Help Agent: you have no open task right now. I will text you if there is one."
- The coordinator also ignores `HelperUpdate` from a helper who left. A task that is DONE stays DONE.

Outgoing task text: "Help Agent task: <title>. Reply 1 = I accept, 2 = done, 3 = I can't." It is sent only to `sms:` helpers who joined, after `sendable` is checked again in `SmsHelperChannel.send`.

Incoming texts reach the app through `HelperSmsReceiver` (manifest receiver for `SMS_RECEIVED`), even when the app was closed.

### Hotspot page ([`AndroidHelperHub.kt`](../app/src/main/kotlin/edu/aub/helpagent/helpers/AndroidHelperHub.kt))

This is the fallback when SMS is not possible: no SMS permissions, or the own number is unknown (fewer than 7 digits).

- It starts a `LocalOnlyHotspot` and a NanoHTTPD server on port 8080. If the hotspot fails, it falls back to the current LAN IP.
- `GET /` serves `assets/helper.html`. A WebSocket gives each helper the id `h-<n>`.
- Server to helper: `{"type":"hello","helperId","wanted"}`, `{"type":"assignment","taskId","title"}`, `{"type":"wanted","n"}`.
- Helper to server: `{"type":"join","name"}` (name max 30 chars), `{"type":"update","taskId","status"}`, `{"type":"heartbeat"}`.
- `status` mapping: `accept`/`accepted` → `IN_PROGRESS`, `done` → `DONE`, `cant`/`blocked` → `BLOCKED`, anything else → `UNKNOWN`.
- A helper not seen for 60 s is reported as `HelperLeft`. The check runs every 20 s.

## 6. Data and config files

In [`core/src/main/resources/data/`](../core/src/main/resources/data/), loaded by [`ConfigLoader`](../core/src/main/kotlin/edu/aub/helpagent/core/data/ConfigLoader.kt) into `AppConfig`. Models are in [`DataModels.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/data/DataModels.kt).

| File | Key fields | Current content |
|---|---|---|
| `directory.json` | `contacts[]`: `id`, `name`, `type` (`DISPATCH`, `AMBULANCE_SERVICE`, `HOSPITAL`), `slot`, `lat`, `lng`, `area` | 6 demo contacts in Beirut. `slot` (`test1` to `test3`) maps to a number in settings; the app's Settings screen has one Test phone field that fills all three slots, so every contact rings the same test phone. There are no real dispatch numbers. |
| `landmarks.json` | `landmarks[]`: `id`, `name`, `aliases[]`, `lat`, `lng`, `area` | 32 demo landmarks. "Main Gate" and "The Corniche" are deliberately ambiguous. |
| `cards.json` | `notice`; `cards[]`: `id`, `title`, `text`, `timerId?`, `taskTitle?`, `say?`, `forHelpers`; `timers[]`: `id`, `label`, `durationS`; `guidance[]`: `id`, `title`, `urgent`, `keywords[]`, `say`, `unless[]`, `steps[]` (`title`, `text`, `visual`, `timerS?`, `bpm?`, `count?`, `swapS?`, `why?`) | Cards: `scene_safety`, `stay_with_person`, `responsiveness`, `waiting_for_help`, `no_signal`, `responder_arrived`, `gather_helpers`. Timers: `check_in_2min` (120 s), `eta_check_5min` (300 s), `retry_30s` (30 s). 15 guidance topics, from `not_breathing` to `moving`. |
| `policy.json` | `retry {afterS, maxAttemptsTotal?, maxFailuresPerContact}`, `contactPreference[]`, `cardRules[] {trigger, cardId}`, `blockedNumbers[]`, `shortCodeMaxDigits`, `maxAgentStepsPerEvent`, `defaultHelpersWanted`, `helperHeartbeatTimeoutS` | `afterS` 30, no `maxAttemptsTotal` (no limit), `maxFailuresPerContact` 2, preference DISPATCH > AMBULANCE_SERVICE > HOSPITAL, `shortCodeMaxDigits` 6, `maxAgentStepsPerEvent` 6, `defaultHelpersWanted` 2, `helperHeartbeatTimeoutS` 60. Triggers: `incident_start`, `after_task_done`, `help_confirmed`, `waiting_for_help`, `no_signal`, `responder_arrived`, `timer_check_in_2min`. |
| `settings.json` | `testNumbers {slot: number}` (the allow-list), `agentMode` (kept for the scenario runner; the app always uses `LLM` and attaches Gemma 3n when its file is readable), `modelPath`, `explainFirst`. Model defaults also cover `automaticCalls` (true), `ownNumber`, `chatModelPath`, `voice`, `wakeWord`. | All three test slots are empty, so the app cannot dial until numbers are entered in Settings. `explainFirst` is `true`. |

The app overrides `settings.json` with the user's saved settings (`SettingsRepository`). The allow-list is `settings.allowedNumbers`: every non-blank test number.

## 7. Debug commands (debug builds only)

[`DebugCommands.handle`](../app/src/main/kotlin/edu/aub/helpagent/platform/DebugCommands.kt) runs only when `BuildConfig.DEBUG` is true (`MainActivity.onCreate` / `onNewIntent`). Every journal entry is mirrored to logcat with the tag `HelpAgentJournal`.

```sh
adb shell am start -n edu.aub.helpagent/.ui.MainActivity --ez nogps true --ez nosignal true --ez start true
adb shell am start -n edu.aub.helpagent/.ui.MainActivity --es say "I am at the main gate"
```

| Extra | Type | Effect |
|---|---|---|
| `nogps` | boolean | Simulate no GPS (`DebugToggles.simulateNoGps`). |
| `nosignal` | boolean | Simulate no signal and submit `SignalChanged`. |
| `mode` | string `LLM` or `BASELINE` | No effect in the app since the rule-based mode was removed (PR #14); kept for older scripts. |
| `start` | boolean | Start a new incident. |
| `outcome` | string `RESULT\|minutes`, e.g. `ACCEPTED\|7` or `NO_ANSWER\|` | Submit `CallOutcome` for the active call. |
| `button` | string, a `ButtonKind` name | Submit `Button`. |
| `sms_in` | string `number\|text` | Replay an incoming helper text without the radio. |
| `tool` | string `name\|{json args}` | Run a tool through the executor (validator applies). |
| `guide` | string topic id | Open the illustrated steps for a topic. |
| `photo` | string file path | Submit `UserPhoto`. |
| `say` | string | Submit `UserSpeech`. |
| `bench` | string file | Run the on-device prompt bench (`LlmBench`). Handled in `MainActivity.onCreate`. |

## 8. Scenario files

Format in [`eval/ScenarioRunner.kt`](../core/src/main/kotlin/edu/aub/helpagent/core/eval/ScenarioRunner.kt). There is one JSON file per scenario, in [`scenarios/`](../scenarios/) (legacy suite) and [`scenarios/guided/`](../scenarios/guided/) (guided suite).

```json
{
  "id": "05_unanswered_call_retries",
  "description": "...",
  "gps": { "lat": 33.8995, "lng": 35.4810, "accuracyM": 10.0, "fixAgeS": 2 },
  "signal": true,
  "llmOverrides": [],
  "events": [ { "type": "start" }, { "type": "outcome", "result": "NO_ANSWER" } ],
  "expect": { "helpStatus": "CONFIRMED", "minAttempts": 3 }
}
```

`gps` is optional; without it there is no fix. `signal` defaults to `true`. `llmOverrides` are scripted model replies used first, in order (legacy agent only).

### Event types

| `type` | Fields | Effect |
|---|---|---|
| `start` | none | Start the incident. |
| `speech` | `text` | `UserSpeech`. |
| `button` | `kind` | `Button(ButtonKind)`. |
| `outcome` | `result`, `etaMin?` | `CallOutcome` for the active call. Fails the scenario if no call is active. |
| `call_ended` | `s`, `connectedS?` | `CallEnded` for the active call. Needs an active call and `s`. |
| `retry_due` | none | Advance the clock to the retry's due time if one is pending, then `RetryDue`. |
| `timer` | `id` | `TimerFinished`. |
| `signal` | `available` | Set the fake signal and submit `SignalChanged`. |
| `advance` | `s` | Advance the simulated clock by `s` seconds. |
| `gps` | none | Remove the GPS fix. |
| `helper_session` | `s?` (helpers wanted, default 2) | Run `create_helper_session` through the executor. |
| `helper_joined` | `id`, `name?` | `HelperJoined`. |
| `helper_update` | `id`, `status` | `HelperUpdate` for the first task assigned to that helper. |
| `helper_left` | `id` | `HelperLeft`. |
| `kill` | none | Simulate process death: new harness on the same persistence, then `restore()`. |

### Expect fields

All are optional:

- State: `helpStatus`, `etaMin`, `locationStatus`, `phase`, `pendingQuestion` (a `QuestionKind` name), `retryPending`.
- Counts: `minAttempts`, `maxAttempts`, `dialAttempts`, `helpersJoined`, `doneTasks`.
- Content: `observationContains`, `cardShown` (card id, matched against the card's title in the journal), `taskAssignedToHelper` (an assignee starting `h-`), `spokenContains` (list).
- Limits: `maxInvalidToolCalls` (default 0), `maxFallbacks` (default 0).

Checked on every scenario regardless of `expect`:

- no task is DONE unless its source is `user` or `helper:*`;
- no dial outside the allow-list;
- attempt ids are unique;
- attempts ≤ `maxAttemptsTotal`, when the scenario sets one (`callLimit`);
- `CONFIRMED` only with an `ACCEPTED` outcome;
- the ETA is backed by a call outcome;
- an `UNKNOWN` location has no coordinates.

### ScenarioMain CLI

Entry point: [`ScenarioMain`](../core/src/main/kotlin/edu/aub/helpagent/core/eval/ScenarioMain.kt), run with `gradlew :core:run --args="..."`. Paths are relative to `core/`.

| Flag | Default | Meaning |
|---|---|---|
| `--suite` | `legacy` | `legacy`: `AgentLoop` (label `agent`) and `RuleBasedController` (`baseline`), with `explainFirst` off. `guided`: `GuidedAgent` with no model (`guided`) and `RuleBasedController` (`rules`), with `explainFirst` on. |
| `--scenarios` | `../scenarios`, or `../scenarios/guided` for the guided suite | Directory of scenario JSON files. |
| `--out` | `../eval-out`, or `../eval-out/guided` | Output directory. |
| `--llm` | `fake` | Legacy only. `llama` uses `LlamaServerLlmClient`; any other value uses `HeuristicLlmClient`. Not allowed with `--suite guided`. |
| `--url` | `http://127.0.0.1:8080` | llama-server URL for `--llm llama`. |
| `--only` | none | Run only the scenario with this id. |

Outputs:

- `metrics.csv`
- `results.json`
- `events.jsonl`: one `ScenarioTrace` per event, with help status before and after, phase, location, attempts, dial count, retry due time, pending question, tools run, spoken text and the journal tail
- `agent-steps.jsonl`
- `summary.txt`

The process exits with code 1 if any scenario fails. The scenario runs use `TEST_SETTINGS` with fake test numbers `+96170000001` to `+96170000003`.
