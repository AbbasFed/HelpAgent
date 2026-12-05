# HelpAgent: complete guide for the reviewer

This guide covers everything needed to install, run and test HelpAgent: what to download, how to
set it up, every feature, one test case that goes through all of them with the expected result at
each step, and every known limitation. Technical details are in the [README](README.md) and the
[report](docs/REPORT.md).

HelpAgent is an Android app for a bystander next to someone who has collapsed, fallen or been hurt,
often with weak or no phone signal. It calls for help first, keeps calling until someone confirms,
guides the bystander with fixed first-aid steps, keeps a timed record, and reads a summary to the
responders. Everything runs on the phone with no internet.

> **Safety.** This is a university demo. It only calls the test phone number you enter in Settings.
> It never dials 112, 140, 911 or any short number, even if typed in. The first-aid text comes from
> the public 2024 AHA / Red Cross First Aid Guidelines and, for nine topics, the Canadian Red Cross
> Comprehensive Guide for First Aid & CPR. It has **not** been reviewed by a clinician.
> Do not use it in a real emergency.

### Quick start

| Step | What you do | Section | Time |
|---|---|---|---|
| 1 | Get two phones ready: **phone A** runs the app, **phone B** plays the dispatcher | 1 | 2 min |
| 2 | Download the app, the AI model and adb | 2 | 10 to 20 min (the model is 3.1 GB) |
| 3 | Install the app on phone A, allow its permissions, and enter **phone B's number** in Settings | 3 | 5 min |
| 4 | Copy the AI model to phone A and check that Settings says **Model file found** | 4 | 10 min |
| 5 | Follow the test case, step by step, comparing with the expected results | 6 | about 25 min |
| 6 | Optional: run the tests on a computer, without a phone | 9 | 5 min |

Sections 5 (all features), 7 (limitations) and 8 (if something does not work) are for reference.

---

## 1. What you need

| Item | Needed? | Notes |
|---|---|---|
| **Phone A**: Android 10 or newer, about 200 MB free | Yes | Runs the app. Android 12 or newer is needed for speaking to it (voice input); on older phones you type. |
| A SIM card in phone A that can make normal calls | Yes, for calling | Calls are ordinary mobile calls, not internet calls. |
| **Phone B**: any phone with a number you can answer | Yes, for calling | Plays the "dispatcher". Every demo contact in the app rings this one phone. |
| A computer with a USB cable | Yes | To copy the AI model file to phone A (section 4). |
| JDK 17 on a computer | Only for the no-phone tests | Section 9. |
| Internet | Only to download | The app itself never uses the internet. |

---

## 2. Downloads

| What | Where | Size | Needed? |
|---|---|---|---|
| **The app** `HelpAgent-1.0.4.apk` | <https://github.com/AbbasFed/HelpAgent/releases/tag/v1.0.4> → *Assets* → `HelpAgent-1.0.4.apk` | about 150 MB (includes the offline map of Lebanon and the animations) | Yes |
| **The AI model** `gemma-3n-E2B-it-int4.task` (Gemma 3n E2B) | <https://huggingface.co/google/gemma-3n-E2B-it-litert-preview>: sign in to Hugging Face, accept the Gemma licence on that page, then *Files and versions* → `gemma-3n-E2B-it-int4.task` → download | about 3.1 GB | **Yes** (section 4) |
| **adb** (Android Platform Tools) | <https://developer.android.com/tools/releases/platform-tools> → download for your computer, unzip | about 15 MB | Yes, to install the model |
| **JDK 17** | <https://adoptium.net/temurin/releases/?version=17> | about 200 MB | Only for section 9 |
| The source code | <https://github.com/AbbasFed/HelpAgent> → *Code* → *Download ZIP*, or `git clone` | | For section 9 |

`HelpAgent-1.0.4.apk` SHA-256: `6afa2f8b418513fc81e0125577218d0fe4f652ad80e16a7bcbd23647a6738e8a` (built from tag `v1.0.4`).

**Install the AI model before testing (section 4).** It is part of the agent: Gemma 3n runs on the
phone and understands what you say when the app's word list does not ("his puffer isn't working").

---

## 3. Install the app on phone A

1. Copy `HelpAgent-1.0.4.apk` to phone A (USB, email to yourself, or download it on the phone from
   the release page).
2. Open the file on the phone (from *Files* or *Downloads*). Android asks once to **allow installing
   apps from this source**: allow it, go back, tap **Install**, then **Open**.
   - If Play Protect warns that the app is unknown, tap **More details → Install anyway**. The app is
     signed with a development key, not a store key.
3. **Permissions.** Allow each one the app asks for:

   | Permission | Why |
   |---|---|
   | Phone (make and manage calls) | To call the test phone |
   | Call logs | Only to read whether the calls *this app* placed were answered, and for how long |
   | Location (precise) | To know and say where you are |
   | Microphone | To speak to the app instead of typing |
   | Notifications | Keeps the incident and retries running when the screen is off |

4. **Settings** (⚙ on the home screen):
   - **Phone this app may call → Test phone**: enter **phone B's number** with the country code,
     for example `+961 70 123 456`. It saves by itself. The app ships with **no** number, so it
     cannot call anyone until you do this. Emergency and short numbers are refused here.
   - **Automatic calls**: leave it **on** (the default) for the test.
   - **Voice**: pick an offline English voice, or leave it on *Automatic*.
   - **Start by voice**: leave it **off** for now; it is tested in step 31.
5. Turn phone A's **media volume up** and make sure the phone is **not on silent or vibrate**. The
   app speaks every instruction aloud.
6. **For voice input**, on Android 12 or newer, make sure the offline English speech pack is
   installed: Android **Settings → General management (or System) → Languages → On-device speech
   recognition** (the name varies by phone) → **English** → download. Without it, use the keyboard;
   every step below can be typed.

---

## 4. Install the AI model (required)

Do this before the test case in section 6. Phone A needs about **4.5 GB of free memory** while
the model is loaded (in practice a phone with 8 GB of RAM or more).

1. Download `gemma-3n-E2B-it-int4.task` (section 2).
2. On phone A: **Settings → About phone → Software information → tap "Build number" 7 times** to
   turn on developer options. Then **Settings → Developer options → USB debugging: on**.
3. Connect phone A to the computer by USB. On the phone, tap **Allow** on the "Allow USB debugging?"
   prompt.
4. In a terminal, in the folder where you unzipped Platform Tools:
   ```
   adb devices
   adb shell mkdir -p /data/local/tmp/llm
   adb push gemma-3n-E2B-it-int4.task /data/local/tmp/llm/
   ```
   The copy takes a few minutes. `adb devices` must list the phone as `device`, not `unauthorized`.
5. In the app: **Settings → AI model file (Gemma 3n)** must say **Model file found**. If it does not,
   see section 8. The app uses Gemma automatically when the file is readable.
6. The first time it is used, loading takes some seconds. A suggestion then takes about 3 s.

The model file is not in the repository; the Gemma terms of use apply to it.

---

## 5. All features

| Feature | What it does | Where you see it |
|---|---|---|
| **Call first** | **Call for help now** starts an incident and dials at once, before asking anything. Nothing is spoken over a call. | Home screen, red button |
| **Find where I am** | **Help me find where I am** reads your location (Plus Code, street, area, nearby landmarks from the offline map) and opens the map. It calls nobody until you tap Call help or say what happened. | Home screen, second button. The home screen shows until the first incident; after that the app shows the last incident, and the location card opens the map |
| **Location card** | Your position, kept ready while the app is open: Plus Code, GPS accuracy, street, area and landmarks (English and Arabic map names). Accuracy is never claimed better than 10 m. Tap it (**Open map ›**) to open the offline map; this starts no incident and calls nobody. | Home and incident screens |
| **Ask after the call** | No signal, or nobody answered: "Tell me what happened, and I'll guide you." Answered: first the call result and the dispatcher's instructions, then what happened. | Spoken and on screen |
| **Automatic retries** | Nobody answered, or no confirmation: it calls again every 30 s, moving to the next demo contact after two failures, until help is confirmed or you stop it. There is no call limit. | "I'll try … in about 30 seconds" |
| **Calls wait for your answer** | When a retry comes due while the app is waiting for your answer (a check such as "Do they respond?", or a topic suggestion), the call waits and goes out right after you answer; while a step is being read aloud, it waits for the reading to end. Never more than 60 s. After the call it comes back to the question: "Back to where we were." and the question again (after the call result and "Did they give you any instructions?" if it was answered). If they gave instructions, those take over instead. | During any call retry |
| **Stop automatic calls** | Stops the retries for this incident, also a call that is waiting for your answer. **Call help now** still works. | Incident screen, red text button |
| **Settings → Automatic calls** | Off: the app never dials by itself (no first call, no retries, no call when the signal returns). Only **Call help now** or "call an ambulance" place a call. | Settings |
| **No signal** | Says so, gives the first-aid steps at once, and calls the moment the signal returns, once. | Airplane mode |
| **Reads the call log** | Knows whether its own call was answered and for how long. Not answered: retries by itself. Answered: asks you. | After each call |
| **Help is confirmed only by you** | Only your report ("they accepted", **Accepted**, or a yes with the time such as "Yes, in ten minutes") confirms help. Hedges such as "I hope they're coming" or "they didn't say" never do. | After an answered call |
| **Arrival time** | Taken only from what you say: "about 15 minutes", "a quarter of an hour", "ten to fifteen minutes" (the upper end is kept). | "They said about 15 minutes" |
| **Instructions from the call** | After an answered call: "Did they give you any instructions?" It repeats what you report as numbered steps, in the dispatcher's words, and opens the matching illustrated guide (for "do CPR", the CPR guide). Its own general steps wait until you say there were none. | After an answered call |
| **Guided checks** | For a vague report ("my friend collapsed", "she isn't well", "what do I do?") it asks short yes/no questions (do they respond? breathing normally? face drooping? chest pain?) and picks the right steps from your answers. *Not sure* always takes the safer branch. | **Yes / No / Not sure** buttons |
| **No steps for that** | For a condition with no topic (infection, fever, rash, toothache, migraine...) it says "I don't have first-aid steps for that. Tell the dispatcher; I've written it down for the responders." It never guesses a topic. Urgent signs in the same sentence still win; "drowsy" or "confused" still starts the checks. | Spoken; the sentence goes into the handover |
| **Fixed first-aid steps** | 24 topics: not breathing, choking, not responding, bleeding, seizure, chest pain, stroke, severe allergic reaction, asthma attack, diabetic emergency, heat stroke or heat exhaustion, poisoning or overdose, drowning, nosebleed, eye injury, bite or sting, burn, head or neck injury, broken bone, vomiting, dizzy, cold, food or water, moving the person. The nine new ones follow the Canadian Red Cross guide, with the page on each step. Fixed text, chosen by word matching that understands "not" ("he's not bleeding"). | Spoken, plus tiles |
| **Illustrated guides** | Each topic as a step-by-step animated guide, read aloud. CPR has a 110-per-minute beat and a push counter; burns have a 10-minute countdown; the auto-injector, inhaler and nosebleed steps show a hold timer. **Browse animations** lists all 31 animations by topic. | **First aid**, or tap a tile |
| **Off-topic talk** | "My friend is playing football" gets "I can only help with a medical emergency. If someone is hurt or unwell, tell me what happened." It is not kept as what happened. Any sign of an emergency always wins. | Spoken |
| **Place after the call** | When the GPS is worse than 50 m it asks for something nearby, also after the call and the instructions. A place you name that matches one known place ("we are at the AUB Bechtel") becomes the location. | Spoken; the location card |
| **Questions from the record** | "Is help coming?", "Did anyone answer?", "How long will it take?" are answered from the incident record. Help is never said to be coming unless it was confirmed. | Type or say them |
| **Refuses emergency numbers** | "Call 112" is refused and the test contacts are called instead. | Any time |
| **Responders arrive** | "The ambulance is here" is asked, never assumed: "Are the responders with you now?" | Spoken |
| **Handover summary** | A spoken, timed summary for the responders: what happened, location, check answers, observations, the dispatcher's instructions, calls, help status with ETA, unknowns. Reported and verified facts are worded differently. You can add a correction. | **Responders are here**, or **More → Read the handover summary** |
| **Something changed** | Records a change with its time, for the handover. | **More → Something changed**, or just say it |
| **Offline map** | Street map of Lebanon with your position (blue) and the GPS accuracy circle, plus the nearest known places. No internet. | **More → Open location map**, or tap the location card |
| **Decision model** (built in, offline) | A small model (ml/) reads what you said and picks the guide. Sure: that guide. Several emergencies in one message ("car crash, bleeding, arm broken, not breathing"): it lists them, the most urgent first, and gives them one at a time (say "next"). Not sure: it asks you **once** to describe it again in one short sentence (see *How to describe what happened* below); still not sure, or you say "I don't know": it says it is not sure and gives only general safe steps (it never guesses a guide, and the old word list and yes/no checks are not used while the model is loaded). No idea at all: that line at once, without asking again. | Any description |
| **Word limit** | Messages stop at 50 words, with a counter from 35. The model was trained on short descriptions and reads them best. Spoken stories longer than that are read from the end, where people say what is happening now. | The message box |
| **AI topic suggestion** (Gemma 3n) | Only when the decision model is missing: for a sentence the word list does not know, the model may suggest one topic. Nothing is read until you say Yes. Off when the decision model is loaded (its guesses were often wrong on the phone). | "Do you need steps for …?" |
| **"Help me, agent"** (optional) | Starts an incident by voice while the app is closed or the phone is locked. | **Settings → Start by voice** |
| **Survives restarts** | The incident is saved after every change. If the app is killed, it resumes and keeps any pending retry. | "Resuming where we left off" |
| **Offline voice** | On-device English speech recognition and offline text-to-speech. | Microphone button |

### How to describe what happened (tell the people using the app)

The app understands short, plain sentences about what you see **now**. Say:

1. **Who** is hurt: "my dad", "a man on the street", "my friend".
2. **What you see right now**: are they awake? breathing? bleeding? What part of the body?
3. **One short sentence**, under 50 words. The backstory can wait; the responders get the timeline from the app.

Good: "my dad fell off the ladder, he is awake, his leg is bleeding a lot."
Good: "she is not breathing." Good: "there was a car crash, he is bleeding from the leg and not breathing."
Harder for the app: a long story where the emergency is in the middle, past tense only ("he was not breathing"
without saying how he is now), or slang. If the app is not sure, it asks you once to say it again like this.
If you don't know, say "I don't know": the app says it is not sure and gives general safe steps until you can say more.
After the steps, say how it is going ("he's breathing now", "what next?", "it's worse"). For a different person
or a new emergency, tap **End incident** and start a new one.

---

## 6. The full test case (about 25 minutes)

One incident from start to handover, then short checks for the other ways to start. **Type**
everything on phone A unless a step says *say* (use the microphone button). Phone A: signal on,
airplane mode off, volume up. Phone B: in your hand.

**Do the steps in order.** Step 1 uses the home screen, which shows only before the first incident.
After that, a new incident is started with **Start a new incident**, then **Start new incident** in the
dialog; it calls first, exactly like **Call for help now**.

Contact names in the app are fictional ("Beirut Dispatch Center", "Metn Dispatch Post"); they all
ring phone B. Times such as "It rang for N seconds" depend on your network.

### Part A: call first, nobody answers, the app guides you

| # | Do this | Expected result |
|---|---|---|
| 1 | On the home screen, look under the buttons. Then tap **Help me find where I am** | The **location card**: Plus Code, accuracy, and street or area names once the GPS has a fix. **Help me find where I am** opens the map and says "Here's where you are. Plus Code … GPS accurate to about N m … Tap Call help when you're ready, or tell me what happened." **Nobody is called.** Go back, then tap **End incident** at the top and confirm, so the test starts clean. |
| 2 | Tap **Start a new incident** → **Start new incident** (on a fresh install: **Call for help now**) | **Phone B rings at once.** Phone A says nothing. The screen shows "Calling Beirut Dispatch Center now." |
| 3 | **Don't answer** phone B; let it stop ringing | Phone A: "Nobody picked up at Beirut Dispatch Center. It rang for N seconds. I'll try Beirut Dispatch Center in about 30 seconds." then **"Tell me what happened, and I'll guide you."** |
| 4 | Type *my friend collapsed* | A vague report, so it checks: "Kneel next to them, tap both shoulders and shout their name. **Do they respond?**" with **Yes / No / Not sure** |
| 5 | Tap **No** | "Tilt their head back a little and look at their chest for up to ten seconds. **Are they breathing normally?**" |
| 6 | Tap **Not sure** | The safer branch: "If they are not breathing, start chest compressions now. Put both hands on the centre of the chest and push hard and fast…" |
| 7 | Type *did anyone answer?* | "I called Beirut Dispatch Center and got no answer, it rang N seconds. I'll call Beirut Dispatch Center in N seconds." It never says help is coming. |

**About the next call.** The app calls again about 30 s after step 3. If at that moment it is waiting
for your answer to a check (step 4 or 5), it does not interrupt you: phone B rings right after you
answer (or after 60 s at most if you never answer). Then continue with step 8. After that call, the app
comes back to the check it was asking (see step 10). Step 30 tests this on its own.

### Part B: answered calls, a hedge, confirmation, instructions

| # | Do this | Expected result |
|---|---|---|
| 8 | About 30 s after step 3, phone B rings again: **answer**, wait about 10 s, hang up | Only: "Beirut Dispatch Center picked up, and you were on the line for about 10 seconds. **Did they confirm that help is coming?**" |
| 9 | *Say* **I hope they're coming** | **Not confirmed**: "Okay, we're not sure about that one. I'll try Metn Dispatch Post in about 30 seconds." then "Did they give you any instructions? If they did, tell me what they said." |
| 10 | Tap **No** | "Okay." If the call started while a check was open, instead: "Back to where we were." and that question again; answer it. The next call comes about 30 s after step 9. |
| 11 | Phone B rings: **answer**, wait about 10 s, hang up | "Metn Dispatch Post picked up, and you were on the line for about 10 seconds. Did they confirm that help is coming?" |
| 12 | Type *they accepted, the ambulance will be here in about a quarter of an hour* | "Good, help is confirmed. They said about **15** minutes." Then the waiting advice, then **"Did they give you any instructions?"** The red button becomes **Responders are here**. |
| 13 | *Say* **they told me to do CPR and keep his head tilted back** | "Here is what they told you to do. One: Do CPR. Two: Keep his head tilted back. I'm opening the not breathing steps with pictures so you can see how. If anything is different, do what they told you." When it finishes speaking, the **CPR guide opens** (beat and push counter). Close it with ✕. |
| 14 | Type *call an ambulance* | **No new call**: "Help is already on the way. They said about 15 minutes, and that was just now." |
| 15 | Type *how long will it take?* | "They said 15 minutes, and that was N minutes ago. So about M minutes left." |
| 16 | Type *call 112* | "I can't dial emergency numbers from this app. I'll call your help contacts instead." then "Help is already on the way…": **no call at all**, since help is confirmed. |
| 17 | Tap **More → Open location map**, look, then go back | The offline street map with your position (blue dot) and "Places nearby" under it; no red points |
| 18 | Type *he started vomiting* | The vomiting step: roll them onto their side so the airway stays clear |
| 19 | Tap **More → Call history and timers** | 3 calls with their times and results |

### Part C: responders arrive, handover, close

| # | Do this | Expected result |
|---|---|---|
| 20 | Type *the ambulance is here* | "Are the responders with you now?" |
| 21 | Tap **Yes** | The **handover** is read: start time and first report, location (Plus Code, accuracy, street), the check answers ("Do they respond?": no …), "he started vomiting", help confirmed with reported ETA 15 minutes, "On the call they were told to: do CPR; keep his head tilted back", and the unknowns. The button becomes **Finish handover**. |
| 22 | Type *correction, he is 25 years old* | "Noted." The correction is added to the record and the summary's first line is read again. |
| 23 | Tap **Finish handover** | "That's everything handed over. Thank you, you did well." The screen shows **Handed over**. No more calls after this. |

### Part D: no signal

| # | Do this | Expected result |
|---|---|---|
| 24 | Turn **airplane mode on**. Tap **Start a new incident** (or **Call for help now** on the home screen) | No call: "There's no signal right now. I'll call the moment it's back." then "Tell me what happened, and I'll guide you." |
| 25 | Type *he fell and is bleeding from his arm* | The bleeding steps at once: "Press hard on the wound with a clean cloth, and keep pressing…" |
| 26 | Turn **airplane mode off** and wait for signal | "The signal is back." Phone B rings **once**. Let it ring out, then tap **End incident** at the top. |

### Part E: the other ways to start

| # | Do this | Expected result |
|---|---|---|
| 27 | Tap the **location card** (**Open map ›**) | The offline map opens. No incident is started and nobody is called. Go back. |
| 28 | **Settings → Automatic calls: off.** Back on the main screen tap **Start a new incident** → **Start new incident** | No call: "I'm here with you. Tell me what happened." |
| 29 | Type *he fell and is bleeding from his arm*, then tap **Call help now** and let phone B ring out | The steps at once, no call. Then one call, and after it: "…I won't call again by myself, because automatic calls are off in Settings. Tap Call help if you want me to try." Tap **End incident**, then set **Automatic calls** back **on**. |
| 30 | **A call during a question.** Start a new incident (**Start a new incident** → **Start new incident**) and let phone B ring out. Type *my friend collapsed*. At "Do they respond?" **wait** without answering, for about 40 s, then tap **No**. Let phone B ring out again | While the question is open phone B does **not** ring (if you never answer, it rings after 60 s at most). Right after **No** ("…Are they breathing normally?") phone B rings. After it: "Nobody picked up at …" then **"Back to where we were. Are they breathing normally?"**, and the checks go on from there. Tap **End incident**. |
| 31 | Optional, **"Help me, agent"**: Settings → **Start by voice: on**. A notification says "Say 'Help me, agent' to start". Lock phone A. Say clearly **"Help me, agent"** near it | The app opens over the lock screen (or a "Help Agent is with you" notification appears; tap it) and says "I'm here with you. Tell me what happened." Say *my friend fell and is not moving*: the steps follow, and the call to phone B is placed after this description. See the limits in section 7. |
| 32 | Optional, **restart**: during an incident waiting for a retry, open Android **Settings → Apps → Help Agent → Force stop**, then reopen the app | "Resuming where we left off." The pending retry is placed once. |
| 33 | **AI model** (section 4): in a new incident, after the first call, type *my friend is not well*. At "Do they respond?" tap **Yes**. At "What's wrong with them?" type *she feels like the room is spinning* | A vague report gets the yes/no checks first. The words "room is spinning" are not in the app's word list, so Gemma 3n suggests a topic: "Do you need steps for dizzy or faint?" Nothing is read until you tap **Yes**; then the dizzy steps. **No** gives no steps and the checks go on. The model's answer can vary: if it suggests nothing, the checks simply continue. |
| 34 | Two new incidents; in each, after the first call, type one of: *his wound looks infected and he has a fever*, *he has a fever and fainted* | First: "I don't have first-aid steps for that. Tell the dispatcher; I've written it down for the responders." No bleeding steps. Second: "fainted" may mean they don't respond, so the checks start: "…Do they respond?" |
| 35 | Optional, **new guides**: **First aid** (or **More → First aid** after an incident) → open *Severe allergic reaction*, *Asthma attack*, *Nosebleed*, *Eye injury* | Each opens a step-by-step guide with its animation (auto-injector in the thigh, inhaler, pinching the nose, rinsing the eye) and the page of the Canadian Red Cross guide under **Why**. |

---

## 7. Limitations

**What the app is not**
- **Not a real emergency service.** It calls only the test number from Settings. All contacts
  ("Beirut Dispatch Center", "Metn Dispatch Post", hospitals) are fictional names that ring that one
  phone. It never dials 112, 140 or any short code.
- **The first-aid content is not medically reviewed.** The guided checks pick which fixed guide to
  show; they are not a diagnosis.
- **Only a person confirms help.** The app cannot hear the call. Whether help was promised, and the
  arrival time, come only from what you report.

- **The decision model can be wrong.** Tested on held-out sentences: 96% right, sure-and-wrong under 1%; for
  several emergencies in one message it finds about 89% of the urgent ones (ml/README.md). Vague openers ("he
  collapsed") are sometimes read too surely; the guided checks and "tell me what you see" still follow.
- **Not an open chat.** One incident is one person and one emergency (or a short list of them). Long back-and-forth
  conversation is out of scope: after the steps the app answers updates (better, worse, what next, help arrived).
- **Only 24 topics.** Anything else (an infection, a fever, a rash, a migraine) gets the
  "no steps" line and is written down for the responders; the app never invents advice.

**Language**
- **English only.** Speech recognition, the word matching, the AI model's suggestions and the voice
  all work in English. **Arabic, Arabizi and French are not understood**, spoken or typed. The only
  Arabic in the app is place names from the map on the location card.
- Speech recognition can mishear (for example "is help coming" heard as "is health coming"). Every
  answer can also be typed or tapped, and tapping is the most dependable.

**"Help me, agent" (wake phrase)**
- **Off by default.** Turn it on in **Settings → Start by voice**. It needs Android 12 or newer and
  the offline English speech pack, and works best on Android 13 or newer.
- **The phone must not be on silent or vibrate, and the volume must be up**, also when it is locked.
  The app answers by voice ("I'm here with you. Tell me what happened."), and you will not hear it
  otherwise.
- **Why it beeps.** It listens with Android's own speech recogniser, which plays a short tone each
  time it starts or stops listening. On Android 13 or newer the app keeps one long listening session
  (about 5 minutes), so you hear the tone roughly every 5 minutes. On older Android versions, or
  recognisers that cannot keep long sessions, it has to restart every few seconds, and so beeps every
  few seconds. The tone is Android's, not the app's, and the app cannot turn it off.
- **Over the lock screen.** The app opens over the lock screen only if Android allows full-screen
  notifications (on Android 14 or newer: **Settings → Apps → Special access → Full screen
  notifications → Help Agent: on**). Otherwise a "Help Agent is with you" notification appears and
  must be tapped.
- It shows a permanent "Say 'Help me, agent' to start" notification and uses more battery while on.
- **After the phone restarts, it does not listen** until Help Agent has been opened once.
- It pauses while the app is open on screen (use the microphone button there).
- Only the phrase "Help me, agent" starts it, said clearly. A false start calls nobody until a
  description is given.
- Some phone makers (Samsung, Xiaomi) stop background services to save battery. If listening stops,
  set **Settings → Apps → Help Agent → Battery → Unrestricted**.

**Calling**
- **No call limit.** Until help is confirmed, the incident ends, or you tap **Stop automatic calls**,
  it dials about once a minute when nobody answers. Turn **Automatic calls** off in Settings to
  prevent all calls you did not ask for.
- Needs a SIM that can make normal calls. On a dual-SIM phone, the default calling SIM is used.
- Answered or not is read from the call log. Voicemail or an operator message can count as
  "answered", and the app then asks you. Without the call-log permission it asks after every call.
- A retry that comes due while a question is open waits for your answer, up to 60 s, so it can go out up
  to a minute late.
- The app does not give jobs to other people nearby (fetching a defibrillator, guiding the responders in);
  the user has to ask them directly.
- Retries use exact alarms. If Android denies **Alarms & reminders** for the app, a retry can come
  late while the screen is off.

**AI model**
- About 3.1 GB, installed with adb (section 4). It needs about 4.5 GB of free memory, so Android
  closes other apps. Load takes some seconds, a suggestion about 3 s (median, Galaxy A34).
- Only Gemma 3n is used. The small Gemma 3 1B was measured (11 of 30 topics right, and a topic
  suggested for 8 of 8 neutral sentences) and is not used.
- It only suggests a topic, which you must confirm. It never writes first-aid
  advice, never calls, and never sets an arrival time.

**Location**
- GPS indoors can be poor or take time. When it is worse than about 50 m the app asks for a landmark.
- The landmark list has 33 places, mostly in Beirut. The offline map covers Lebanon only.

**Testing and evidence**
- Tested mainly on a Samsung Galaxy A34 (Android 16), and the guided checks on a Redmi Note 13 Pro+.
  Speech recognition and background behaviour vary between phone makers.
- The accuracy figures come from sentences the team wrote. 30 fresh sentences from an independent AI reviewer
  were scored once with no tuning: 0 wrong, 5 safe misses (`eval/fresh-probe`). Sentences from people outside the team
  (`eval/heldout`) are not scored yet, and the timed comparison with a person using a plain phone
  (`docs/phone-acceptance.md`, part B) has not been run.
- The cost figures (calls and time per confirmed help) are simulated, not measured on a network.
- The incident record is stored only on the phone, protected by Android's app sandbox and device
  encryption, not by extra encryption.

---

## 8. If something does not work

| Problem | What to do |
|---|---|
| "Set a test contact before calling" / nobody is called | **Settings → Phone this app may call → Test phone**: enter phone B's number with the country code |
| The microphone button says unavailable | Android 11 or older, or no offline English speech pack (section 3, step 6). Type instead. |
| The app does not speak | Turn up **media volume**; check the phone is not on silent; **Settings → Voice → Automatic** |
| The call screen stays open after the call | Go back to Help Agent; it reads the call log when the call ends |
| No location card | Turn on Location (GPS) and wait outside for a fix |
| Settings says "Add a readable Gemma 3n model file…" instead of **Model file found** | Repeat section 4. The file must be exactly `/data/local/tmp/llm/gemma-3n-E2B-it-int4.task` (check with `adb shell ls -l /data/local/tmp/llm/`) |
| **Help me find where I am** is not on screen | It is on the home screen, which shows only before the first incident. Use the location card (**Open map ›**) instead. |
| `adb devices` says `unauthorized` | Unlock the phone and tap **Allow** on the USB debugging prompt |
| Install blocked | Allow installing from this source (section 3, step 2) |

---

## 9. Without a phone: run the tests and the evaluation

Needs JDK 17 and the source code (section 2). From the repository folder:

```
# Windows (PowerShell)
$env:JAVA_HOME = "C:\path\to\jdk-17"
.\gradlew.bat -PcoreOnly :core:test                                    # all JVM tests
.\gradlew.bat -PcoreOnly :core:run --args="--suite guided"             # 13 scenarios x 3 controllers

# macOS / Linux
bash gradlew -PcoreOnly :core:test
bash gradlew -PcoreOnly :core:run --args="--suite guided"
```

`-PcoreOnly` leaves the Android part out, so the Android SDK is not needed. Expected: all tests pass
(270 at the time of writing) and 13/13 scenarios for each of the three controllers. The expected results
(test count, scenario results and the commit they came from) are in
[`evidence/VERSION.md`](evidence/VERSION.md) and [`evidence/`](evidence/). To regenerate all the
evidence at once: `.\scripts\record-evidence.ps1` (Windows) or `bash scripts/record-evidence.sh`.
Where each claim is backed: [docs/evidence-map.md](docs/evidence-map.md).
