package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The first loading of a class of JMC by a process of a cutoff run, for every use of the symbolic values
 * (DESIGN-A 4.5; the manner of {@code LifecycleLinkageMain}). A failed load is no failure of the program: the verdict
 * is never UNSAFE, and it is SAFE only if nothing failed. Each run has a JVM of its own.
 */
class S1LinkageTest {

    /** Identity of the thread that is watched. */
    private static final String THREAD = "s1.linkage.thread";
    /** What is done with its loads: "record", "all" (all fail), or the name of the class whose load fails. */
    private static final String MODE = "s1.linkage.mode";

    /** What the program does with the error of a failed load. */
    private static final List<String> ENDINGS = List.of("swallowed", "then-assert", "propagates");

    /** A message with a term. */
    record Term(SymBool formula, SymInt term) implements MpMessage {}

    // ------------------------------------------------------------------ the child

    /** Loads everything but the JDK itself. */
    private static final class Loader extends URLClassLoader {
        Loader(URL[] urls) {
            super(urls, ClassLoader.getPlatformClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.startsWith("org.mpi_sws.jmc.") && !name.startsWith(S1LinkageTest.class.getName())
                    && Integer.toString(System.identityHashCode(Thread.currentThread()))
                    .equals(System.getProperty(THREAD))) {
                String mode = System.getProperty(MODE);
                if (mode.equals("all") || mode.equals(name)) {
                    System.out.println("S1-FAILED " + name);
                    throw new NoClassDefFoundError(name);
                }
                System.out.println("S1-LOADED " + name);
            }
            return super.findClass(name);
        }
    }

    /** The child JVM. */
    static final class Main {
        private Main() {}

        /**
         * Loads {@link Program} by the class loader above and runs it.
         *
         * @param args mode, operation, ending
         * @throws Exception if the child cannot be set up
         */
        public static void main(String[] args) throws Exception {
            System.setProperty(MODE, args[0]);
            List<URL> urls = new ArrayList<>();
            for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
                urls.add(Path.of(entry).toUri().toURL());
            }
            Loader loader = new Loader(urls.toArray(new URL[0]));
            Thread.currentThread().setContextClassLoader(loader);
            var run = loader.loadClass(Program.class.getName()).getDeclaredMethod("run", String.class, String.class);
            run.setAccessible(true);
            run.invoke(null, args[1], args[2]);
        }
    }

    /** The checked program. */
    static final class Program {
        private Program() {}

        private static SymBool positive() {
            return SymInt.variable("x").gt(0);
        }

        /** The uses, by name: "eval-" evaluates a condition, "text-" formats a term. */
        private static Map<String, Runnable> operations() {
            Map<String, Runnable> m = new LinkedHashMap<>();
            m.put("variable", () -> SymInt.variable("x"));
            m.put("constant", () -> SymInt.of(3));
            m.put("true", () -> SymBool.of(true));
            m.put("terms", () -> {
                SymInt x = SymInt.variable("x");
                SymInt t = x.plus(1).minus(x).negate().times(3).plus(x.times(SymInt.of(2)));
                t.eq(x).and(t.ne(1)).or(t.lt(x).not()).and(t.le(1)).and(t.gt(1)).and(t.ge(x)).and(SymBool.of(true));
            });
            m.put("folding", () -> SymInt.of(2).times(SymInt.of(3)).minus(1).lt(7).not().or(SymBool.of(true)));
            m.put("compare", () -> {
                positive().equals(positive());
                positive().hashCode();
            });
            m.put("text-toString", () -> {
                SymInt x = SymInt.variable("x");
                x.plus(1).minus(x).negate().times(3).toString();
                x.lt(1).and(x.le(1)).or(x.eq(1).not()).toString();
                SymBool.of(true).toString();
            });
            m.put("accessors", () -> {
                positive().kind();
                positive().leftTerm().kind();
                positive().rightTerm().name();
            });
            m.put("text-of-a-refusal", () -> {
                try {
                    SymInt.variable("x").times(SymInt.variable("y"));
                } catch (IllegalArgumentException e) {
                    // refused, as documented
                }
            });
            m.put("wrong-accessor", () -> {
                try {
                    SymInt.of(1).name();
                } catch (IllegalStateException e) {
                    // refused, as documented
                }
            });
            m.put("message", () -> {
                Channel.send(CommunicationModel.ASYN, MpProcess.self(), new Term(positive(), SymInt.of(1)));
                Channel.recv(CommunicationModel.ASYN);
            });
            m.put("constant-condition", () -> {
                Symbolic.eval(SymBool.of(false));
                Symbolic.check(SymInt.of(1).lt(2));
                Symbolic.check(SymBool.of(true), "m");
                Symbolic.assume(SymBool.of(true));
            });
            m.put("null-condition", () -> {
                try {
                    Symbolic.eval(null);
                } catch (NullPointerException e) {
                    // refused, as documented
                }
            });
            // for the control: a class of JMC that no cutoff run loads; a method reference would load it at once
            m.put("control", () -> new JmcBooleanFormula());
            m.put("eval-eval", () -> Symbolic.eval(positive()));
            m.put("eval-check", () -> Symbolic.check(positive()));
            m.put("eval-check-message", () -> Symbolic.check(positive(), "m"));
            m.put("eval-assume", () -> Symbolic.assume(positive()));
            return m;
        }

        static void run(String operation, String ending) {
            Runnable use = operations().get(operation);
            String[] failed = {"none"};
            Runnable program = () -> MpProcess.create("p").start(() -> {
                Throwable failure = null;
                System.setProperty(THREAD, Integer.toString(System.identityHashCode(Thread.currentThread())));
                try {
                    use.run();
                } catch (Throwable t) {
                    failure = t;
                } finally {
                    System.clearProperty(THREAD);
                }
                if (failure != null) {
                    failed[0] = failure.getClass().getSimpleName();
                    if (ending.equals("then-assert")) {
                        throw new AssertionError("the use failed");
                    }
                    if (ending.equals("propagates")) {
                        Program.<RuntimeException>sneaky(failure);
                    }
                }
            });
            String out;
            try {
                CutoffRun.Result r = CutoffRun.run(program, CutoffRun.Options.defaults()
                        .withFailures(List.of(Throwable.class)).withReportPath("build/test-results/s1-linkage"));
                out = r.verdict().kind() + " " + r.verdict().reason() + " " + r.verdict().detail();
            } catch (Throwable t) {
                out = "REFUSED " + t;
            }
            System.out.println("S1-RESULT " + failed[0] + " " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> void sneaky(Throwable t) throws T {
            throw (T) t;
        }
    }

    // ------------------------------------------------------------------ the parent

    /** The lines of a child after the given word; exactly one result line is required. */
    private record Child(String failed, String verdict, List<String> loaded, List<String> lost) {}

    private static Child child(String mode, String operation, String ending) throws Exception {
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), Main.class.getName(), mode, operation, ending)
                .redirectErrorStream(true).start();
        String out = S1RefusalTest.output(p);
        List<String> results = lines(out, "S1-RESULT ");
        assertEquals(1, results.size(), mode + " " + operation + " " + ending + "\n" + out);
        String[] r = results.get(0).split(" ", 2);
        Child child = new Child(r[0], r[1], lines(out, "S1-LOADED "), lines(out, "S1-FAILED "));
        System.out.println("S1 linkage " + mode + " " + operation + " " + ending + ": " + child);
        return child;
    }

    private static List<String> lines(String out, String prefix) {
        return out.lines().filter(l -> l.startsWith(prefix)).map(l -> l.substring(prefix.length())).toList();
    }

    /** What is wrong with the verdict, or null. */
    private static String wrong(String operation, Child c) {
        boolean evaluates = operation.startsWith("eval-");
        boolean good = c.verdict().startsWith("UNKNOWN ")
                || !evaluates && c.failed().equals("none") && c.verdict().startsWith("SAFE ");
        return good ? null : c.toString();
    }

    private static List<String> uses(String kind) {
        return Program.operations().keySet().stream().filter(n -> !n.equals("control")).filter(n ->
                kind.isEmpty() ? !n.startsWith("eval-") && !n.startsWith("text-") : n.startsWith(kind)).toList();
    }

    private static void neverWrong(List<String> operations) throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String operation : operations) {
            // which classes a process is the first to load; each of these loads can fail
            Child recorded = child("record", operation, "swallowed");
            List<String> modes = new ArrayList<>(List.of("all"));
            modes.addAll(new TreeSet<>(recorded.loaded()));
            for (String mode : modes) {
                for (String ending : ENDINGS) {
                    String w = wrong(operation, child(mode, operation, ending));
                    if (w != null) {
                        wrong.add(operation + ", load of " + mode + " fails, " + ending + ": " + w);
                    }
                }
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " wrong verdicts:\n" + String.join("\n", wrong));
    }

    /** {@code eval}, {@code check} and {@code assume} of a condition: UNKNOWN, whatever fails. */
    @Test
    void failedLoad_inAnEvaluation_isUnknown() throws Exception {
        neverWrong(uses("eval-"));
    }

    /** Terms, constant conditions and messages: UNKNOWN if a load failed, else SAFE. */
    @Test
    void failedLoad_inATerm_isUnknown() throws Exception {
        neverWrong(uses(""));
    }

    /** The text of a term, asked for by the program or in the refusal of a product: as for the terms. */
    @Test
    void failedLoad_inTheTextOfATerm_isUnknown() throws Exception {
        neverWrong(uses("text-"));
    }

    /** No class of the symbolic values is loaded by a process: all are there before the run starts. */
    @Test
    void symbolicClasses_areLoadedBeforeTheRun() throws Exception {
        Map<String, List<String>> late = new LinkedHashMap<>();
        for (String operation : Program.operations().keySet()) {
            if (operation.equals("control")) {
                continue;
            }
            Child c = child("record", operation, "swallowed");
            List<String> symbolic = c.loaded().stream().filter(n -> n.startsWith("org.mpi_sws.jmc.mp.symbolic.")
                    || n.startsWith("org.mpi_sws.jmc.api.mp.Symbolic")).toList();
            if (!symbolic.isEmpty()) {
                late.put(operation, symbolic);
            }
        }
        assertEquals(Map.of(), late, "classes that a process is the first to load");
    }

    /** The control: the first load by a process is seen, and it fails if so set. */
    @Test
    void theLoader_failsTheLoadsOfTheProcess() throws Exception {
        Child seen = child("record", "control", "swallowed");
        String first = JmcBooleanFormula.class.getName();
        assertTrue(seen.failed().equals("none") && seen.loaded().contains(first), seen.toString());
        Child c = child("all", "control", "swallowed");
        assertTrue(c.failed().equals("NoClassDefFoundError") && !c.lost().isEmpty(), c.toString());
        Child normal = child("record", "constant-condition", "swallowed");
        assertTrue(normal.failed().equals("none") && normal.verdict().startsWith("SAFE "), normal.toString());
    }
}
