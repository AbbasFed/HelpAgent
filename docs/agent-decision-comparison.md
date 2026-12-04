# The agent's decision, tested against simpler designs

## What the agent decides

HelpAgent makes one model decision: when a sentence about the person matches no first-aid topic, the on-device model proposes one topic id from the fixed list, or `none`. Everything else (recording, place lookup, calling, retrying, the handover) is deterministic policy and tools.

| Responsibility | Who decides | Where |
|---|---|---|
| Which topic an unmatched sentence is about | **The model**, as a proposal only | `GuidedAgent.suggest` |
| Whether the proposal is acted on | **The user**: an explicit Yes, not a question, not a polite request | `GuidedAgent.confirmTopic` |
| The words read aloud for any topic | **Fixed text** in `cards.json`; no model writes or edits it | `GuidanceMatcher`, `cards.json` |
| Topics for sentences the matcher knows | **Deterministic** whole-word matching with negation handling | `GuidanceMatcher` |
| Whether a reply is a usable topic | **Deterministic check**: the first word must be one of the topic ids | `GuidedAgent.suggest` |
| When and whom to call, retries (no call limit by default; the user or Settings stops them) | **Policy** (`policy.json`), the Automatic calls setting and the number allow-list | `PolicyEngine`, `NumberSafety` |
| That help was promised, that responders arrived, that a task is done | **The user** | `IncidentCoordinator`, `InvariantsTest` |

## Why rules alone struggle

The word matcher only knows the phrases listed for each topic. On the team's own labelled sentences it first missed 4 of 86 ("he is gasping", "his lips are turning blue", both found again in a phone test on December 4); keywords were added, and it now misses 2 of 98 ("she touched the stove", "there is red liquid everywhere"). The four sentences in fixtures 09 to 12 ("he keeps rubbing his chest and looks grey", "he says his chest feels heavy", "his left arm is numb and he is sweating") are also missed. A new phrasing can always appear. Adding keywords catches the ones already seen. A model can generalise to new wording, but on a phone it is slow and it makes mistakes, so its role has to be bounded.

## Same cases, three designs

`--suite guided` runs every fixture in `scenarios/guided` through three controllers with the same tools, contacts, inputs and simulated clock:

- **rules**: `RuleBasedController`, no matcher and no model;
- **guided**: the Android controller with the matcher and no model (the app with no model installed);
- **guided+model**: the same controller with a scripted stand-in for the topic model.

The stand-in (`ScenarioRunner.scriptedTopicModel`) replies with the text a fixture names for a sentence, and `none` otherwise. It tests what the controller does with a proposal, not how good the model is. Model accuracy comes from the phone measurements below.

| Fixture | What happens | rules | guided | guided+model |
|---|---|---|---|---|
| 01 to 08 | Calls, retries, restart, signal, blocked number, hedged replies | pass | pass | pass, identical metrics; the model is never consulted |
| 09 | Unmatched chest pain sentence, user says Yes | no steps | no steps | asks "Do you need steps for chest pain?", reads the fixed steps after Yes |
| 10 | Same sentence, user says No | no steps | no steps | asks, reads nothing, points to First aid |
| 11 | Model proposes the **wrong** topic (burn), user says No | no steps | no steps | asks about burn, reads nothing |
| 12 | Model replies with a sentence instead of an id | no steps | no steps | proposal dropped: no question, nothing from the reply is said |

All 39 runs pass (13 fixtures × 3 controllers). `ScenarioSuiteTest` asserts the 09, 11 and 12 rows from the traces on every pull request. Results: [`evidence/guided-suite/`](../evidence/guided-suite/).

## A decision that changed the outcome

Fixture `09_model_suggestion_confirmed`, from `evidence/guided-suite/events.jsonl`:

| Controller | Event | Input | Pending question after | Spoken |
|---|---|---|---|---|
| guided | 5 | "he keeps rubbing his chest and looks grey" | none | "Okay, I've noted that." |
| guided | 6 | "yes" | none | "Got it, that's written down." |
| guided+model | 5 | "he keeps rubbing his chest and looks grey" | TOPIC_CONFIRM | "Okay, I've noted that." "Do you need steps for chest pain?" |
| guided+model | 6 | "yes" | none | "Help them rest in the position that is most comfortable for them, usually sitting up, ..." |
| rules | 5 | "he keeps rubbing his chest and looks grey" | none | "Got it, that's written down." |

Identical input and state up to event 5. The model's proposal is the only difference, and it changes the outcome from "noted" to the chest pain steps, after the user's Yes.

## Why the boundary sits here

The boundary was moved twice, each time because of a measurement on the phone (details in `NOTES.md`):

| Design tried | What was measured | Decision |
|---|---|---|
| Gemma 3 1B choosing every step (ReAct loop, about 1000-token prompt) | Looped, replied with thoughts only, invented a tool (`respond_to_emergency`), copied placeholders above about 250 prompt tokens | Model removed from sequencing; policy orders location, contacts, call |
| Gemma 3n writing free first-aid replies | The same question got "No, he might choke" in one run and "Yes, give him water right now" in another; it joked at temperature 0.6 | Model removed from writing advice; all guidance is fixed text |
| Gemma 3n proposing a topic for unmatched sentences | 27/30 right topic, 0 of 8 neutral sentences given a topic, median 3.2 s; Gemma 3 1B 11/30 and 8 of 8 neutral (`eval-out/on-device-results.md`) | Kept, with the user's Yes required |

The legacy ReAct loop still runs in `--suite legacy` with a scripted model. It passes 20/20 but averages 7.2 interactions against 4.5 for the rule-based baseline, and makes 4 invalid tool calls, so it is kept as a comparison only.

## Limits

- **A wrong proposal plus a Yes reads the wrong fixed steps.** Changing fixture 11's final answer to "yes" reads the burn steps for a heavy chest. The question names the topic so the user can judge, but the safeguard is the user's judgment. Model accuracy (27/30 on the phone) bounds how often it is needed.
- **The stand-in model is scripted.** It shows the controller handles correct, wrong and malformed proposals safely. It does not measure model quality.
- **The on-device numbers above come from a run whose 30 sentences and raw outputs must be committed to be checkable.** Two of the prompt's three examples ("his lips are turning blue", "she touched the stove") are also sentences in `FeatureAccuracyTest`. Any of the 30 that repeat them should be reported separately.
