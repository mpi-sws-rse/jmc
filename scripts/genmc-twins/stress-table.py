#!/usr/bin/env python3
"""Table of a stress run (stress-run.sh results.tsv): per program, core setting and side, the
outcome distribution, the launches with the planned result, the reach share, the launches with
program threads alive, the time per launch and the counts of the forbidden log lines.

Usage:
    stress-table.py [--lines leftover|step|all] <results.tsv> [<results.tsv> ...]

--lines names the log-line set of the run (stress-run.sh LINESET; default leftover).

Planned result of a launch: every check's RESULT line as listed in PLAN (pass, or a failure whose
exception message contains the given text). Reach of a launch (from the counters of its RESULT
lines):
  programs with threads parked at main's end: parkedAtEnd >= 1 in the first check
  callsInAgainAfterTheMark: parkedAtEnd >= 1 in check 1; check 2 is refused, because the thread goes on.
    The thread waits 30 s for a mark that is never set, so it is expected among the threads alive at the end
  mp-random programs: the planned failure (fixed side) or a "Failed to wait for task" line
  mainReturns*/trustMainReturns* (k = 1, 2, 4 workers): parkedAtEnd = k and leftoverWake = k (every
    parked worker, released by the tear-down, left at the task manager's check under its lock)
  mainAssertFailsWithParkedThreads: parkedAtEnd = 2, leftoverWake = 2, fail AssertionError
  failingIterationThenTearDown: parkedAtEnd = 2 and the check fails
  executorShutdownWithParkedWorker: parkedAtShutdown >= 1 and a "Failed to wait for task" line
  programInterruptsParkedTask: parkedAtInterrupt >= 1, and a "Failed to wait for task" line or
    leftoverWake >= 1 (the parked worker left its wait as a leftover); planned is the refusal of the
    interrupt, once in main (refusedInMain = 1), with the worker not interrupted (no workerInterrupted)
  mainReturnsLingering twice in one JVM: parkedAtEnd >= 1 in check 1, leftoverWake >= 1, and leftoverWakeInLaterCheck = 0
    in check 2 (it waits for the worker of check 1, which never reaches the task manager's check while its
    main runs)
  LeftoverQueuedOnLockStress.run (the lock program): queuedAtAdvance >= 1 (a worker was queued on the
    held scheduling step when the generation advanced); the planned result is pass with no
    secondSteppedAfterAdvance counter (a step of the queued worker after the advance is a failure)
  trust programs and test methods: no reach indicator ("-")
Threads alive: launches whose THREADS line is missing or names a live program thread; "-" for a
runner that prints no THREADS line (every launch "-").
Log-line columns, in the order of stress-run.sh. Set "leftover": no current task, already paused,
non existent, does not exist, exception running the thread, exception in thread, current already
paused, failed wait. Set "step": no task, failed wait, completed 0, lock not acquired (shut-down
bound expired), re-entry skipped, scheduler-thread failure, step failure, shut-down wait. Set "all":
the eight of "leftover", then those of "step" without its failed wait.

Excluded "no task" lines: in executorShutdownWithParkedWorker only (the end of the
iteration interrupts a parked managed worker, and the worker's own end step can find no task), a launch's
"no task" lines are left out of the column, and the launch is counted in "no task excluded" and listed
below the table with its out.txt, only if all hold: the outcome is pass and not a hang; the scheduler-thread
failure and step failure columns are 0 (no failure flag); the expiry column is 0 (the shut-down wait stayed
within its bound); and in its out.txt (runs/<side>/<setting>/<methods>/<i>/ next to results.tsv) every line
holding "No task to schedule." has a [thread] field and is matched to an earlier, not yet matched "Failed to wait
for task" line of the same thread (one "no task" line per "failed wait" line), and the number of matched lines
equals the launch's "no task" count. Any other launch keeps its lines in the column. Needs --lines step or all.
"""
import os
import re
import sys

LIVE = "were still live"
REFUSED = "org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException not supported: java.lang.Thread.interrupt()"
STILL_RUNS = "still runs after the time limit"
PLAN = {
    "parkedAtReturn,parkedAtReturn": ["pass", "pass"],
    "assertionInIteration5": ["fail java.lang.AssertionError iteration 5"],
    "poolWorkerParkedAtTheReset": ["pass"],
    "poolShutdownNowWithParkedWorker": ["pass"],
    "parkedInsideSynchronizedBlock": ["pass"],
    "callsInAgainAfterTheMark,setsTheMarkThenYields": ["pass", "fail " + STILL_RUNS],
    "trustPoolDebugOn": ["pass"],
    "trustPoolDebugOff": ["pass"],
    "s1Pool": ["fail " + LIVE],
    "s2Pool": ["fail " + LIVE],
    "mpPool": ["fail " + LIVE],
    "programInterruptsParkedTask": ["fail " + REFUSED],
}
PARKED = {"parkedAtReturn,parkedAtReturn", "assertionInIteration5", "poolWorkerParkedAtTheReset",
          "poolShutdownNowWithParkedWorker", "parkedInsideSynchronizedBlock"}
MP = {"s1Pool", "s2Pool", "mpPool"}
K = {"mainReturnsWithParkedThread": 1, "mainReturnsWithTwoParkedThreads": 2,
     "mainReturnsWithFourParkedThreads": 4, "trustMainReturnsWithParkedThread": 1,
     "trustMainReturnsWithTwoParkedThreads": 2, "trustMainReturnsWithFourParkedThreads": 4}
HEADERS = {
    "leftover": "no current task, already paused, non existent, does not exist, exception running, "
                "exception in thread, current paused, failed wait",
    "step": "no task, failed wait, completed 0, expiry, re-entry, scheduler-thread failure, failure, "
            "shut-down wait",
}
HEADERS["all"] = HEADERS["leftover"] + ", no task, completed 0, expiry, re-entry, scheduler-thread failure, " \
    "failure, shut-down wait"
FAILED_WAIT = {"leftover": 7, "step": 1, "all": 7}
# column indexes of: no task, expiry, scheduler-thread failure, step failure
STEP_COLS = {"step": (0, 3, 5, 6), "all": (8, 10, 12, 13)}
INTERRUPTING = {"executorShutdownWithParkedWorker"}
THREAD = re.compile(r"\[([^\]]+)\]")


def own_thread_no_task(out, count):
    """True if every line holding "No task to schedule." has a [thread] field and is matched to an earlier,
    not yet matched "Failed to wait for task" line of the same thread, and the number of matched lines equals
    count (the launch's "no task" count)."""
    try:
        with open(out, encoding="utf-8", errors="replace") as f:
            text = f.read().splitlines()
    except OSError:
        return False
    waits, matched = {}, 0
    for line in text:
        if "No task to schedule." in line:
            m = THREAD.search(line)
            if not m or waits.get(m.group(1), 0) == 0:
                return False
            waits[m.group(1)] -= 1
            matched += 1
        elif "Failed to wait for task" in line:
            m = THREAD.search(line)
            if m:
                waits[m.group(1)] = waits.get(m.group(1), 0) + 1
    return matched > 0 and matched == count


def excluded(methods, lines, logs, outcome, out):
    if methods not in INTERRUPTING or lines not in STEP_COLS:
        return False
    nt, exp, stf, sf = STEP_COLS[lines]
    return (logs[nt] > 0 and outcome == "pass" and logs[exp] == 0 and logs[stf] == 0 and logs[sf] == 0
            and own_thread_no_task(out, logs[nt]))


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


LOCK = "LeftoverQueuedOnLockStress.run"


def planned(prog, methods, cs):
    if prog == LOCK:
        return len(cs) == 1 and cs[0][0] == "pass" and cs[0][1].get("secondSteppedAfterAdvance", 0) == 0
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
    if methods == "programInterruptsParkedTask":
        c = cs[0][1]
        return c.get("refusedInMain", 0) == 1 and c.get("workerInterrupted", 0) == 0
    return True


def reach(prog, methods, cs, logs, ok, outcome, fw):
    c = cs[-1][1] if cs else {}
    if prog == LOCK:
        return c.get("queuedAtAdvance", 0) >= 1
    if methods == "mainReturnsLingering,mainReturnsLingering":
        return (len(cs) >= 2 and cs[0][1].get("parkedAtEnd", 0) >= 1
                and c.get("leftoverWake", 0) >= 1 and c.get("leftoverWakeInLaterCheck", 0) == 0)
    if methods in K:
        return c.get("parkedAtEnd", 0) == K[methods] and c.get("leftoverWake", 0) == K[methods]
    if methods == "mainAssertFailsWithParkedThreads":
        return (c.get("parkedAtEnd", 0) == 2 and c.get("leftoverWake", 0) == 2
                and outcome == "fail:java.lang.AssertionError")
    if methods == "failingIterationThenTearDown":
        return c.get("parkedAtEnd", 0) == 2 and outcome.startswith("fail")
    if methods == "executorShutdownWithParkedWorker":
        return c.get("parkedAtShutdown", 0) >= 1 and logs[fw] >= 1
    if methods == "programInterruptsParkedTask":
        return c.get("parkedAtInterrupt", 0) >= 1 and (logs[fw] >= 1 or c.get("leftoverWake", 0) >= 1)
    if methods in PARKED:
        return bool(cs) and cs[0][1].get("parkedAtEnd", 0) >= 1
    if methods.startswith("callsInAgainAfterTheMark"):
        return len(cs) == 2 and cs[0][1].get("parkedAtEnd", 0) >= 1
    if methods in MP:
        return bool(ok) or logs[fw] >= 1
    return None


def main():
    args = sys.argv[1:]
    lines = "leftover"
    if args[:1] == ["--lines"]:
        lines = args[1]
        args = args[2:]
    if lines not in HEADERS:
        sys.exit("--lines must be leftover, step or all")
    fw = FAILED_WAIT[lines]
    rows = {}
    excl = []
    for path in args:
        with open(path, encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split("\t")
                if len(p) < 13:
                    continue
                side, st, cls, methods, i, rc, wall, outcome = p[:8]
                logs = [int(x) for x in p[11].split(",")]
                alive = p[12]
                prog = cls.rsplit(".", 1)[-1] + "." + methods
                key = (prog, st, side)
                r = rows.setdefault(key, {"n": 0, "out": {}, "plan": 0, "pdef": True, "reach": 0,
                                          "rdef": True, "alive": 0, "adef": False, "wall": [],
                                          "logs": [0] * len(logs), "excl": 0})
                out_txt = os.path.join(os.path.dirname(path), "runs", side, st, methods, i, "out.txt")
                if excluded(methods, lines, logs, outcome, out_txt):
                    r["excl"] += 1
                    excl.append("%s %s %s #%s: %d line(s), %s" % (prog, st, side, i,
                                                                  logs[STEP_COLS[lines][0]], out_txt))
                    logs = list(logs)
                    logs[STEP_COLS[lines][0]] = 0
                r["n"] += 1
                r["out"][outcome] = r["out"].get(outcome, 0) + 1
                cs = checks(p[10])
                ok = planned(prog, methods, cs)
                if ok is None:
                    r["pdef"] = False
                elif ok and outcome != "hang":
                    r["plan"] += 1
                rc_ = reach(prog, methods, cs, logs, ok, outcome, fw)
                if rc_ is None:
                    r["rdef"] = False
                elif rc_:
                    r["reach"] += 1
                if alive != "-":
                    r["adef"] = True
                if alive not in ("0", "-"):
                    r["alive"] += 1
                r["wall"].append(float(wall))
                r["logs"] = [a + b for a, b in zip(r["logs"], logs)]
    print("| program | setting | side | launches | outcomes | planned | reach | threads alive | "
          "mean wall s | max wall s | log lines (" + HEADERS[lines] + ") | no task excluded |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for key in sorted(rows):
        r = rows[key]
        out = ", ".join("%s %d" % (k, v) for k, v in sorted(r["out"].items()))
        pc = "%d/%d" % (r["plan"], r["n"]) if r["pdef"] else "-"
        rc = "%d/%d (%.0f %%)" % (r["reach"], r["n"], 100.0 * r["reach"] / r["n"]) if r["rdef"] else "-"
        al = str(r["alive"]) if r["adef"] else "-"
        ex = str(r["excl"]) if key[0].split(".", 1)[1] in INTERRUPTING and lines in STEP_COLS else "-"
        print("| %s | %s | %s | %d | %s | %s | %s | %s | %.2f | %.2f | %s | %s |" % (
            key[0], key[1], key[2], r["n"], out, pc, rc, al,
            sum(r["wall"]) / len(r["wall"]), max(r["wall"]), ",".join(map(str, r["logs"])), ex))
    if excl:
        print()
        print("Launches whose \"no task\" lines are excluded:")
        for e in excl:
            print("- " + e)


if __name__ == "__main__":
    main()
