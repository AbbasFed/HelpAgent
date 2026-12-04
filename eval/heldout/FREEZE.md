# Freeze record

Fill this in at step 4 of [README.md](README.md), in the same commit as `cases.csv`.

| Field | Value |
|---|---|
| Collected by (not a code author for this step) | |
| Writers | W1, W2, W3 (outside the team) |
| Date and time collected | |
| Labelled by | |
| Number of cases (report / call_reply / arrival / place) | |
| SHA-256 of `cases.csv` | |
| Code commit at freeze (`git rev-parse --short HEAD`) | |
| Code changed between this commit and scoring? | No |

SHA-256 on Windows: `Get-FileHash eval/heldout/cases.csv -Algorithm SHA256`. On Linux or macOS: `sha256sum eval/heldout/cases.csv`.
