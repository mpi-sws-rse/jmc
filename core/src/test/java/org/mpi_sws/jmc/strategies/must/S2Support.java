package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;

import java.io.File;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** What the tests of {@link PathSolver} share. The evaluator and the oracles use no solver. */
final class S2Support {

    static final String THREAD = "jmc-path-solver";
    /** Set by JavaSMT when it creates a Z3 context, also by the older solver path. */
    static final String JAVASMT_PROPERTY = "z3.skipLibraryLoad";
    static final SymBool TRUE = SymBool.of(true);

    private S2Support() {}

    static SymInt v(String name) {
        return SymInt.variable(name);
    }

    static SymInt n(BigInteger value) {
        return SymInt.of(value);
    }

    static BigInteger p2(int exponent) {
        return BigInteger.ONE.shiftLeft(exponent);
    }

    static BigInteger big(long value) {
        return BigInteger.valueOf(value);
    }

    static MpLabel.Constraint c(SymBool formula, boolean taken) {
        return new MpLabel.Constraint(formula, taken);
    }

    static List<MpLabel.Constraint> list(SymBool... formulas) {
        return Arrays.stream(formulas).map(f -> c(f, true)).toList();
    }

    static SymBool all(List<SymBool> formulas) {
        return formulas.stream().reduce(TRUE, SymBool::and);
    }

    // ---- the evaluator: iterative, each object once

    static boolean holds(SymBool f, Map<String, BigInteger> values) {
        return (Boolean) value(f, values);
    }

    private static Object value(Object root, Map<String, BigInteger> values) {
        Map<Object, Object> done = new IdentityHashMap<>();
        ArrayDeque<Object> open = new ArrayDeque<>();
        open.push(root);
        while (!open.isEmpty()) {
            Object node = open.peek();
            if (done.containsKey(node)) {
                open.pop();
                continue;
            }
            boolean missing = false;
            for (Object operand : operands(node)) {
                if (!done.containsKey(operand)) {
                    open.push(operand);
                    missing = true;
                }
            }
            if (!missing) {
                open.pop();
                done.put(node, node instanceof SymInt t ? number(t, done, values) : truth((SymBool) node, done));
            }
        }
        return done.get(root);
    }

    private static List<Object> operands(Object node) {
        if (node instanceof SymInt t) {
            return switch (t.kind()) {
                case CONSTANT, VARIABLE -> List.of();
                case NEGATION, MULTIPLE -> List.of(t.left());
                case SUM, DIFFERENCE -> List.of(t.left(), t.right());
            };
        }
        SymBool b = (SymBool) node;
        return switch (b.kind()) {
            case CONSTANT -> List.of();
            case NOT -> List.of(b.left());
            case AND, OR -> List.of(b.left(), b.right());
            case EQUAL, LESS, LESS_EQUAL -> List.of(b.leftTerm(), b.rightTerm());
        };
    }

    private static BigInteger number(SymInt t, Map<Object, Object> done, Map<String, BigInteger> values) {
        return switch (t.kind()) {
            case CONSTANT -> t.value();
            case VARIABLE -> {
                BigInteger value = values.get(t.name());
                assertTrue(value != null, "no value for " + t.name().length() + ":" + t);
                yield value;
            }
            case NEGATION -> ((BigInteger) done.get(t.left())).negate();
            case MULTIPLE -> ((BigInteger) done.get(t.left())).multiply(t.value());
            case SUM -> ((BigInteger) done.get(t.left())).add((BigInteger) done.get(t.right()));
            case DIFFERENCE -> ((BigInteger) done.get(t.left())).subtract((BigInteger) done.get(t.right()));
        };
    }

    private static Boolean truth(SymBool b, Map<Object, Object> done) {
        return switch (b.kind()) {
            case CONSTANT -> b.constantValue();
            case NOT -> !(Boolean) done.get(b.left());
            case AND -> (Boolean) done.get(b.left()) && (Boolean) done.get(b.right());
            case OR -> (Boolean) done.get(b.left()) || (Boolean) done.get(b.right());
            case EQUAL -> done.get(b.leftTerm()).equals(done.get(b.rightTerm()));
            case LESS -> ((BigInteger) done.get(b.leftTerm())).compareTo((BigInteger) done.get(b.rightTerm())) < 0;
            case LESS_EQUAL ->
                    ((BigInteger) done.get(b.leftTerm())).compareTo((BigInteger) done.get(b.rightTerm())) <= 0;
        };
    }

    /** Asks for a model of {@code f} under {@code kept}, which the solver holds, and evaluates both. */
    static Map<String, BigInteger> model(PathSolver p, List<SymBool> kept, SymBool f) {
        PathSolver.Solution s = p.model(f);
        assertEquals(Answer.SAT, s.answer(), () -> f + " " + p.unknownReason());
        assertTrue(holds(f, s.values()), () -> f + " is false in " + s.values());
        for (SymBool k : kept) {
            assertTrue(holds(k, s.values()), () -> "kept " + k + " is false in " + s.values());
        }
        return s.values();
    }

    /** {@code f} has solutions, and in all of them {@code name} has the value. */
    static void only(PathSolver p, SymBool f, String name, BigInteger value) {
        assertEquals(value, model(p, List.of(), f).get(name), f.toString());
        assertEquals(Answer.UNSAT, p.sat(f.and(v(name).ne(n(value)))), f.toString());
    }

    static void only(PathSolver p, SymBool f, String name, long value) {
        only(p, f, name, big(value));
    }

    /** {@code p_ij} for {@code pigeons} in {@code holes}: no solution if there are more pigeons, and hard to refute. */
    static SymBool pigeons(int pigeons, int holes) {
        SymBool all = TRUE;
        SymInt[][] in = new SymInt[pigeons][holes];
        for (int i = 0; i < pigeons; i++) {
            SymInt sum = SymInt.of(0);
            for (int j = 0; j < holes; j++) {
                in[i][j] = v("p" + i + "_" + j);
                all = all.and(in[i][j].ge(0)).and(in[i][j].le(1));
                sum = sum.plus(in[i][j]);
            }
            all = all.and(sum.ge(1));
        }
        for (int j = 0; j < holes; j++) {
            for (int i = 0; i < pigeons; i++) {
                for (int k = i + 1; k < pigeons; k++) {
                    all = all.and(in[i][j].eq(0).or(in[k][j].eq(0)));
                }
            }
        }
        return all;
    }

    /** The native libraries of Z3 that this JVM has loaded, with Z3's own version; empty if there is none. */
    static String natives() {
        try {
            Set<String> files = new TreeSet<>();
            for (String line : Files.readAllLines(Path.of("/proc/self/maps"))) {
                if (line.contains("libz3")) {
                    files.add(line.substring(line.indexOf('/')));
                }
            }
            return files.isEmpty() ? "" : "\nNATIVE " + com.microsoft.z3.Version.getFullVersion() + " " + files;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // ---- threads

    static List<Thread> solverThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().equals(THREAD)).toList();
    }

    static void awaitNoSolverThread() throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!solverThreads().isEmpty()) {
            if (System.nanoTime() > end) {
                fail("solver threads left: " + stacks());
            }
            Thread.sleep(5);
        }
    }

    static String stacks() {
        StringBuilder out = new StringBuilder();
        Thread.getAllStackTraces().forEach((t, stack) -> {
            out.append('\n').append(t);
            Arrays.stream(stack).limit(12).forEach(e -> out.append("\n    ").append(e));
        });
        return out.toString();
    }

    /** Runs {@code body} in a daemon thread. */
    static <T> CompletableFuture<T> start(Callable<T> body) {
        CompletableFuture<T> done = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try {
                done.complete(body.call());
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        }, "s2-caller");
        t.setDaemon(true);
        t.start();
        return done;
    }

    /** The result, which has to come within the time; otherwise all stacks are shown. */
    static <T> T within(long seconds, CompletableFuture<T> done) throws Exception {
        try {
            return done.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError("nothing after " + seconds + " s" + stacks());
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception x) {
                throw x;
            }
            throw new AssertionError(e.getCause());
        }
    }

    static <T> T bounded(Callable<T> body) throws Exception {
        return within(30, start(body));
    }

    // ---- a JVM of its own

    record Child(int exit, String out, long millis) {
        void ok(String expected) {
            assertTrue(exit == 0 && out.contains(expected), () -> "exit " + exit + " after " + millis + " ms\n" + out);
        }
    }

    static Child child(long seconds, List<String> options, Class<?> main, String... args) throws Exception {
        return child(seconds, System.getProperty("java.class.path"), options, main, args);
    }

    /** Runs {@code main}; a JVM that does not end in time is killed and has the exit code -1. */
    static Child child(long seconds, String classpath, List<String> options, Class<?> main, String... args)
            throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(options);
        command.addAll(List.of("-cp", classpath, main.getName()));
        command.addAll(List.of(args));
        File out = File.createTempFile("s2-child", ".out");
        File work = Files.createTempDirectory("s2-child").toFile();
        long begin = System.nanoTime();
        Process p = new ProcessBuilder(command).directory(work).redirectErrorStream(true).redirectOutput(out).start();
        try {
            boolean ended = p.waitFor(seconds, TimeUnit.SECONDS);
            if (!ended) {
                p.destroyForcibly().waitFor();
            }
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
            String text = Files.readString(out.toPath());
            System.out.println("CHILD " + main.getSimpleName() + " " + String.join(" ", args) + ": exit "
                    + (ended ? p.exitValue() : "KILLED") + " after " + millis + " ms\n"
                    + text.substring(0, Math.min(text.length(), 4000)));
            return new Child(ended ? p.exitValue() : -1, text, millis);
        } finally {
            p.destroyForcibly();
            out.delete();
            for (File f : work.listFiles()) {
                f.delete();
            }
            work.delete();
        }
    }

    /** Resident memory of this JVM in MB, after a collection. */
    static long residentMb() throws Exception {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(50);
        }
        String line = Files.readAllLines(Path.of("/proc/self/status")).stream()
                .filter(l -> l.startsWith("VmRSS")).findFirst().orElseThrow();
        return Long.parseLong(line.replaceAll("\\D", "")) / 1024;
    }

    /** After each test: no solver thread, no thread of a caller, and the same system properties and handler. */
    static final class Clean implements BeforeEachCallback, AfterEachCallback {
        private Properties before;
        private Thread.UncaughtExceptionHandler handler;

        @Override
        public void beforeEach(ExtensionContext context) {
            before = (Properties) System.getProperties().clone();
            handler = Thread.getDefaultUncaughtExceptionHandler();
        }

        @Override
        public void afterEach(ExtensionContext context) throws Exception {
            System.out.println("LOADED in the test JVM: " + natives());
            if (context.getExecutionException().isPresent()) {
                return;
            }
            awaitNoSolverThread();
            assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("s2-caller")),
                    () -> "callers left" + stacks());
            assertEquals(handler, Thread.getDefaultUncaughtExceptionHandler());
            assertTrue(Set.of(JAVASMT_PROPERTY).containsAll(changed(before)), () -> "changed " + changed(before));
        }
    }

    /** The names of the system properties that differ from {@code before}. */
    static Set<String> changed(Properties before) {
        Set<String> names = new TreeSet<>(before.stringPropertyNames());
        names.addAll(System.getProperties().stringPropertyNames());
        names.removeIf(k -> java.util.Objects.equals(before.getProperty(k), System.getProperty(k)));
        return Collections.unmodifiableSet(names);
    }
}
