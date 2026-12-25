#!/usr/bin/env python3
"""Compares decision-sequence records (DecisionSequenceChecks, written by decision-run.sh).

Usage:
    decision-compare.py <dir-A> <tag-A> <dir-B> <tag-B> [--expect <n>] [--invariants <prefix>]...
                        [--require <prefix> <kind>]...

Records are <name>.<tag>.dec with a result line in <name>.<tag>.result. The names are the union of
the names present in either directory. For each name both records and both result lines must
exist; the records are compared line by line (iteration marks, events, nextTask results) and the
result lines must be equal. A name starting with an --invariants prefix (a program that is not
reproducible for a fixed seed) is not compared line by line; instead each of its two records must
satisfy, on its own: no exception lines (NX, EX); the iteration marks come in pairs "I n" ... "R n"
with n = 0, 1, 2, ... and nothing outside a pair; every "N block-execution" is the last N line of
its iteration; the result line is "ok" with blocked=0. A name starting with a --require prefix must
have the given nextTask result kind (value, task, block-task, block-execution, null, end) in both
records, and both result lines must start with "ok " and carry no time-out message.

Printed per name: the verdict, the number of lines, both result lines, and the nextTask result
kinds that occur (task with a value, task without a value, block-task, block-execution, end, null,
exceptions). The exit status is 1 when any name differs, is missing, fails its invariants, when no
record is found, when a --require or --invariants prefix matches no record, or when --expect is given
and the number of names differs from it.
"""
import os
import sys


def kinds(lines):
    out = set()
    for ln in lines:
        p = ln.split(" ")
        if p[0] == "N":
            if p[1] == "task":
                out.add("value" if len(p) > 3 and p[3] != "-" else "task")
            else:
                out.add(p[1])
        elif p[0] in ("NX", "EX"):
            out.add(p[0] + ":" + p[1])
    return sorted(out)


def read(path):
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as f:
        return f.read().splitlines()


def invariants(lines, result):
    """The list of violated invariants of one record (empty when it satisfies all)."""
    bad = []
    expect = 0
    inside = False
    last_n = None
    for k, ln in enumerate(lines, 1):
        p = ln.split(" ")
        if p[0] in ("NX", "EX"):
            bad.append("exception line %d" % k)
        elif p[0] == "I":
            if inside or p[1] != str(expect):
                bad.append("iteration mark %r at line %d" % (ln, k))
            inside = True
            last_n = None
        elif p[0] == "R":
            if not inside or p[1] != str(expect):
                bad.append("reset mark %r at line %d" % (ln, k))
            inside = False
            expect += 1
        else:
            if not inside:
                bad.append("line %d outside an iteration" % k)
            if p[0] == "N":
                if last_n is not None and last_n[0] == "block-execution":
                    bad.append("N line after block-execution at line %d" % k)
                last_n = (p[1], k)
    if inside:
        bad.append("last iteration without reset mark")
    if not result or not result[0].startswith("ok ") or " blocked=0 " not in result[0] + " ":
        bad.append("result %r" % (result[0] if result else None))
    return bad


def main():
    args = sys.argv[1:]
    expect = None
    prefixes = []
    while "--expect" in args:
        i = args.index("--expect")
        expect = int(args[i + 1])
        del args[i:i + 2]
    required = []
    while "--require" in args:
        i = args.index("--require")
        required.append((args[i + 1], args[i + 2]))
        del args[i:i + 3]
    while "--invariants" in args:
        i = args.index("--invariants")
        prefixes.append(args[i + 1])
        del args[i:i + 2]
    da, ta, db, tb = args
    bad = 0

    def names(d, t):
        suf = "." + t + ".dec"
        return {f[:-len(suf)] for f in os.listdir(d) if f.endswith(suf)} if os.path.isdir(d) else set()

    allnames = sorted(names(da, ta) | names(db, tb))
    print("record\tverdict\tlines\tresult_A\tresult_B\tkinds")
    for n in allnames:
        a = read(os.path.join(da, "%s.%s.dec" % (n, ta)))
        b = read(os.path.join(db, "%s.%s.dec" % (n, tb)))
        ra = read(os.path.join(da, "%s.%s.result" % (n, ta)))
        rb = read(os.path.join(db, "%s.%s.result" % (n, tb)))
        if a is None or b is None or ra is None or rb is None:
            verdict = "MISSING " + ",".join(x for x, v in (("A", a), ("B", b), ("result A", ra),
                                                           ("result B", rb)) if v is None)
        elif any(n.startswith(p) for p in prefixes):
            ia, ib = invariants(a, ra), invariants(b, rb)
            verdict = "invariants hold" if not ia and not ib else "INVARIANTS A %s B %s" % (ia, ib)
        elif a == b and ra == rb:
            verdict = "equal"
        elif a == b:
            verdict = "RESULT DIFFERS"
        else:
            i = next((k for k in range(min(len(a), len(b))) if a[k] != b[k]), min(len(a), len(b)))
            verdict = "DIFFER at line %d: %r vs %r" % (i + 1, a[i] if i < len(a) else "<end>",
                                                     b[i] if i < len(b) else "<end>")
        if a is not None and b is not None and ra and rb:
            for pre, kind in required:
                if not n.startswith(pre):
                    continue
                miss = [x for x, rec in (("A", a), ("B", b)) if kind not in kinds(rec)]
                if miss:
                    verdict += "; REQUIRED KIND %s ABSENT in %s" % (kind, ",".join(miss))
                for x, res in (("A", ra[0]), ("B", rb[0])):
                    if not res.startswith("ok ") or "timeout" in res.lower():
                        verdict += "; RESULT %s NOT A CLEAN END: %r" % (x, res)
        if verdict not in ("equal", "invariants hold"):
            bad += 1
        print("%s\t%s\t%s/%s\t%s\t%s\t%s" % (
            n, verdict, len(a) if a is not None else "-", len(b) if b is not None else "-",
            ra[0] if ra else "-", rb[0] if rb else "-", ",".join(kinds(a or []))))
    for pre, kind in required:
        if not any(n.startswith(pre) for n in allnames):
            print("# --require %s %s matches no record" % (pre, kind))
            bad += 1
    for pre in prefixes:
        if not any(n.startswith(pre) for n in allnames):
            print("# --invariants %s matches no record" % pre)
            bad += 1
    print("# records %d, differ, missing or failing %d" % (len(allnames), bad))
    if not allnames or bad or (expect is not None and expect != len(allnames)):
        sys.exit(1)


if __name__ == "__main__":
    main()
