#!/usr/bin/env python3
"""Compares the twin-check records of two builds (a base build and a changed build).

Usage:
    twin-compare.py <base-run-dir> <after-run-dir> [--tags r1,r2 | --planned <jobs-file>]

Both directories are output directories of twin-run.sh or revisit-jrun.sh (rec/<twin>/...rec,
.digests, jobs.tsv, logs/). The outcome of a job is computed as twin-table.py computes it (the
cross-policy "set differs" part left out, since it compares several runs). For every row (twin,
mode, policy, seed) present at either side and every tag:

  - base_repeat: whether the base runs of all tags agree (outcome, complete and blocked count,
    and for collector runs the digest-set hash, duplicates and findings);
  - outcome: every after run has the outcome of the base runs; when the base runs disagree, the
    after outcome must be one of theirs;
  - counts: for ok runs, complete and blocked as at the base; for crash runs, complete as at the
    base where the base runs agree on it (else not compared);
  - digests: for ok collector runs, the digest file (sorted "digest occurrences" lines) and its
    hash are identical to the base's; a missing digest file is a difference;
  - every requested tag must exist at both sides (else "missing <tag>"); with --planned, the rows
    and their tags are those of a jobs file ("<twin>\t<mode>\t<policy>\t<seed>\t<tag>" in its first
    five columns, as twin-run.sh's jobs.in and both runners' jobs.tsv), so a tag never planned for a
    row is not required;
  - time limit (one-sided): a row cut by the checker's limit at the Base is reported "CUT AT BASE"
    (it is decided by a rerun of both sides at a longer limit), provided every after run is
    "agrees" or cut again, with a count at least the Base's count at the cut and at most the
    expected count; an after run that crashes, fails or has no record is a difference; a row
    complete at the Base and cut after is a difference. The count rule compares two time-cut
    counts, so a slower correct after run is a difference here; the longer-limit pair decides.

Printed: one tab-separated row per row and verdict (same | CUT AT BASE | DIFF: <what>), then a
summary; the exit status is 1 when any row differs or there are no records.
"""
import importlib.util
import os
import sys


def table_module():
    here = os.path.dirname(os.path.abspath(__file__))
    spec = importlib.util.spec_from_file_location("twin_table", os.path.join(here, "twin-table.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def digests(rec):
    path = rec["_base"] + ".digests"
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as f:
        return sorted(line.rstrip("\n") for line in f if line.strip())


def main():
    args = sys.argv[1:]
    tags = ["r1", "r2"]
    if "--tags" in args:
        i = args.index("--tags")
        tags = args[i + 1].split(",")
        del args[i:i + 2]
    planned = None
    if "--planned" in args:
        i = args.index("--planned")
        planned = {}
        with open(args[i + 1], encoding="utf-8") as f:
            for line in f:
                q = line.rstrip("\n").split("\t")
                if len(q) >= 5:
                    planned.setdefault(tuple(q[:4]), []).append(q[4])
        del args[i:i + 2]
    base_dir, after_dir = args
    tt = table_module()
    bj, br = tt.load(base_dir)
    aj, ar = tt.load(after_dir)
    rows = sorted({k[:4] for k in list(br) + list(ar) + list(bj) + list(aj)})
    if planned is not None:
        rows = sorted(set(rows) | set(planned))
    if not rows:
        print("# no records")
        sys.exit(1)
    count = {"same": 0, "cut": 0, "diff": 0}
    print("twin\tmode\tpolicy\tseed\tbase_outcomes\tafter_outcomes\tbase_repeat\tverdict")
    for row in rows:
        twin, mode, pol, seed = row
        bs, as_, why = [], [], []
        for t in (sorted(planned.get(row, [])) if planned is not None else tags):
            b = (br.get(row + (t,)), bj.get(row + (t,)))
            a = (ar.get(row + (t,)), aj.get(row + (t,)))
            if b == (None, None):
                why.append("missing %s at base" % t)
            else:
                bs.append(b)
            if a == (None, None):
                why.append("missing %s after" % t)
            else:
                as_.append(a)
        bo = [tt.outcome(r, j) for r, j in bs]
        ao = [tt.outcome(r, j) for r, j in as_]
        repeat = len({tt.signature(r, j, mode) for r, j in bs}) == 1
        cut_b = [r for r, _ in bs if r is not None and r.get("outcome") == "cut"]
        cut_a = [r for r, _ in as_ if r is not None and r.get("outcome") == "cut"]
        verdict = None
        if not why and cut_b:
            # Cut by the time limit at the Base: rerun of the pair at the longer limit decides.
            # Here: after must reach at least the Base's count, and no more than the expected.
            for r, j in as_:
                if r is None:
                    why.append("after run without a record (%s)" % tt.outcome(None, j))
                    continue
                if r.get("outcome") not in ("ok", "cut"):
                    why.append("after outcome %r at a row cut at the Base" % tt.outcome(r, j))
                    continue
                if r.get("outcome") == "ok" and tt.outcome(r, j) != "agrees":
                    why.append("after outcome %r (not agrees) at a row cut at the Base"
                               % tt.outcome(r, j))
                exp = int(r.get("expected", "0") or 0)
                c = int(r.get("complete", "-1") or -1)
                if exp and c > exp:
                    why.append("after count %d above expected %d" % (c, exp))
                for b in cut_b:
                    if c < int(b.get("complete", "0") or 0):
                        why.append("after count %d below the Base's %s at the cut" % (c, b.get("complete")))
            if not why:
                verdict = "CUT AT BASE (rerun both sides at the longer limit)"
        if verdict is None and not why:
            if cut_a:
                why.append("cut after, complete at base")
            for o in ao:
                if o not in bo:
                    why.append("outcome %r not at base" % o)
            okb = [r for r, _ in bs if r is not None and r.get("outcome") == "ok"]
            oka = [r for r, _ in as_ if r is not None and r.get("outcome") == "ok"]
            for r in oka:
                for b in okb:
                    if (r.get("complete"), r.get("blocked")) != (b.get("complete"), b.get("blocked")):
                        why.append("counts %s/%s vs base %s/%s" % (r.get("complete"), r.get("blocked"),
                                                                    b.get("complete"), b.get("blocked")))
                    if mode == "collector":
                        if r.get("set_hash") != b.get("set_hash"):
                            why.append("set hash differs")
                        dr, db = digests(r), digests(b)
                        if dr is None or db is None:
                            why.append("digest file missing")
                        elif dr != db:
                            why.append("digest file differs")
            crb = [r for r, _ in bs if r is not None and r.get("outcome") == "crash"]
            cra = [r for r, _ in as_ if r is not None and r.get("outcome") == "crash"]
            if crb and len({r.get("complete") for r in crb}) == 1 and len(crb) == len(bs):
                for r in cra:
                    if r.get("complete") != crb[0].get("complete"):
                        why.append("crash count %s vs base %s" % (r.get("complete"),
                                                                 crb[0].get("complete")))
        why = sorted(set(why))
        if why:
            verdict = "DIFF: " + "; ".join(why)
            count["diff"] += 1
        elif verdict is None:
            verdict = "same"
            count["same"] += 1
        else:
            count["cut"] += 1
        print("\t".join([twin, mode, pol, seed, " | ".join(bo), " | ".join(ao),
                         "yes" if repeat else "no", verdict]))
    print("# rows %d, same %d, cut at base %d, differ %d"
          % (len(rows), count["same"], count["cut"], count["diff"]))
    sys.exit(1 if count["diff"] else 0)


if __name__ == "__main__":
    main()
