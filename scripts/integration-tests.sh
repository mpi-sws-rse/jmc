#!/usr/bin/env bash
# Runs the tests of integration-test or agent that JUnit finds, and fails if one of them fails, does not end or did
# not run.
#
#   integration-tests.sh each          one Gradle invocation per method, without the packages jmt and mpmem
#   integration-tests.sh read-values   the packages jmt and mpmem, in one invocation of testReadValues
#   integration-tests.sh agent         the tests of the module agent, in one invocation
#
# JUnit's own discovery gives the list (task listTests); a listener notes each method that starts. Methods with
# @Disabled are left out, and so are the classes of scripts/tests-by-hand.txt.
#
# PER_TEST_TIMEOUT (600 s) ends a test that hangs. TOTAL_BUDGET (10800 s) bounds the whole run of "each": no further
# test starts after it, and the last one is cut short.
set -euo pipefail
cd "$(dirname "$0")/.."
MODE="${1:-}"
PER_TEST_TIMEOUT="${PER_TEST_TIMEOUT:-600}"
TOTAL_BUDGET="${TOTAL_BUDGET:-10800}"
GRADLE=(./gradlew --no-daemon ${GRADLE_ARGS:-})
MODULE=integration-test
[ "$MODE" != agent ] || MODULE=agent
OUT=$MODULE/build/test-selection
LIST=$MODULE/build/test-list.tsv
READ_VALUES='^org\.mpi_sws\.jmc\.test\.(jmt|mpmem)\.'

timeout -k 30s 1800s "${GRADLE[@]}" ":$MODULE:listTests"
rm -rf "$OUT"
mkdir -p "$OUT"

awk -F'\t' '$1 == "manual" { sub(/#.*/, "", $2); print $2 }' "$LIST" | sort -u > "$OUT/by-hand"
: > "$OUT/by-hand-expected"
[ "$MODULE" = agent ] || grep -v '^#' scripts/tests-by-hand.txt | sort -u > "$OUT/by-hand-expected"
if ! diff "$OUT/by-hand-expected" "$OUT/by-hand"; then
  echo "scripts/tests-by-hand.txt (<) and the classes with tests whose names do not end in Test (>) differ."
  exit 1
fi

case "$MODE" in
  each) awk -F'\t' '$1 == "enabled" { print $2 }' "$LIST" | grep -Ev "$READ_VALUES" | sort -u > "$OUT/found" ;;
  read-values) awk -F'\t' '$1 == "enabled" { print $2 }' "$LIST" | grep -E "$READ_VALUES" | sort -u > "$OUT/found" ;;
  agent) awk -F'\t' '$1 == "enabled" { print $2 }' "$LIST" | sort -u > "$OUT/found" ;;
  *) echo "usage: $0 each|read-values|agent"; exit 2 ;;
esac
echo "JUnit finds $(wc -l < "$LIST") test methods: $(wc -l < "$OUT/found") to run here," \
  "$(grep -c '^disabled' "$LIST" || true) disabled, $(grep -c '^manual' "$LIST" || true) run by hand."

JMC_TESTS_RUN="$PWD/$OUT/started"
export JMC_TESTS_RUN
: > "$JMC_TESTS_RUN"
: > "$OUT/problems"
problem() {
  echo ">>> $1"
  echo "  - $1" >> "$OUT/problems"
}

if [ "$MODE" = read-values ]; then
  # By name, because the engine of JMC would run the methods with @Disabled too.
  mapfile -t SELECTED < <(sed 's/#/./; s/^/--tests=/' "$OUT/found")
  timeout -k 30s 1800s "${GRADLE[@]}" :integration-test:testReadValues "${SELECTED[@]}" || problem "testReadValues ended with exit code $?"
elif [ "$MODE" = agent ]; then
  timeout -k 30s 1800s "${GRADLE[@]}" :agent:test || problem ":agent:test ended with exit code $?"
else
  while read -r TEST <&3; do
    remaining=$((TOTAL_BUDGET - SECONDS))
    if [ "$remaining" -le 0 ]; then
      problem "not run, the budget of ${TOTAL_BUDGET}s is used up: $TEST"
      continue
    fi
    limit=$((PER_TEST_TIMEOUT < remaining ? PER_TEST_TIMEOUT : remaining))
    echo ">>> running $TEST (timeout ${limit}s; ${remaining}s left in budget)"
    rc=0
    timeout -k 30s "${limit}s" "${GRADLE[@]}" :integration-test:test --tests "${TEST/\#/.}" < /dev/null || rc=$?
    case "$rc" in
      0) ;;
      124 | 137) problem "timeout after ${limit}s: $TEST" ;;
      *) problem "failed (exit $rc): $TEST" ;;
    esac
  done 3< "$OUT/found"
fi

sort -u "$JMC_TESTS_RUN" > "$OUT/ran"
while read -r TEST; do
  sed 's/.*: //' "$OUT/problems" | grep -qxF "$TEST" || problem "found by JUnit, but no test of it started: $TEST"
done < <(comm -23 "$OUT/found" "$OUT/ran")
while read -r TEST; do
  problem "ran, but is not one of the tests to run here: $TEST"
done < <(comm -13 "$OUT/found" "$OUT/ran")

echo "===================== test summary (elapsed ${SECONDS}s) ====================="
echo "Found by JUnit: $(wc -l < "$OUT/found"). Ran: $(comm -12 "$OUT/found" "$OUT/ran" | wc -l)."
if [ -s "$OUT/problems" ]; then
  cat "$OUT/problems"
  exit 1
fi
echo "All tests passed."
