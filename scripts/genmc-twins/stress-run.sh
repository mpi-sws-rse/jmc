#!/bin/bash
# Stress runs: one JVM per launch of one or more checks, started without Gradle (StressMain), each
# in a fresh working directory, pinned, with an outer timeout and a thread dump on expiry.
#
# Usage:
#   stress-run.sh cp <checkout> <cp-file>
#       prints the test runtime class path and the test JVM arguments of :integration-test of the
#       built checkout into <cp-file>, with the init script stress-cp.gradle (only this call uses it)
#   stress-run.sh launch <jobs-file> <out-dir> <slot> [<slot> ...]
#       <jobs-file>: "<side>\t<setting>\t<class>\t<method>[,<method>]\t<i>" per check
#       <slot>: "<setting>@<cpus>"; a slot takes the jobs of its setting, one at a time
#       <side>: a name; the class path file is <out-dir>/cp.<side>
# A check is refused (outcome "refused") unless the JVM arguments contain -javaagent: and -ea.
# Required environment: JAVA_HOME (JDK 17), GRADLE_USER_HOME; TIMEOUT (seconds per check, default 60).
# LINESET (default "leftover"): which JMC log lines are counted; "leftover" counts the lines of the
# off-turn paths, "step" the lines of the scheduling step (its skips, failures and shut-down), "all"
# the lines of both sets, each once (for signatures that need a line of each set).
# Output: <out-dir>/runs/<side>/<setting>/<method>/<i>/ (working directory, out.txt, dump.txt on
# expiry), <out-dir>/results.tsv: side setting class methods i exit wall outcome load cpus
# RESULT-lines (with the reach counters), the counts of the JMC log lines named below, and the
# threads column.
# Outcome: "hang" (outer timeout), "incomplete" (fewer RESULT lines than methods), "fail:<class>"
# (the first failed check), "pass", or "noresult".
# Threads column: the number of registered program threads alive 10 s after the last check (from
# StressMain's THREADS line), "-" when that line is missing; a launch whose value is not 0 has
# "threads alive".
set -u
export JAVA_HOME=${JAVA_HOME:?set JAVA_HOME to a JDK 17}
export GRADLE_USER_HOME=${GRADLE_USER_HOME:?set GRADLE_USER_HOME}
TIMEOUT=${TIMEOUT:-60}
HERE=$(cd "$(dirname "$0")" && pwd)
case "${LINESET:-leftover}" in
  leftover)
    LINES=("No current task" "Yielding an already paused task" "Resuming a non existent task" \
      "Task does not exist" "Exception running the thread" "Exception in thread" \
      "Current thread is already paused" "Failed to wait for task") ;;
  step)
    LINES=("No task to schedule." "Failed to wait for task" "Completed 0 iterations" \
      "lock not acquired" "Re-entrant scheduler call skipped" "Scheduler thread threw an exception" \
      "Scheduler threw an exception" "for a scheduling step") ;;
  all)
    LINES=("No current task" "Yielding an already paused task" "Resuming a non existent task"       "Task does not exist" "Exception running the thread" "Exception in thread"       "Current thread is already paused" "Failed to wait for task" "No task to schedule."       "Completed 0 iterations" "lock not acquired" "Re-entrant scheduler call skipped"       "Scheduler thread threw an exception" "Scheduler threw an exception" "for a scheduling step") ;;
  *) echo "LINESET must be leftover, step or all" >&2; exit 2 ;;
esac

next_job() {
  local jobs=$1 out=$2 want=$3
  (
    flock 9
    # one pass: the first non-empty line of setting $want whose number is not in the claimed list
    local n
    n=$(awk -F '\t' -v want="$want" -v cf="$out/claimed" \
      'BEGIN { while ((getline l < cf) > 0) c[l] = 1 }
       $0 != "" && $2 == want && !(FNR in c) { print FNR; exit }' "$jobs")
    [ -z "$n" ] && exit 0
    echo "$n" >> "$out/claimed"
    sed -n "${n}p" "$jobs"
  ) 9> "$out/claim.lock"
}

check() {  # out side setting class methods i cpus
  local out=$1 side=$2 setting=$3 cls=$4 methods=$5 i=$6 cpus=$7
  local cp jvm
  cp=$(grep -m1 '^STRESS_CP=' "$out/cp.$side" | cut -d= -f2-)
  mapfile -t jvm < <(grep '^STRESS_JVM_ARG=' "$out/cp.$side" | cut -d= -f2-)
  local first=${methods%%,*}
  local dir=$out/runs/$side/$setting/$first/$i
  mkdir -p "$dir"
  local args="${jvm[*]}"
  if [[ "$args" != *-javaagent:* ]] || ! printf '%s\n' "${jvm[@]}" | grep -qx -- '-ea'; then
    printf '%s\t%s\t%s\t%s\t%s\t-\t-\trefused\n' "$side" "$setting" "$cls" "$methods" "$i" >> "$out/results.tsv"
    return
  fi
  local nm; nm=$(awk -F, '{print NF}' <<< "$methods")
  local tmo=$((TIMEOUT * nm + 45))
  local load0; load0=$(cut -d' ' -f1-3 /proc/loadavg)
  local t0; t0=$(date +%s.%N)
  ( cd "$dir" && exec taskset -c "$cpus" "$JAVA_HOME/bin/java" "${jvm[@]}" -cp "$cp" \
      org.mpi_sws.jmc.test.stress.StressMain "$cls" ${methods//,/ } > out.txt 2>&1 < /dev/null ) &
  local pid=$!
  local rc= waited=0
  while kill -0 "$pid" 2> /dev/null; do
    if [ "$waited" -ge $((tmo * 10)) ]; then
      local jp; jp=$(pgrep -P "$pid" java || echo "$pid")
      "$JAVA_HOME/bin/jcmd" "$jp" Thread.print -l > "$dir/dump.txt" 2>&1
      kill -9 "$pid" $(pgrep -P "$pid") 2> /dev/null
      rc=timeout
      break
    fi
    sleep 0.1; waited=$((waited + 1))
  done
  wait "$pid" 2> /dev/null; local ec=$?
  [ -z "$rc" ] && rc=$ec
  local t1; t1=$(date +%s.%N)
  local outcome=pass nres
  # The RESULT pattern is the same everywhere: a RESULT line may follow text written to stderr.
  nres=$(grep -o 'CHECK [0-9]* RESULT ' "$dir/out.txt" | wc -l)
  if [ "$rc" = timeout ]; then outcome=hang
  elif [ "$nres" -lt "$nm" ]; then outcome=incomplete
  elif grep -q ' RESULT fail' "$dir/out.txt"; then outcome="fail:$(grep -m1 ' RESULT fail' "$dir/out.txt" | awk '{print $5}')"
  elif ! grep -q ' RESULT pass' "$dir/out.txt"; then outcome=noresult
  fi
  local alive
  alive=$(grep -m1 '^THREADS ' "$dir/out.txt" | sed -n 's/.* alive=\([0-9]*\).*/\1/p')
  [ -z "$alive" ] && alive=-
  local res; res=$(grep 'CHECK [0-9]* RESULT ' "$dir/out.txt" | sed 's/^.*CHECK \([0-9]* RESULT \)/\1/' | tr '\t\n' '  ')
  local counts=() l
  for l in "${LINES[@]}"; do counts+=("$(grep -cF -- "$l" "$dir/out.txt")"); done
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$side" "$setting" "$cls" "$methods" "$i" "$rc" \
    "$(echo "$t1 - $t0" | bc)" "$outcome" "$load0" "$cpus" "$res" "$(IFS=,; echo "${counts[*]}")" "$alive" \
    >> "$out/results.tsv"
}

case "${1:-}" in
  cp)
    src=$2; f=$3
    ( cd "$src" && ./gradlew --no-daemon --offline --console=plain -q -I "$HERE/stress-cp.gradle" \
        :integration-test:printStressCp < /dev/null ) | grep '^STRESS_' > "$f.tmp" && mv "$f.tmp" "$f"
    ;;
  launch)
    jobs=$2; out=$3; shift 3
    mkdir -p "$out"
    : > "$out/claimed"
    for slot in "$@"; do
      ( setting=${slot%%@*}; cpus=${slot#*@}
        while :; do
          line=$(next_job "$jobs" "$out" "$setting"); [ -z "$line" ] && break
          IFS=$'\t' read -r side st cls methods i <<< "$line"
          check "$out" "$side" "$st" "$cls" "$methods" "$i" "$cpus"
        done ) &
    done
    wait
    date -Is > "$out/done.$(basename "$jobs").flag"
    ;;
  *) sed -n '2,25p' "$0" >&2; exit 2 ;;
esac
