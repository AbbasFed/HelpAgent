# The decision model: how the app understands what happened

This page is for the reviewer. It explains why we replaced keyword matching with a small offline model, how we
built and tested it, the cases worth trying, how users should talk to the app, and what it cannot do.
Technical details: [`ml/README.md`](../ml/README.md). Code: `core/.../guidance/CaseClassifier.kt` (what the app does with
the model's answer), `app/.../llm/OnnxCaseClassifier.kt` (running it on the phone), `ml/train.py` (training).

## 1. Why

The app chose which first-aid guide to give by matching words. Phone tests showed where that breaks:

| Found on the phone (Dec 2026) | Why words were not enough |
|---|---|
| "his lips are turning blue" got no guide | no keyword for it |
| Gemma 1B guessed topics for unknown sentences: 11/30 right, 8 confidently wrong | a generative model guessing a medical topic |
| "car crash, bleeding a lot, arm broken, not breathing" got only the bleeding guide | one answer per sentence |
| a 134-word story with "not breathing" at the end was read as "not an emergency" | the emergency was past what was read |
| after the CPR steps, "they look better now, what should I do?" got "Tap Call help" four times | no memory of what was already given |

## 2. What we built

A classifier, not a chatbot. It reads the sentence and gives **probabilities**, never text. Every word the app
says is still fixed, written text from the guides (Red Cross guidance and our `cards.json` guides).

```
what the person said ──> bge-small encoder (33M parameters, int8, 34 MB, offline) ──┬─> which case (22 cases + "none"), calibrated
                                                                                      ├─> which emergencies are present now (one yes/no per case)
                                                                                      └─> facts: awake? breathing? bleeding? (yes / no / not said)
```

- Runs on the phone's CPU with ONNX Runtime. About 5 ms per sentence on a laptop CPU; on the phone it is logged
  under the `HelpAgentModel` tag.
- The LLM (Gemma) is no longer asked to pick guides; with the decision model loaded it only helps decide whether a message is off-topic.
- Safety rules win over the model (found in phone tests): a condition with no steps ("infected wound and a fever") always gets the
  honest "no steps" line, and words that may mean unconscious ("fainted", "passed out") always go to the unresponsive steps or
  the "Do they respond?" check. When the model is not sure, the safety checks start at once (no request to describe it again).
- Base encoder: BAAI bge-small-en-v1.5 (MIT licence), fine-tuned by us.
- The app keeps the memory (the incident record: what was said, which guides were given, which checks were
  answered). The model reads one sentence at a time.

## 3. How we developed it

1. **Cases and facts from the guides.** 22 cases, one per guide topic in `cards.json`, and a bank of 22 yes/no
   facts. Abbas's 24 guides define the topics; the Red Cross guide gives the wording of the steps.
2. **Training sentences.** 996 sentences across the 22 cases, written to sound like a frightened bystander, plus:
   - 130 "not an emergency" sentences (football, cooking);
   - 110 vague openers ("he collapsed", "something is wrong") with the cases they could be;
   - look-alike pairs that differ by one detail ("coughing and can talk" vs "can't breathe");
   - 42 hand-written messages with several emergencies or with time and negation ("he was not breathing, now he is").
3. **Question dialogues.** Training also includes the app's own yes/no question loop ("described | asked:
   do they respond? answer: no"), simulated, so the model improves as answers come in.
4. **Calibration.** A temperature fitted on held-out data, so "0.9" means right about 9 times in 10
   (expected calibration error 1.6%).
5. **Three versions, compared before replacing.** Each was trained on Google Colab (T4 GPU) and
   checked by `ml/compare.py` on the same held-out sentences. A new version replaces the old one only if it is not
   weaker anywhere that matters:
   - **v1**: one answer per sentence;
   - **v2**: adds the "several emergencies" output;
   - **v3**: trained on natural mixed messages (emergencies that happen together to one person). **Shipped.**
6. **Phone tests drove the app side.**
   - The "Tap Call help" loop led to follow-up answers: better, worse, what next, alone, help arrived.
   - The long story led to reading long text from the end.
   - The car crash led to listing several emergencies.
   - Wrong Gemma guesses led to turning its suggestions off.

## 4. What the app does with the answer

| The model says | The app does | Why |
|---|---|---|
| one case at 85% or more | that guide | sure |
| two cases together at 80% or more | both, the more urgent first | it's one of two; no time lost choosing |
| several emergencies at once | lists them, most urgent first, one guide at a time ("next") | the car crash |
| not sure (top case 35–85%) | asks **once**: "Tell me again in one short sentence: who is hurt, and what you see right now. Awake? Breathing? Bleeding?" | a clearer sentence is usually enough |
| still not sure, or "I don't know" | the safety checks: "Do they respond?" "Are they breathing normally?" | never stall |
| no idea at all (under 35%) | the safety checks at once, no extra question | asking again would only cost the victim time |
| "not an emergency" | "I can only help with a medical emergency…" | |
| after a guide: "he's better", "what now?", "help is here" | answers about the same case; "This case is handled" at the end | an update, not a new case |

In a list of several, a case the model is sure of stays first, unless a more urgent one is itself likely (60% or more).
Urgency alone put "choking" before "allergic reaction" for "throat closing after peanuts". With this rule, single
reports given a wrong first guide fell from 21 to 9 of 223. The most urgent real emergency still comes first about as often.

## 5. Evaluation and reliability

All numbers are on held-out sentences that the model never trained on (same split and seed for every version):

| Test | v1 | v2 | **v3 (shipped)** |
|---|---|---|---|
| Single case: right on the first guess | 94.6% | 95.5% | **96.4%** |
| Single case: sure **and** wrong (the dangerous error) | 2.7% | 1.8% | **0.9%** |
| Vague openers it is wrongly sure about (lower is better) | 59% | 59% | 55% |
| Several emergencies, natural messages: urgent ones found | 51% | 84% | **89%** |
| Several emergencies, random mixes: urgent ones found | 51% | 88% | 87% |
| Hand-written tricky messages: all emergencies found | 60% | 100% | 100% |

v3 single cases: the right case is in the top two 99.1% of the time.

Other evidence:
- **Unit and integration tests**: all core tests pass, including:
  - `ModelDecisionsTest`: several emergencies stepped through with "next", ask-once, "I don't know", no idea at all, and the order rule;
  - `FollowUpTest`: the football conversation from the phone;
  - `LongInputTest`;
  - the tokenizer's parity with the Python tokenizer.
- **Simulated conversations** (`metrics.json`, `dialogue_validation`): on clear descriptions the model was never
  confidently wrong. On vague openers it asks about one question on average; 7 of 69 still ended confidently on a
  wrong urgent case. That is why vague openers go through the clarify question and the safety checks.

**Real outputs of the shipped model** (run on the model file in `app/src/main/assets/decision`):

| Sentence | Model | App |
|---|---|---|
| my dad collapsed and he is not breathing | not breathing 1.00 | CPR guide |
| car crash, bleeding a lot from his leg, arm looks broken, not breathing | bleeding 0.94; present: bleeding 1.00, not breathing 0.89, head 0.69, broken bone 0.67 | lists 4, **not breathing first**, then bleeding… |
| she cut her hand deep while cooking and it won't stop bleeding | bleeding 1.00 | bleeding guide |
| my grandmother's face is drooping and she can't lift her arm | stroke 1.00 | stroke guide |
| we pulled him out of the pool, he is not breathing and he is freezing | present: not breathing 0.92, cold 0.91, drowning 0.77 | not breathing, drowning, cold |
| the kid drank bleach and is now vomiting | present: poisoning 0.97, vomiting 0.95 | poisoning first, then vomiting |
| he is acting strange | seizure 0.39, diabetic 0.33 | asks once for a clearer description |
| something is wrong with my friend | stroke 0.54 | asks once for a clearer description |
| we are playing football and having fun | none 1.00 | "I can only help with a medical emergency" |

## 6. Cases to try (strong demos)

1. **Clear and urgent:** "my dad collapsed and he is not breathing". The CPR guide follows at once. Then "he's
   breathing again": recovery-position advice, then "This case is handled for now… for a new emergency, tap End incident".
2. **Several at once:** the car crash sentence above. The app lists the problems, the most urgent first; say "next" for each.
3. **Not sure → clearer → safe:** "he is acting strange". The app asks for one short sentence. Answer "I don't
   know": the yes/no safety checks start.
4. **Follow-up memory:** after any guide, try "what now?", "there is no help, I'm alone", "it's getting worse",
   "the ambulance is here". Each is answered about the same case, not as a new one.
5. **Long story:** a long paragraph about a wedding that ends with "and now my father is not breathing". It is read from the end.
6. **Not an emergency:** "we are playing football". The app says what it is for.

## 7. How users should describe what happened (also in GUIDE.md)

- Say **who** is hurt and **what you see right now**: awake? breathing? bleeding? Which part of the body?
- **One short sentence, under 50 words.** The message box stops at 50 words and shows a counter from 35.
- Good: "my dad fell off the ladder, he is awake, his leg is bleeding a lot."
- If the app asks again, say it more simply. If you don't know, say "I don't know"; the app then asks yes/no questions.
- After the steps, say how it is going: "he's breathing now", "what next?", "it's worse".
- **One incident = one person.** For someone else or a new emergency, tap End incident and start a new one.

## 8. Limitations users must acknowledge

- **Not a diagnosis, not a doctor.** It picks which fixed first-aid guide to show. The guides were not reviewed by a clinician.
- **It can be wrong.** It is sure and wrong on about 1 in 100 clear single descriptions, and more often on vague ones
  (hence the clarify question and safety checks). Always call for help; the app calls only the test number.
- **Several emergencies:** about 1 urgent emergency in 9 is missed in mixed messages. It also adds a wrong extra
  item on about 1 in 4 such lists; often a plausible companion ("dizzy" with "chest pain"), but the person must
  judge it.
- **Vague openers** ("he collapsed", "something is wrong") are where it is weakest.
- **Retelling the past** ("he was not breathing, I did CPR, now he is breathing") as a *first* message can still be
  read as the old emergency. After a guide was given, the app treats it as an update.
- **English only**, short plain sentences. Slang, Arabic, Arabizi and French are not understood.
- **Not an open chat.** It handles the description, a few yes/no questions, the steps, updates until help
  arrives, and a wrap-up. Long free conversation is out of scope.
- **22 cases.** Not covered yet:
  - shock, minor cuts, impaled objects, amputation, chest wounds;
  - electrical injury, chemical burns, childbirth, carbon monoxide, opioid overdose.
  For those, the app falls back to the safety checks and the "no steps for that" line.
- **The test sentences were written by the team.** A test set written by people outside the team (`ml/data/test.jsonl`)
  is the next step; until then, treat the numbers as an upper bound.

## 9. Reproduce

```powershell
python ml/compare.py ml/models/v1-softmax ml/models/v2-multi ml/models/v3-natural   # needs the .onnx files (Colab output, not in git)
.\gradlew -PcoreOnly :core:test                                                        # app-side tests, no model needed
```

Training: open `ml/HelpAgent_train.ipynb` in Colab with a T4 GPU, choose Runtime → Run all, and download the zip.
