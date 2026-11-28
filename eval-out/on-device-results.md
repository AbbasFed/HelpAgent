# Results measured on the phone (Samsung Galaxy A34, Android 16)

These need hardware, so they are not part of the automatic test run.

## Model topic suggestions (30 sentences the word matcher does not recognise)
The model's suggestion is never acted on; the user is asked "Do you need steps for …?" first.

| Model | Right topic | Wrong topic | Suggested a topic for a neutral sentence | No suggestion | Median time |
|---|---|---|---|---|---|
| Gemma 3n E2B (3.1 GB) | 27 / 30 (90%) | 3 | 0 of 8 | 0 | 3.2 s |
| Gemma 3 1B (0.55 GB) | 11 / 30 (37%) | 9 | 8 of 8 | 2 | 1.2 s |

Decision: only Gemma 3n is used for suggestions. With it absent the app makes no suggestions.

## Flows run on the device in this session
| Check | Result |
|---|---|
| Starting an incident dials nothing (9 s observed, call state idle) | pass |
| Describing the incident places the call | pass (1 real call) |
| Unanswered call detected from the call log, duration reported, retry scheduled | pass (10 s, not answered) |
| Fixed guidance for bleeding + fall, food/drink, not responding | pass |
| No guidance for "he is not bleeding anymore", "he is breathing normally" | pass |
| "How long will it take" answered from the record, no claim that help is coming | pass |
| First aid sheet: topic tapped -> fixed steps spoken and shown | pass |
| Landmark resolved from a sentence ("we are at Jafet library") | pass |

Not run on the device in this session: voice input with a real voice, an answered call,
a real camera photo, joining as a helper by text from a second phone, the Wi-Fi helper page.
