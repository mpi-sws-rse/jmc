#!/bin/bash
# Whole-class runs: every test method of one class in one Gradle invocation and one test JVM
# (cleanTest + test --tests <class>, --console=plain, stdin from /dev/null), with the init script
# class-order.gradle, which prints the order and the result of each method. An outer limit per job;
# at the limit a thread dump of every JVM of the job is taken, then the job is killed.
#
# Usage:
#   class-run.sh launch <jobs-file> <out-dir> <cpus> [<cpus> ...]
#     <jobs-file>: one job per line, "<side>\t<checkout>\t<module>\t<class>\t<rep>\t<limit-s>"
#     <cpus>: a CPU list for taskset; one worker per list, each takes the next free job
#     Jobs of one checkout must not run at the same time (Gradle locks the project directory):
#     give each worker its own checkouts, or one worker per checkout.
# Required environment: JAVA_HOME (JDK 17), GRADLE_USER_HOME.
# Output in <out-dir>: results.tsv (side module class rep exit wall-s outcome), logs/<side>.<class>.r<rep>.log
# (Gradle console with the CLASSRUN lines), dumps/<side>.<class>.r<rep>.txt at the limit, and
# done.<jobs-file name>.flag at the end. Outcome: "limit" (outer limit reached), else the Gradle exit.
set -u
export JAVA_HOME=${JAVA_HOME:?set JAVA_HOME to a JDK 17}
export GRADLE_USER_HOME=${GRADLE_USER_HOME:?set GRADLE_USER_HOME}
HERE=$(cd "$(dirname "$0")" && pwd)

next_job() {  # print the next unclaimed job line or nothing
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

descendants() {  # all descendant pids of $1
  local c
  for c in $(pgrep -P "$1"); do
    echo "$c"
    descendants "$c"
  done
}

run_job() {  # out cpus side checkout module class rep limit
  local out=$1 cpus=$2 side=$3 tree=$4 module=$5 cls=$6 rep=$7 limit=$8
  local log=$out/logs/$side.$cls.r$rep.log
  local t0; t0=$(date +%s)
  ( cd "$tree" && exec taskset -c "$cpus" ./gradlew --offline --no-daemon --console=plain \
      -I "$HERE/class-order.gradle" ":$module:cleanTest" ":$module:test" --tests "$cls" \
      > "$log" 2>&1 < /dev/null ) &
  local pid=$! waited=0 outcome=
  while kill -0 "$pid" 2> /dev/null; do
    if [ "$waited" -ge "$limit" ]; then
      local p
      for p in $(descendants "$pid"); do
        if [ "$(cat "/proc/$p/comm" 2> /dev/null)" = java ]; then
          echo "=== pid $p" >> "$out/dumps/$side.$cls.r$rep.txt"
          "$JAVA_HOME/bin/jcmd" "$p" Thread.print -l >> "$out/dumps/$side.$cls.r$rep.txt" 2>&1
        fi
      done
      kill -9 $(descendants "$pid") "$pid" 2> /dev/null
      outcome=limit
      break
    fi
    sleep 1; waited=$((waited + 1))
  done
  wait "$pid" 2> /dev/null; local ec=$?
  [ -z "$outcome" ] && outcome=$ec
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$side" "$module" "$cls" "$rep" "$ec" "$(( $(date +%s) - t0 ))" \
    "$outcome" >> "$out/results.tsv"
}

case "${1:-}" in
  launch)
    jobs=$2; out=$3; shift 3
    mkdir -p "$out/logs" "$out/dumps"
    echo 0 > "$out/ctr"
    for cpus in "$@"; do
      ( while :; do
          line=$(next_job "$jobs" "$out"); [ -z "$line" ] && break
          IFS=$'\t' read -r side tree module cls rep limit <<< "$line"
          run_job "$out" "$cpus" "$side" "$tree" "$module" "$cls" "$rep" "$limit"
        done ) &
    done
    wait
    date -Is > "$out/done.$(basename "$jobs").flag"
    ;;
  *) sed -n '2,18p' "$0" >&2; exit 2 ;;
esac
