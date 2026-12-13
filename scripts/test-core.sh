#!/usr/bin/env bash
# Replay the 14 core trading cases on S++ Community and compare them with the recorded OPEX traces.
# The replay driver is OpexLocalRuntimeTest of the spp-basic repository (generated code, embedded H2,
# local quantum store). It runs the trading core model that spp-basic ships as a test fixture;
# this script first checks that spp/trading holds the same model.
# Needs JDK 25, Maven, Python 3 and a spp-basic checkout in SPP_BASIC_DIR.
# Optional: MAVEN_REPO (default ~/.m2/repository), SPP_WORK (work directory).
set -euo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
: "${SPP_BASIC_DIR:?Set SPP_BASIC_DIR to a spp-basic checkout}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
export PATH="$JAVA_HOME/bin:$PATH"
M2=${MAVEN_REPO:-$HOME/.m2/repository}
work=${SPP_WORK:-$root/.work}/core
rm -rf "$work"; mkdir -p "$work/cases" "$work/traces" "$work/tmp"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djava.io.tmpdir=$work/tmp"
fixture="$SPP_BASIC_DIR/generator/src/test/resources/opex-trading"
for f in opex.spp opex.app; do
    diff -q "$fixture/$f" "$root/spp/trading/$f" >/dev/null || { echo "spp/trading/$f differs from the spp-basic fixture" >&2; exit 1; }
done
cp "$root/core/index.txt" "$work/cases/index.txt"
while IFS= read -r name; do
    src="$root/cases/$name.json"; [[ -f "$src" ]] || src="$root/core/golden/scenarios/$name.json"
    cp "$src" "$work/cases/"; cp "$root/evidence/$name.opex.trace" "$work/traces/"
done < "$work/cases/index.txt"
mvn -B -ntp -q -f "$SPP_BASIC_DIR/pom.xml" -Pbasic -pl :generator "-Dmaven.repo.local=$M2" \
    -Dtest=OpexLocalRuntimeTest#replaySliceCasesThroughGeneratedJdbcScenarios -Dsurefire.failIfNoSpecifiedTests=false \
    "-Dopex.replay.cases=$work/cases" test
python3 "$root/scripts/compare_core.py" "$work/cases" "$root/core/golden" "$work/traces" --opex-source "$work/none"
