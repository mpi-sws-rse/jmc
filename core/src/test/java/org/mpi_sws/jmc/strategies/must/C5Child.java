package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.strategies.must.C5Program.Kind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The child JVM: one case, one result line ({@code C5-RESULT}, verdict, milliseconds, differences, places of program
 * code), then a halt with code {@link #OK} or {@link #WRONG}.
 */
public final class C5Child {
    static final String RESULT = "C5-RESULT";
    static final int OK = 40;
    static final int WRONG = 41;

    private C5Child() {}

    /**
     * Runs the case.
     *
     * @param args the name of the case
     */
    public static void main(String[] args) {
        List<String> differences = new ArrayList<>();
        String verdict = "none";
        long ms = 0;
        try {
            C5Adapter.checkNames();
            C5Case c = C5Cases.byName(args[0]);
            C5Oracle.Result oracle = c.program == null ? null : C5Oracle.explore(c.program, 200_000);
            if (oracle != null && oracle.overflow()) {
                throw new IllegalStateException("the oracle gave up");
            }
            C5Recorder[] made = new C5Recorder[1];
            CutoffRun.Options options = CutoffRun.Options.defaults().withLimits(30_000, c.iterationMillis, c.drainMillis)
                    .withFailures(List.of(C5Program.Declared.class))
                    .withReportPath("build/test-results/c5/run-" + ProcessHandle.current().pid());
            C5Probe.bombAt = c.bombAt;
            C5Probe.mode = c.mode;
            long start = System.nanoTime();
            CutoffRun.Result r = null;
            try {
                r = CutoffRun.run(c.init, options, control -> {
                    CutoffEngine engine = C5Adapter.engine(control);
                    // A run that is refused as a whole gets no recorder data, but the same engine.
                    made[0] = new C5Recorder(control, engine, c.hook, oracle == null || c.tampered ? null
                            : oracle.reachable());
                    C5Probe.recorder = made[0];
                    C5Probe.active = true;
                    return made[0];
                });
            } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException e) {
                if (!c.mayThrow) {
                    throw e;
                }
                verdict = "refused by " + e.getClass().getSimpleName();
            }
            ms = (System.nanoTime() - start) / 1_000_000;
            C5Probe.active = false;
            C5Adapter.checkDebugChecks(c.debug, c.debug && c.prefixChecks);
            if (r != null) {
                verdict = text(r.verdict()) + " (" + r.complete() + "," + r.blocked() + ") missing "
                        + r.certificate().missing() + " " + r.verdict().detail();
                compare(c, oracle, r, made[0], differences);
                if (!c.noticedBy.isEmpty()) {
                    List<String> missed = c.noticedBy.stream()
                            .filter(x -> differences.stream().noneMatch(y -> y.contains(x))).toList();
                    differences.clear();
                    missed.forEach(x -> differences.add("the wrong engine was not noticed by: " + x));
                }
            }
        } catch (Throwable t) {
            t.printStackTrace();
            differences.add("the child threw " + t.getClass().getName());
        }
        String line = String.join("\t", RESULT, clean(verdict), Long.toString(ms),
                clean(String.join(" ;; ", differences)), clean(C5Probe.sites()));
        System.out.println();
        System.out.println(line);
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(differences.isEmpty() ? OK : WRONG);
    }

    private static String clean(String s) {
        return s.replaceAll("\\s+", " ");
    }

    private static String text(Verdict v) {
        return v.kind() == Verdict.Kind.UNKNOWN ? v.reason().name() : v.kind().name();
    }

    private static void compare(C5Case c, C5Oracle.Result oracle, CutoffRun.Result r, C5Recorder rec,
                                List<String> d) {
        Verdict v = r.verdict();
        String verdict = text(v);
        List<String> allowed = c.verdicts;
        if (allowed.isEmpty()) {
            allowed = expected(oracle.kinds());
        }
        boolean anyUnknown = allowed.contains("*") && v.kind() == Verdict.Kind.UNKNOWN;
        if (!allowed.contains(verdict) && !anyUnknown) {
            d.add("verdict " + verdict + " of " + v.failureClass() + ", expected " + allowed);
        }
        if (v.kind() == Verdict.Kind.SAFE && !r.certificate().missing().isEmpty()) {
            d.add("SAFE without " + r.certificate().missing());
        }
        if (v.kind() == Verdict.Kind.SAFE && c.complete >= 0
                && (r.complete() != c.complete || r.blocked() != c.blocked)) {
            d.add("counts " + r.complete() + "," + r.blocked() + ", by hand " + c.complete + "," + c.blocked);
        }
        d.addAll(C6Adapter.badNumbers(r));
        if (!r.certificate().missing().containsAll(c.missing)) {
            d.add("the certificate misses only " + r.certificate().missing() + ", expected " + c.missing);
        }
        if (c.process >= 0 && v.process() != c.process) {
            d.add("process " + v.process() + ", expected " + c.process);
        }
        if (c.failureClass != null && !c.failureClass.equals(v.failureClass())) {
            d.add("class " + v.failureClass() + ", expected " + c.failureClass);
        }
        if (rec == null) {
            c.check.accept(new C5Case.Check(r, null, d));
            return;
        }
        if (!c.tampered) {
            d.addAll(C5Probe.problems());
        }
        if (v.kind() == Verdict.Kind.UNSAFE && rec.confirms != 1) {
            d.add("UNSAFE after " + rec.confirms + " confirmations");
        }
        if (oracle != null) {
            compare(oracle, r, rec, d);
        }
        if (c.bombAt > 0) {
            bomb(c, rec, d);
        }
        c.check.accept(new C5Case.Check(r, rec, d));
    }

    /** The verdicts that the reachable failures allow. The first failure met decides. */
    private static List<String> expected(Set<Kind> kinds) {
        if (kinds.isEmpty()) {
            return List.of(C5Case.SAFE);
        }
        return kinds.stream().map(k -> k.isUnsafe() ? C5Case.UNSAFE : k.reason).distinct().toList();
    }

    private static void compare(C5Oracle.Result oracle, CutoffRun.Result r, C5Recorder rec, List<String> d) {
        Set<String> seen = new HashSet<>(rec.executions);
        if (seen.size() != rec.executions.size()) {
            d.add("an execution was explored twice: " + rec.executions);
        }
        for (String e : seen) {
            if (!oracle.terminals().contains(e)) {
                d.add("no execution of the program: " + e);
            }
        }
        Verdict v = r.verdict();
        if (v.kind() == Verdict.Kind.SAFE) {
            Set<String> lost = new HashSet<>(oracle.terminals());
            lost.removeAll(seen);
            if (!lost.isEmpty()) {
                d.add("SAFE without the executions " + lost);
            }
            if (r.complete() != oracle.complete() || r.blocked() != oracle.blocked()) {
                d.add("counts " + r.complete() + "," + r.blocked() + ", by the oracle " + oracle.complete() + ","
                        + oracle.blocked());
            }
            String stuck = C6Oracle.stuck(oracle.terminals());
            if (!C6Adapter.stuck(r).equals(stuck)) {
                d.add("blocked at receive/assume " + C6Adapter.stuck(r) + ", by the oracle " + stuck);
            }
            if (rec.iterations != oracle.terminals().size()) {
                d.add(rec.iterations + " iterations for " + oracle.terminals().size() + " executions");
            }
        }
        if (v.kind() == Verdict.Kind.UNSAFE) {
            // The verdict's process fails after the causal prefix that was executed, with this class.
            String at = " " + rec.failurePrefix;
            boolean real = oracle.kinds().stream().anyMatch(k -> k.isUnsafe()
                    && k.thrown.getName().equals(v.failureClass())
                    && oracle.failing().contains((v.process() - 2) + " " + k + at));
            if (!real || rec.failing != v.process()) {
                d.add("UNSAFE for a failure that no execution has: " + v.process() + " " + v.failureClass() + at);
            }
        }
    }

    private static void bomb(C5Case c, C5Recorder rec, List<String> d) {
        if (C5Probe.bombState == null) {
            d.add("the chosen call was never made: " + c.bombAt);
        } else if (rec.stateAtTeardown == null) {
            if (c.mode != C5Probe.Mode.LOOP) {
                d.add("no tear-down");
            }
        } else if (c.mode != C5Probe.Mode.LOOP && !rec.stateAtTeardown.equals(C5Probe.bombState)) {
            d.add("graph, worklist or declarations changed after the latch, at " + C5Probe.bombSite);
        }
    }
}
