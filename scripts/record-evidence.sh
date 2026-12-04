#!/usr/bin/env bash
# Regenerates everything in evidence/ from the committed code and stamps it with the commit.
# Usage (from the repository root): bash scripts/record-evidence.sh
# Needs JDK 17. The Android SDK is not needed (-PcoreOnly).
set -euo pipefail
cd "$(dirname "$0")/.."
if [ -n "$(git status --porcelain -- core scenarios settings.gradle.kts build.gradle.kts gradle)" ]; then
  echo "Commit the code and scenarios first, so the evidence matches a commit." >&2
  exit 1
fi
G="bash gradlew --no-daemon -PcoreOnly"
$G :core:test
$G :core:run --args="--suite guided --out ../evidence/guided-suite"
$G :core:run --args="--suite legacy --scenarios ../scenarios --out ../evidence/legacy-suite --llm fake"
$G :core:run --args="--sweep --out ../evidence/cost-sweep"
mkdir -p evidence/tests
rm -f evidence/tests/*.xml
cp core/build/test-results/test/*.xml evidence/tests/
cp eval-out/feature-accuracy.md evidence/feature-accuracy.md
tests=$(grep -ho '<testsuite [^>]*tests="[0-9]*"' evidence/tests/*.xml | grep -o 'tests="[0-9]*"' | grep -o '[0-9]*' | awk '{s+=$1} END {print s+0}')
failures=$(grep -ho '<testsuite [^>]*failures="[0-9]*"' evidence/tests/*.xml | grep -o 'failures="[0-9]*"' | grep -o '[0-9]*' | awk '{s+=$1} END {print s+0}')
{
  echo "# Evidence version"
  echo
  echo "| Field | Value |"
  echo "|---|---|"
  echo "| Commit | \`$(git rev-parse HEAD)\` |"
  echo "| Generated | $(date -u +%Y-%m-%dT%H:%M:%SZ) |"
  echo "| Java | $(java -version 2>&1 | head -1) |"
  echo "| JVM tests | $tests run, $failures failed |"
  echo "| Command | \`bash scripts/record-evidence.sh\` |"
} > evidence/VERSION.md
cat evidence/VERSION.md
cat evidence/guided-suite/summary.txt
echo "Now commit evidence/ in its own commit."
