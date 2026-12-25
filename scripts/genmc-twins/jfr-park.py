#!/usr/bin/env python3
"""Outside check of the hand-off and thread-lifecycle shares from a JFR recording.

Usage:
    jfr print --json --stack-depth 12 --events jdk.ThreadPark,jdk.ThreadStart,jdk.ThreadEnd <file>.jfr \\
        | python3 -I jfr-park.py [--method] > <file>.park.md

Add org.mpi_sws.jmc.OffPath to --events to also print the exit time of the threads that the
reset released: the profiler (on) writes that event when a thread leaves the progress path; for
each such event with resetEnded true, the exit time is the thread's jdk.ThreadEnd minus the event.

With --method a park site is the class and the method of the first org.mpi_sws.jmc frame
(Class.method), so that two park sites in one class (a queue's take and its put) are apart.

The recording must have jdk.ThreadPark with threshold 0 (every park recorded) and stack traces.
`jfr print` keeps 5 frames by default; the JMC frame of a park is at depth 8-9, hence
--stack-depth 12.
The JSON is read line by line (one field per line, as `jfr print --json` writes it), so the whole
document is never held in memory.

Threads: a thread counts as a JMC thread if one of its parks has a frame of org.mpi_sws.jmc in its
stack. A park site is named by the class of the first org.mpi_sws.jmc frame on the stack
(Thread.join waits on a monitor and is not a park).

Printed:
  - per park site: number of parks and total parked time;
  - thread starts and ends;
  - the JMC window: from the first to the last park start of a JMC thread;
  - all-parked time: time inside the window during which every live JMC thread is parked, where a
    thread is live from its first to its last park event. Meant as an outside view of the hand-off
    time of the region profiler (a hand-off's sender still runs between enabling and parking, and its
    receiver counts as parked until its park returns); the liveness rule is an approximation, and a
    thread outside its park interval counts as running.
"""
import re
import sys
from datetime import datetime


def ts(s):
    # 2026-11-21T13:41:39.594123456+01:00 -> nanoseconds since the epoch
    m = re.match(r"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(?:\.(\d+))?([+-]\d\d:\d\d|Z)", s)
    base = datetime.fromisoformat(m.group(1) + (m.group(3) if m.group(3) != "Z" else "+00:00"))
    frac = (m.group(2) or "0").ljust(9, "0")[:9]
    return int(base.timestamp()) * 1_000_000_000 + int(frac)


def dur(s):
    # PT0.000012345S, PT1M2.5S, PT0S
    m = re.match(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:([0-9.]+)S)?", s)
    h, mi, se = m.group(1), m.group(2), m.group(3)
    total = (int(h or 0) * 3600 + int(mi or 0) * 60) * 1_000_000_000
    if se:
        a, _, b = se.partition(".")
        total += int(a) * 1_000_000_000 + int((b or "0").ljust(9, "0")[:9])
    return total


def main():
    by_method = "--method" in sys.argv[1:]
    events = []  # (type, start, duration, thread, site, jmc)
    cur = None
    in_stack = False
    depth = 0         # brace depth before the current line
    method_depth = -1  # depth of the fields of the current frame's method object
    want_method = False
    for line in sys.stdin:
        s = line.strip().replace("\\/", "/")
        d0 = depth
        depth += s.count("{") - s.count("}")
        if s.startswith('"type": "jdk.') or s.startswith('"type": "org.mpi_sws.jmc.'):
            if cur:
                events.append(cur)
            cur = {"type": s.split('"')[3], "start": None, "dur": 0, "thread": None,
                   "site": None, "jmc": False, "thread_next": False}
            in_stack = False
            want_method = False
            continue
        if cur is None:
            continue
        if s.startswith('"startTime"') and cur["start"] is None:
            cur["start"] = ts(s.split('"')[3])
        elif s.startswith('"resetEnded"'):
            cur["reset"] = s.split(":")[1].strip().rstrip(",") == "true"
        elif s.startswith('"duration"') and cur["type"] == "jdk.ThreadPark":
            cur["dur"] = dur(s.split('"')[3])
        elif s.startswith('"eventThread"'):
            cur["thread_next"] = True
        elif s.startswith('"javaThreadId"') and cur["thread_next"] and cur["thread"] is None:
            cur["thread"] = int(re.sub(r"[^0-9]", "", s.split(":")[1]))
            cur["thread_next"] = False
        elif s.startswith('"stackTrace"'):
            in_stack = True
        elif in_stack and s.startswith('"method"'):
            method_depth = d0 + 1
        elif in_stack and want_method and s.startswith('"name"') and d0 == method_depth:
            cur["site"] += "." + s.split('"')[3]
            want_method = False
        elif in_stack and s.startswith('"name": "org/mpi_sws/jmc/') and d0 == method_depth + 1:
            cur["jmc"] = True
            if cur["site"] is None:
                cur["site"] = s.split('"')[3].replace("/", ".")
                want_method = by_method
    if cur:
        events.append(cur)

    parks = [e for e in events if e["type"] == "jdk.ThreadPark" and e["start"] is not None]
    jmc_threads = {e["thread"] for e in parks if e["jmc"]}
    sites = {}
    for e in parks:
        if e["thread"] not in jmc_threads:
            continue
        k = e["site"] or "-"
        n, t = sites.get(k, (0, 0))
        sites[k] = (n + 1, t + e["dur"])
    print("| park site (first JMC frame) | parks | parked s |")
    print("|---|---|---|")
    for k, (n, t) in sorted(sites.items(), key=lambda x: -x[1][0]):
        print("| %s | %d | %.3f |" % (k, n, t / 1e9))
    starts = sum(1 for e in events if e["type"] == "jdk.ThreadStart")
    ends = sum(1 for e in events if e["type"] == "jdk.ThreadEnd")
    offs = [e for e in events if e["type"] == "org.mpi_sws.jmc.OffPath" and e["start"] is not None]
    if offs:
        end_at = {e["thread"]: e["start"] for e in events if e["type"] == "jdk.ThreadEnd"}
        released = [e for e in offs if e.get("reset")]
        exits = [end_at[e["thread"]] - e["start"] for e in released if e["thread"] in end_at]
        print("\nOffPath events %d (reset-ended %d, leftover entries %d); reset-ended with a ThreadEnd %d"
              % (len(offs), len(released), len(offs) - len(released), len(exits)))
        if exits:
            print("exit time after the release: total %.3f s, mean %.1f us, max %.1f us"
                  % (sum(exits) / 1e9, sum(exits) / len(exits) / 1e3, max(exits) / 1e3))
    jp = [e for e in parks if e["thread"] in jmc_threads]
    print("\nJMC threads %d; thread starts %d, ends %d (all threads of the JVM); JMC parks %d"
          % (len(jmc_threads), starts, ends, len(jp)))
    if not jp:
        return
    first, last = {}, {}
    for e in jp:
        th = e["thread"]
        first[th] = min(first.get(th, e["start"]), e["start"])
        last[th] = max(last.get(th, e["start"] + e["dur"]), e["start"] + e["dur"])
    w0 = min(first.values())
    w1 = max(last.values())
    pts = []
    for th in jmc_threads:
        pts.append((first[th], 0, +1))   # becomes live
        pts.append((last[th], 3, -1))    # ends being live
    for e in jp:
        pts.append((e["start"], 1, -2))  # running -> parked (live - parked counts running)
        pts.append((e["start"] + e["dur"], 2, +2))
    pts.sort()
    live = parked = 0
    prev = w0
    allparked = 0
    for t, kind, d in pts:
        if live > 0 and parked >= live and t > prev:
            allparked += t - prev
        prev = t
        if kind in (0, 3):
            live += d
        else:
            parked += 1 if d == -2 else -1
    print("JMC window %.3f s; all-parked time %.3f s (%.1f %% of the window)"
          % ((w1 - w0) / 1e9, allparked / 1e9, 100.0 * allparked / (w1 - w0)))


if __name__ == "__main__":
    main()
