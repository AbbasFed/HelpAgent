# Guided checks: knowledge base + workflow, with a small model

The usual advice for a first-aid assistant on a small local model is to combine **retrieval of verified
procedures (RAG)** with **predefined emergency workflows** and keep the model away from medical decisions.
This is how HelpAgent does it.

| Piece of the usual design | In HelpAgent | Where |
|---|---|---|
| Verified knowledge base, one entry per procedure | The guidance topics in `cards.json`: fixed text, step-by-step screens and a "why" with its source (2024 AHA / Red Cross). | `core/src/main/resources/data/cards.json` → `guidance` |
| Retrieval | Look a topic up by id. With about 16 procedures a vector database adds nothing; strict word matching (`GuidanceMatcher`) plus the checks below find the right one. | `guidance/Guidance.kt` |
| Workflow / state machine | The **guided checks**: a fixed question tree. Each answer leads to another question or to a topic id. | `cards.json` → `checks`, `guidance/Checks.kt` |
| Triage red flags in code | An urgent topic in any reply ("he stopped breathing", "a lot of blood") jumps straight to it, whatever was asked. "Not sure" always takes the safer branch. | `CheckEngine.next`, `CheckEngine.follow` |
| The LLM understands, it doesn't decide | The model may only suggest one topic id at "What's wrong?" (the person is known to be awake), or after the checks; the user confirms it, and a No carries on with the checks. Replies to questions are read by fixed words only. | `GuidedAgent.suggest` |
| Safety validator on the output | Not needed: no model writes first-aid text. Everything said comes from `cards.json`. | — |
| Escalation is separate | Calling, retries and the no-signal path are the policy and coordinator. A call question always comes before a check question. | `PolicyEngine`, `IncidentCoordinator` |

## The tree

```
"he collapsed" / "she isn't well" / "what do I do?" / user said No to a model suggestion
   │
   ▼
responding: "Kneel next to them, tap both shoulders and shout their name. Do they respond?"
   ├─ no / not sure ──► breathing: "Tilt their head back … Are they breathing normally?"
   │                       ├─ yes ─────────────► recovery position (leaf; offers the unresponsive steps)
   │                       └─ no / gasping / not sure ─► topic not_breathing (compressions)
   └─ yes ──► awake_problem: "What's wrong with them?"  (free answer, matched against the topics)
                 └─ nothing matched ─► face_check: "Face drooping, speech slurred?"  yes / not sure ─► stroke
                                          └─ no ─► chest_check: "Chest pain or pressure?"  yes / not sure ─► chest_pain
                                                      └─ no ─► stay and watch (leaf)
```

What was already said can answer the first question: "my brother is unconscious" goes straight to the
breathing question. A description that already names where the checks would end ("collapsed and not
breathing") skips them.

## Rules the code enforces (tested in `GuidedChecksTest`)

1. **Urgent first.** An urgent topic in a reply wins over the question being asked.
2. **Never stall.** An unclear reply is asked once more (`maxReasks`), then the *not sure* branch is taken.
3. **Not sure is cautious.** Every yes/no question has a not-sure branch; the data test fails without one.
4. **No broken links.** `CheckEngine.brokenLinks` must be empty: every branch reaches a node, a leaf or a topic.
5. **Calls first.** Checks start only when no other question is open, so during a call the app stays quiet.
6. **On the record.** Each answer is stored as an unconfirmed observation, so the handover says
   "asked 'Do they respond?': no".
7. **A question is not an answer.** "How long until they come?" during a check is answered, and the check is asked again.
8. **The question is said last.** Notices said after it (no signal, the place question) are followed by the question again.
9. **A report is not a reply.** The first sentence answers "Do they respond?" only with that question's own words
   ("he's unconscious", "he's talking"); a hedge such as "I think" never counts (`CheckEngine.answerFromReport`).
10. **No topic, no guess.** A condition the app has no steps for (infection, fever, rash, allergy...) gets one fixed
   line and no checks, unless the sentence hints they may not respond ("drowsy", "confused", "hard to wake")
   (`cards.json` → `noTopic`).
11. **A call waits for the answer.** An automatic retry that comes due while a check is open goes out right after the
   answer (at most 60 s later), and after the call the app says "Back to where we were." and asks the check again,
   unless the person on the call gave instructions (`CallResumeTest`).

## What phone testing changed (Redmi Note 13 Pro+, on-device model)

- The model's topic guess used to go first. For "my friend is not ok" it asked "Do you need steps for not
  breathing?", and a Yes read out CPR. Now the checks always go first for a vague report.
- The model used to read unclear replies; it read "the weather is bad" and "blue car outside" as *no*. Now an
  unclear reply is asked again plainly, then the not-sure branch is taken.

## Editing the tree

Add or change nodes in `cards.json` → `checks`. A node has `ask`, optional `lead` (said once before it),
`yes` / `no` / `unsure` targets (`node id`, `leaf id` or `topic:<id>`), and `yesWords` / `noWords` for answers
in the user's own words (negation-aware, like topic keywords). `free: true` with `fallback` makes it an
open question. To start the checks from a topic, set `check` on that topic (as `unresponsive` does).

Like all the first-aid content, the tree is demo content that has **not** been reviewed by a medical
professional. Have it reviewed before any real use.

## How to measure it

Run the scenario suite with and without the checks (and with and without the model), and count, per
scenario: dangerous misses (an urgent case that never reached its topic), wrong topics, and the number
of turns before the first useful instruction. The adversarial cases worth adding: contradictory answers,
"I don't know" to every question, slang and misspellings, and a user who insists it is minor.
