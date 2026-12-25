#!/usr/bin/env python3
"""Tables of the scheduler measurement: gain with the profiler off, counts with it on.

Usage:
    measure-table.py <gain-dir> [<counts-dir>:<label> ...]

<gain-dir> is an output directory of region-jrun.sh with plain runs, profiler off, of the Base
(tree base) and the changed build (tree src) under tags m1, m2, ...: the TwinRunner records
rec/<twin>/<policy>-s<seed>-plain-off-<tree>-<tag>.rec. Per twin it prints the time per complete
execution (wall_ms / complete) of every run, the mean per tree, the ratio Base / after (above 1
means the change is faster) and the spread (max - min over the runs of a tree, relative to its
mean). A run that is not "ok" or whose count differs between runs is printed and marks the row.

Each <counts-dir> is an output directory of region-jrun.sh with runs of the changed build, profiler
on (regions/<name>.tsv blocks). Per twin it prints the identities of the step counters of the
region profiler, whole run (column 3 of the block):
  sites: SITE_CALLS = STEPS + STEP_SKIPS + sites_open, and
         SITE_CALLS = SITE_CALLS_PAUSE + SITE_CALLS_END + SITE_CALLS_FIRST
  steps: STEPS = DECISIONS + SCHED_IDLE + STEPS_UNDECIDED + steps_open
and that the counters of a scheduler thread (ENABLES, ENABLE_BACKLOG, SCHED_WAKEUPS,
SCHED_BLOCKED_TAKES, SCHED_READY_TAKES, TAKES_WITHOUT_RECORD, TAKES_UNDECIDED, SCHED_LOOP_EXITS) and
DECISIONS_INTERFERED read 0, since the step runs, under the scheduler lock, on the thread that calls
a scheduler site; then the hand-off share: the R-handoff regions over the sum of
all regions, after the cut (column 4), with the same-task share of the decisions. The exit status
is 1 when an identity does not hold, a hook failed, a block has no counter rows or no site call
(a cut-off file, or a block of a build without the step counters), or a run is missing or not ok.
"""
import os
import re
import sys


def read_rec(path):
    rec = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            k, _, v = line.rstrip("\n").partition("\t")
            rec[k] = v
    return rec


def read_block(path):
    v = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            p = line.rstrip("\n").split("\t")
            if len(p) >= 4 and p[0] in ("counter", "region", "entries", "meta"):
                try:
                    v[(p[0], p[1])] = (int(p[2]), int(p[3]))
                except ValueError:
                    pass
    return v


def main():
    gain = sys.argv[1]
    bad = 0
    print("## Gain (profiler off; ms per complete execution)\n")
    print("| twin | complete | Base runs | after runs | Base mean | after mean | ratio | spread Base | spread after |")
    print("|---|---|---|---|---|---|---|---|---|")
    rdir = os.path.join(gain, "rec")
    ratios = []
    for twin in sorted(os.listdir(rdir)):
        per = {"base": [], "src": []}
        counts = set()
        notes = []
        for f in sorted(os.listdir(os.path.join(rdir, twin))):
            m = re.match(r".*-plain-off-(base|src)-(m\d+)\.rec$", f)
            if not m:
                continue
            r = read_rec(os.path.join(rdir, twin, f))
            if r.get("outcome") != "ok":
                notes.append("%s %s: %s" % (m.group(1), m.group(2), r.get("outcome")))
                bad += 1
                continue
            c = int(r["complete"])
            counts.add(c)
            per[m.group(1)].append(int(r["wall_ms"]) / c)
        if len(counts) > 1:
            notes.append("counts differ: %s" % sorted(counts))
            bad += 1
        if not per["base"] or not per["src"]:
            bad += 1
            print("| %s | - | missing | | | | | | |" % twin)
            continue
        mb = sum(per["base"]) / len(per["base"])
        ma = sum(per["src"]) / len(per["src"])
        sb = (max(per["base"]) - min(per["base"])) / mb
        sa = (max(per["src"]) - min(per["src"])) / ma
        ratios.append(mb / ma)
        print("| %s | %s | %s | %s | %.4f | %.4f | **%.2f** | %.1f %% | %.1f %% |%s" % (
            twin, ",".join(map(str, sorted(counts))),
            " ".join("%.4f" % x for x in per["base"]), " ".join("%.4f" % x for x in per["src"]),
            mb, ma, mb / ma, 100 * sb, 100 * sa, (" " + "; ".join(notes)) if notes else ""))
    if ratios:
        print("\nratio min %.2f, max %.2f" % (min(ratios), max(ratios)))
    for spec in sys.argv[2:]:
        d, _, label = spec.partition(":")
        print("\n## Counts, profiler on, after (%s)\n" % label)
        print("| twin | complete | site calls | steps + skips + open | by type | sites | steps | "
              "decisions + idle + undecided + open | steps id. | thread counters | decisions | same share | "
              "hand-off share | hook errors |")
        print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
        reg = os.path.join(d, "regions")
        for f in sorted(os.listdir(reg)):
            v = read_block(os.path.join(reg, f))
            c = lambda n: v.get(("counter", n), (0, 0))[0]
            meta = lambda n: v.get(("meta", n), (0, 0))[0]
            twin = f.split(".")[0]
            s1 = c("STEPS") + c("STEP_SKIPS") + meta("sites_open")
            ok1 = c("SITE_CALLS") == s1
            ok1t = c("SITE_CALLS") == c("SITE_CALLS_PAUSE") + c("SITE_CALLS_END") + c("SITE_CALLS_FIRST")
            s2 = c("DECISIONS") + c("SCHED_IDLE") + c("STEPS_UNDECIDED") + meta("steps_open")
            ok2 = c("STEPS") == s2
            thread = sum(c(n) for n in ("ENABLES", "ENABLE_BACKLOG", "SCHED_WAKEUPS", "SCHED_BLOCKED_TAKES",
                                        "SCHED_READY_TAKES", "TAKES_WITHOUT_RECORD", "TAKES_UNDECIDED",
                                        "SCHED_LOOP_EXITS", "DECISIONS_INTERFERED"))
            empty = not any(k[0] == "counter" for k in v) or c("SITE_CALLS") == 0
            regions = [k[1] for k in v if k[0] == "region"]
            tot = sum(v[("region", k)][1] for k in regions)
            ho = sum(v[("region", k)][1] for k in regions if k.startswith("R-handoff"))
            dec = c("DECISIONS")
            herr = v.get(("meta", "profiler_hook_errors"), (0, 0))[0]
            if not (ok1 and ok1t and ok2) or thread or herr or empty:
                bad += 1
            print("| %s | %d | %s | %d | %s | %s | %d | %d | %s | %s | %d | %.2f | %.1f %% | %d |" % (
                twin, c("ITER_COMPLETE"), "**no step counters**" if empty else "%d" % c("SITE_CALLS"), s1,
                "holds" if ok1t else "**FAILS**",
                "holds" if ok1 else "**FAILS**", c("STEPS"), s2, "holds" if ok2 else "**FAILS**",
                "0" if thread == 0 else "**%d**" % thread, dec, c("DECISIONS_SAME") / dec if dec else 0,
                100.0 * ho / tot if tot else 0, herr))
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
