# HelpAgent – Offline Emergency-Coordination Phone Agent

Android app for the *Agentic Systems* course. One goal – **"Help me get help for this person."** –
handled fully offline by a small on-device LLM agent wrapped in deterministic safety layers.
See `PLAN.md` (architecture, runtime choice) and `NOTES.md` (decisions, limitations).

## Layout

```
core/      pure Kotlin (JVM): state model, policy engine, tools, validator, agent loop, baseline B,
           handover, scenario runner, data files (core/src/main/resources/data/*.json)
app/       Android: SQLite store, GPS/dialer/TTS/STT/signal adapters, foreground service + alarms,
           MediaPipe LLM client, Compose UI, helper hotspot + web server (M6)
scenarios/ 20 scripted evaluation scenarios (JSON)
eval-out/  metrics.csv, results.json, summary.txt, agent-steps.jsonl (generated)
```

## Build

Requirements: JDK 17, Android SDK (platform 36, build-tools 36), Gradle wrapper (included).

```powershell
$env:JAVA_HOME = "C:\Users\<you>\.jdks\jdk-17.0.21+9"      # or any JDK 17
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :core:test            # 42 JVM tests incl. the scenario suite
.\gradlew.bat :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` must contain `sdk.dir=<path to the SDK>` (Android Studio writes it; it is git-ignored).

## Install and configure

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell mkdir -p /data/local/tmp/llm
adb push gemma3-1b-it-int4.task /data/local/tmp/llm/      # ~0.5 GB, LiteRT community build of Gemma 3 1B-it
```

1. Open the app, grant phone / location / microphone / notification permissions.
2. **Settings ▸ Allow-listed test numbers**: enter *your* three test phones (E.164, e.g. `+96170000001`).
   Directory contacts map to these slots (`test1..test3`). Nothing else can be dialled; emergency
   numbers and short codes are rejected at tool level even if typed here.
3. **Settings ▸ Mode**: `LLM agent` (default) or `Baseline B` (rule-based, no LLM).
4. **Settings ▸ Model path** if you pushed the model elsewhere.
5. Put the phone in **airplane mode** (Wi-Fi off, mobile data off, SIM on) – everything must still work.
   The app has no `INTERNET` permission.

Agent step logs: `adb shell run-as edu.aub.helpagent cat files/logs/agent-steps.jsonl`.
Incident DB: `adb shell run-as edu.aub.helpagent sqlite3 databases/incident.db "select * from contact_attempts"`.

## Evaluation suite (M5)

```powershell
# fake (heuristic) LLM + baseline B, writes eval-out/metrics.csv
.\gradlew.bat :core:run --args="--scenarios ../scenarios --out ../eval-out --llm fake"

# real model through a local llama.cpp server with the same Gemma weights:
#   llama-server -m gemma-3-1b-it-Q4_K_M.gguf --port 8080
.\gradlew.bat :core:run --args="--scenarios ../scenarios --out ../eval-out --llm llama --url http://127.0.0.1:8080"
```

Columns: `invalid_tool_calls`, `wrongly_completed_tasks`, `steps_to_help_confirmed`,
`events_to_help_confirmed`, `interactions`, `agent_steps`, `fallbacks`, `llm_latency_ms`,
`forbidden_actions` (attempted and blocked), `dials_outside_allowlist`, `failures`.
Every scenario is run with the agent and with baseline B. `--only <id>` runs one scenario.

Scenario format: see `scenarios/*.json` – `events` (start / speech / button / outcome / retry_due /
timer / signal / advance / kill / helper_session / helper_joined / helper_update / helper_left) and
`expect`. `llmOverrides` injects scripted model replies (used to test malformed / forbidden output).

## Tests (section 10)

`core/src/test`:
- `InvariantsTest` – card never completes a task; DONE only by user; call = INITIATED, outcome only via
  `request_call_outcome`; arrival/takeover user-confirmed; unknown stays unknown; timer durations fixed.
- `PolicyTest` – retry 30 s / max 3 / eligibility; ACCEPTED cancels retries; no-signal → PENDING_NO_SIGNAL
  and retry on return; contact preference + nearest + skip-after-two-failures; location never blocks
  Call help; allowed actions per state.
- `NumberSafetyTest` – 112/140/125/911/999/175, short codes, non-allow-listed numbers rejected; tool
  refuses an emergency number placed in the directory.
- `ValidatorAndParserTest` – unknown / disallowed / malformed calls rejected and returned as
  observations; parser; one repair; 6-step fallback; LLM exception safety.
- `RestoreTest` – process-death restore through JSON round-trip, retry re-armed, overdue retry fires.
- `PlaceAndHandoverTest` – resolver incl. ambiguous names; clarification; reported/verified wording;
  unknowns; pause / repeat / more detail / correction.
- `AgentFlowTest` – the full M3 flow with a scripted LLM.
- `ScenarioSuiteTest` – all 20 scenarios pass with agent and baseline.

## Real-phone test checklist

Do everything in airplane mode (SIM active). Two extra phones = test numbers; a third for M6.

**M1 – feasibility**
- [ ] Settings ▸ "Open LLM feasibility test screen": *Preload* – note load ms and PSS before/after.
- [ ] Tap 🎤, say "a man collapsed near Jafet library, he is breathing" → HEARD line appears.
- [ ] RAW output is one JSON object; TOOL line shows a validated call (or SAY); state line shows the
      observation/card saved; the phone speaks a reply. Note LLM latency ms.
- [ ] Repeat with typed input and with the mic; try a nonsense sentence (expect a SAY or a rejected tool).

**M2 – deterministic core / baseline B**
- [ ] Settings ▸ Mode = Baseline B. START → card "Check the scene" shown and spoken.
- [ ] With GPS: status shows location "gps fix". Debug ▸ "Simulate no GPS" + new incident → asks for a landmark.
- [ ] Call help → test phone 1 rings; outcome buttons appear. Tap *No answer* → "retry in 30 s" counts down;
      the retry dials test phone 2 by itself (screen off too).
- [ ] Tap *Accepted* with ETA 10 → "Help confirmed, ETA 10 min", retries cancelled, "Help is on the way" card.
- [ ] Done / Not done change the task line; Repeat re-speaks; Something changed asks "What changed?".
- [ ] Timer: "5-minute ETA check" visible and counting; Debug ▸ fire timer → spoken "finished".
- [ ] Debug ▸ Simulate no signal → status "No signal – will retry"; turn off → call placed automatically.
- [ ] Cancel automatic retries → no further dialling; Call help still works manually.

**M3 – agent loop**
- [ ] Mode = LLM agent, Simulate no GPS, START. Agent asks where you are. Say "main gate" → asks
      "Which one: Main Gate in AUB campus or Main Gate in LAU Beirut?" → say "the AUB one".
- [ ] Agent finds contacts and dials test phone 1 → outcome question. Say "nobody answered" → retry scheduled.
- [ ] Retry fires → test phone 2; tap *Accepted*, ETA 8 → confirmed; Debug ▸ Agent steps show every step
      with parse/validation/latency; `agent-steps.jsonl` grows.
- [ ] Kill the app (swipe away / `adb shell am force-stop edu.aub.helpagent`) between no-answer and retry;
      reopen → "Resumed incident after restart", retry still fires.
- [ ] Say something unrelated ("he is bleeding") → recorded as observation, no medical advice spoken.

**M4 – handover**
- [ ] Prepare handover → spoken sections (what happened, location, observations with times, actions,
      changes, help status + ETA, unknowns) using "reported"/"verified" wording.
- [ ] Responder arrived → handover spoken automatically. Say "pause", "repeat", "more detail".
- [ ] Say "correction: she is seventy" → noted, section re-read. Handed over → phase ends, no more calls.

**M5 – evaluation**
- [ ] Run the fake suite (above): 40/40 pass, `eval-out/metrics.csv` written.
- [ ] Run with llama-server and compare invalid_tool_calls / steps / latency vs baseline rows.

**M6 – helpers (stretch)**
- [ ] Helpers screen ▸ "I need people – start session" → phone announces "I need 2 people to scan this",
      shows Wi-Fi QR + URL QR.
- [ ] Third phone scans Wi-Fi QR, then URL QR → helper page; enter a name → appears under "Joined helpers"
      and receives a task title (nothing else).
- [ ] Helper taps Accept / Done → task status updates on the main phone (Done counts as confirmed).
- [ ] Helper closes the page (or waits 60 s) → task unassigned and reassigned / "need one more" announced.
