package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Generated programs against the proved search's executable explorer. The input is the output of a Lean driver that
 * runs {@code exploreXC} (thread order 0, 1, 2, the least tie) on each generated program: a line {@code P <index>
 * <exhausted> <program>} with the program in the explorer's notation ({@code Prog.str}), then one line {@code G
 * <index> <signature>} per reported graph ({@code Sig.str}). Each program is parsed into a term of {@link
 * SharedMemoryWitnessTest} and run under must with shared memory; its set of graph signatures must equal the
 * explorer's, each reported once, and the run must be exhaustive. Programs whose explorer run was cut (exhausted)
 * are skipped and counted.
 *
 * <p>{@code main(in, out[, k, m])}: compares the programs whose index is {@code k} mod {@code m} (all if omitted),
 * writes one line per difference and a last line {@code RESULT programs P compared C skipped S differences D}.
 */
public final class LeanProgramComparison {

    private LeanProgramComparison() {}

    /** One program of the input with the explorer's signatures. */
    record Case(long index, boolean exhausted, String program, List<String> graphs) {}

    /** Reads the driver's output. */
    static List<Case> read(Path in) throws IOException {
        Map<Long, Case> byIndex = new LinkedHashMap<>();
        try (BufferedReader r = Files.newBufferedReader(in, StandardCharsets.UTF_8)) {
            String l;
            while ((l = r.readLine()) != null) {
                String[] f = l.split("\t", 4);
                if (f[0].equals("P")) {
                    long i = Long.parseLong(f[1]);
                    byIndex.put(i, new Case(i, Boolean.parseBoolean(f[2]), f[3], new ArrayList<>()));
                } else if (f[0].equals("G")) {
                    String g = f[2];
                    byIndex.get(Long.parseLong(f[1])).graphs().add(g.substring(1, g.length() - 1));
                }
            }
        }
        return new ArrayList<>(byIndex.values());
    }

    // ---------------------------------------------------------------- the explorer's program notation

    /** A recursive-descent parser of {@code Code.str} and {@code Prog.str}. */
    static final class Parser {
        private final String s;
        private int at;

        Parser(String s) {
            this.s = s;
        }

        private boolean take(String t) {
            if (s.startsWith(t, at)) {
                at += t.length();
                return true;
            }
            return false;
        }

        private void expect(String t) {
            if (!take(t)) {
                throw new IllegalArgumentException("expected '" + t + "' at " + at + " in " + s);
            }
        }

        private int number() {
            int start = at;
            while (at < s.length() && Character.isDigit(s.charAt(at))) {
                at++;
            }
            if (start == at) {
                throw new IllegalArgumentException("expected a number at " + at + " in " + s);
            }
            return Integer.parseInt(s.substring(start, at));
        }

        /** {@code *} or a value. */
        private Integer pred() {
            return take("*") ? null : number();
        }

        /** {@code v:code}. */
        private SharedMemoryWitnessTest.Code branch(int v) {
            expect(v + ":");
            return code();
        }

        /** After {@code store v} or {@code send(t,v)}: {@code ; code} or nothing. */
        private SharedMemoryWitnessTest.Code tail() {
            return take("; ") ? code() : SharedMemoryWitnessTest.DONE;
        }

        /** The branches of a receive accepting {@code p}: {@code 0:c, 1:c} without the excluded ones. */
        private SharedMemoryWitnessTest.Code[] branches(Integer p) {
            SharedMemoryWitnessTest.Code[] k = {SharedMemoryWitnessTest.DONE, SharedMemoryWitnessTest.DONE};
            boolean first = true;
            for (int v = 0; v <= 1; v++) {
                if (p != null && p != v) {
                    continue;
                }
                if (!first) {
                    expect(", ");
                }
                k[v] = branch(v);
                first = false;
            }
            return k;
        }

        SharedMemoryWitnessTest.Code code() {
            if (take("done")) {
                return SharedMemoryWitnessTest.DONE;
            }
            if (take("block")) {
                return new SharedMemoryWitnessTest.Blk();
            }
            if (take("error")) {
                return new SharedMemoryWitnessTest.Err();
            }
            if (take("store ")) {
                int v = number();
                return new SharedMemoryWitnessTest.St("x", v, tail());
            }
            if (take("send(")) {
                int t = number();
                expect(",");
                int v = number();
                expect(")");
                return new SharedMemoryWitnessTest.Sd(t, v, tail());
            }
            if (take("load{")) {
                SharedMemoryWitnessTest.Code k0 = branch(0);
                expect(", ");
                SharedMemoryWitnessTest.Code k1 = branch(1);
                expect("}");
                return new SharedMemoryWitnessTest.Ld("x", SharedMemoryWitnessTest.by(k0, k1));
            }
            if (take("choose{")) {
                SharedMemoryWitnessTest.Code k0 = branch(0);
                expect(", ");
                SharedMemoryWitnessTest.Code k1 = branch(1);
                expect("}");
                return new SharedMemoryWitnessTest.Ch(SharedMemoryWitnessTest.by(k0, k1));
            }
            if (take("recvB(")) {
                Integer p = pred();
                expect("){");
                SharedMemoryWitnessTest.Code[] k = branches(p);
                expect("}");
                return new SharedMemoryWitnessTest.Rb(p, SharedMemoryWitnessTest.by(k[0], k[1]));
            }
            if (take("recvNB(")) {
                Integer p = pred();
                expect("){⊥:");
                SharedMemoryWitnessTest.Code kb = code();
                expect(", ");
                SharedMemoryWitnessTest.Code[] k = branches(p);
                expect("}");
                return new SharedMemoryWitnessTest.Rn(p, kb, SharedMemoryWitnessTest.by(k[0], k[1]));
            }
            throw new IllegalArgumentException("unknown code at " + at + " in " + s);
        }

        /** {@code T0: code ‖ T1: code ...}. */
        List<SharedMemoryWitnessTest.Code> program() {
            List<SharedMemoryWitnessTest.Code> out = new ArrayList<>();
            for (int t = 0; ; t++) {
                expect("T" + t + ": ");
                out.add(code());
                if (!take(" ‖ ")) {
                    break;
                }
            }
            if (at != s.length()) {
                throw new IllegalArgumentException("trailing text at " + at + " in " + s);
            }
            return out;
        }
    }

    /** The program as a runnable term on location {@code x} (initially 0). */
    static Runnable program(String text) {
        List<SharedMemoryWitnessTest.Code> threads = new Parser(text).program();
        return SharedMemoryWitnessTest.program(List.of("x"), threads.toArray(new SharedMemoryWitnessTest.Code[0]));
    }

    /**
     * Compares one program.
     *
     * @return {@code null} if must reports exactly the explorer's graphs, each once, exhaustively; else what differs
     */
    static String compare(Case c) throws ReflectiveOperationException {
        Runnable body = program(c.program());
        SharedMemoryWitnessTest.Recorder s = new SharedMemoryWitnessTest.Recorder();
        Throwable thrown = null;
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(x -> s)
                    .numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L)
                    .reportPath("build/test-results/lean-comparison").build())
                    .check(new JmcFunctionalTestTarget("lean-" + c.index(), () -> MpProcess.runMain(body)));
        } catch (Throwable t) {
            thrown = t;
        }
        Set<String> seen = new TreeSet<>(s.signatures);
        Set<String> lean = new TreeSet<>(c.graphs());
        List<String> bad = new ArrayList<>();
        if (thrown != null) {
            bad.add("threw " + thrown);
        }
        if (lean.size() != c.graphs().size()) {
            bad.add("the explorer reported a graph twice");
        }
        if (s.signatures.size() != seen.size()) {
            bad.add("must reported a graph twice");
        }
        if (!seen.equals(lean)) {
            Set<String> missing = new TreeSet<>(lean);
            missing.removeAll(seen);
            Set<String> extra = new TreeSet<>(seen);
            extra.removeAll(lean);
            bad.add("missing " + missing + " extra " + extra);
        }
        if (!s.exhausted()) {
            bad.add("must not exhausted");
        }
        if (!s.problems.isEmpty()) {
            bad.add("problems " + s.problems);
        }
        return bad.isEmpty() ? null : String.join("; ", bad);
    }

    /**
     * Compares the programs of an input file.
     *
     * @param args the input file, the output file, and optionally {@code k m}
     * @throws Exception on a harness failure
     */
    public static void main(String[] args) throws Exception {
        System.setProperty("jmc.must.memory", "true");
        long k = args.length > 2 ? Long.parseLong(args[2]) : 0;
        long m = args.length > 3 ? Long.parseLong(args[3]) : 1;
        List<Case> cases = read(Path.of(args[0]));
        long compared = 0;
        long skipped = 0;
        long differences = 0;
        long graphs = 0;
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of(args[1]), StandardCharsets.UTF_8))) {
            for (Case c : cases) {
                if (c.index() % m != k) {
                    continue;
                }
                if (c.exhausted()) {
                    skipped++;
                    continue;
                }
                compared++;
                graphs += c.graphs().size();
                String bad;
                try {
                    bad = compare(c);
                } catch (RuntimeException e) {
                    bad = "harness: " + e;
                }
                if (bad != null) {
                    differences++;
                    out.println("DIFF\t" + c.index() + "\t" + c.program() + "\t" + bad);
                    out.flush();
                }
            }
            out.println("RESULT programs " + (compared + skipped) + " compared " + compared + " skipped " + skipped
                    + " graphs " + graphs + " differences " + differences);
        }
        System.exit(differences == 0 ? 0 : 1);
    }
}
