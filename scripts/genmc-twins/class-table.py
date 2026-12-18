#!/usr/bin/env python3
"""Comparison of whole-class runs (class-run.sh) of two sides, per method.

Usage:
    class-table.py <out-dir> <base-side> <after-side> [<single-runs.tsv>]

<single-runs.tsv> (optional): "<Class.method>\t<result>" from the one-method-per-invocation runs
of the Base side (result PASS or anything else); a method passing there counts as passing at the
Base as well.

Per class: the repetitions of each side, whether each finished (Gradle ended before the limit), and
whether the method order was the same in every repetition of both sides. Per method: the results of
each repetition (S success, F failure, K skipped, - missing). Listed:
  STOP      passing at the Base (single run, or every Base repetition) and failing, missing, or in a
            class that reached the limit, in any after repetition;
  VARIES    different results among the Base repetitions;
  FIXED     failing in every Base repetition and passing in every after repetition;
  NOT-COMPARED (per class) a class that did not finish in every Base repetition.
"""
import collections
import os
import re
import sys

RES = re.compile(r"^CLASSRUN RESULT (\S+) (SUCCESS|FAILURE|SKIPPED) (\d+)")
ORD = re.compile(r"^CLASSRUN ORDER (\S+)")
SHORT = {"SUCCESS": "S", "FAILURE": "F", "SKIPPED": "K"}


def main():
    out, base, after = sys.argv[1:4]
    single = {}
    if len(sys.argv) > 4:
        with open(sys.argv[4], encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split("\t")
                if len(p) >= 2:
                    single[p[0]] = p[1]
    runs = collections.defaultdict(dict)  # (cls) -> {(side, rep): (outcome, results, order)}
    with open(os.path.join(out, "results.tsv"), encoding="utf-8") as f:
        for line in f:
            side, module, cls, rep, ec, wall, outcome = line.rstrip("\n").split("\t")[:7]
            if side not in (base, after):
                continue
            results, order = {}, []
            log = os.path.join(out, "logs", "%s.%s.r%s.log" % (side, cls, rep))
            if os.path.exists(log):
                with open(log, encoding="utf-8", errors="replace") as g:
                    for l in g:
                        m = RES.match(l)
                        if m:
                            results[m.group(1)] = SHORT[m.group(2)]
                        m = ORD.match(l)
                        if m:
                            order.append(m.group(1))
            runs[cls][(side, rep)] = (outcome, results, order)
    stops, varies, fixed, notcmp = [], [], [], []
    print("| class | Base runs (outcome) | after runs (outcome) | same order |")
    print("|---|---|---|---|")
    for cls in sorted(runs):
        r = runs[cls]
        b = sorted(k for k in r if k[0] == base)
        a = sorted(k for k in r if k[0] == after)
        orders = {tuple(v[2]) for v in r.values() if v[0] != "limit"}
        print("| %s | %s | %s | %s |" % (cls, " ".join(r[k][0] for k in b),
                                         " ".join(r[k][0] for k in a),
                                         "yes" if len(orders) <= 1 else "no (%d orders)" % len(orders)))
        if any(r[k][0] == "limit" for k in b) or not b:
            notcmp.append(cls)
        methods = set()
        for v in r.values():
            methods.update(v[1])
        for m in sorted(methods):
            bres = [r[k][1].get(m, "-") for k in b]
            ares = [r[k][1].get(m, "-") if r[k][0] != "limit" else "L" for k in a]
            row = "%s base=%s after=%s" % (m, "".join(bres), "".join(ares))
            passing = single.get(m) == "PASS" or (bres and all(x == "S" for x in bres))
            if passing and any(x != "S" for x in ares):
                stops.append(row)
            if len(set(bres)) > 1:
                varies.append(row)
            if bres and all(x == "F" for x in bres) and ares and all(x == "S" for x in ares):
                fixed.append(row)
    for name, rows in (("STOP", stops), ("VARIES", varies), ("FIXED", fixed),
                       ("NOT-COMPARED", notcmp)):
        print()
        print("%s: %d" % (name, len(rows)))
        for x in rows:
            print("  " + x)


if __name__ == "__main__":
    main()
