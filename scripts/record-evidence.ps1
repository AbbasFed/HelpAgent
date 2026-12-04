# Regenerates everything in evidence/ from the committed code and stamps it with the commit.
# Usage (from the repository root, PowerShell): .\scripts\record-evidence.ps1
# Needs JDK 17 (JAVA_HOME). The Android SDK is not needed (-PcoreOnly).
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..")
if (git status --porcelain -- core scenarios settings.gradle.kts build.gradle.kts gradle) {
    throw "Commit the code and scenarios first, so the evidence matches a commit."
}
function G { & .\gradlew.bat --no-daemon -PcoreOnly @args; if ($LASTEXITCODE -ne 0) { throw "gradlew $args failed" } }
G :core:test
G :core:run "--args=--suite guided --out ../evidence/guided-suite"
G :core:run "--args=--suite legacy --scenarios ../scenarios --out ../evidence/legacy-suite --llm fake"
G :core:run "--args=--sweep --out ../evidence/cost-sweep"
New-Item -ItemType Directory -Force evidence/tests | Out-Null
Remove-Item evidence/tests/*.xml -ErrorAction SilentlyContinue
Copy-Item core/build/test-results/test/*.xml evidence/tests/
Copy-Item eval-out/feature-accuracy.md evidence/feature-accuracy.md
$tests = 0; $failures = 0
foreach ($f in Get-ChildItem evidence/tests/*.xml) { $x = [xml](Get-Content $f); $tests += [int]$x.testsuite.tests; $failures += [int]$x.testsuite.failures }
$commit = git rev-parse HEAD
$java = (cmd /c "java -version 2>&1" | Select-Object -First 1)
@"
# Evidence version

| Field | Value |
|---|---|
| Commit | ``$commit`` |
| Generated | $((Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ")) |
| Java | $java |
| JVM tests | $tests run, $failures failed |
| Command | ``.\scripts\record-evidence.ps1`` |
"@ | Set-Content -Encoding UTF8 evidence/VERSION.md
Get-Content evidence/VERSION.md
Get-Content evidence/guided-suite/summary.txt
Write-Host "Now commit evidence/ in its own commit."
