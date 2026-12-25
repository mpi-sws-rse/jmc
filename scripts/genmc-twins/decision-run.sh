#!/bin/bash
# Required environment: GRADLE_USER_HOME. JAVA_HOME defaults to $HOME/jdk17 (a JDK 17).
#
# Runs the methods of DecisionSequenceChecks (the decision-sequence records of a build), one test
# method per Gradle invocation (cleanTest + test, --console=plain, stdin from /dev/null, outer
# timeout), in the built checkout <src>, pinned to <cpus>. The trust twins run under FIFO (seed 0)
# and RANDOM seeds 1-3; the other programs under seeds 1-3. Run it detached; a lock file prevents
# two runs on one output directory.
#
# Usage: decision-run.sh <src> <cpus> <out-dir> <tag>
#   ONLY (environment): a space-separated list of method names; only those are run.
#   CLASS (environment): the test class holding the methods, default
#     org.mpi_sws.jmc.test.genmcbench.DecisionSequenceChecks; on a tree where the trust twins live in
#     DecisionTwinSequenceChecks, run those with CLASS=org.mpi_sws.jmc.test.genmcbench.DecisionTwinSequenceChecks.
# Output: <out-dir>/<method>.<policy>-s<seed>.<tag>.{dec,result} (written by the test),
#   <out-dir>/logs/<method>.<policy>-s<seed>.<tag>.log (Gradle console),
#   <out-dir>/jobs.tsv (method policy seed tag gradle-exit wall-s junit-counts start load cpus),
#   <out-dir>/done.<tag>.flag at the end.
set -u
src=$1; cpus=$2; out=$3; tag=$4
PER_TEST_TIMEOUT=${PER_TEST_TIMEOUT:-900}
CLASS=${CLASS:-org.mpi_sws.jmc.test.genmcbench.DecisionSequenceChecks}
export JAVA_HOME=${JAVA_HOME:-$HOME/jdk17}
export GRADLE_USER_HOME=${GRADLE_USER_HOME:?set GRADLE_USER_HOME}
mkdir -p "$out/logs"
out=$(realpath "$out")
exec 8> "$out/run.$tag.lock"
flock -n 8 || { echo "already running for $out $tag" >&2; exit 1; }
jobs=()
for m in rwValN3 lockIncN6 incN3; do
  jobs+=("$m:FIFO:0")
  for s in 1 2 3; do jobs+=("$m:RANDOM:$s"); done
done
for m in counterRandom counterPct counterBlockExecution mpTwoChildrenParked mpValues big0TrustEstimation; do
  for s in 1 2 3; do jobs+=("$m:-:$s"); done
done
for job in "${jobs[@]}"; do
  IFS=: read -r m policy seed <<< "$job"
  if [ -n "${ONLY:-}" ] && ! [[ " $ONLY " == *" $m "* ]]; then continue; fi
  name=$m.$policy-s$seed.$tag
  load=$(cut -d' ' -f1-3 /proc/loadavg); start=$(date -Is); t0=$(date +%s.%N)
  pol=$policy; [ "$pol" = "-" ] && pol=FIFO
  ( cd "$src" && JMC_DEC_OUT=$out JMC_DEC_TAG=$tag JMC_DEC_POLICY=$pol JMC_DEC_SEED=$seed \
      taskset -c "$cpus" timeout -k 5s "${PER_TEST_TIMEOUT}s" \
      ./gradlew --no-daemon --offline --console=plain :integration-test:cleanTest \
      :integration-test:test --tests "$CLASS.$m" < /dev/null > "$out/logs/$name.log" 2>&1 )
  rc=$?; t1=$(date +%s.%N)
  xml=$src/integration-test/build/test-results/test/TEST-$CLASS.xml
  counts=NA
  if [ -f "$xml" ]; then
    counts=$(for a in tests failures errors skipped; do
      grep -m1 -oE "$a=\"[0-9]+\"" "$xml" | grep -oE '[0-9]+'; done | paste -sd/ -)
  fi
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$m" "$policy" "$seed" "$tag" "$rc" \
    "$(echo "$t1 - $t0" | bc)" "$counts" "$start" "$load" "$cpus" >> "$out/jobs.tsv"
done
touch "$out/done.$tag.flag"
