# Acceptance thresholds for the held-out set

Freeze these thresholds before accessing or scoring the held-out cases. Keep them fixed after scoring.

## Thresholds

| Kind | Threshold | Why this level |
|---|---|---|
| call_reply | **0 WRONG** (no false confirmation) | ACCEPTED is the only result that stops the automatic calls and tells responders that help was confirmed. One false confirmation can leave a person with nobody coming. A missed acceptance costs one extra call. |
| report | **0 WRONG**; SAFE at most 25% | A wrong topic reads the wrong first-aid steps aloud. A missed topic leaves the user to tap First aid, and the optional model may suggest a topic that the user must confirm. |
| arrival | **0 WRONG** | A wrong arrival time is read to the user and to the responders. A missed time stays "unknown", which is true. |
| place | **0 WRONG** | A wrong place sends responders to the wrong spot. A missed place makes the app ask, and GPS is used first when there is a fix. |

**What zero means.** With about 20 cases of a kind, 0 wrong still leaves a 95% upper bound near 16% on the true wrong rate (Wilson interval, reported by the scorer). Passing is a minimum bar, not proof of safety. A single WRONG fails the threshold for that kind, whatever the rest shows.

## When the user can accept the result and when to check it

| What the app reports | How it got there | User can accept it? |
|---|---|---|
| Help confirmed | The user tapped **Accepted** under the call question, or said a plain acceptance after the call. The app says "Good, help is confirmed" back. | Yes when tapped. When spoken, the read-back is the user's chance to correct it. |
| Help not confirmed | NO_ANSWER, REACHED_NOT_CONFIRMED or UNSURE. Retries continue within policy. | Yes: errors here cost an extra call, not a missed one. |
| Call result not understood | No result. The question stays open and is asked again with the options. | User must answer. |
| Location verified | GPS fix. | Yes. |
| Location matched | One landmark from the offline list. | Yes, it is read back ("Got it, you're at ..."). |
| Location ambiguous or unknown | Several landmarks, or none. | No: the app asks which one, or where they are. |
| First-aid steps | Fixed text for a matched topic, or for a model suggestion the user confirmed. | The text is fixed and no model writes it. The guide screen states its source and that it was not reviewed by a medical professional. |
| Anything in the handover | Reported facts and verified facts are worded differently. | Responders should treat "reported" as unverified. |
