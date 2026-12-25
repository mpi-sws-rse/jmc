#!/usr/bin/env python3
"""Compares collector runs of region-jrun.sh with the committed reference files of the twins.

Usage:
    region-refcheck.py <run-dir> <resources-dir>

For every reference file <twin>.ref or <twin>.<policy>-s<seed>.ref in <resources-dir> and every
collector record of that twin and policy/seed in <run-dir>/rec/<twin>/ (any profiler setting and
tag), prints one row: reference, record, the compared fields and "same" or "DIFFERS".

Compared:
  - a reference with a set_hash line (the run completed): the record's outcome is ok and its
    complete, blocked, distinct, duplicates and set_hash equal the reference's;
  - a reference whose outcome is a crash: the record's outcome is crash, and the innermost
    exception (class and message) and the method of the first trust frame equal the reference's
    (the line number of the frame is not compared: the instrumentation moves lines). When the
    record's exception chain carries no stack (crash_frame "-"), the frame is the first
    trust-package frame in logs/<twin>.<policy>-s<seed>-collector-<tag>.log, as twin-table.py does.
A reference without a record is listed as "no run".
"""
import os
import re
import sys


def read_kv(path):
    d = {}
    with open(path) as f:
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#") or "\t" not in line:
                continue
            k, v = line.split("\t", 1)
            d.setdefault(k, v)
    return d


def policies(ref_name, kv):
    m = re.match(r"^(.+?)\.(FIFO|RANDOM|LIFO)-s(\d+)\.ref$", ref_name)
    if m:
        return m.group(1), [(m.group(2), m.group(3))]
    twin = ref_name[:-len(".ref")]
    out = []
    for p in kv.get("policies", "").split(","):
        p = p.strip()
        if p == "FIFO":
            out.append(("FIFO", "0"))
        else:
            m = re.match(r"RANDOM seed (\d+)", p)
            if m:
                out.append(("RANDOM", m.group(1)))
    return twin, out


def crash_key(outcome):
    # "crash (Class.method(File.java:N); Exception: message)" -> (Class.method, Exception: message)
    m = re.match(r"^crash \((.+?)\(.*?\); (.*)\)$", outcome)
    return (m.group(1), m.group(2)) if m else None


def rec_crash_key(rec, log):
    frame = rec.get("crash_frame", "-")
    if frame == "-" and os.path.exists(log):
        with open(log, errors="replace") as f:
            m = re.search(r"at org\.mpi_sws\.jmc\.strategies\.trust\.([A-Za-z0-9_$]+\.[^(\s]+)\(",
                          f.read())
        if m:
            frame = m.group(1) + "("
    meth = frame.split("(")[0] if frame != "-" else "-"
    inner = rec.get("crash", "").split(" <- ")[-1]
    return (meth, inner)


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    run, res = sys.argv[1], sys.argv[2]
    print("| reference | record | compared | result |")
    print("|---|---|---|---|")
    n_same = n_diff = n_none = 0
    for f in sorted(os.listdir(res)):
        if not f.endswith(".ref"):
            continue
        ref = read_kv(os.path.join(res, f))
        twin, pols = policies(f, ref)
        recdir = os.path.join(run, "rec", twin)
        found = False
        for pol, seed in pols:
            prefix = "%s-s%s-collector-" % (pol, seed)
            if not os.path.isdir(recdir):
                continue
            for r in sorted(os.listdir(recdir)):
                if not (r.startswith(prefix) and r.endswith(".rec")):
                    continue
                found = True
                rec = read_kv(os.path.join(recdir, r))
                if "set_hash" in ref:
                    keys = ["complete", "blocked", "distinct", "duplicates", "set_hash"]
                    ok = rec.get("outcome") == "ok" and all(rec.get(k) == ref.get(k) for k in keys)
                    what = "outcome=%s; %s" % (rec.get("outcome"), "; ".join(
                        "%s %s/%s" % (k, rec.get(k, "-")[:12], ref.get(k, "-")[:12]) for k in keys))
                else:
                    want = crash_key(ref.get("outcome", ""))
                    log = os.path.join(run, "logs", "%s.%s.log" % (twin, r[:-len(".rec")]))
                    got = rec_crash_key(rec, log) if rec.get("outcome") == "crash" else None
                    ok = want is not None and got == want
                    what = "crash %s / reference %s" % (got, want)
                n_same += ok
                n_diff += not ok
                print("| %s | %s/%s | %s | %s |" % (f, twin, r, what, "same" if ok else "DIFFERS"))
        if not found:
            n_none += 1
            print("| %s | - | - | no run |" % f)
    print("\nsame %d, differs %d, references without a run %d" % (n_same, n_diff, n_none))


if __name__ == "__main__":
    main()
