#!/usr/bin/env python3
"""Tables of the JMC side of the region profile, and the comparison with the GenMC side.

Usage:
    region-jtable.py <measure-dir> <genmc-tables> [--events <twin>=<record>]... [--noise <dir>]

<measure-dir>: an output directory of region-jrun.sh with the jobs of `region-jobs.py measure`
(records rec/<twin>/FIFO-s0-plain-<on|off>-src-m<k>.rec, profiler blocks regions/<name>.tsv,
jobs.tsv). <genmc-tables>: the GenMC side's tables (the output of region-table.py;
sections "Runs", "Label kinds per complete graph" and "Like-for-like groups, GenMC side" are read).
--events: the collector record that gives a twin's events per graph (event_types / complete).
--noise: an output directory of the jobs of `region-jobs.py noise` (base against src, profiler off).

Definitions (all from the files; nothing is estimated):
  - JMC exploration time = the profiler's wall after iteration 0 (column 4 of the block: the cut
    leaves out JVM start, Gradle, and iteration 0, in which the program classes are loaded and
    instrumented); a region's time is its self time after iteration 0. Counters used as
    denominators are taken after iteration 0 as well.
  - complete / started / blocked / aborted iterations: ITER_COMPLETE, ITER_STARTED, ITER_BLOCKED,
    started - complete - blocked.
  - JMC events per graph = EV_END_COMPLETE / ITER_COMPLETE (graph events of all kinds, the init
    event included); READ/WRITE events per graph from the collector record's event_types (READ,
    WRITE, READ_EX, WRITE_EX).
  - JMC groups (the GenMC side's like-for-like groups): 1 program + replay = R-prog + R-replay;
    2 scheduling = R-guide + R-sched; 3 revisit machinery = R-pop + R-copy + R-cand + R-max;
    4 event + consistency = R-event + R-cons; 5a execution boundary = R-reset; R-diag + R-other;
    H hand-off = the three R-handoff regions (GenMC: 0 by construction). GenMC's 5b, 6a, 6c are
    GenMC-only and left out of the like-for-like sum; 6b (NA/alloc events) is left out except for
    readers, where JMC executes those accesses as events.
  - R-reset is the sum of its sub-rows (R-reset:init, :end, :start-parent, :start-gap,
    :start-child, :join; a block with a single R-reset row is read as it is). Thread lifecycle =
    start-parent + start-gap + start-child + join; reset proper = init + end.
  - Two tool ratios: like-for-like = JMC exploration time / GenMC's like-for-like sum; whole =
    JMC exploration time / GenMC's total exploration time.
  - For the order of the gap, 5a is split into the thread lifecycle (GenMC 0: it starts no OS
    thread) and the reset proper (set against GenMC's whole 5a).
  - GenMC columns marked "(i)" in the GenMC tables (fewer perf samples) keep the mark; instances
    whose JMC exploration time is under 15 s are marked with a dagger (JIT warm-up not cut off).
  - Estimated timer cost of a region = its entries x the calibrated enter/exit pair cost / its
    self time; of the hand-off = five clock reads per decision / the hand-off time.
  - A cell over the three runs is "mean (min-max)".
"""
import os
import re
import statistics
import sys

GROUPS = [
    ("1 program + replay", ["R-prog", "R-replay"]),
    ("2 scheduling", ["R-guide", "R-sched"]),
    ("3 revisit machinery", ["R-pop", "R-copy", "R-cand", "R-max"]),
    ("4 event + consistency", ["R-event", "R-cons"]),
    ("5a execution boundary", ["R-reset"]),
    ("R-diag + R-other", ["R-diag", "R-other"]),
    ("H hand-off", ["R-handoff:yield", "R-handoff:resume-same", "R-handoff:resume-change"]),
]
RESET_SUB = ["R-reset:init", "R-reset:end", "R-reset:start-parent", "R-reset:start-gap",
             "R-reset:start-child", "R-reset:join"]
LIFECYCLE = ["R-reset:start-parent", "R-reset:start-gap", "R-reset:start-child", "R-reset:join"]
PROPER = ["R-reset:init", "R-reset:end"]
REGIONS = RESET_SUB + ["R-pop", "R-guide", "R-replay", "R-event", "R-cand", "R-max", "R-cons",
           "R-copy", "R-sched", "R-prog", "R-diag", "R-handoff:yield", "R-handoff:resume-same",
           "R-handoff:resume-change", "R-other"]
TABLE = ["readersN14", "rwValN5", "rwValN6", "nwritersValN6", "writersOnlyN8", "fetchAddN8",
         "mrwR4W3", "mrwR5W3", "mrwR6W3", "lockIncN6", "lockIncN7", "lockIncN8"]
GENMC_COL = {"readersN14": "readers-n14", "rwValN5": "rwval-n5", "rwValN6": "rwval-n6",
             "nwritersValN6": "nwval-n6", "writersOnlyN8": "wonly-n8", "fetchAddN8": "faa-n8",
             "mrwR5W3": "mrw-r5w3", "mrwR6W3": "mrw-r6w3", "lockIncN7": "lockinc-n7",
             "lockIncN8": "lockinc-n8"}
GENMC_LTR = {"mrwR5W3": "mrwltr-r5w3", "mrwR6W3": "mrwltr-r6w3", "readersN14": "readersltr-n14",
             "nwritersValN6": "nwvalltr-n6", "writersOnlyN8": "wonlyltr-n8"}
GENMC_GROUPS_LFL = ["1 program + replay", "2 scheduling", "3 revisit machinery",
                    "4 event + consistency", "5a execution boundary", "R-diag + R-other"]
KIND = {"readersN14": "readers", "rwValN5": "value-passing", "rwValN6": "value-passing",
        "nwritersValN6": "value-passing", "writersOnlyN8": "value-passing",
        "fetchAddN8": "fetchAdd", "mrwR4W3": "mrw", "mrwR5W3": "mrw", "mrwR6W3": "mrw",
        "lockIncN6": "lockInc", "lockIncN7": "lockInc", "lockIncN8": "lockInc"}


def region_cut(v, r):
    """A region's self time after the cut; R-reset is the sum of its sub-rows if there are any."""
    if r == "R-reset" and ("region", "R-reset") not in v:
        return sum(v[("region", x)][1] for x in RESET_SUB if ("region", x) in v)
    if r == "R-lifecycle":
        return sum(v[("region", x)][1] for x in LIFECYCLE if ("region", x) in v)
    if r == "R-reset-proper":
        return sum(v[("region", x)][1] for x in PROPER if ("region", x) in v)
    return v.get(("region", r), (0, 0))[1]


def cnt(v, c, k=1):
    return v.get(("counter", c), (0, 0))[k]


def read_kv(path):
    d = {}
    with open(path) as f:
        for line in f:
            line = line.rstrip("\n")
            if "\t" in line:
                k, v = line.split("\t", 1)
                d.setdefault(k, v)
    return d


def read_block(path):
    """Returns {(kind, name): (all, cut)} and meta strings."""
    vals, meta = {}, {}
    with open(path) as f:
        for line in f:
            if line.startswith("#"):
                continue
            p = line.rstrip("\n").split("\t")
            if len(p) == 4:
                vals[(p[0], p[1])] = (int(p[2]), int(p[3]))
            elif len(p) == 3 and p[0] == "kind":
                vals[("kind", p[1])] = (int(p[2]), int(p[2]))
            elif len(p) == 3:
                meta[p[1]] = p[2]
    return vals, meta


def event_types(rec):
    out = {}
    for m in re.finditer(r"(\w+)=(\d+)", rec.get("event_types", "")):
        out[m.group(1)] = int(m.group(2))
    return out


def cell(xs, fmt="%.0f"):
    if not xs:
        return "–"
    return (fmt + " (" + fmt + "-" + fmt + ")") % (statistics.mean(xs), min(xs), max(xs))


def mean(xs):
    return statistics.mean(xs) if xs else float("nan")


def parse_genmc(path):
    """Returns (lfl, labels): lfl[unit][group][col] = mean; labels[col] = (all, atomic)."""
    lines = open(path).read().split("\n")
    lfl, labels, indicative = {}, {}, set()
    sec = None
    header = None
    unit = None
    for line in lines:
        if line.startswith("## "):
            sec = line[3:].strip()
            header = None
            continue
        if not line.startswith("|") or line.startswith("|---"):
            continue
        cells = [c.strip() for c in line.strip().strip("|").split("|")]
        if header is None:
            header = [re.sub(r" \(i\)$", "", c) for c in cells]
            if sec == "Like-for-like groups, GenMC side":
                indicative |= {re.sub(r" \(i\)$", "", c) for c in cells if c.endswith(" (i)")}
            continue
        if sec == "Runs":
            labels.setdefault(cells[0], [None, None])[0] = float(cells[header.index("events/exec")])
        elif sec and sec.startswith("Label kinds"):
            labels.setdefault(cells[0], [None, None])[1] = int(cells[-1])
        elif sec == "Like-for-like groups, GenMC side":
            if cells[0].startswith("**"):
                unit = cells[0].strip("*")
                lfl[unit] = {}
                continue
            if unit is None:
                continue
            row = {}
            for c, v in zip(header[1:], cells[1:]):
                m = re.match(r"^(-?[0-9.]+)", v)
                if m:
                    row[c] = float(m.group(1))
            lfl[unit][cells[0]] = row
    return lfl, labels, indicative


def main():
    args = sys.argv[1:]
    if len(args) < 2:
        sys.exit(__doc__)
    mdir, gpath = args[0], args[1]
    events, noise = {}, None
    i = 2
    while i < len(args):
        if args[i] == "--events":
            t, r = args[i + 1].split("=", 1)
            events[t] = r
            i += 2
        elif args[i] == "--noise":
            noise = args[i + 1]
            i += 2
        else:
            sys.exit("unknown argument " + args[i])
    lfl, glabels, indicative = parse_genmc(gpath)
    jobs = {}
    with open(os.path.join(mdir, "jobs.tsv")) as f:
        for line in f:
            p = line.rstrip("\n").split("\t")
            jobs[p[0]] = p

    data = {}
    for t in TABLE:
        d = {"on": [], "off": [], "blocks": [], "loads": [], "jobs": []}
        for k in (1, 2, 3):
            for prof in ("on", "off"):
                name = "%s.FIFO-s0-plain-%s-src-m%d" % (t, prof, k)
                rec = os.path.join(mdir, "rec", t, "FIFO-s0-plain-%s-src-m%d.rec" % (prof, k))
                if not os.path.exists(rec):
                    continue
                r = read_kv(rec)
                d[prof].append(r)
                if name in jobs:
                    d["jobs"].append(jobs[name])
                    d.setdefault("cpus_" + prof, []).append(jobs[name][16])
                    d["loads"].append(jobs[name][13].split()[0])
                    d["loads"].append(jobs[name][14].split()[0])
                if prof == "on":
                    b = os.path.join(mdir, "regions", name + ".tsv")
                    if os.path.exists(b):
                        d["blocks"].append(read_block(b))
        data[t] = d

    # 1. runs, counts, overhead
    print("## JMC runs: plain mode, FIFO, profiler on and off, three repetitions\n")
    print("wall = TwinRunner's wall_ms (System.nanoTime around JmcModelChecker.check), ms. "
          "overhead = mean(on)/mean(off) - 1. spread = (max-min)/mean.\n")
    print("| instance | outcome (on/off runs) | complete | blocked | wall off ms | spread off | "
          "wall on ms | spread on | overhead | load (1-min, before/after each run) | "
          "CPU sets on (m1,m2,m3) | CPU sets off |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for t in TABLE:
        d = data[t]
        recs = d["on"] + d["off"]
        if not recs:
            print("| %s | no run | | | | | | | | |" % t)
            continue
        oc = ",".join(r.get("outcome", "?") for r in d["on"]) + " / " + ",".join(
            r.get("outcome", "?") for r in d["off"])
        comp = sorted(set(r.get("complete") for r in recs))
        blk = sorted(set(r.get("blocked") for r in recs))
        won = [int(r["wall_ms"]) for r in d["on"]]
        woff = [int(r["wall_ms"]) for r in d["off"]]
        sp = lambda w: "%.1f %%" % (100.0 * (max(w) - min(w)) / mean(w)) if w else "–"
        ov = "%+.1f %%" % (100.0 * (mean(won) / mean(woff) - 1)) if won and woff else "–"
        loads = [float(x) for x in d["loads"]]
        lr = "%.1f-%.1f" % (min(loads), max(loads)) if loads else "–"
        print("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            t, oc, "/".join(comp), "/".join(blk), cell(woff), sp(woff), cell(won), sp(won), ov, lr,
            ",".join(d.get("cpus_on", [])), ",".join(d.get("cpus_off", []))))

    # 2. JVM, gate, residual
    print("\n## Profiler blocks (runs with the profiler on): gate, cut, residual, JVM\n")
    print("| instance | log level | wall after cut s | regions sum / wall | R-other % | "
          "iteration 0 s | allocated GB (cut) | GC count (cut) | GC ms (cut) | GC % of cut wall | "
          "mismatches | enter/exit pair ns | clock read ns | region entries per complete | "
          "est. timer cost % of cut wall |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for t in TABLE:
        bl = data[t]["blocks"]
        if not bl:
            continue
        lv = ",".join(sorted(set(m.get("log_level", "?") for _, m in bl)))
        wc = [v[("meta", "wall_ns")][1] / 1e9 for v, _ in bl]
        rs = [v[("meta", "regions_sum_ns")][1] / v[("meta", "wall_ns")][1] for v, _ in bl]
        ro = [100.0 * v[("meta", "R-other_ns")][1] / v[("meta", "wall_ns")][1] for v, _ in bl]
        i0 = [(v[("meta", "wall_ns")][0] - v[("meta", "wall_ns")][1]) / 1e9 for v, _ in bl]
        al = [v[("meta", "jvm_allocated_bytes")][1] / 1e9 for v, _ in bl]
        gc = [v[("meta", "jvm_gc_count")][1] for v, _ in bl]
        gm = [v[("meta", "jvm_gc_ms")][1] for v, _ in bl]
        gp = [100.0 * v[("meta", "jvm_gc_ms")][1] * 1e6 / v[("meta", "wall_ns")][1] for v, _ in bl]
        mm = [v[("counter", "MISMATCHES")][0] for v, _ in bl]
        pair = [v[("meta", "calib_enter_exit_pair_ns_x1000")][0] / 1000.0 for v, _ in bl]
        clk = [v[("meta", "calib_nanotime_ns_x1000")][0] / 1000.0 for v, _ in bl]
        ent = []
        cost = []
        for v, _ in bl:
            e = sum(v[("entries", r)][1] for r in REGIONS if ("entries", r) in v)
            # hand-off and park hooks read the clock once each (enables, wake-ups, decisions, parks,
            # resumes); an enter/exit pair reads it twice.
            hooks = sum(cnt(v, c) for c in ["ENABLES", "SCHED_WAKEUPS", "DECISIONS", "PARKS"]) * 2
            comp = v[("counter", "ITER_COMPLETE")][1]
            ent.append(e / comp if comp else 0)
            p = v[("meta", "calib_enter_exit_pair_ns_x1000")][0] / 1000.0
            c = v[("meta", "calib_nanotime_ns_x1000")][0] / 1000.0
            cost.append(100.0 * (e * p + hooks * c) / v[("meta", "wall_ns")][1])
        print("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            t, lv, cell(wc, "%.2f"), cell(rs, "%.3f"), cell(ro, "%.1f"), cell(i0, "%.2f"),
            cell(al, "%.2f"), cell(gc), cell(gm), cell(gp, "%.1f"), "/".join(map(str, mm)),
            cell(pair, "%.1f"), cell(clk, "%.1f"), cell(ent, "%.0f"), cell(cost, "%.1f")))

    # 3. counters and cross-checks
    print("\n## Counters (whole run of repetition 1; per complete execution in brackets) and "
          "cross-checks\n")
    names = ["ITER_STARTED", "ITER_COMPLETE", "ITER_BLOCKED", "ITER_UNREPORTED", "ITER_REEXEC",
             "ITER_MAIN_HALTED", "EV_RETAINED", "EV_FRESH_ADDED", "EV_END_COMPLETE",
             "EV_END_BLOCKED", "RT_EVENTS", "EV_GUIDED", "EV_FRESH", "GRAPH_ADD", "PUSHED",
             "POPPED", "POPPED_VALID", "POPPED_INVALID", "RF_READS", "RF_CANDS", "RF_SHORTCUT",
             "RF_CHOICE_FREE", "CO_WRITES", "CO_CANDS", "BWD_CANDS", "WRITE_CHOICE_FREE",
             "LOCK_READS", "LOCK_BLOCKED", "LOCK_RF_CANDS", "LOCK_BWD_CANDS", "LOCK_RDX_REJECTED",
             "MAX_CHECKS", "MAX_PASS", "MAX_NODES", "CLONES", "CLONES_VIEW", "CLONES_CONS",
             "CONS_CHECKS", "CONS_AT_POP", "CONS_AT_PUSH", "GUIDES", "TASKS", "THREAD_STARTS",
             "ENABLES", "SCHED_WAKEUPS", "DECISIONS", "DECISIONS_SAME", "DECISIONS_CHANGE",
             "SCHED_IDLE", "SITE_CALLS", "STEPS", "STEP_SKIPS", "STEPS_THREW", "STEPS_UNDECIDED",
             "PARKS", "MISMATCHES", "START_PAIRS", "START_OVERLAPS",
             "START_OVERLAP_NS", "START_UNPAIRED", "CHILD_UNPAIRED", "ENTER_ON_STOPPED"]
    have = [t for t in TABLE if data[t]["blocks"]]
    print("| counter | " + " | ".join(have) + " |")
    print("|---|" + "---|" * len(have))
    for n in names:
        row = []
        for t in have:
            v = data[t]["blocks"][0][0]
            x = cnt(v, n, 0)
            c = v[("counter", "ITER_COMPLETE")][0]
            row.append("%d (%.2f)" % (x, x / c if c else 0))
        print("| %s | %s |" % (n, " | ".join(row)))
    kinds = sorted({k[1] for t in have for k in data[t]["blocks"][0][0] if k[0] == "kind"})
    for kn in kinds:
        row = []
        for t in have:
            v = data[t]["blocks"][0][0]
            x = v.get(("kind", kn), (0, 0))[0]
            c = v[("counter", "ITER_COMPLETE")][0]
            row.append("%d (%.2f)" % (x, x / c if c else 0))
        print("| %s | %s |" % (kn, " | ".join(row)))
    same = []
    for t in have:
        sigs = set()
        for v, _ in data[t]["blocks"]:
            sigs.add(tuple(cnt(v, n, 0) for n in names
                           if n not in ("MISMATCHES", "START_OVERLAPS", "START_OVERLAP_NS")))
        same.append("yes" if len(sigs) == 1 else "NO (%d)" % len(sigs))
    print("| counters equal in the 3 runs (overlap counts excluded: they depend on timing) | %s |"
          % " | ".join(same))
    errs = []
    for t in have:
        e = set()
        for v, m in data[t]["blocks"]:
            e.add("%d hook errors" % v.get(("meta", "profiler_hook_errors"), (0, 0))[0])
            if "profiler_error" in m:
                e.add("block error: " + m["profiler_error"])
        errs.append(", ".join(sorted(e)))
    print("| profiler failures | %s |" % " | ".join(errs))

    print("\n### Cross-checks against the oracle's records\n")
    print("events per graph: JMC counter EV_END_COMPLETE / ITER_COMPLETE (whole run) against the "
          "collector record's event_types sum / complete. Graph identity: EV_RETAINED + "
          "EV_FRESH_ADDED = EV_END_COMPLETE + EV_END_BLOCKED (the graph at the end of a started "
          "iteration is the retained prefix plus the net additions of its fresh events). "
          "iterations: ITER_COMPLETE against the record's complete count and GenMC's count.\n")
    print("| instance | record | record graphs | record events/graph (all) | record READ/WRITE "
          "kinds/graph | JMC events/graph | equal | complete x events/graph = EV_END_COMPLETE | "
          "retained + fresh = end | ITER_COMPLETE / record complete (plain) | started / blocked "
          "/ aborted |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    epg = {}
    for t in have:
        v = data[t]["blocks"][0][0]
        comp = v[("counter", "ITER_COMPLETE")][0]
        endc = v[("counter", "EV_END_COMPLETE")][0]
        endb = v[("counter", "EV_END_BLOCKED")][0]
        ret = v[("counter", "EV_RETAINED")][0]
        fr = v[("counter", "EV_FRESH_ADDED")][0]
        st = v[("counter", "ITER_STARTED")][0]
        bk = v[("counter", "ITER_BLOCKED")][0]
        jepg = endc / comp if comp else 0
        recp = events.get(t)
        if recp and os.path.exists(recp):
            r = read_kv(recp)
            et = event_types(r)
            g = int(r.get("complete", "0"))
            allk = sum(et.values()) / g if g else 0
            rw = sum(et.get(k, 0) for k in ("READ", "WRITE", "READ_EX", "WRITE_EX")) / g if g else 0
            epg[t] = (allk, rw)
            eq = "yes" if abs(allk - jepg) < 1e-9 else "NO"
            prod = "yes" if abs(comp * allk - endc) < 1e-6 else "NO"
            recs = "%s (%s)" % (recp, r.get("outcome"))
        else:
            allk = rw = float("nan")
            eq = prod = "no record"
            recs = "none"
            g = 0
        rc = data[t]["on"][0].get("complete")
        print("| %s | %s | %s | %.3f | %.3f | %.3f | %s | %s | %s | %d / %s | %d / %d / %d |" % (
            t, recs, g, allk, rw, jepg, eq, prod, "yes" if ret + fr == endc + endb else "NO",
            comp, rc, st, bk, st - comp - bk))

    # 4. regions per unit
    print("\n## JMC regions after the cut: ns per complete execution, mean (min-max) over the "
          "three runs\n")
    print("| region | " + " | ".join(have) + " |")
    print("|---|" + "---|" * len(have))
    per = {}
    for t in have:
        per[t] = {}
        for unit, cn in (("complete", "ITER_COMPLETE"), ("started", "ITER_STARTED")):
            per[t][unit] = {}
            for r in REGIONS + ["R-reset", "R-lifecycle", "R-reset-proper", "total"]:
                xs = []
                for v, _ in data[t]["blocks"]:
                    n = v[("counter", cn)][1]
                    if r == "total":
                        x = v[("meta", "wall_ns")][1]
                    elif r == "R-other":
                        x = v[("meta", "R-other_ns")][1]
                    else:
                        x = region_cut(v, r)
                    xs.append(x / n)
                per[t][unit][r] = xs
    short = {t for t in have
             if mean([v[("meta", "wall_ns")][1] for v, _ in data[t]["blocks"]]) < 15e9}
    mark = lambda t: t + (" †" if t in short else "")
    for r in REGIONS + ["R-reset", "R-lifecycle", "R-reset-proper", "total"]:
        print("| %s | %s |" % (r, " | ".join(cell(per[t]["complete"][r]) for t in have)))
    print("\nR-lifecycle = start-parent + start-gap + start-child + join; R-reset-proper = init + "
          "end; R-reset = both. † = exploration time under 15 s.\n")
    print("\n### Shares of the exploration time (%, mean over the three runs)\n")
    print("| region | " + " | ".join(mark(t) for t in have) + " |")
    print("|---|" + "---|" * len(have))
    for r in REGIONS + ["R-reset", "R-lifecycle", "R-reset-proper"]:
        print("| %s | %s |" % (r, " | ".join(
            "%.1f" % (100.0 * mean(per[t]["complete"][r]) / mean(per[t]["complete"]["total"]))
            for t in have)))
    print("\n### Hand-off detail (ns per hand-off of each kind; counts per complete execution)\n")
    print("| instance | decisions per complete | same-task share | yield half ns | resume-same ns "
          "| resume-change ns | thread starts per complete | parks per complete |")
    print("|---|---|---|---|---|---|---|---|")
    for t in have:
        v = data[t]["blocks"][0][0]
        c = v[("counter", "ITER_COMPLETE")][1]
        dec = v[("counter", "DECISIONS")][1]
        sm = v[("counter", "DECISIONS_SAME")][1]
        f = lambda rn, en: v[("region", rn)][1] / v[("entries", rn)][1] if v[("entries", rn)][1] else 0
        print("| %s | %.1f | %.2f | %.0f | %.0f | %.0f | %.2f | %.1f |" % (
            t, dec / c, sm / dec if dec else 0, f("R-handoff:yield", 0),
            f("R-handoff:resume-same", 0), f("R-handoff:resume-change", 0),
            v[("counter", "THREAD_STARTS")][1] / c, v[("counter", "PARKS")][1] / c))

    print("\n### Thread lifecycle (after the cut; mean over the three runs)\n")
    print("Per thread = divided by THREAD_STARTS. pairs = START_PAIRS / THREAD_STARTS. overlap = "
          "starts whose child entered before the parent parked (that time is the child's; it is "
          "taken off the parent). Owner: start-parent the parent; start-gap and start-child the "
          "child; join the joining thread.\n")
    print("| instance | threads per complete | pairs | overlaps (share, mean ns) | start-parent us/thread "
          "| start-gap us/thread | start-child us/thread | join us/thread | lifecycle us/thread | "
          "lifecycle us/exec | reset proper us/exec (init, end) | hand-off us/exec | R-other us/exec "
          "| R-other us/thread | enter on stopped clock | unpaired (parent, child) |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for t in have:
        bl = data[t]["blocks"]
        ts_ = [cnt(v, "THREAD_STARTS") for v, _ in bl]
        cs_ = [cnt(v, "ITER_COMPLETE") for v, _ in bl]
        pt = lambda r: mean([region_cut(v, r) / cnt(v, "THREAD_STARTS") / 1e3 for v, _ in bl
                             if cnt(v, "THREAD_STARTS")])
        pe = lambda r: mean([region_cut(v, r) / cnt(v, "ITER_COMPLETE") / 1e3 for v, _ in bl])
        ov = mean([cnt(v, "START_OVERLAPS") / cnt(v, "THREAD_STARTS") for v, _ in bl
                   if cnt(v, "THREAD_STARTS")])
        ovn = mean([cnt(v, "START_OVERLAP_NS") / cnt(v, "START_OVERLAPS") for v, _ in bl
                    if cnt(v, "START_OVERLAPS")]) if any(cnt(v, "START_OVERLAPS") for v, _ in bl) \
            else 0
        pairs = mean([cnt(v, "START_PAIRS") / cnt(v, "THREAD_STARTS") for v, _ in bl
                      if cnt(v, "THREAD_STARTS")])
        ho = mean([sum(region_cut(v, r) for r in GROUPS[-1][1]) / cnt(v, "ITER_COMPLETE") / 1e3
                   for v, _ in bl])
        ro = [v[("meta", "R-other_ns")][1] for v, _ in bl]
        roe = mean([x / c / 1e3 for x, c in zip(ro, cs_)])
        rot = mean([x / n / 1e3 for x, n in zip(ro, ts_) if n])
        print("| %s | %.2f | %.3f | %.3f, %.0f | %.2f | %.2f | %.2f | %.2f | %.2f | %.1f | %.1f "
              "(%.1f, %.1f) | %.1f | %.1f | %.2f | %s | %s |" % (
                  mark(t), mean([n / c for n, c in zip(ts_, cs_)]), pairs, ov, ovn,
                  pt("R-reset:start-parent"), pt("R-reset:start-gap"), pt("R-reset:start-child"),
                  pt("R-reset:join"), pt("R-lifecycle"), pe("R-lifecycle"), pe("R-reset-proper"),
                  pe("R-reset:init"), pe("R-reset:end"), ho, roe, rot,
                  "/".join(str(cnt(v, "ENTER_ON_STOPPED")) for v, _ in bl),
                  "/".join("%d,%d" % (cnt(v, "START_UNPAIRED"), cnt(v, "CHILD_UNPAIRED"))
                           for v, _ in bl)))

    print("\n### Estimated timer cost per region (% of the region's own time; repetition 1)\n")
    print("entries x calibrated enter/exit pair / self time; hand-off: 5 clock reads per decision "
          "/ hand-off time. Residual-only regions (R-prog, start-*, join) carry no entries of "
          "their own; their share of the hooks is in the regions the hooks sit in.\n")
    est = [r for r in REGIONS if r not in ("R-other",) and not r.startswith("R-handoff")]
    print("| region | " + " | ".join(mark(t) for t in have) + " |")
    print("|---|" + "---|" * len(have))
    for r in est + ["hand-off"]:
        row = []
        for t in have:
            v = data[t]["blocks"][0][0]
            pair = v[("meta", "calib_enter_exit_pair_ns_x1000")][0] / 1000.0
            clk = v[("meta", "calib_nanotime_ns_x1000")][0] / 1000.0
            if r == "hand-off":
                tm = sum(region_cut(v, x) for x in GROUPS[-1][1])
                c = 5 * cnt(v, "DECISIONS") * clk
            else:
                tm = region_cut(v, r)
                c = v.get(("entries", r), (0, 0))[1] * pair
            row.append("%.1f" % (100.0 * c / tm) if tm else "–")
        print("| %s | %s |" % (r, " | ".join(row)))

    # 5. comparison
    print("\n## Two-tool comparison (GenMC vanilla columns; JMC FIFO; ns per execution)\n")
    print("GenMC cells: the means of `Like-for-like groups, GenMC side` of %s. JMC: groups of the "
          "regions above, mean over the three runs. ratio = JMC / GenMC. gap = JMC - GenMC. "
          "GenMC's like-for-like total = groups 1-4, 5a and R-diag + R-other (+ 6b for readers); "
          "JMC's total is its whole exploration time.\n" % gpath)
    comp_rows = [
        ("1 program + replay", ["R-prog", "R-replay"], "1 program + replay"),
        ("2 scheduling", ["R-guide", "R-sched"], "2 scheduling"),
        ("3 revisit machinery", ["R-pop", "R-copy", "R-cand", "R-max"], "3 revisit machinery"),
        ("4 event + consistency", ["R-event", "R-cons"], "4 event + consistency"),
        ("5a execution boundary", ["R-reset"], "5a execution boundary"),
        ("5a.L thread lifecycle (start + gap + join)", ["R-lifecycle"], None),
        ("5a.P reset proper (init + end)", ["R-reset-proper"], "5a execution boundary"),
        ("R-diag + R-other", ["R-diag", "R-other"], "R-diag + R-other"),
        ("H hand-off", GROUPS[-1][1], None),
    ]
    ranked = ["1 program + replay", "2 scheduling", "3 revisit machinery", "4 event + consistency",
              "5a.L thread lifecycle (start + gap + join)", "5a.P reset proper (init + end)",
              "R-diag + R-other", "H hand-off"]
    for unit, gunit in (("complete", "ns per complete execution"),
                        ("started", "ns per started execution")):
        print("\n### %s\n" % gunit)
        cols = [t for t in have if t in GENMC_COL]
        head = lambda t: mark(t) + (" (i)" if GENMC_COL[t] in indicative else "")
        print("| group | " + " | ".join("%s JMC / GenMC / ratio" % head(t) for t in cols) + " |")
        print("|---|" + "---|" * len(cols))
        gaps = {t: {} for t in cols}
        for gname, regs, gk in comp_rows:
            row = []
            for t in cols:
                j = sum(mean(per[t][unit][r]) for r in regs)
                g = lfl[gunit][gk].get(GENMC_COL[t], 0.0) if gk else 0.0
                gaps[t][gname] = j - g
                row.append("%.0f / %.0f / %s" % (j, g, ("%.1f" % (j / g)) if g else "–"))
            print("| %s | %s |" % (gname, " | ".join(row)))
        lflsum, whole = {}, {}
        for t in cols:
            gc = GENMC_COL[t]
            names_ = GENMC_GROUPS_LFL + (["6b NA/alloc events"] if t == "readersN14" else [])
            lflsum[t] = sum(lfl[gunit][n].get(gc, 0.0) for n in names_)
            whole[t] = lfl[gunit]["total exploration"].get(gc, 0.0)
        print("| **total**: JMC / GenMC like-for-like / ratio | %s |" % " | ".join(
            "%.0f / %.0f / **%.1f**" % (mean(per[t][unit]["total"]), lflsum[t],
                                         mean(per[t][unit]["total"]) / lflsum[t]) for t in cols))
        print("| **total**: JMC / GenMC whole exploration / ratio | %s |" % " | ".join(
            "%.0f / %.0f / **%.1f**" % (mean(per[t][unit]["total"]), whole[t],
                                         mean(per[t][unit]["total"]) / whole[t]) for t in cols))
        if unit == "complete":
            print("| 6b NA/alloc (GenMC; in the sum for readers only) | %s |" % " | ".join(
                "– / %.0f / –" % lfl[gunit]["6b NA/alloc events"].get(GENMC_COL[t], 0) for t in cols))
            print("| 5b + 6a + 6c (GenMC-only, not in the like-for-like sum) | %s |" % " | ".join(
                "– / %.0f / –" % sum(lfl[gunit][n].get(GENMC_COL[t], 0) for n in
                                     ["5b reconstructState",
                                      "6a state tracking elsewhere (incl. ExecutionState::clear)",
                                      "6c race/memory-error checks"]) for t in cols))
            print("\n#### Order of the gap per instance (ns per complete execution; share of JMC "
                  "total - GenMC like-for-like total; 5a split into L and P)\n")
            print("| instance | kind | total gap ns | groups by share of the gap |")
            print("|---|---|---|---|")
            for t in cols:
                tot = mean(per[t][unit]["total"]) - lflsum[t]
                top = sorted(((gaps[t][n], n) for n in ranked), reverse=True)
                print("| %s | %s | %.0f | %s |" % (head(t), KIND[t], tot, "; ".join(
                    "%s %.1f %%" % (n.split(" (")[0], 100.0 * gp / tot) for gp, n in top)))
    print("\n### Per event: two per-tool rates (no quotient where the event counts differ)\n")
    print("JMC: exploration ns per JMC graph event of a complete graph (all kinds) and per JMC "
          "READ/WRITE event; GenMC: total exploration ns per complete execution / labels per graph "
          "(all) and / atomic accesses per graph. ratio per access only where JMC's READ/WRITE "
          "events per graph equal GenMC's atomic accesses per graph.\n")
    print("| instance | JMC events/graph (all; READ/WRITE) | GenMC labels/graph (all; atomic) | "
          "JMC ns/event (all) | GenMC ns/label (all) | JMC ns/READ-WRITE event | GenMC ns/atomic "
          "access | ratio per access |")
    print("|---|---|---|---|---|---|---|---|")
    for t in [t for t in have if t in GENMC_COL]:
        gc = GENMC_COL[t]
        la, at = glabels.get(gc, [None, None])
        gtot = lfl["ns per complete execution"]["total exploration"].get(gc, 0.0)
        jtot = mean(per[t]["complete"]["total"])
        ea, er = epg.get(t, (float("nan"), float("nan")))
        ratio = "%.1f" % ((jtot / er) / (gtot / at)) if at and er == at else "– (counts differ)"
        print("| %s | %.0f; %.0f | %s; %s | %.0f | %.0f | %.0f | %.0f | %s |" % (
            t, ea, er, la, at, jtot / ea, gtot / la if la else 0, jtot / er, gtot / at if at else 0,
            ratio))

    print("\n### ltr flag set (labelled; not the vanilla comparison)\n")
    print("| instance | GenMC column | JMC total ns/complete | GenMC ltr total ns/complete | ratio |")
    print("|---|---|---|---|---|")
    for t in [t for t in have if t in GENMC_LTR]:
        gc = GENMC_LTR[t]
        g = sum(lfl["ns per complete execution"][n].get(gc, 0.0) for n in GENMC_GROUPS_LFL)
        if t == "readersN14":
            g += lfl["ns per complete execution"]["6b NA/alloc events"].get(gc, 0.0)
        j = mean(per[t]["complete"]["total"])
        print("| %s | %s | %.0f | %.0f | %.1f |" % (t, gc, j, g, j / g if g else 0))

    if noise:
        print("\n## Noise check: base commit against the instrumented tree, profiler off\n")
        print("| program | base wall_ms x3 | mean | src (off) wall_ms x3 | mean | src/base - 1 | "
              "spread base | spread src | complete base/src |")
        print("|---|---|---|---|---|---|---|---|---|")
        for t in sorted({d for d in os.listdir(os.path.join(noise, "rec"))}):
            b, s, cb, cs = [], [], set(), set()
            for k in (1, 2, 3):
                for tree, lst, cc in (("base", b, cb), ("src", s, cs)):
                    p = os.path.join(noise, "rec", t, "FIFO-s0-plain-off-%s-n%d.rec" % (tree, k))
                    if os.path.exists(p):
                        r = read_kv(p)
                        lst.append(int(r["wall_ms"]))
                        cc.add(r.get("complete"))
            if not b or not s:
                continue
            sp = lambda w: "%.1f %%" % (100.0 * (max(w) - min(w)) / mean(w))
            print("| %s | %s | %.0f | %s | %.0f | %+.1f %% | %s | %s | %s / %s |" % (
                t, " ".join(map(str, b)), mean(b), " ".join(map(str, s)), mean(s),
                100.0 * (mean(s) / mean(b) - 1), sp(b), sp(s), ",".join(sorted(cb)),
                ",".join(sorted(cs))))


if __name__ == "__main__":
    main()
