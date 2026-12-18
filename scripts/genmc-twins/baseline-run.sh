#!/bin/bash
# Baseline run of a list of test methods, one test method per Gradle invocation, in the
# form of the CI test stage (cleanTest + test, --console=plain, stdin from /dev/null),
# with a per-invocation outer timeout. Several workers run in parallel, each in its own
# copy of the checkout (parallel Gradle invocations in one project directory block each
# other) and each pinned to its own CPU set.
#
# Usage:
#   baseline-run.sh launch <jobs-file> <out-dir> <cpuset-1> [<cpuset-2> ...]
#     <jobs-file>: one job per line, "<module>\t<Class.method>\t<rep>"
#     Worker k uses the checkout $ROOT/$WORKER_PREFIX<k> (prepared by "prepare") and <cpuset-k>.
#   baseline-run.sh prepare <n> [<src>]  copy $ROOT/jmc (or <src>) to $ROOT/$WORKER_PREFIX1..n
#     (with build/)
#   WORKER_PREFIX (environment, default jmc-w) names the worker checkouts.
# Required environment: ROOT (directory of the checkouts), JAVA_HOME, GRADLE_USER_HOME.
#
# Output in <out-dir>: results.tsv (one row per job), logs/<Class.method>.r<rep>.log
# (Gradle console), xml/<Class.method>.r<rep>.xml (JUnit result), done.flag at the end.
set -u
ROOT=${ROOT:?set ROOT to the directory that holds the checkouts}
PER_TEST_TIMEOUT=${PER_TEST_TIMEOUT:-900}
WORKER_PREFIX=${WORKER_PREFIX:-jmc-w}
export JAVA_HOME=${JAVA_HOME:?set JAVA_HOME to a JDK 17}
export GRADLE_USER_HOME=${GRADLE_USER_HOME:?set GRADLE_USER_HOME}
# Same native-library environment as the CI before_script (Z3).
export JAVA_TOOL_OPTIONS="-Djava.library.path=/usr/lib:/usr/lib/x86_64-linux-gnu:/usr/lib/x86_64-linux-gnu/jni"
export LD_LIBRARY_PATH="/usr/lib:/usr/lib/x86_64-linux-gnu:/usr/lib/x86_64-linux-gnu/jni:${LD_LIBRARY_PATH:-}"

next_job() {  # print the next job line (shared counter under flock) or nothing
  local jobs=$1 out=$2
  (
    flock 9
    local n; n=$(cat "$out/ctr")
    n=$((n + 1))
    local line; line=$(sed -n "${n}p" "$jobs")
    if [ -n "$line" ]; then echo "$n" > "$out/ctr"; fi
    echo "$line"
  ) 9> "$out/ctr.lock"
}

worker() {
  local k=$1 cpus=$2 jobs=$3 out=$4
  local dir=$ROOT/$WORKER_PREFIX$k
  while :; do
    local line; line=$(next_job "$jobs" "$out")
    [ -z "$line" ] && break
    local module sel rep
    IFS=$'\t' read -r module sel rep <<< "$line"
    local cls=${sel%.*}
    local tag=$sel.r$rep
    local load0; load0=$(cut -d' ' -f1-3 /proc/loadavg)
    local t0; t0=$(date +%s.%N)
    local start; start=$(date -Is)
    ( cd "$dir" && taskset -c "$cpus" timeout -k 5s "${PER_TEST_TIMEOUT}s" \
        ./gradlew --no-daemon --offline --console=plain ":$module:cleanTest" ":$module:test" \
        --tests "$sel" < /dev/null > "$out/logs/$tag.log" 2>&1 )
    local rc=$?
    local t1; t1=$(date +%s.%N)
    # A killed Gradle launcher can leave its test JVM behind: stop what remains of this
    # worker's checkout (the javaagent argument names the checkout path).
    local left; left=$(pgrep -u "$(id -u)" -f -- "-javaagent:$dir/" | tr '\n' ' ')
    if [ -n "$left" ]; then kill $left 2> /dev/null; sleep 2; kill -9 $left 2> /dev/null; fi
    local xml=$dir/$module/build/test-results/test/TEST-$cls.xml
    if [ -f "$xml" ]; then cp "$xml" "$out/xml/$tag.xml"; fi
    local wall; wall=$(echo "$t1 - $t0" | bc)
    local complete blocked
    complete=$(grep -oE 'Model checking explored: [0-9]+ completed iterations' "$out/logs/$tag.log" \
      | grep -oE '[0-9]+' | paste -sd, -)
    blocked=$(grep -oE 'Model checking explored: [0-9]+ blocked iterations' "$out/logs/$tag.log" \
      | grep -oE '[0-9]+' | paste -sd, -)
    local tests fails errs skips
    if [ -f "$out/xml/$tag.xml" ]; then
      tests=$(grep -m1 -oE 'tests="[0-9]+"' "$out/xml/$tag.xml" | grep -oE '[0-9]+')
      fails=$(grep -m1 -oE 'failures="[0-9]+"' "$out/xml/$tag.xml" | grep -oE '[0-9]+')
      errs=$(grep -m1 -oE 'errors="[0-9]+"' "$out/xml/$tag.xml" | grep -oE '[0-9]+')
      skips=$(grep -m1 -oE 'skipped="[0-9]+"' "$out/xml/$tag.xml" | grep -oE '[0-9]+')
    else
      tests=NA; fails=NA; errs=NA; skips=NA
    fi
    local outcome
    if [ "$rc" -eq 124 ] || [ "$rc" -eq 137 ]; then outcome=timeout
    elif [ "$rc" -eq 0 ] && [ "$tests" != NA ] && [ "$tests" -ge 1 ] && [ "$skips" = 0 ]; then outcome=pass
    elif [ "$tests" != NA ] && [ "$fails" != NA ] && [ $((fails + errs)) -ge 1 ]; then outcome=fail
    else outcome=error
    fi
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
      "$sel" "$rep" "$module" "$outcome" "$rc" "${complete:--}" "${blocked:--}" "$wall" \
      "$tests/$fails/$errs/$skips" "$start" "$load0" "w$k" "$cpus" "${left:--}" >> "$out/results.tsv"
  done
}

case "${1:-}" in
  prepare)
    n=$2; src=${3:-$ROOT/jmc}
    for k in $(seq 1 "$n"); do
      rsync -a --delete "$src/" "$ROOT/$WORKER_PREFIX$k/"
    done
    ;;
  launch)
    jobs=$2; out=$3; shift 3
    mkdir -p "$out/logs" "$out/xml"
    exec 8> "$out/launch.lock"
    flock -n 8 || { echo "already running for $out" >&2; exit 1; }
    [ -f "$out/ctr" ] || echo 0 > "$out/ctr"
    echo "START $(date -Is) load $(cat /proc/loadavg) cpusets $*" >> "$out/launch.log"
    k=0
    for cpus in "$@"; do
      k=$((k + 1))
      worker "$k" "$cpus" "$jobs" "$out" &
    done
    wait
    echo "END $(date -Is) load $(cat /proc/loadavg)" >> "$out/launch.log"
    touch "$out/done.flag"
    ;;
  worker)
    shift; worker "$@"
    ;;
  *)
    echo "usage: $0 prepare <n> | launch <jobs-file> <out-dir> <cpuset>..." >&2
    exit 2
    ;;
esac
