package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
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
 * are skipped and counted. The driver for atomic operations ({@code GenSigsExcl}) writes programs as lists of calls,
 * with {@code X} and {@code Y} lines; their graphs are compared in the oracle's notation ({@link
 * SharedMemoryWitnessTest#leanSignature}).
 *
 * <p>{@code main(in, out[, k, m])}: compares the programs whose index is {@code k} mod {@code m} (all if omitted),
 * writes one line per difference and a last line {@code RESULT programs P compared C skipped S differences D}.
 */
public final class LeanProgramComparison {

    private LeanProgramComparison() {}

    /**
     * One program of the input with the explorer's signatures. For the mixed driver ({@code GenSigsMix}), one program
     * under one assignment of models: {@code variant} numbers the assignments of the program and {@code kinds} is the
     * assignment ({@code t.i=a|p|c}, comma separated, {@code -} if the program has no message); otherwise the variant
     * is 0 and every message is asyn. A program of {@code GenSigsExcl} has the kinds {@link #CALLS}.
     */
    record Case(long index, int variant, boolean exhausted, String kinds, String program, List<String> graphs) {

        /** The {@code kinds} of a program written as lists of calls. */
        static final String CALLS = "calls";

        Case(long index, boolean exhausted, String program, List<String> graphs) {
            this(index, 0, exhausted, "-", program, graphs);
        }

        /** The case's name in outputs: the index, and the variant if any. */
        String id() {
            return (kinds.equals("-") || kinds.equals(CALLS)) && variant == 0
                    ? Long.toString(index) : index + "/" + variant;
        }
    }

    /**
     * Reads the driver's output: {@code GenSigs} ({@code P <index> <exhausted> <program>}, {@code G <index> <sig>}) or
     * {@code GenSigsMix} ({@code P <index> <variant> <exhausted> <kinds> <program>}, {@code G <index> <variant> <sig>})
     * or {@code GenSigsExcl} ({@code X <index> <exhausted> <program>}, {@code Y <index> <sig>}).
     */
    static List<Case> read(Path in) throws IOException {
        Map<String, Case> byIndex = new LinkedHashMap<>();
        try (BufferedReader r = Files.newBufferedReader(in, StandardCharsets.UTF_8)) {
            String l;
            while ((l = r.readLine()) != null) {
                String[] f = l.split("\t");
                if (f[0].equals("P") && f.length == 4) {
                    long i = Long.parseLong(f[1]);
                    byIndex.put(f[1], new Case(i, Boolean.parseBoolean(f[2]), f[3], new ArrayList<>()));
                } else if (f[0].equals("P") && f.length == 6) {
                    byIndex.put(f[1] + "/" + f[2], new Case(Long.parseLong(f[1]), Integer.parseInt(f[2]),
                            Boolean.parseBoolean(f[3]), f[4], f[5], new ArrayList<>()));
                } else if (f[0].equals("G") && f.length == 3) {
                    byIndex.get(f[1]).graphs().add(f[2].substring(1, f[2].length() - 1));
                } else if (f[0].equals("G") && f.length == 4) {
                    byIndex.get(f[1] + "/" + f[2]).graphs().add(f[3].substring(1, f[3].length() - 1));
                } else if (f[0].equals("X") && f.length == 4) {
                    Case old = byIndex.put(f[1], new Case(Long.parseLong(f[1]), 0, Boolean.parseBoolean(f[2]),
                            Case.CALLS, f[3], new ArrayList<>()));
                    if (old != null) {
                        throw new IllegalArgumentException("index " + f[1] + " twice, the second is " + f[3]);
                    }
                } else if (f[0].equals("Y") && f.length == 3) {
                    byIndex.get(f[1]).graphs().add(f[2]);
                } else {
                    throw new IllegalArgumentException("unknown line: " + l);
                }
            }
        }
        return new ArrayList<>(byIndex.values());
    }

    // ---------------------------------------------------------------- the explorer's program notation

    /**
     * A recursive-descent parser of {@code Code.str} and {@code Prog.str}. A send or receive at depth {@code i} (the
     * number of labels before it on its path) of thread {@code t} gets the model the assignment gives position
     * {@code t.i} ({@code MixCross.kappa}), asyn if none.
     */
    static final class Parser {
        private final String s;
        private final Map<String, CommunicationModel> kinds;
        private int at;
        private int thread;

        Parser(String s) {
            this(s, "-");
        }

        Parser(String s, String kinds) {
            this.s = s;
            this.kinds = new HashMap<>();
            if (!kinds.equals("-")) {
                for (String k : kinds.split(",")) {
                    String[] kv = k.split("=");
                    this.kinds.put(kv[0], switch (kv[1]) {
                        case "a" -> CommunicationModel.ASYN;
                        case "p" -> CommunicationModel.P2P;
                        case "c" -> CommunicationModel.CD;
                        default -> throw new IllegalArgumentException("unknown model " + k);
                    });
                }
            }
        }

        private CommunicationModel model(int depth) {
            return kinds.getOrDefault(thread + "." + depth, CommunicationModel.ASYN);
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

        /** {@code v:code} at depth {@code d}. */
        private SharedMemoryWitnessTest.Code branch(int v, int d) {
            expect(v + ":");
            return code(d);
        }

        /** After {@code store v} or {@code send(t,v)}: {@code ; code} at depth {@code d}, or nothing. */
        private SharedMemoryWitnessTest.Code tail(int d) {
            return take("; ") ? code(d) : SharedMemoryWitnessTest.DONE;
        }

        /** The branches of a receive accepting {@code p}: {@code 0:c, 1:c} without the excluded ones. */
        private SharedMemoryWitnessTest.Code[] branches(Integer p, int d) {
            SharedMemoryWitnessTest.Code[] k = {SharedMemoryWitnessTest.DONE, SharedMemoryWitnessTest.DONE};
            boolean first = true;
            for (int v = 0; v <= 1; v++) {
                if (p != null && p != v) {
                    continue;
                }
                if (!first) {
                    expect(", ");
                }
                k[v] = branch(v, d);
                first = false;
            }
            return k;
        }

        SharedMemoryWitnessTest.Code code() {
            return code(0);
        }

        /** A code tree whose first label is at depth {@code d}. */
        SharedMemoryWitnessTest.Code code(int d) {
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
                return new SharedMemoryWitnessTest.St("x", v, tail(d + 1));
            }
            if (take("send(")) {
                int t = number();
                expect(",");
                int v = number();
                expect(")");
                return new SharedMemoryWitnessTest.Sd(t, v, tail(d + 1), model(d));
            }
            if (take("load{")) {
                SharedMemoryWitnessTest.Code k0 = branch(0, d + 1);
                expect(", ");
                SharedMemoryWitnessTest.Code k1 = branch(1, d + 1);
                expect("}");
                return new SharedMemoryWitnessTest.Ld("x", SharedMemoryWitnessTest.by(k0, k1));
            }
            if (take("choose{")) {
                SharedMemoryWitnessTest.Code k0 = branch(0, d + 1);
                expect(", ");
                SharedMemoryWitnessTest.Code k1 = branch(1, d + 1);
                expect("}");
                return new SharedMemoryWitnessTest.Ch(SharedMemoryWitnessTest.by(k0, k1));
            }
            if (take("recvB(")) {
                Integer p = pred();
                expect("){");
                SharedMemoryWitnessTest.Code[] k = branches(p, d + 1);
                expect("}");
                return new SharedMemoryWitnessTest.Rb(p, SharedMemoryWitnessTest.by(k[0], k[1]), model(d));
            }
            if (take("recvNB(")) {
                Integer p = pred();
                expect("){⊥:");
                SharedMemoryWitnessTest.Code kb = code(d + 1);
                expect(", ");
                SharedMemoryWitnessTest.Code[] k = branches(p, d + 1);
                expect("}");
                return new SharedMemoryWitnessTest.Rn(p, kb, SharedMemoryWitnessTest.by(k[0], k[1]), model(d));
            }
            throw new IllegalArgumentException("unknown code at " + at + " in " + s);
        }

        /** {@code T0: code ‖ T1: code ...}. */
        List<SharedMemoryWitnessTest.Code> program() {
            List<SharedMemoryWitnessTest.Code> out = new ArrayList<>();
            for (int t = 0; ; t++) {
                expect("T" + t + ": ");
                thread = t;
                out.add(code(0));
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

    /** The program as a runnable term on location {@code x} (initially 0), every message asyn. */
    static Runnable program(String text) {
        return program(text, "-");
    }

    /** The program as a runnable term on location {@code x} (initially 0), messages by the assignment {@code kinds}. */
    static Runnable program(String text, String kinds) {
        if (kinds.equals(Case.CALLS)) {
            return callProgram(text);
        }
        List<SharedMemoryWitnessTest.Code> threads = new Parser(text, kinds).program();
        return SharedMemoryWitnessTest.program(List.of("x"), threads.toArray(new SharedMemoryWitnessTest.Code[0]));
    }

    /**
     * A program of {@code GenSigsExcl}: {@code T0: call; call ‖ T1: ...}, {@code -} for a thread without a call, on
     * the locations {@code x} (0) and {@code x1} (1).
     */
    private static Runnable callProgram(String text) {
        String[] threads = text.split(" ‖ ");
        SharedMemoryWitnessTest.Code[] codes = new SharedMemoryWitnessTest.Code[threads.length];
        for (int t = 0; t < threads.length; t++) {
            String prefix = "T" + t + ": ";
            if (!threads[t].startsWith(prefix)) {
                throw new IllegalArgumentException("expected " + prefix + " in " + text);
            }
            String calls = threads[t].substring(prefix.length());
            String[] l = calls.equals("-") ? new String[0] : calls.split("; ");
            SharedMemoryWitnessTest.Code c = SharedMemoryWitnessTest.DONE;
            for (int i = l.length - 1; i >= 0; i--) {
                c = call(l[i].split(" "), c);
            }
            codes[t] = c;
        }
        return SharedMemoryWitnessTest.program(List.of("x", "x1"), codes);
    }

    private static SharedMemoryWitnessTest.Code call(String[] c, SharedMemoryWitnessTest.Code k) {
        if (c[0].startsWith("send") || c[0].startsWith("recv")) {
            CommunicationModel m = switch (c[0].charAt(c[0].length() - 1)) {
                case 'a' -> CommunicationModel.ASYN;
                case 'p' -> CommunicationModel.P2P;
                case 'c' -> CommunicationModel.CD;
                default -> throw new IllegalArgumentException("unknown model in " + c[0]);
            };
            return switch (c[0].substring(0, c[0].length() - 1)) {
                case "send" -> new SharedMemoryWitnessTest.Sd(Integer.parseInt(c[1]), Integer.parseInt(c[2]), k, m);
                case "recvB" -> new SharedMemoryWitnessTest.Rb(null, SharedMemoryWitnessTest.any(k), m);
                case "recvNB" -> new SharedMemoryWitnessTest.Rn(null, k, SharedMemoryWitnessTest.any(k), m);
                default -> throw new IllegalArgumentException("unknown call " + c[0]);
            };
        }
        String x = c[1].equals("0") ? "x" : "x" + c[1];
        return switch (c[0]) {
            case "rd" -> new SharedMemoryWitnessTest.Ld(x, SharedMemoryWitnessTest.any(k));
            case "wr" -> new SharedMemoryWitnessTest.St(x, Integer.parseInt(c[2]), k);
            case "faa" -> new SharedMemoryWitnessTest.Faa(x, SharedMemoryWitnessTest.any(k));
            case "cas" -> new SharedMemoryWitnessTest.Cas(x, Integer.parseInt(c[2]), Integer.parseInt(c[3]),
                    SharedMemoryWitnessTest.any(k));
            default -> throw new IllegalArgumentException("unknown call " + c[0]);
        };
    }

    /** The iterations of the last {@link #compare} that ended at a collision. */
    private static int lastCollisions;

    /**
     * Compares one program.
     *
     * @return {@code null} if must reports exactly the explorer's graphs, each once, exhaustively; else what differs
     */
    static String compare(Case c) throws ReflectiveOperationException {
        Runnable body = program(c.program(), c.kinds());
        SharedMemoryWitnessTest.Recorder s = new SharedMemoryWitnessTest.Recorder();
        s.recordLean = c.kinds().equals(Case.CALLS);
        Throwable thrown = null;
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(x -> s)
                    .numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L)
                    .reportPath("build/test-results/lean-comparison").build())
                    .check(new JmcFunctionalTestTarget("lean-" + c.id().replace('/', '-'),
                            () -> MpProcess.runMain(body)));
        } catch (Throwable t) {
            thrown = t;
        }
        lastCollisions = s.collided;
        List<String> signatures = s.recordLean ? s.leanSignatures : s.signatures;
        Set<String> seen = new TreeSet<>(signatures);
        Set<String> lean = new TreeSet<>(c.graphs());
        List<String> bad = new ArrayList<>();
        if (thrown != null) {
            bad.add("threw " + thrown);
        }
        if (lean.size() != c.graphs().size()) {
            bad.add("the explorer reported a graph twice");
        }
        if (signatures.size() != seen.size()) {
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
        long collisions = 0;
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
                    collisions += lastCollisions;
                } catch (RuntimeException e) {
                    bad = "harness: " + e;
                }
                if (bad != null) {
                    differences++;
                    out.println("DIFF\t" + c.id() + "\t" + c.kinds() + "\t" + c.program() + "\t" + bad);
                    out.flush();
                }
            }
            out.println("RESULT programs " + (compared + skipped) + " compared " + compared + " skipped " + skipped
                    + " graphs " + graphs + " differences " + differences + " collisions " + collisions);
        }
        System.exit(differences == 0 ? 0 : 1);
    }
}
