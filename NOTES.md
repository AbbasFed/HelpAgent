# NOTES – decisions made without a real phone, and known gaps

Things I could not verify on hardware in this session, plus the choices I made. Each item says
what to check on a phone.

## LLM runtime
- **MediaPipe `tasks-genai` 0.10.27** with `LlmInference` + `LlmInferenceSession` (temperature 0, topK 1).
  Model file is NOT in the repo: push `gemma3-1b-it-int4.task` (LiteRT community build) to
  `/data/local/tmp/llm/` or change the path in Settings. Check on phone: load time, PSS, tokens/s on the
  M1 screen. If the `.task` fails to load on an older device, try the GPU backend or a `.litertlm` build.
- MediaPipe's session API has changed between 0.10.x releases. If `LlmInferenceSession.createFromOptions`
  does not exist in the resolved version, fall back to `engine.generateResponse(prompt)` (single call).
- No grammar-constrained decoding: strict parse + one repair (section 6 allows this). The desktop
  llama.cpp runner does request `response_format: json_object`, which llama-server honours.
- Gemma has no system role; the system prompt is folded into the single user turn.

## Data files
- The editable JSON files live in `core/src/main/resources/data/` (not `app/src/main/assets/`) so the
  JVM tests, the scenario runner and the app all read the same copies. Settings (allow-list, mode,
  model path) are overridden in-app via SharedPreferences.
- Directory contacts reference **slots** (`test1..test3`); the allow-list is the set of slot numbers.
  Six contacts map onto three test phones.

## Android specifics to verify
- `SpeechRecognizer.isOnDeviceRecognitionAvailable` + `createOnDeviceSpeechRecognizer` need API 31+
  and the Google offline language pack. On API 29/30 the mic button shows "unavailable" and the
  typed-text fallback is used. Check: airplane mode, say "near Jafet library".
- TTS: an offline voice is selected when `voices` reports `!isNetworkConnectionRequired`. Check with
  Wi-Fi + data off that it still speaks (Google TTS English is offline by default on most phones).
- Foreground service type `specialUse` (API 34+) with a manifest property. On API < 34 the plain
  `startForeground` path is used. Check that the notification appears and timers fire with the screen off.
- Exact alarms: on API 31+ `SCHEDULE_EXACT_ALARM` may need the user to grant "Alarms & reminders";
  otherwise an inexact alarm is used (still fine for a 30 s demo retry while the service is alive).
- Calls use `ACTION_CALL` (needs CALL_PHONE granted) else `ACTION_DIAL`. The outcome is always asked
  from the user; the app never reads the call log.
- Signal detection uses the deprecated `PhoneStateListener` (works on 29+ without extra permissions);
  `TelephonyCallback` needs API 31. Simulate via the debug drawer toggle on an emulator.
- `LocalOnlyHotspot` needs location permission; SSID/password are read from `softApConfiguration`
  on API 30+. The hotspot IP is discovered from `ap*/swlan*/wlan1` interfaces; falls back to
  192.168.43.1. If the hotspot cannot start (some OEMs), the server still runs on the current Wi-Fi.
- No `INTERNET` permission at all. NanoHTTPD binds a local socket without it (verified in docs,
  not on hardware). If a device refuses, the only acceptable fix is still NOT adding INTERNET; use
  `android:usesCleartextTraffic` is irrelevant since nothing is fetched.

## Behaviour choices
- Deterministic layer handles call outcomes, retries, signal, Call-help, phase changes and handover
  BEFORE the controller runs, so the LLM can never block those. The agent only interprets free
  text, picks cards, records observations and decides contact order within policy.
- Spoken outcome answers are mapped by keyword (no answer / accepted / reached-not-confirmed / not
  sure). Anything else re-asks with the four options instead of guessing.
- `Done` applies to the task created by the current card (the "active task"). `Not done` sets it
  PENDING. Nothing else can set DONE except a helper's own confirmation.
- Helper confirmation is treated like user confirmation for the helper's own task (section 3 allows
  "user/helper confirmation").
- Baseline B waits for the location answer before dialing (the Call-help button still works at any
  time). The agent path does the same via `request_location` being a terminal tool.
- Scenario 20 expects exactly one deterministic fallback: three wasted steps + the normal path
  exceed the 6-step budget. That is the budget rule working, not a bug.

## Not done / limitations
- No instrumentation (on-device) tests; all tests are JVM. UI was not exercised on a device.
- The heuristic fake LLM is a deterministic stand-in; real-model metrics must come from
  `--llm llama` against a local llama-server (same Gemma weights in GGUF) or from the phone's
  `files/logs/agent-steps.jsonl`.
- Helper page is plain HTML/JS; helper identity is per-WebSocket (reconnect = new helper id).
- Cards are placeholders marked "PLACEHOLDER – to be reviewed"; no medical content was authored.
