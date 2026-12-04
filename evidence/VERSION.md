# Evidence version

| Field | Value |
|---|---|
| Code | Patch working tree of December 4, 2026, before it was committed; base: the repository zip of the same day |
| Generated | 2026-12-04, by the reviewer |
| Toolchain | Kotlin compiler 2.2.21, kotlinx-serialization 1.9.0, kotlinx-coroutines-test 1.10.2, JUnit 4.13.2, OpenJDK 21 (the reviewer's sandbox could not download Gradle; the same sources and resources were compiled directly) |
| JVM tests | 187 run, 0 failed |
| Regenerate | `bash scripts/record-evidence.sh` after committing. It replaces this file with the commit hash and the Gradle run. |
