#!/bin/bash
# JMC side of the region profile: runs twin check methods (GenmcTwinChecks, RevisitTwinChecks,
# ProfileTwinChecks), one test method per Gradle invocation (cleanTest + test, --console=plain,
# stdin from /dev/null), with the region profiler switched on or off, under /usr/bin/time -v.
# Each worker takes jobs from a shared list (flock) and runs them in its own checkout, pinned to
# its own CPU set.
#
# Usage:
#   region-jrun.sh launch <jobs-file> <out-dir> <slot-1> [<slot-2> ...]
#     <slot>: "<checkout-dir>@<cpuset>[@<prof>]", e.g. /local/.../prof-src-w1@48-51@on; with
#             <prof> the slot takes only jobs of that profile (on, off or jfr), so that a
#             sequence of launches can swap the CPU sets of the profiles between repetitions
#     <jobs-file>: one job per line, tab-separated:
#       <class> <twin> <mode> <policy> <seed> <tag> <prof> <tree>
#       <class>: GenmcTwinChecks | RevisitTwinChecks | ProfileTwinChecks
#       <mode>: plain | collector (TwinRunner's JMC_TWIN_MODE)
#       <prof>: on | off | jfr (on = -Djmc.regions=true; jfr = off plus a JFR recording of the
#               test JVM with the settings file $JFC, passed in the environment variable
#               TWIN_JFR_OPTIONS; the build does not pass that variable to the test JVM, so a
#               checkout must add it to the test task's JVM arguments for the recording to happen)
#       <tree>: src | base; a job runs only on a slot whose checkout name contains "-<tree>"
#               (e.g. prof-src-w1, prof-base-w1); other slots skip it and leave it for later
#               workers of the right tree
# Every option reaches the test JVM through JAVA_TOOL_OPTIONS (Gradle passes its environment to
# the test JVM; Gradle's own JVM gets the options too and ignores the property).
#
# Output in <out-dir>: rec/<twin>/... (TwinRunner records), regions/<name>.tsv (the profiler's
# block), jfr/<name>.jfr, logs/<name>.log (Gradle console), logs/<name>.time (/usr/bin/time -v),
# jobs.tsv (one row per job: name, class, twin, mode, policy, seed, tag, prof, tree, gradle exit
# code, wall seconds, JUnit tests/failures/errors/skipped, start, load before, load after, slot
# checkout, cpus, voluntary and involuntary context switches, max RSS kB, leftover pids).
# Environment: JAVA_HOME (default $HOME/jdk17), GRADLE_USER_HOME (Gradle's default when unset; it
# must hold the offline caches), JFC (for the jfr profile), PER_TEST_TIMEOUT (seconds, default 900).
set -u
PER_TEST_TIMEOUT=${PER_TEST_TIMEOUT:-900}
PKG=org.mpi_sws.jmc.test.genmcbench
export JAVA_HOME=${JAVA_HOME:-$HOME/jdk17}

next_job() {  # print "<n>\t<line>" of the next job of this tree and profile (claimed under flock)
  local jobs=$1 out=$2 tree=$3 want=$4
  (
    flock 9
    local n=0 line
    while IFS= read -r line; do
      n=$((n + 1))
      [ -z "$line" ] && continue
      local t; t=$(printf '%s\n' "$line" | cut -f8)
      [ "$t" != "$tree" ] && continue
      if [ -n "$want" ]; then
        local pr; pr=$(printf '%s\n' "$line" | cut -f7)
        [ "$pr" != "$want" ] && continue
      fi
      grep -qx "$n" "$out/claimed" 2> /dev/null && continue
      echo "$n" >> "$out/claimed"
      printf '%s\t%s\n' "$n" "$line"
      break
    done < "$jobs"
  ) 9> "$out/claim.lock"
}

worker() {
  local slot=$1 jobs=$2 out=$3
  local dir=${slot%%@*} rest=${slot#*@}
  local cpus=${rest%%@*} want=
  [ "$rest" != "$cpus" ] && want=${rest#*@}
  local tree=src
  case "$dir" in *-base*) tree=base ;; esac
  while :; do
    local got; got=$(next_job "$jobs" "$out" "$tree" "$want")
    [ -z "$got" ] && break
    local n class twin mode policy seed tag prof jtree
    IFS=$'\t' read -r n class twin mode policy seed tag prof jtree <<< "$got"
    local name=$twin.$policy-s$seed-$mode-$prof-$jtree-$tag
    local opts="-Djmc.regions.out=$out/regions/$name.tsv" jfr=
    case "$prof" in
      on) opts="$opts -Djmc.regions=true" ;;
      jfr) jfr="-XX:StartFlightRecording=filename=$out/jfr/$name.jfr,settings=$JFC" ;;
    esac
    local load0; load0=$(cut -d' ' -f1-3 /proc/loadavg)
    local t0; t0=$(date +%s.%N)
    local start; start=$(date -Is)
    ( cd "$dir" && TWIN_JFR_OPTIONS="$jfr" JAVA_TOOL_OPTIONS="$opts" JMC_TWIN_MODE=$mode JMC_TWIN_POLICY=$policy \
        JMC_TWIN_SEED=$seed JMC_TWIN_TAG=$prof-$jtree-$tag JMC_TWIN_OUT=$out/rec \
        taskset -c "$cpus" /usr/bin/time -v -o "$out/logs/$name.time" \
        timeout -k 5s "${PER_TEST_TIMEOUT}s" \
        ./gradlew --no-daemon --offline --console=plain :integration-test:cleanTest \
        :integration-test:test --tests "$PKG.$class.$twin" < /dev/null > "$out/logs/$name.log" 2>&1 )
    local rc=$?
    local t1; t1=$(date +%s.%N)
    local load1; load1=$(cut -d' ' -f1-3 /proc/loadavg)
    # A killed Gradle launcher can leave its test JVM behind: stop what remains of this
    # checkout (the javaagent argument names the checkout path).
    local left; left=$(pgrep -u "$(id -u)" -f -- "-javaagent:$dir/" | tr '\n' ' ')
    if [ -n "$left" ]; then kill $left 2> /dev/null; sleep 2; kill -9 $left 2> /dev/null; fi
    local xml=$dir/integration-test/build/test-results/test/TEST-$PKG.$class.xml
    local counts=NA
    if [ -f "$xml" ]; then
      counts=$(for a in tests failures errors skipped; do
        grep -m1 -oE "$a=\"[0-9]+\"" "$xml" | grep -oE '[0-9]+'; done | paste -sd/ -)
    fi
    local vcs ics rss
    vcs=$(grep -m1 'Voluntary context switches' "$out/logs/$name.time" | grep -oE '[0-9]+$')
    ics=$(grep -m1 'Involuntary context switches' "$out/logs/$name.time" | grep -oE '[0-9]+$')
    rss=$(grep -m1 'Maximum resident set size' "$out/logs/$name.time" | grep -oE '[0-9]+$')
    local wall; wall=$(echo "$t1 - $t0" | bc)
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
      "$name" "$class" "$twin" "$mode" "$policy" "$seed" "$tag" "$prof" "$jtree" "$rc" "$wall" \
      "$counts" "$start" "$load0" "$load1" "$dir" "$cpus" "${vcs:-NA}" "${ics:-NA}" "${rss:-NA}" \
      "${left:--}" >> "$out/jobs.tsv"
  done
}

case "${1:-}" in
  launch)
    jobs=$2; out=$3; shift 3
    mkdir -p "$out/rec" "$out/regions" "$out/jfr" "$out/logs"
    exec 8> "$out/launch.lock"
    flock -n 8 || { echo "another launch holds $out/launch.lock" >&2; exit 1; }
    : > "$out/claimed"
    for slot in "$@"; do
      worker "$slot" "$jobs" "$out" &
    done
    wait
    date -Is > "$out/done.flag"
    ;;
  *)
    sed -n '3,30p' "$0" >&2
    exit 2
    ;;
esac
