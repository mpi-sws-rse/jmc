#!/usr/bin/env python3
"""Hand-off figures from a JFR recording, without a liveness rule.

Usage:
    jfr print --json --stack-depth 12 --events jdk.ThreadPark <file>.jfr \\
        | python3 -I jfr-handoff.py > <file>.handoff.md

The recording must have jdk.ThreadPark with threshold 0 and stack traces (as for jfr-park.py).
A park is a scheduler park if the first org.mpi_sws.jmc frame of its stack is the scheduler
thread's class (its wait in LinkedBlockingQueue.take), a task park if it is TaskManager (its wait
in CompletableFuture.get). JFR records a park only if the thread really parked: a get() on a
future that is already complete records nothing.

Printed (all from the recorded start times and durations):
  - per kind (scheduler, task): number of parks, mean, percentiles, and a histogram of the
    durations in 1-us bins up to 40 us;
  - task parks split by the number of scheduler wake-ups (scheduler park ends) inside them:
    1 = the task was resumed by the first decision after its park began: a same-task round trip
    (the part of the yield half after the task parked + the scheduler's work + the resume half),
    or a parent's park over a thread start whose first decision resumes the parent (a second,
    slower mode of the histogram);
    0 = the scheduler woke before the task's park began (the sender was not yet parked);
    2 or more = another task ran in between;
  - pair gaps: for every scheduler wake-up, wake - start of the nearest task park (the part of the
    yield half in which the sender is already parked; negative if the sender parked after the
    wake-up); for every scheduler park start (the scheduler is back in take after a decision),
    end of the nearest task park - that start (negative if the resumed task returned before the
    scheduler parked again). Pairs farther apart than 200 us are not used.
"""
import bisect
import re
import statistics
import sys
from datetime import datetime

SCHED = "org.mpi_sws.jmc.runtime.scheduling.Scheduler$SchedulerThread"
TASK = "org.mpi_sws.jmc.runtime.TaskManager"
WINDOW = 200_000


def ts(s):
    m = re.match(r"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(?:\.(\d+))?([+-]\d\d:\d\d|Z)", s)
    base = datetime.fromisoformat(m.group(1) + (m.group(3) if m.group(3) != "Z" else "+00:00"))
    frac = (m.group(2) or "0").ljust(9, "0")[:9]
    return int(base.timestamp()) * 1_000_000_000 + int(frac)


def dur(s):
    m = re.match(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:([0-9.]+)S)?", s)
    h, mi, se = m.group(1), m.group(2), m.group(3)
    total = (int(h or 0) * 3600 + int(mi or 0) * 60) * 1_000_000_000
    if se:
        a, _, b = se.partition(".")
        total += int(a) * 1_000_000_000 + int((b or "0").ljust(9, "0")[:9])
    return total


def read(stream):
    """Returns (sched, task): lists of (start, duration) of the two kinds of parks."""
    sched, task = [], []
    cur = None
    in_stack = False

    def flush(c):
        if c and c["start"] is not None and c["site"] in (SCHED, TASK):
            (sched if c["site"] == SCHED else task).append((c["start"], c["dur"]))

    for line in stream:
        s = line.strip().replace("\\/", "/")
        if s.startswith('"type": "jdk.'):
            flush(cur)
            cur = {"park": s.split('"')[3] == "jdk.ThreadPark", "start": None, "dur": 0,
                   "site": None}
            in_stack = False
            continue
        if cur is None or not cur["park"]:
            continue
        if s.startswith('"startTime"') and cur["start"] is None:
            cur["start"] = ts(s.split('"')[3])
        elif s.startswith('"duration"'):
            cur["dur"] = dur(s.split('"')[3])
        elif s.startswith('"stackTrace"'):
            in_stack = True
        elif in_stack and cur["site"] is None and s.startswith('"name": "org/mpi_sws/jmc/'):
            cur["site"] = s.split('"')[3].replace("/", ".")
    flush(cur)
    sched.sort()
    task.sort()
    return sched, task


def pct(xs, ps=(5, 10, 25, 50, 75, 90, 95)):
    xs = sorted(xs)
    n = len(xs)
    return [xs[min(n - 1, int(p / 100.0 * n))] for p in ps]


def summary(name, xs):
    if not xs:
        print("| %s | 0 | | | | | | | | | |" % name)
        return
    p = pct(xs)
    print("| %s | %d | %.2f | %s |" % (name, len(xs), statistics.mean(xs) / 1e3,
                                     " | ".join("%.2f" % (v / 1e3) for v in p)))


def histogram(name, xs):
    bins = [0] * 41
    for x in xs:
        bins[min(40, x // 1000)] += 1
    n = len(xs) or 1
    print("| %s | %s |" % (name, " | ".join("%.1f" % (100.0 * b / n) for b in bins)))


def nearest(sorted_vals, x):
    i = bisect.bisect_left(sorted_vals, x)
    best = None
    for j in (i - 1, i):
        if 0 <= j < len(sorted_vals):
            d = sorted_vals[j] - x
            if best is None or abs(d) < abs(best):
                best = d
    return best


def main():
    sched, task = read(sys.stdin)
    sd = [d for _, d in sched]
    td = [d for _, d in task]
    wakes = sorted(s + d for s, d in sched)
    print("## Park durations (us)\n")
    print("| parks | n | mean | p5 | p10 | p25 | p50 | p75 | p90 | p95 |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    summary("scheduler (take)", sd)
    summary("task (get)", td)
    classes = {0: [], 1: [], 2: []}
    for s, d in task:
        k = bisect.bisect_right(wakes, s + d) - bisect.bisect_right(wakes, s)
        classes[min(k, 2)].append(d)
    summary("task, 0 wake-ups inside", classes[0])
    summary("task, 1 wake-up inside (same-task round trip or park over a thread start)", classes[1])
    summary("task, 2+ wake-ups inside", classes[2])
    print("\n## Histogram of park durations (% of the parks per 1-us bin; last bin = 40 us and more)\n")
    print("| parks | " + " | ".join(str(i) for i in range(41)) + " |")
    print("|---|" + "---|" * 41)
    histogram("scheduler", sd)
    histogram("task", td)
    histogram("task, 1 wake-up inside", classes[1])

    tstarts = [s for s, _ in task]
    tends = sorted(s + d for s, d in task)
    g1 = [g for g in (-nearest(tstarts, w) for w in wakes) if g is not None and abs(g) < WINDOW]
    g2 = [g for g in (nearest(tends, s) for s, _ in sched) if g is not None and abs(g) < WINDOW]
    print("\n## Pair gaps (us)\n")
    print("gap 1 = scheduler wake-up - nearest task park start; gap 2 = nearest task park end - "
          "scheduler park start.\n")
    print("| gap | n | mean | p5 | p10 | p25 | p50 | p75 | p90 | p95 | negative |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    for name, xs in (("gap 1 (yield side)", g1), ("gap 2 (resume side)", g2)):
        if not xs:
            continue
        p = pct(xs)
        print("| %s | %d | %.2f | %s | %.1f %% |" % (
            name, len(xs), statistics.mean(xs) / 1e3, " | ".join("%.2f" % (v / 1e3) for v in p),
            100.0 * sum(1 for x in xs if x < 0) / len(xs)))
    if sched and task:
        w0 = min(sched[0][0], task[0][0])
        w1 = max(wakes[-1], tends[-1])
        print("\nwindow %.3f s; scheduler parks %d, task parks %d; scheduler parked %.3f s, "
              "tasks parked %.3f s (task-seconds)" % ((w1 - w0) / 1e9, len(sched), len(task),
                                                       sum(sd) / 1e9, sum(td) / 1e9))


if __name__ == "__main__":
    main()
