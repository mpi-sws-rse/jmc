#!/usr/bin/env python3
"""Table of a stress run (stress-run.sh results.tsv): per program, core setting and side, the
outcome distribution, the launches with the planned result, the reach share, the launches with
program threads alive, the time per launch and the counts of the forbidden log lines.

Usage:
    stress-table.py <results.tsv> [<results.tsv> ...]

Planned result of a launch: every check's RESULT line as listed in PLAN (pass, or a failure whose
exception message contains the given text). Reach of a launch (from the counters of its RESULT
lines):
  programs with threads parked at main's end: parkedAtEnd >= 1 in the first check
  callsInAgainAfterTheMark: attemptsAfterMark = 4 (all four attempts made after the mark)
  mp-random programs: the planned failure (fixed side) or a "Failed to wait for task" line
  trust programs and test methods: no reach indicator ("-")
Threads alive: launches whose THREADS line is missing or names a live program thread.
Log-line columns, in the order of stress-run.sh: no current task, already paused, non existent,
does not exist, exception running the thread, exception in thread, current already paused, failed
wait.
"""
import re
import sys

LIVE = "were still live"
PLAN = {
    "parkedAtReturn,parkedAtReturn": ["pass", "pass"],
    "assertionInIteration5": ["fail java.lang.AssertionError iteration 5"],
    "poolWorkerParkedAtTheReset": ["pass"],
    "poolShutdownNowWithParkedWorker": ["pass"],
    "parkedInsideSynchronizedBlock": ["pass"],
    "callsInAgainAfterTheMark,setsTheMarkThenYields": ["pass", "pass"],
    "trustPoolDebugOn": ["fail Explored an inconsistent execution graph"],
    "trustPoolDebugOff": ["pass"],
    "s1Pool": ["fail " + LIVE],
    "s2Pool": ["fail " + LIVE],
    "mpPool": ["fail " + LIVE],
}
PARKED = {"parkedAtReturn,parkedAtReturn", "assertionInIteration5", "poolWorkerParkedAtTheReset",
          "poolShutdownNowWithParkedWorker", "parkedInsideSynchronizedBlock"}
MP = {"s1Pool", "s2Pool", "mpPool"}


def checks(res):
    """(result text, counter map) of each RESULT line of a launch, in order."""
    out = []
    for part in re.split(r"(?=\b\d+ RESULT )", res):
        if " RESULT " not in part:
            continue
        head, _, tail = part.partition(" | ")
        text = head.split(" RESULT ", 1)[1].strip()
        m = {}
        for kv in tail.split():
            k, _, v = kv.partition("=")
            if v.isdigit():
                m[k] = int(v)
        out.append((text, m))
    return out


def planned(methods, cs):
    plan = PLAN.get(methods)
    if plan is None:
        return None
    if len(cs) != len(plan):
        return False
    for want, (text, _) in zip(plan, cs):
        if want == "pass":
            if text != "pass":
                return False
        else:
            words = want.split(" ", 1)[1]
            if not text.startswith("fail") or words not in text:
                return False
    return True


def reach(methods, cs, logs, ok):
    if methods in PARKED:
        return bool(cs) and cs[0][1].get("parkedAtEnd", 0) >= 1
    if methods.startswith("callsInAgainAfterTheMark"):
        # The counters are a snapshot of the whole JVM taken at each RESULT line.
        return len(cs) == 2 and cs[-1][1].get("attemptsAfterMark", 0) == 4
    if methods in MP:
        return bool(ok) or logs[7] >= 1
    return None


def main():
    rows = {}
    for path in sys.argv[1:]:
        with open(path, encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split("\t")
                if len(p) < 13:
                    continue
                side, st, cls, methods, i, rc, wall, outcome = p[:8]
                logs = [int(x) for x in p[11].split(",")]
                alive = p[12]
                key = (cls.rsplit(".", 1)[-1] + "." + methods, st, side)
                r = rows.setdefault(key, {"n": 0, "out": {}, "plan": 0, "pdef": True, "reach": 0,
                                          "rdef": True, "alive": 0, "wall": [],
                                          "logs": [0] * len(logs)})
                r["n"] += 1
                r["out"][outcome] = r["out"].get(outcome, 0) + 1
                cs = checks(p[10])
                ok = planned(methods, cs)
                if ok is None:
                    r["pdef"] = False
                elif ok and outcome != "hang":
                    r["plan"] += 1
                rc_ = reach(methods, cs, logs, ok)
                if rc_ is None:
                    r["rdef"] = False
                elif rc_:
                    r["reach"] += 1
                if alive != "0":
                    r["alive"] += 1
                r["wall"].append(float(wall))
                r["logs"] = [a + b for a, b in zip(r["logs"], logs)]
    print("| program | setting | side | launches | outcomes | planned | reach | threads alive | "
          "mean wall s | max wall s | log lines (no current task, already paused, non existent, "
          "does not exist, exception running, exception in thread, current paused, failed wait) |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    for key in sorted(rows):
        r = rows[key]
        out = ", ".join("%s %d" % (k, v) for k, v in sorted(r["out"].items()))
        pc = "%d/%d" % (r["plan"], r["n"]) if r["pdef"] else "-"
        rc = "%d/%d (%.0f %%)" % (r["reach"], r["n"], 100.0 * r["reach"] / r["n"]) if r["rdef"] else "-"
        print("| %s | %s | %s | %d | %s | %s | %s | %d | %.2f | %.2f | %s |" % (
            key[0], key[1], key[2], r["n"], out, pc, rc, r["alive"],
            sum(r["wall"]) / len(r["wall"]), max(r["wall"]), ",".join(map(str, r["logs"]))))


if __name__ == "__main__":
    main()
