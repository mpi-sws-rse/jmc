#!/usr/bin/env bash
# Runs the tests of a module that JUnit finds, and fails if one of them fails, does not end or did not run.
#
#   integration-tests.sh each [i/n]    one Gradle invocation per method, without the packages jmt and mpmem; with i/n
#                                      only part i of n: every n-th test, so that the parts together are all tests
#   integration-tests.sh read-values   the packages jmt and mpmem, in one invocation of testReadValues
#   integration-tests.sh agent         the tests of the module agent, in one invocation
#   integration-tests.sh launcher      the classes of core that scripts/launcher-tests.txt names, one invocation per
#                                      class
#
# JUnit's own discovery gives the list (task listTests); a listener notes each method that starts, and each test of JMC
# that was planned but did not start. Methods with @Disabled are left out, and so are the classes of
# scripts/tests-by-hand.txt. If JMC warns that it leaves out methods that look like tests, nothing is run.
#
# The job log has one line per invocation, and the end of the output of one that failed. The rest is in
# <module>/build/test-selection:
#
#   found, ran, problems   the tests to run, those that started, and what went wrong
#   out-of-time            the tests that did not run, or not to their end, because the budget was used up
#   skipped                the tests, or rows of them, that are in the results as skipped, of classes that started
#   logs/                  the output of each invocation, with what the tests have printed
#   results/               the results of JUnit for each invocation
#
# The files are numbered in the order of the invocations.
#
# PER_TEST_TIMEOUT (600 s) ends a test that hangs. TOTAL_BUDGET (10800 s) bounds the whole run of "each" and of
# "launcher": no further invocation starts after it, and the last one is cut short.
#
# Exit codes: 0 if all tests passed, 1 if something went wrong, 2 for wrong arguments, and 3 if nothing went wrong in
# the tests that ran, but the budget was used up before all of them had run.
set -euo pipefail
cd "$(dirname "$0")/.."
MODE="${1:-}"
PER_TEST_TIMEOUT="${PER_TEST_TIMEOUT:-600}"
TOTAL_BUDGET="${TOTAL_BUDGET:-10800}"
GRADLE=(./gradlew --no-daemon ${GRADLE_ARGS:-})
case "$MODE" in
  each | read-values) MODULE=integration-test ;;
  agent) MODULE=agent ;;
  launcher) MODULE=core ;;
  *) echo "usage: $0 each [i/n]|read-values|agent|launcher"; exit 2 ;;
esac
PART="${2:-1/1}"
if ! [[ "$PART" =~ ^([1-9][0-9]?)/([1-9][0-9]?)$ ]] || [ "${PART%/*}" -gt "${PART#*/}" ] || { [ "$MODE" != each ] && [ $# -gt 1 ]; }; then
  echo "usage: $0 each [i/n]|read-values|agent|launcher, with i from 1 to n"
  exit 2
fi
OUT=$MODULE/build/test-selection
LIST=$MODULE/build/test-list.tsv
READ_VALUES='^org\.mpi_sws\.jmc\.test\.(jmt|mpmem)\.'

rm -rf "$OUT"
mkdir -p "$OUT/logs" "$OUT/results"
if ! timeout -k 30s 1800s "${GRADLE[@]}" ":$MODULE:listTests" > "$OUT/logs/000-listTests.log" 2>&1; then
  tail -n 200 "$OUT/logs/000-listTests.log" | cut -c 1-500
  echo "The tests could not be compiled or listed."
  exit 1
fi
# The engine of JMC warns of methods that look like tests but are none.
if grep -a 'are not run as tests' "$OUT/logs/000-listTests.log"; then
  echo "These methods are not run. Annotate them, or change them so that they do not look like tests."
  exit 1
fi

if [ "$MODULE" = integration-test ]; then
  awk -F'\t' '$1 == "manual" { sub(/#.*/, "", $2); print $2 }' "$LIST" | sort -u > "$OUT/by-hand"
  grep -v '^#' scripts/tests-by-hand.txt | sort -u > "$OUT/by-hand-expected"
  if ! diff "$OUT/by-hand-expected" "$OUT/by-hand"; then
    echo "scripts/tests-by-hand.txt (<) and the classes with tests whose names do not end in Test (>) differ."
    exit 1
  fi
fi

awk -F'\t' '$1 == "enabled" { print $2 }' "$LIST" | sort -u > "$OUT/enabled"
case "$MODE" in
  each)
    grep -Ev "$READ_VALUES" "$OUT/enabled" > "$OUT/all-parts"
    awk -v i="${PART%/*}" -v n="${PART#*/}" 'NR % n == i % n' "$OUT/all-parts" > "$OUT/found"
    [ "$PART" = 1/1 ] || echo "Part $PART of the $(wc -l < "$OUT/all-parts") tests that run one by one."
    ;;
  read-values) grep -E "$READ_VALUES" "$OUT/enabled" > "$OUT/found" ;;
  agent) cp "$OUT/enabled" "$OUT/found" ;;
  launcher)
    grep -v '^#' scripts/launcher-tests.txt | sort -u > "$OUT/classes"
    awk 'NR == FNR { named[$1]; next } { class = $1; sub(/[$#].*/, "", class) } class in named' "$OUT/classes" "$OUT/enabled" \
      > "$OUT/found"
    ;;
esac
if [ ! -s "$OUT/found" ]; then
  echo "No test to run."
  exit 1
fi
echo "JUnit finds $(wc -l < "$LIST") test methods: $(wc -l < "$OUT/found") to run here," \
  "$(grep -c '^disabled' "$LIST" || true) disabled, $(grep -c '^manual' "$LIST" || true) run by hand."

JMC_TESTS_RUN="$PWD/$OUT/started"
export JMC_TESTS_RUN
: > "$JMC_TESTS_RUN"
: > "$OUT/problems"
: > "$OUT/out-of-time"
problem() {
  echo ">>> $1"
  echo "  - $1" >> "$OUT/problems"
}
out_of_time() {
  echo ">>> $1"
  echo "  - $1" >> "$OUT/out-of-time"
}

# A test that prints without end must not fill the artifacts: the first and the last 5 MB of its output stay.
shorten() {
  if [ "$(stat -c %s "$1")" -gt 11000000 ]; then
    { head -c 5000000 "$1"; printf '\n----- cut -----\n'; tail -c 5000000 "$1"; } > "$1.short"
    mv "$1.short" "$1"
  fi
}

# keep <directory> <directory>: copies the complete results. A large one loses the output of the tests, which is in the
# log.
keep() {
  local xml
  mkdir -p "$2"
  for xml in "$1"/TEST-*.xml; do
    if [ -f "$xml" ] && tail -c 100 "$xml" | grep -q '</testsuite>'; then
      if [ "$(stat -c %s "$xml")" -gt 2000000 ]; then
        # An element with output begins on a line of its own. Its end is never part of the output: ]]> is escaped there.
        awk '
          /^ *<system-(out|err)><!\[CDATA\[/ { cut = 1 }
          !cut { print }
          /\]\]><\/system-(out|err)>/ { cut = 0 }
        ' "$xml" > "$2/$(basename "$xml")"
      else
        cp "$xml" "$2/"
      fi
    fi
  done
}

# invoke <name> <seconds> <task> <Gradle arguments...>: one invocation, with its log and its results.
COUNT=0
SHOWN=0
invoke() {
  COUNT=$((COUNT + 1))
  local name="$1" limit="$2" task="$3" file start=$SECONDS rc=0
  file=$(printf '%03d-%s' "$COUNT" "${1//[^A-Za-z0-9._-]/_}")
  local log="$OUT/logs/$file.log" kept="$OUT/results/$file" written="$MODULE/build/test-results/$task"
  shift 3
  # Otherwise the results of the invocation before would stay if this one is killed.
  rm -rf "$written"
  timeout -k 30s "${limit}s" "${GRADLE[@]}" ":$MODULE:$task" "$@" > "$log" 2>&1 < /dev/null || rc=$?
  # Taken from the log, because the results name a row of a parameterized test without its method.
  local failed more
  failed=$(grep -a '^[^ >].* > .* FAILED$' "$log" | sed 's/ FAILED$//' | cut -c 1-300 || true)
  shorten "$log"
  keep "$written" "$kept"
  if [ "$rc" = 0 ] && ls "$kept"/TEST-*.xml > /dev/null 2>&1; then
    echo "passed ($((SECONDS - start)) s): $name"
    return
  fi
  # Cut short by the budget, and no row of it has failed before: that is no failure of the test. The budget is used up
  # then; a process that something else has killed ends with 137 as well.
  if { [ "$rc" = 124 ] || [ "$rc" = 137 ]; } && [ "$limit" -lt "$PER_TEST_TIMEOUT" ] && [ -z "$failed" ] \
    && [ "$SECONDS" -ge "$TOTAL_BUDGET" ]; then
    out_of_time "cut short after ${limit}s (see $log), the budget of ${TOTAL_BUDGET}s is used up: $name"
    return
  fi
  case "$rc" in
    0) problem "no result was written: $name" ;;
    124) problem "timeout after ${limit}s: $name" ;;
    137)
      if [ $((SECONDS - start)) -ge "$limit" ]; then
        problem "timeout after ${limit}s: $name"
      else
        problem "killed after $((SECONDS - start))s (exit 137): $name"
      fi
      ;;
    *) problem "failed (exit $rc): $name" ;;
  esac
  # An invocation of many tests has failed: the summary names them.
  if [ "$MODE" != each ] && [ -n "$failed" ]; then
    more=$(($(wc -l <<< "$failed") - 100))
    head -n 100 <<< "$failed" | sed 's/^/      /' >> "$OUT/problems"
    [ "$more" -le 0 ] || echo "      and $more more" >> "$OUT/problems"
  fi
  # A test that is killed leaves no result.
  if [ "$rc" = 124 ] || [ "$rc" = 137 ] || ! ls "$kept"/TEST-*.xml > /dev/null 2>&1; then
    cat > "$kept/TEST-incomplete.xml" << END
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="${name%%#*}" tests="1" skipped="0" failures="1" errors="0" time="$((SECONDS - start))">
  <testcase name="${name#*#}" classname="${name%%#*}" time="$((SECONDS - start))">
    <failure message="incomplete, exit code $rc after $((SECONDS - start)) s">See $log</failure>
  </testcase>
</testsuite>
END
  fi
  # The job log has a limit: the output of the first failures only, and no long lines.
  SHOWN=$((SHOWN + 1))
  if [ "$SHOWN" -le 25 ]; then
    grep ' FAILED$' "$log" | head -n 50 | cut -c 1-500 || true
    echo "----- the last 50 lines of $log"
    tail -n 50 "$log" | cut -c 1-500
    echo "-----"
  else
    echo "      see $log"
  fi
}

# The seconds for the next invocation, at most those left in the budget; 0 if it is used up.
next_limit() {
  local remaining=$((TOTAL_BUDGET - SECONDS))
  LIMIT=$((PER_TEST_TIMEOUT < remaining ? PER_TEST_TIMEOUT : remaining))
  [ "$LIMIT" -gt 0 ] || LIMIT=0
}

# The invocations: one per test, or one per class.
if [ "$MODE" = launcher ]; then RUNS=$OUT/classes; else RUNS=$OUT/found; fi
case "$MODE" in
  read-values)
    # By name, because the engine of JMC would run the methods with @Disabled too.
    mapfile -t SELECTED < <(sed 's/#/./; s/^/--tests=/' "$OUT/found")
    invoke testReadValues 1800 testReadValues "${SELECTED[@]}"
    ;;
  agent)
    invoke agent 1800 test
    ;;
  *)
    while read -r TEST <&3; do
      next_limit
      if [ "$LIMIT" = 0 ]; then
        out_of_time "not run, the budget of ${TOTAL_BUDGET}s is used up: $TEST"
      else
        invoke "$TEST" "$LIMIT" test --tests "${TEST/\#/.}"
      fi
    done 3< "$RUNS"
    ;;
esac

sort -u "$JMC_TESTS_RUN" > "$OUT/ran"
sed 's/.*: //' "$OUT/out-of-time" > "$OUT/late"
sed 's/.*: //' "$OUT/problems" | cat - "$OUT/late" > "$OUT/named"
while read -r TEST; do
  # An invocation of the launcher mode is a whole class.
  grep -qxF "$TEST" "$OUT/named" || grep -qxF "${TEST%%[#$]*}" "$OUT/late" \
    || problem "found by JUnit, but no test of it started: $TEST"
done < <(comm -23 "$OUT/found" "$OUT/ran")
while read -r TEST; do
  case "$TEST" in
    *" (did not start)") problem "planned by JUnit, but it did not start: ${TEST% (did not start)}" ;;
    *) problem "ran, but is not one of the tests to run here: $TEST" ;;
  esac
done < <(comm -13 "$OUT/found" "$OUT/ran")

# A test that an assumption ended has started and is in the results of JUnit as skipped: named here, since it has
# shown nothing. A row of a parameterized test counts by itself, and the results name it without its method, as in
# "Class#[1] random". A test that a condition has kept from starting is in the results as skipped too; it is left
# out if no test of its class has started, and its class is not one of the tests to run then. The output of the
# tests is left out, as in keep: a test can print such lines.
find "$OUT/results" -name 'TEST-*.xml' -print0 | sort -z | xargs -0 -r awk -v ran="$OUT/ran" '
  BEGIN { while ((getline line < ran) > 0) { sub(/#.*/, "", line); started[line] = 1 } }
  FNR == 1 { cut = 0 }
  /^ *<system-(out|err)><!\[CDATA\[/ { cut = 1 }
  !cut && /^ *<testcase / {
    name = $0; sub(/.*<testcase name="/, "", name); sub(/".*/, "", name)
    class = $0; sub(/.* classname="/, "", class); sub(/".*/, "", class)
  }
  !cut && /^ *<skipped/ && class in started { print class "#" name }
  /\]\]><\/system-(out|err)>/ { cut = 0 }
' > "$OUT/skipped"

echo "===================== test summary (elapsed ${SECONDS}s) ====================="
echo "Found by JUnit: $(wc -l < "$OUT/found"). Ran: $(comm -12 "$OUT/found" "$OUT/ran" | wc -l)." \
  "Ended as skipped, tests or rows of them: $(wc -l < "$OUT/skipped")."
if [ -s "$OUT/skipped" ]; then
  head -n 50 "$OUT/skipped" | cut -c 1-300 | sed 's/^/  skipped: /'
  [ "$(wc -l < "$OUT/skipped")" -le 50 ] || echo "  and more, see $OUT/skipped"
fi
cat "$OUT/problems" "$OUT/out-of-time"
LATE=$(wc -l < "$OUT/out-of-time")
if [ -s "$OUT/problems" ]; then
  [ "$LATE" = 0 ] || echo "OUT OF TIME too: $LATE of $(wc -l < "$RUNS") invocations did not run to their end."
  echo "FAILED, see the list above."
  exit 1
fi
if [ "$LATE" != 0 ]; then
  echo "OUT OF TIME: no test has failed, but the budget of ${TOTAL_BUDGET}s was used up before $LATE of" \
    "$(wc -l < "$RUNS") invocations (one per test, or per class for launcher) had run to their end."
  exit 3
fi
echo "All tests passed."
