#!/usr/bin/env python3
"""Job lists of the JMC side of the region profile (input of region-jrun.sh).

Usage:
    region-jobs.py <phase> <resources-dir>  > jobs.in

Phases (one tab-separated job per line: class, twin, mode, policy, seed, tag, prof, tree):
  refs      collector runs of every twin that has a reference file in <resources-dir>
            (<twin>.ref: FIFO and RANDOM seeds 1-3 with the profiler off, FIFO with it on;
            <twin>.<policy>-s<seed>.ref: that policy/seed, off and on); tree src.
  events    one collector run (profiler off) of each table instance that has no record of its
            events per graph at the table's size.
  noise     plain runs, three repetitions, of three programs on the base tree and on the
            instrumented tree with the profiler off (repetition-major, base and src alternating).
  noise:<k> the jobs of repetition k of noise only (one launch per repetition, so the CPU sets
            of the base and the src slot can be swapped between repetitions).
  measure   plain runs, three repetitions, of every table instance, profiler on and off
            (repetition-major; within a repetition on and off of an instance are adjacent).
  measure:<k> the jobs of repetition k of measure only, after a warm-up pair (readersN2, on and
            off); meant for one launch per repetition with one slot per profile
            (<checkout>@<cpus>@on, <checkout>@<cpus>@off) and the CPU sets swapped between
            repetitions.
  jfr       one plain run with a JFR recording per kind of program (profiler off).
<resources-dir> is integration-test/src/test/resources/genmcbench (only read by the phase refs).
"""
import os
import re
import sys

CLASS = {}
for t in ["readersN2", "readersN14", "fibNum1", "fibNum2", "fibNum4", "nwritersN1", "nwritersN4",
          "incN2", "incN3", "incN5", "rwN2", "rwN3", "rwN5", "lastzeroN5", "rwValN2", "rwValN3",
          "rwValN5", "rwValN6", "nwritersValN1", "nwritersValN4", "nwritersValN6", "nwritersValN7",
          "writersOnlyN2", "writersOnlyN3", "fetchAddN2", "fetchAddN3"]:
    CLASS[t] = "GenmcTwinChecks"
for t in ["mrwR4W3", "mrwR5W3", "mrwR6W3", "lockIncN6", "lockIncN7", "lockIncN8"]:
    CLASS[t] = "RevisitTwinChecks"
for t in ["writersOnlyN8", "fetchAddN8"]:
    CLASS[t] = "ProfileTwinChecks"

# The instances of the GenMC side's like-for-like table (plus the three small ones of its region
# table), in the order of that table.
TABLE = ["readersN14", "rwValN5", "rwValN6", "nwritersValN6", "writersOnlyN8", "fetchAddN8",
         "mrwR4W3", "mrwR5W3", "mrwR6W3", "lockIncN6", "lockIncN7", "lockIncN8"]
# Table instances whose events per graph at the table's size are not recorded by a collector run.
NO_EVENTS_RECORD = ["rwValN6", "writersOnlyN8", "fetchAddN8", "mrwR5W3", "mrwR6W3"]
NOISE = ["readersN14", "nwritersValN6", "lockIncN7"]
JFR = ["readersN14", "lockIncN7", "mrwR5W3"]


def job(twin, mode, policy, seed, tag, prof, tree):
    return "\t".join([CLASS[twin], twin, mode, policy, str(seed), tag, prof, tree])


def refs(resources):
    out_off, out_on = [], []
    for f in sorted(os.listdir(resources)):
        m = re.match(r"^([A-Za-z0-9]+?)(?:\.(FIFO|RANDOM|LIFO)-s(\d+))?\.ref$", f)
        if not m:
            continue
        twin, policy, seed = m.group(1), m.group(2), m.group(3)
        if policy is None:
            runs = [("FIFO", 0), ("RANDOM", 1), ("RANDOM", 2), ("RANDOM", 3)]
            on = [("FIFO", 0)]
        else:
            runs = [(policy, int(seed))]
            on = runs
        for p, s in runs:
            out_off.append(job(twin, "collector", p, s, "v1", "off", "src"))
        for p, s in on:
            out_on.append(job(twin, "collector", p, s, "v1", "on", "src"))
    return out_off + out_on


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    phase, resources = sys.argv[1], sys.argv[2]
    lines = []
    if phase == "refs":
        lines = refs(resources)
    elif phase == "events":
        lines = [job(t, "collector", "FIFO", 0, "e1", "off", "src") for t in NO_EVENTS_RECORD]
    elif phase == "noise":
        for k in (1, 2, 3):
            for t in NOISE:
                lines.append(job(t, "plain", "FIFO", 0, "n%d" % k, "off", "base"))
                lines.append(job(t, "plain", "FIFO", 0, "n%d" % k, "off", "src"))
    elif phase.startswith("noise:"):
        k = int(phase.split(":", 1)[1])
        for t in NOISE:
            lines.append(job(t, "plain", "FIFO", 0, "n%d" % k, "off", "base"))
            lines.append(job(t, "plain", "FIFO", 0, "n%d" % k, "off", "src"))
    elif phase.startswith("measure:"):
        k = int(phase.split(":", 1)[1])
        lines.append(job("readersN2", "plain", "FIFO", 0, "w%d" % k, "on", "src"))
        lines.append(job("readersN2", "plain", "FIFO", 0, "w%d" % k, "off", "src"))
        for t in TABLE:
            lines.append(job(t, "plain", "FIFO", 0, "m%d" % k, "on", "src"))
            lines.append(job(t, "plain", "FIFO", 0, "m%d" % k, "off", "src"))
    elif phase == "measure":
        for k in (1, 2, 3):
            for t in TABLE:
                lines.append(job(t, "plain", "FIFO", 0, "m%d" % k, "on", "src"))
                lines.append(job(t, "plain", "FIFO", 0, "m%d" % k, "off", "src"))
    elif phase == "jfr":
        lines = [job(t, "plain", "FIFO", 0, "j1", "jfr", "src") for t in JFR]
    else:
        sys.exit("unknown phase: " + phase)
    sys.stdout.write("".join(l + "\n" for l in lines))


if __name__ == "__main__":
    main()
