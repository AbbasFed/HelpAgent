# NOTES – decisions made without a real phone, and known gaps

> **Read first: statements below that later sessions replaced.** This is a log, so older entries are
> kept as written. Where they disagree with the code, the code and the later entries are current:
>
> | Earlier statement | Current |
> |---|---|
> | "The outcome is always asked from the user; the app never reads the call log." | Since the second phone session, `CallWatcher` reads the call log (`READ_CALL_LOG`). A phone-verified no answer is applied directly; an answered call still needs the user's confirmation. |
> | "No `INTERNET` permission at all." | `INTERNET` is declared so the helper page can serve requests over the local hotspot. Nothing is fetched from the internet. |
> | Model file `gemma3-1b-it-int4.task`. | The app uses Gemma 3n E2B (`gemma-3n-E2B-it-int4.task`) for topic suggestions and photos only. Gemma 3 1B and `OnDeviceAgent` remain in code and tests but are unused. |
> | `ConversationalAgent` writes replies (third session). | Replaced in the fourth session by `GuidedAgent`: fixed guidance only. |
> | "Cards are placeholders ... no medical content was authored." | Step cards still carry the PLACEHOLDER marker (not read aloud). Guidance topics are fixed text based on the 2024 AHA and Red Cross First Aid Guidelines, not reviewed by a medical professional. |
> | "Spoken outcome answers are mapped by keyword." | Still true. Since December 4, a hedge before the promise ("I hope they're coming") gives UNSURE; see `docs/diagnosis-hedged-confirmation.md`. |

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
  Six contacts map onto three slots; since December 4 the Settings screen has one Test phone field that fills all three.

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

## First real-phone session (Galaxy A34, Android 16) – what changed
- **Model on the phone**: Gemma 3 1B int4 loads and runs offline. GPU backend: ~7 s load (28 s the
  very first time), ~2–4 s per reply for a ~110-token prompt, ~1.5 GB PSS. CPU: ~10–15 s per reply.
  The client tries GPU first and falls back to CPU.
- **A 1B model cannot drive the full ReAct loop on the phone.** With the full prompt (rules + state
  + 15 tools, ~1000 tokens) it looped, replied with a thought only, invented a tool
  (`respond_to_emergency`), or echoed the user. Above ~250 prompt tokens it copied placeholders.
  With a ~110-token few-shot prompt it picks the right tool reliably.
- **Design consequence – `OnDeviceAgent`**: the LLM interprets free speech (one small prompt → one
  tool call `resolve_place` / `record_observation`, or a short reply, through the same validator);
  the policy sequences the fixed steps (location → contacts → call → outcome), where only one
  action is legal anyway. Unusable model output never runs: the sentence is stored as an
  unconfirmed observation. Observation text is always the user's own words (the model paraphrased).
  The full ReAct `AgentLoop` (section 6) is kept for larger models: desktop evaluation with
  `--llm llama`, and the scenario suite.
- **MediaPipe pitfalls found**: a prompt longer than `maxTokens` aborts the process (now checked
  with `sizeInTokens` first); closing a session while it is still generating aborts the process
  (now: cancel, wait for the final callback, then close); generation is stopped at the first
  complete JSON object.
- **Behaviour fixes from testing**: speech is cut when a call is placed and held until the call
  ends; any user action interrupts speech ("Stop talking" button); a new incident checks the real
  signal state; the app announces "Calling X now" before dialling.
- **Debug-only adb hooks** (`BuildConfig.DEBUG`): `--es bench <file>` (prompt bench, see
  `LlmBench`), `--ez start true`, `--es say "..."`, `--ez nogps/nosignal true`, `--es mode LLM|BASELINE`;
  journal mirrored to logcat tag `HelpAgentJournal`.

## Second real-phone session – chat UI, voice, call awareness
- **Main screen is a conversation** built from the incident journal (so it survives a restart):
  user bubbles (spoken/typed, or outlined when a button was tapped), assistant bubbles, step
  cards, and small notes for what the phone did (calls, location, timers). Live transcript bubble
  while listening, "Thinking" while the agent works, "Speaking… / Stop" while it talks. Pinned
  header: help status (tap for call details) and the current step with Done / Not yet.
- **Voice**: the app now uses Google's speech engine when installed (it was using the Samsung
  default) and Settings ▸ Voice lists the offline English voices with a preview. It is still a
  synthetic offline voice; a neural cloud voice is not possible without internet.
- **Call awareness** (`CallWatcher`, new permission `READ_CALL_LOG`): when a call the app placed
  ends, the phone reports its duration and, from the call log, whether it was ever connected.
  Connected 0 s → NO_ANSWER is applied without asking and the policy retry starts. Connected > 0 →
  the user is asked only "did they confirm help is coming?". Without the permission the normal
  four-option question is used. This deliberately extends the original invariant "outcome only via
  request_call_outcome": a *phone-verified* no-answer is now also accepted; "accepted" still only
  ever comes from the user. Verified on the A34 with one real unanswered call (9 s, not answered).
  The answered path is covered by unit tests only.
- **Questions are answered from the record** (`StatusAnswers`): "how long will it take", "did
  anyone answer", "where am I", "what should I do". The model only classifies the sentence as a
  question; it never writes the answer.
- Guidance cards are read out without the "PLACEHOLDER" marker; "(demo)" is not read out.

## Third real-phone session – free conversation with Gemma 3n E2B (text + photos)
- User decisions: use a larger **offline** model for free conversation and photos, and allow
  **basic first-aid suggestions** (this replaces the original "never give medical instructions").
- `ConversationalAgent`: the model writes the reply; recording what was said, place lookup, calls,
  retries and call detection stay deterministic. Facts (location, help status, calls) are handed
  to the model from the record each turn.
- Measured on the Galaxy A34 (8 GB): loads on GPU in 22–47 s, **~4.5 GB PSS**; first word after
  ~8 s when the whole prompt is re-read each turn, ~2.8 s with one running session; ~5 tokens/s.
  Loading a second copy of the model at the same time exhausted memory and Android killed the
  app and several background processes.
- **Quality is not reliable enough to trust for first aid.** Same question ("should I give him
  water"): one run "No, he might choke", another "Yes, give him water right now". At temperature
  0.6 it also joked ("a matter of minutes, folks") and once suggested tilting the neck of a person
  who had fallen. Mitigations in the code: fixed lines for life-threatening signs (`redFlags` in
  cards.json: not breathing, unresponsive, heavy bleeding) spoken at once without the model;
  sentence-level check that drops any claim that help is coming / an arrival time the record does
  not support; temperature 0.2; instruction reminder every turn.
- **Prompt format decided by benchmark on the phone** (12 cases): a short complete prompt sent
  fresh each turn (system rules + one status sentence + last 4 exchanges, ~230 tokens) gave
  steady, sober answers ("No, please do not give him water"; "Help is not confirmed yet, but I
  will call when I have a signal"). A running MediaPipe session was faster to first word (2.8 s vs
  ~5.7 s) but the model drifted into analysing the record. The agent uses the stateless format.
- Photos verified on the device with a synthetic test picture (model described it; ~10 s to first
  word). The camera capture path itself (button -> camera app -> file) was not exercised from adb.
- Advice is plausible but generic and still unreviewed; it must stay labelled as suggestions.

## Helpers by text message (replaces the hotspot as the main channel)
- Why: a helper's useful jobs take them out of Wi-Fi range of the phone. The project rule is "no
  internet", not "no mobile network" (calls already need it), so SMS fits.
- How (`SmsHelperProtocol` in core, `SmsHelperChannel` in app): one QR code (`SMSTO:<own number>:JOIN`)
  opens a ready-written text; the phone answers with a welcome and one task; the helper replies
  1 = accept, 2 = done, 3 = can't, 0 = leave. Same events and tasks as the web page.
- Safety: incoming texts are read only while a helper session is open; only JOIN and replies from
  numbers that joined are acted on; texts are sent only to numbers that joined, never to short
  codes or emergency numbers. New permissions: SEND_SMS, RECEIVE_SMS, READ_PHONE_NUMBERS.
- No presence over SMS: a helper who walks away is not detected (web-page helpers still time out
  after 60 s). They leave by replying 0.
- The SIM in the test phone does not report its own number, so it must be entered in Settings;
  until then the screen says so and falls back to the hotspot.
- Verified on the A34: three real texts sent to the test phone (welcome, task, thanks) and the
  join/accept/done flow with replayed incoming texts; a reply from a number that had not joined
  was ignored. NOT verified: receiving a real incoming text, and scanning the join code with
  another phone. The hotspot fallback did start on this phone (SSID and both codes shown).

## Fourth session – explain first, fixed guidance only, measured accuracy
- **Start no longer calls.** The app asks "Tell me what happened" and looks for GPS quietly; it
  starts calling after the first description, or at once when Call help is pressed.
- **No model-written first aid.** `GuidedAgent` replaces the free-conversation agent: guidance is
  fixed text (`guidance` in cards.json, 14 topics) chosen by strict whole-word matching with
  negation ("not bleeding", "the bleeding stopped") and contradiction ("collapsed but awake")
  handling. Questions about the incident are answered from the record. A model, when installed,
  may only *suggest* a topic for an unmatched sentence, and the user must confirm; a photo is only
  described and labelled as unverified. The app works with no model at all.
- **Bugs found by the new tests and fixed**: "not confirmed" / "did not accept" were read as
  ACCEPTED; "twenty five minutes" was read as 5; a late or duplicate call event could undo a
  confirmation; an arrival time could be negative or attached to a non-acceptance; a helper could
  complete another person's task; blank speech counted as a description and was stored; urgent
  sentences were swallowed while a call-result question was open; "Bliss gate" was ambiguous.
- **Accuracy** (`FeatureAccuracyTest` -> `eval-out/feature-accuracy.md`, 240 labelled sentences
  written by the developers): 0 wrong results in every feature; 4 unusual phrasings not
  recognised by the guidance matcher (the app then says nothing rather than guess).
- Limits: the test sentences are ours, not real users'; guidance text is unreviewed; the new
  screen and the explain-first flow were not run on a phone in this session (phone not connected).
