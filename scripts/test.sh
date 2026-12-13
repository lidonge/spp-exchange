#!/usr/bin/env bash
# Build every S++ domain with the S++ Community (spp-basic) CLI, replay each recorded case on
# the generated code (single process, embedded H2), and compare the replies and state with the
# recorded OPEX trace. Needs JDK 25 (JAVA_HOME), Maven on PATH and BASIC_CLI_JAR.
# The Basic Maven artifacts must be installed locally: mvn -Pbasic -pl :spp-basic-cli -am install -DskipTests
# Optional: MAVEN_REPO (default ~/.m2/repository), SPP_WORK (work directory).
# Usage: scripts/test.sh [case-name ...]   (default: every case in scripts/cases.tsv)
set -euo pipefail
root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
: "${BASIC_CLI_JAR:?Set BASIC_CLI_JAR to the spp-basic CLI jar}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
export PATH="$JAVA_HOME/bin:$PATH"
work=${SPP_WORK:-$root/.work}
rm -rf "$work"; mkdir -p "$work/traces" "$work/tmp"
# The recorded OPEX traces hold local timestamps taken in UTC+8; pin the zone so the replay does not depend on the machine.
export TMPDIR="$work/tmp" JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djava.io.tmpdir=$work/tmp -Duser.timezone=Asia/Shanghai"
M2=${MAVEN_REPO:-$HOME/.m2/repository}
mvn_opts=(-B -ntp -q "-Dmaven.repo.local=$M2")
want=" $* "
built=" "
pass=0; fail=0

build() {  # domain
    local d=$1 src="$root/spp/$1" out="$work/$1"
    mkdir -p "$out/harness"
    java -jar "$BASIC_CLI_JAR" check --source "$src" --format text || return 1
    java -jar "$BASIC_CLI_JAR" generate --source "$src" --output "$out/project" --package com.servpp.generated >/dev/null || return 1
    mvn "${mvn_opts[@]}" -f "$out/project/pom.xml" compile || return 1
    mvn "${mvn_opts[@]}" -f "$out/project/pom.xml" dependency:build-classpath -Dmdep.outputFile="$out/classpath.txt" >/dev/null || return 1
    local h2; h2=$(find "$M2/com/h2database/h2" -name 'h2-*.jar' | sort | tail -1)
    echo "$out/project/target/classes:$(cat "$out/classpath.txt"):$h2" > "$out/cp.txt"
    javac -cp "$(cat "$out/cp.txt")" -d "$out/harness" "$root"/tests/$d/*.java || return 1
}

while IFS=$'\t' read -r name domain harness; do
    [[ -z "$name" || "$name" == \#* ]] && continue
    [[ "$want" != "  " && "$want" != *" $name "* ]] && continue
    if [[ "$built" != *" $domain "* ]]; then build "$domain"; built+="$domain "; fi
    out="$work/$domain"
    cp "$root/evidence/$name.opex.trace" "$work/traces/"
    echo "== $name ($domain)"
    ( cd "$root/spp/$domain" && java -cp "$out/harness:$(cat "$out/cp.txt")" "$harness" \
        "$root/cases/$name.json" "$work/traces/$name.oqe.trace" \
        "$out/project/src/main/resources" "$out/project/target/classes" )
    if python3 "$root/scripts/compare_wallet.py" "$root/cases/$name.json" "$work/traces" > "$work/$name.table" 2> "$work/$name.diff"; then
        echo "PASS $name: $(grep -c '^| ' "$work/$name.table") table lines"; pass=$((pass+1))
    else
        echo "FAIL $name"; cat "$work/$name.diff"; fail=$((fail+1))
    fi
done < "$root/scripts/cases.tsv"

# domains without a recorded OPEX trace in evidence/ are checked, generated and compiled only
if [[ "$want" == "  " ]]; then
    for dir in "$root"/spp/*/; do
        d=$(basename "$dir"); [[ "$d" == trading || "$built" == *" $d "* ]] && continue
        echo "== $d (check, generate, compile; no recorded trace)"
        if build "$d"; then echo "PASS $d"; pass=$((pass+1)); else echo "FAIL $d"; fail=$((fail+1)); fi
    done
fi

# the single-market trading core (spp/trading) is checked, generated and compiled; it is replayed by the demo in spp-examples, not here
if [[ "$want" == "  " ]]; then
    build_trading() {
        local out="$work/trading"; mkdir -p "$out"
        java -jar "$BASIC_CLI_JAR" check --source "$root/spp/trading" --format text || return 1
        java -jar "$BASIC_CLI_JAR" generate --source "$root/spp/trading" --output "$out/project" --package generated.opex >/dev/null || return 1
        mvn "${mvn_opts[@]}" -f "$out/project/pom.xml" compile || return 1
    }
    echo "== trading (check, generate, compile)"
    if build_trading; then echo "PASS trading"; pass=$((pass+1)); else echo "FAIL trading"; fail=$((fail+1)); fi
fi
echo "passed=$pass failed=$fail"
[[ $fail -eq 0 ]]
