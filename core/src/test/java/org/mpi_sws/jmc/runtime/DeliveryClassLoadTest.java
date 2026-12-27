package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * In a cold JVM, NO class at all (of JMC, of the JDK, of a library) is LOADED or INITIALIZED
 * while deliveries, a waiting reset and leftover posts contend for the delivery lock, including
 * when a leftover post is refused and when a strategy callback throws; the only records allowed
 * inside a window are the initialization and verification records of the marker that opens it.
 *
 * <p>A child JVM runs {@link Child} with {@code -Xlog:class+load=info,class+init=info} on its
 * standard output.
 * The child loads five marker classes ({@link Begin}, {@link Middle}, {@link End}, {@link Third},
 * {@link Last}) by name; their load lines cut the log into three windows. Window 1: two carriers
 * are inside the strategy at once (a second reader of the lock), the reset parks for the write
 * side, and a leftover carrier parks behind it. Window 2: the deliveries end, the reset runs on,
 * the leftover carrier gets the exit. Window 3, after the reset: a carrier of the new generation
 * is inside the strategy; while it stays there, a leftover carrier takes the read side beside it
 * and is refused with {@link LeftoverThreadExit}, and a carrier of the new generation whose
 * callback throws ends its delivery through the error path ({@link HaltExecutionException}). The
 * child turns the logger of {@link JmcRuntime} off before window 1, so that the error path logs
 * nothing.
 * {@code Generation.init()} (run by the static initialiser of {@link JmcRuntime}, before window 1)
 * is meant to have loaded everything these steps need from the lock and the exit path. The child
 * runs with the limit of the reset's bounded wait set through its system property to {@link
 * DeliveryWait#LONG_MS}, so the wait does not run out between the windows. Every wait of the child
 * is bounded: if a step is not seen (a reset that does not park, a thread that does not end), the
 * child prints {@code STUCK} and the reason and ends with {@link #STUCK_EXIT}.
 *
 * <p>Both loading ({@code class,load} records) and initialization ({@code class,init} records,
 * which also name a class the JVM verifies) are observed, on the JDK the test runs on (Temurin
 * 17.0.21; another JDK or log format is not parsed): ANY load record and ANY {@code class,init}
 * record inside a window fails the test, whatever the class, and the failure lists every such
 * record. There is no filter list: a class the strategy, the reset, the error handling of a
 * delivery or the JDK loads for the steps under test fails it as a class of the lock does. The
 * allow-list holds only the window's opening marker ({@link #offending} gives the reason). So
 * that the driver code of the windows cannot cause a record, the child runs the same driver
 * code once on a {@link Rehearsal} poster before window 1, and builds every object it uses in
 * the windows before window 1.
 *
 * <p>The reset's own work after its wait ({@code JmcRuntimeUtils.clearSyncLocks()}, which loads
 * and initialises {@code JmcRuntimeUtils} and {@code JmcRuntimeUtils$JmcSyncLocksStore}) and the
 * error handling of a delivery whose callback throws (the {@code catch (Exception)} of {@code
 * JmcRuntime.deliver}, which initialises {@link HaltExecutionException} and loads its {@code Type})
 * use classes of their own; neither is a step under test (the leftover check, the exit, the lock).
 * So that the windows show only what the steps under test load, the child rehearses both paths
 * before window 1, after the scheduler thread is idle: one complete reset (a {@link Resetter}),
 * then one delivery of the new generation ({@code "g0"}) whose callback throws and ends with
 * {@link HaltExecutionException}; the allow-list stays empty. This does not weaken the test: the
 * rehearsal takes the lock only uncontended (the read side once, the write side through the
 * timed {@code tryLock} of the reset's wait), and {@code Generation.init()} already takes both
 * sides uncontended and creates a {@link LeftoverThreadExit} before window 1 (untimed {@code
 * tryLock} there); what only contention or a refusal loads (a parked reset, a parked leftover
 * carrier, a refused carrier) is not rehearsed and is still observed in the windows. So that a
 * JDK that prints no {@code class,init} records cannot
 * make that half vacuous, the test first requires records naming the child's main class, the
 * marker {@link Begin} inside window 1, and the marker {@link Last}.
 */
class DeliveryClassLoadTest {

    /**
     * Bound of every wait of the child, in nanoseconds; the child ends with {@link #STUCK_EXIT}
     * when one runs out, well before the parent's limit of 60 s.
     */
    static final long CHILD_BOUND_NANOS = 15_000_000_000L;

    /** Exit value of a child that did not see a step of the scenario happen. */
    static final int STUCK_EXIT = 3;

    /** Prefix of the binary names of the marker classes; a constant, so naming loads nothing. */
    static final String MARKERS = "org.mpi_sws.jmc.runtime.DeliveryClassLoadTest$";

    /** Loaded by name before window 1, so that no marker load inside a window is the first. */
    static final class Warmup {}

    /** Marker: window 1 begins when it is loaded. */
    static final class Begin {}

    /** Marker: window 1 ends and window 2 begins when it is loaded. */
    static final class Middle {}

    /** Marker: window 2 ends when it is loaded. */
    static final class End {}

    /** Marker: window 3 begins when it is loaded. */
    static final class Third {}

    /** Marker: window 3 ends when it is loaded. */
    static final class Last {}

    /**
     * Strategy whose {@code updateEvent} counts its callers and then: for the threads named
     * {@code "g"} and {@code "g0"} (the rehearsal of g), throws {@link #failure}; for the thread
     * named {@code "e"}, spins until {@link
     * #releaseE}; for any other thread, spins until {@link #release}. It uses no lock, so that the
     * test's own synchronization loads nothing of the lock package.
     */
    static final class SpinStrategy implements SchedulingStrategy {
        /** Number of callers inside {@code updateEvent}. */
        final java.util.concurrent.atomic.AtomicInteger inside =
                new java.util.concurrent.atomic.AtomicInteger();
        /** Set to let every caller of {@code updateEvent} other than {@code "e"} return. */
        volatile boolean release;
        /** Set to let the caller {@code "e"} of {@code updateEvent} return. */
        volatile boolean releaseE;
        /** Thrown by {@code updateEvent} for the thread {@code "g"}; created before the windows. */
        final IllegalStateException failure = new IllegalStateException("callback fails");

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {}

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            inside.incrementAndGet();
            String name = Thread.currentThread().getName();
            if (name.equals("g") || name.equals("g0")) {
                throw failure;
            }
            if (name.equals("e")) {
                while (!releaseE) {
                    Thread.onSpinWait();
                }
                return;
            }
            while (!release) {
                Thread.onSpinWait();
            }
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            return null;
        }

        @Override
        public void resetIteration(int iteration) {}

        @Override
        public void teardown(JmcModelCheckerReport report) {}
    }

    /** A carrier of the generation current at its construction that posts one event. */
    static class Poster extends Thread implements GenerationCarrier {
        /** The carried generation. */
        private final long generation = Generation.current();
        /** The event to post, built before the windows. */
        private final JmcRuntimeEvent event =
                new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L);
        /** How the post ended: {@code "returned"} or the simple name of what it threw. */
        volatile String outcome = "not run";

        /**
         * Creates a daemon poster.
         *
         * @param name the thread name
         */
        Poster(String name) {
            super(name);
            setDaemon(true);
        }

        @Override
        public long carriedGeneration() {
            return generation;
        }

        /**
         * The step under test: posts the event.
         *
         * @throws Exception what the post throws
         */
        void post() throws Exception {
            JmcRuntime.updateEvent(event);
        }

        @Override
        public void run() {
            try {
                post();
                outcome = "returned";
            } catch (Throwable t) {
                outcome = t.getClass().getSimpleName();
            }
        }
    }

    /** Thrown by the {@link Rehearsal}; a class of the test that no step under test touches. */
    static final class RehearsalFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** Creates the failure. */
        RehearsalFailure() {
            super("rehearsal ends");
        }
    }

    /**
     * A poster whose {@link #post} touches no class of JMC: it parks in {@link #nap} until {@link
     * #go}, then throws a {@link RehearsalFailure}. Run by the child before window 1 through the
     * same driver code as the posters of the windows (start, {@code spinUntilWaitingIn}, the
     * {@code catch} and {@code getSimpleName} of {@link Poster#run}, the end of the thread, {@code
     * joinOrStuck}), so that whatever that driver code loads or initialises is loaded and
     * initialised before the windows open.
     */
    static final class Rehearsal extends Poster {
        /** Set to let {@link #nap} return. */
        volatile boolean go;
        /** Thrown at the end of {@link #post}; created before the rehearsal. */
        private final RehearsalFailure failure = new RehearsalFailure();

        /** Creates the daemon rehearsal poster. */
        Rehearsal() {
            super("rehearsal");
        }

        @Override
        void post() throws Exception {
            nap();
            throw failure;
        }

        /**
         * Sleeps (state {@code TIMED_WAITING}) in steps of 1 ms until {@link #go}.
         *
         * @throws InterruptedException if interrupted
         */
        void nap() throws InterruptedException {
            while (!go) {
                Thread.sleep(1);
            }
        }
    }

    /** A thread that is no carrier and ends iteration 0. */
    static final class Resetter extends Thread {
        /** Creates a daemon resetter. */
        Resetter() {
            super("resetter");
            setDaemon(true);
        }

        @Override
        public void run() {
            JmcRuntime.resetIteration(0);
        }
    }

    /** The program of the child JVM. */
    static final class Child {
        /** Not instantiated. */
        private Child() {}

        /**
         * Ends the child with {@link #STUCK_EXIT} after printing why.
         *
         * @param why what the child waited for and did not see
         */
        static void stuck(String why) {
            System.out.println("STUCK " + why);
            System.exit(STUCK_EXIT);
        }

        /**
         * Spins until {@code t} is parked ({@code WAITING} or {@code TIMED_WAITING}) in {@code
         * method} of the class named {@code className}; ends the child through {@link #stuck} if
         * {@code t} ends first or {@link #CHILD_BOUND_NANOS} pass.
         *
         * @param t the thread
         * @param className the binary name of the class, computed by the caller before the windows
         * @param method the method name
         */
        static void spinUntilWaitingIn(Thread t, String className, String method) {
            long deadline = System.nanoTime() + CHILD_BOUND_NANOS;
            while (t.isAlive() && System.nanoTime() - deadline < 0) {
                Thread.State s = t.getState();
                if (s == Thread.State.WAITING || s == Thread.State.TIMED_WAITING) {
                    for (StackTraceElement f : t.getStackTrace()) {
                        if (f.getClassName().equals(className)
                                && f.getMethodName().equals(method)) {
                            return;
                        }
                    }
                }
                Thread.onSpinWait();
            }
            stuck(t.getName() + " not seen parked in " + className + "." + method + "; it is "
                    + (t.isAlive() ? t.getState() : "ended"));
        }

        /**
         * Joins {@code t} for at most {@link #CHILD_BOUND_NANOS}; ends the child through {@link
         * #stuck} if it is still alive then.
         *
         * @param t the thread
         * @throws InterruptedException if the join is interrupted
         */
        static void joinOrStuck(Thread t) throws InterruptedException {
            t.join(TimeUnit.NANOSECONDS.toMillis(CHILD_BOUND_NANOS));
            if (t.isAlive()) {
                stuck(t.getName() + " did not end; it is " + t.getState());
            }
        }

        /**
         * Runs the scenario and prints {@code RESULT} with the outcomes of the posters a, b, c,
         * d, e, g and whether e was still inside the strategy at the end of window 3.
         *
         * @param args unused
         * @throws Exception if a marker class cannot be loaded or a join is interrupted
         */
        public static void main(String[] args) throws Exception {
            SpinStrategy s = new SpinStrategy();
            Configurator.setLevel(JmcRuntime.class.getName(), Level.OFF);
            JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(s).build());
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (t.getClass().getName().endsWith("Scheduler$SchedulerThread")) {
                    long deadline = System.nanoTime() + CHILD_BOUND_NANOS;
                    while (t.getState() != Thread.State.WAITING) {
                        if (System.nanoTime() - deadline >= 0) {
                            stuck("the scheduler thread is not idle; it is " + t.getState());
                        }
                        Thread.onSpinWait();
                    }
                }
            }
            // Rehearsal of the reset's own work and of the error handling of a delivery (see the
            // class comment): one complete, uncontended reset, then one delivery of the new
            // generation whose callback throws. The posters of the windows are built after it, so
            // that they carry the generation it leaves current.
            Resetter r0 = new Resetter();
            r0.start();
            joinOrStuck(r0);
            JmcRuntime.beginExecutionForTest();
            Poster g0 = new Poster("g0");
            g0.start();
            joinOrStuck(g0);
            if (!g0.outcome.equals("HaltExecutionException")) {
                stuck("the rehearsal delivery g0 ended with " + g0.outcome);
            }
            s.inside.set(0);
            Poster a = new Poster("a");
            Poster b = new Poster("b");
            Poster c = new Poster("c");
            Poster d = new Poster("d");
            Resetter r = new Resetter();
            ClassLoader l = Child.class.getClassLoader();
            String gen = Generation.class.getName();
            // Rehearsal of every driver call made inside the windows (Class.forName of a marker,
            // start, the spin on the inside count, spinUntilWaitingIn with getState and
            // getStackTrace, the catch and getSimpleName of Poster.run, the end of a thread,
            // joinOrStuck), on objects no step under test uses; the steps themselves (updateEvent,
            // resetIteration) are not rehearsed.
            Rehearsal h = new Rehearsal();
            Class.forName(MARKERS + "Warmup", true, l);
            h.start();
            while (s.inside.get() < 0) {
                Thread.onSpinWait();
            }
            spinUntilWaitingIn(h, Rehearsal.class.getName(), "nap");
            h.go = true;
            joinOrStuck(h);
            if (!h.outcome.equals("RehearsalFailure")) {
                stuck("the rehearsal ended with " + h.outcome);
            }
            Class.forName(MARKERS + "Begin", true, l);
            a.start();
            b.start();
            long bothInside = System.nanoTime() + CHILD_BOUND_NANOS;
            while (s.inside.get() < 2) {
                if (System.nanoTime() - bothInside >= 0) {
                    stuck("a and b not both seen inside the strategy; inside: " + s.inside.get());
                }
                Thread.onSpinWait();
            }
            r.start();
            spinUntilWaitingIn(r, gen, "awaitDeliveries");
            c.start();
            spinUntilWaitingIn(c, gen, "beginDelivery");
            Class.forName(MARKERS + "Middle", true, l);
            s.release = true;
            joinOrStuck(a);
            joinOrStuck(b);
            joinOrStuck(c);
            joinOrStuck(r);
            JmcRuntime.beginExecutionForTest();
            Class.forName(MARKERS + "End", true, l);
            Poster e = new Poster("e");
            Poster g = new Poster("g");
            Class.forName(MARKERS + "Third", true, l);
            e.start();
            long deadline = System.nanoTime() + CHILD_BOUND_NANOS;
            while (s.inside.get() < 3) {
                if (System.nanoTime() - deadline >= 0) {
                    stuck("e not seen inside the strategy");
                }
                Thread.onSpinWait();
            }
            d.start();
            joinOrStuck(d);
            g.start();
            joinOrStuck(g);
            boolean eInside = e.isAlive();
            Class.forName(MARKERS + "Last", true, l);
            s.releaseE = true;
            joinOrStuck(e);
            System.out.println("RESULT " + a.outcome + " " + b.outcome + " " + c.outcome + " "
                    + d.outcome + " " + e.outcome + " " + g.outcome + " e inside: " + eInside);
            JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/jmc-report"));
            System.exit(0);
        }
    }

    /**
     * Runs {@link Child} in a JVM that logs class loading and class initialization, and checks
     * that none of the three windows holds a load record or an initialization record other than
     * the allowed records of the window's opening marker.
     *
     * @throws Exception if the child cannot be started or its output read
     */
    @Test
    @Timeout(120)
    void noLockOrExitClassLoadedWhileDeliveriesContend() throws Exception {
        File out = Files.createTempFile("delivery-class-load", ".log").toFile();
        out.deleteOnExit();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(javaBin, "-Xlog:class+load=info,class+init=info",
                "-D" + DeliveryWait.PROPERTY + "=" + DeliveryWait.LONG_MS, "-cp",
                System.getProperty("java.class.path"), Child.class.getName())
                .redirectErrorStream(true).redirectOutput(out).start();
        boolean ended = child.waitFor(60, TimeUnit.SECONDS);
        if (!ended) {
            child.destroyForcibly();
        }
        assertTrue(ended, "the child JVM did not end within 60 s");
        List<String> lines = Files.readAllLines(out.toPath());
        assertEquals(0, child.exitValue(), "exit value of the child; last lines: "
                + lines.subList(Math.max(0, lines.size() - 20), lines.size()));

        int begin = indexOfLoad(lines, Begin.class.getName());
        int middle = indexOfLoad(lines, Middle.class.getName());
        int end = indexOfLoad(lines, End.class.getName());
        int third = indexOfLoad(lines, Third.class.getName());
        int last = indexOfLoad(lines, Last.class.getName());
        assertTrue(0 <= begin && begin < middle && middle < end && end < third && third < last,
                "marker lines at " + begin + ", " + middle + ", " + end + ", " + third + ", "
                        + last);
        int generation = indexOfLoad(lines, Generation.class.getName());
        assertTrue(0 <= generation && generation < begin,
                "the log names Generation before window 1 (the log is on and parsed)");
        assertTrue(lines.contains("RESULT returned returned LeftoverThreadExit LeftoverThreadExit"
                        + " returned HaltExecutionException e inside: true"),
                "outcomes of the posters a, b, c, d, e, g, and e still inside the strategy while"
                        + " d was refused and the callback of g threw");
        assertTrue(hasInitRecord(lines, -1, lines.size(), Child.class.getName())
                        && hasInitRecord(lines, begin, middle, Begin.class.getName())
                        && hasInitRecord(lines, -1, lines.size(), Last.class.getName()),
                "the [class,init] records do not name the child's main class, the marker Begin"
                        + " inside window 1 and the marker Last, all certainly initialised:"
                        + " -Xlog:class+init=info does not print a record per initialised class"
                        + " on this JDK (or its format is not parsed), so initialization inside"
                        + " the windows is not observed");
        assertEquals("window 1: [], window 2: [], window 3: []",
                "window 1: " + offending(lines, begin, middle, Begin.class.getName())
                        + ", window 2: " + offending(lines, middle, end, Middle.class.getName())
                        + ", window 3: " + offending(lines, third, last, Third.class.getName()),
                "classes loaded or named by a [class,init] record (initialised or verified)"
                        + " while deliveries contended; every such record is listed");
    }

    /**
     * Returns the class names a {@code class,init} record names, in dotted form. HotSpot 17
     * prints, at info level, {@code [..][info][class,init] N Initializing
     * 'org/mpi_sws/jmc/runtime/Generation'(no method) (0x...)} before running (or skipping) the
     * initializer of each class, and {@code Start class verification for: a.b.C} when it verifies
     * one. The parser does not rely on either form: it takes every token of the record made of
     * name characters, turns {@code /} into {@code .} and keeps it.
     *
     * @param line a line of the log
     * @return the names, empty if the line is no {@code class,init} record
     */
    private static List<String> initNames(String line) {
        List<String> out = new ArrayList<>();
        int at = line.indexOf("class,init");
        if (at < 0) {
            return out;
        }
        for (String token : line.substring(at + "class,init".length())
                .split("[^A-Za-z0-9_$./]+")) {
            if (!token.isEmpty()) {
                out.add(token.replace('/', '.'));
            }
        }
        return out;
    }

    /**
     * Whether a {@code class,init} record strictly between two indices names {@code name}.
     *
     * @param lines the log
     * @param from the first index (excluded; -1 for the start of the log)
     * @param to the last index (excluded)
     * @param name the binary class name
     * @return whether one does
     */
    static boolean hasInitRecord(List<String> lines, int from, int to, String name) {
        for (int i = Math.max(0, from + 1); i < to; i++) {
            if (initNames(lines.get(i)).contains(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns every record strictly between two indices that the window does not allow, as
     * {@code "load <class>"} or {@code "init <record text>"}. Every {@code class,load} record is
     * offending. A {@code class,init} record is allowed only if the class names it holds (its
     * tokens containing a {@code .}, after {@code /} to {@code .}) are not empty and all equal
     * {@code marker}; a record without such a name is offending too, since what it is about is
     * not known.
     *
     * <p>The allow-list is the window's opening marker and nothing else: the child initialises
     * it through {@code Class.forName(.., true, ..)} right after its load record, which opens the
     * window, so its initialization and verification records fall inside the window. The
     * driver's other calls inside the windows were rehearsed before window 1 (see {@link
     * Rehearsal}), and the classes of the child (posters, strategy, events, the failure of {@code
     * "g"}) are created before window 1, so neither is allow-listed.
     *
     * @param lines the log
     * @param from the first index (excluded)
     * @param to the last index (excluded)
     * @param marker the binary name of the window's opening marker
     * @return the offending records, in log order
     */
    static List<String> offending(List<String> lines, int from, int to, String marker) {
        List<String> out = new ArrayList<>();
        for (int i = from + 1; i < to; i++) {
            String line = lines.get(i);
            int at = line.indexOf("[class,load] ");
            if (at >= 0) {
                String rest = line.substring(at + "[class,load] ".length());
                int space = rest.indexOf(' ');
                out.add("load " + (space < 0 ? rest : rest.substring(0, space)));
                continue;
            }
            int init = line.indexOf("class,init");
            if (init < 0) {
                continue;
            }
            boolean named = false;
            boolean allowed = true;
            for (String name : initNames(line)) {
                if (name.contains(".")) {
                    named = true;
                    allowed &= name.equals(marker);
                }
            }
            if (!named || !allowed) {
                out.add("init " + line.substring(init).trim());
            }
        }
        return out;
    }

    /**
     * Returns the index of the class-load line of {@code name}, or -1.
     *
     * @param lines the log
     * @param name the binary class name
     * @return the line index
     */
    static int indexOfLoad(List<String> lines, String name) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains("[class,load] " + name + " ")) {
                return i;
            }
        }
        return -1;
    }
}
