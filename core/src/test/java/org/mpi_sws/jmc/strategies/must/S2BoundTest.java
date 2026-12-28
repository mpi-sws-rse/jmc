package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNKNOWN;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2StaleTest.field;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.bounded;
import static org.mpi_sws.jmc.strategies.must.S2Support.c;
import static org.mpi_sws.jmc.strategies.must.S2Support.holds;
import static org.mpi_sws.jmc.strategies.must.S2Support.n;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Round 4, tests 58, 62 and 63: the replacement of a context that has grown too large, a full heap, and errors in the
 * calling thread.
 */
@ExtendWith(S2Support.Clean.class)
class S2BoundTest {

    // ---- the replacement at the bound

    /** A context whose conditions fix all variables but those of closed levels, so the evaluator decides. */
    private static final class Fixed {
        private final PathSolver p;
        private final int size;
        private final int own;
        private final Map<String, BigInteger> values = new HashMap<>();
        private final ArrayDeque<String> levels = new ArrayDeque<>();

        Fixed(PathSolver p, int size, int own, Random r) {
            this.p = p;
            this.size = size;
            this.own = own;
            reset(r);
        }

        /** The names are the same in all contexts, the values are not. */
        private BigInteger filler(int i) {
            return big(1_000L * own + i);
        }

        void reset(Random r) {
            values.clear();
            levels.clear();
            List<MpLabel.Constraint> kept = new ArrayList<>();
            for (String name : List.of("x", "y", "z")) {
                values.put(name, new BigInteger(70, r).subtract(S2Support.p2(69)));
                kept.add(c(v(name).eq(n(values.get(name))), true));
            }
            for (int i = 0; i < size; i++) {
                values.put("f" + i, filler(i));
                kept.add(i % 2 == 0 ? c(v("f" + i).eq(n(filler(i))), true) : c(v("f" + i).ne(n(filler(i))), false));
            }
            java.util.Collections.shuffle(kept, r);
            p.reset(TRUE, kept);
        }

        void level(Random r) {
            if (levels.size() < 6 && (levels.isEmpty() || r.nextInt(5) < 3)) {
                String name = "l" + levels.size();
                p.push();
                levels.push(name);
                values.put(name, big(r.nextInt(1000)));
                p.assertBranch(v(name).eq(n(values.get(name))), true);
            } else {
                p.pop();
                values.remove(levels.pop());
            }
        }

        /** With numbers that were never used before. */
        private SymBool fresh(Random r) {
            SymInt sum = SymInt.of(0);
            BigInteger at = BigInteger.ZERO;
            for (String name : List.of("x", "y", "z")) {
                BigInteger k = new BigInteger(60, r);
                sum = sum.plus(v(name).times(k));
                at = at.add(values.get(name).multiply(k));
            }
            SymInt bound = n(at.add(big(r.nextInt(3) - 1)));
            return switch (r.nextInt(3)) {
                case 0 -> sum.eq(bound);
                case 1 -> sum.lt(bound);
                default -> bound.le(sum);
            };
        }

        /** A solution, in which every kept condition shows: each fixes a variable. */
        void askForAll(Random r) {
            SymBool f = fresh(r);
            while (!holds(f, values)) {
                f = fresh(r);
            }
            PathSolver.Solution s = p.model(f);
            assertEquals(SAT, s.answer(), "WRONG " + f + " " + p.unknownReason());
            assertEquals(values, s.values(), "WRONG model");
        }

        /** A question and its answer; the last kind is about a variable of a level that is closed or never opened. */
        void ask(Random r, int modelOne) {
            int kind = r.nextInt(12);
            SymBool f = fresh(r);
            boolean some = holds(f, values);
            if (kind == 0 && size > 0) {
                int i = r.nextInt(size);
                f = f.or(TRUE).and(v("f" + i).ne(n(filler(i))));
                some = false;
            } else if (kind == 1 && !levels.isEmpty()) {
                String name = levels.stream().skip(r.nextInt(levels.size())).findFirst().orElseThrow();
                f = f.or(v(name).eq(n(values.get(name).add(big(1)))));
            } else if (kind == 2) {
                // Free here: kept in no open level.
                f = f.or(v("l" + (levels.size() + r.nextInt(2))).eq(r.nextInt()));
                some = true;
            }
            if (r.nextInt(modelOne) == 0) {
                PathSolver.Solution s = p.model(f);
                assertEquals(some ? SAT : UNSAT, s.answer(), "WRONG " + f + " " + p.unknownReason());
                if (some) {
                    values.forEach((name, value) -> assertEquals(value, s.values().get(name), "WRONG " + name));
                    assertTrue(s.values().size() <= values.size() + 1);
                }
            } else {
                assertEquals(some ? SAT : UNSAT, p.sat(f), "WRONG " + f + " " + p.unknownReason());
            }
        }
    }

    /** Questions to several contexts of one solver, over many replacements; what was open at those is counted. */
    static String cross(long seed, int questions, int... sizes) throws Exception {
        Random r = new Random(seed);
        try (PathSolver first = new PathSolver()) {
            SolverService service = (SolverService) field(first, "service");
            List<Fixed> all = new ArrayList<>();
            for (int i = 0; i < sizes.length; i++) {
                all.add(new Fixed(i == 0 ? first : first.newContext(TRUE, List.of()), sizes[i], i, r));
            }
            int replaced = 0;
            int levels = 0;
            int injected = 0;
            long slowest = 0;
            for (int q = 0; q < questions; q++) {
                Fixed f = all.get(r.nextInt(all.size()));
                if (r.nextInt(Math.max(3_000, 3 * f.size)) == 0) {
                    f.reset(r);
                }
                if (r.nextInt(10) == 0) {
                    f.level(r);
                }
                if (r.nextInt(50_000) == 0) {
                    first.injectUnknown(0);
                    assertEquals(UNKNOWN, f.p.sat());
                    assertEquals(SAT, f.p.sat());
                    injected++;
                }
                int before = service.generation();
                long begin = System.nanoTime();
                if (size(service) + 200 > (long) field(service, "bound")) {
                    // Perhaps the one that is asked after the replacement.
                    f.askForAll(r);
                } else {
                    f.ask(r, Math.max(20, f.size));
                }
                slowest = Math.max(slowest, System.nanoTime() - begin);
                if (service.generation() != before) {
                    replaced++;
                    levels += f.levels.isEmpty() ? 0 : 1;
                    // Directly after it: each context has its own conditions, and a model.
                    for (Fixed g : all) {
                        g.ask(r, 1);
                        assertEquals(SAT, g.p.sat());
                    }
                }
            }
            return "BOUND kept " + java.util.Arrays.toString(sizes) + ": questions " + questions + ", replacements "
                    + replaced + ", with open levels " + levels + ", injected " + injected + ", slowest "
                    + slowest / 1_000_000 + " ms";
        }
    }

    @Test
    void t58a_replacementsWithFewConditions() throws Exception {
        String s = cross(1, 60_000, 0, 100);
        System.out.println(s);
        assertTrue(s.matches(".*replacements [3-9].*open levels [1-9].*"), s);
    }

    @Test
    void t58b_replacementsWithManyConditions() throws Exception {
        String s = cross(2, 40_000, 5_000, 0, 100);
        System.out.println(s);
        assertTrue(s.matches(".*replacements [1-9].*"), s);
    }

    /** A deadline that ends within the replacement: no wrong answer, and the next question is right. */
    @Test
    void t58c_theDeadlineMeetsAReplacement() throws Exception {
        int[] count = new int[2];
        try (PathSolver p = new PathSolver()) {
            SolverService service = (SolverService) field(p, "service");
            Random r = new Random(3);
            Fixed f = new Fixed(p, 5_000, 0, r);
            f.level(r);
            for (int wait = 1; wait < 300; wait = wait * 3 / 2 + 1) {
                // Up to just below the bound, whatever it is now.
                while (size(service) + 60 < (long) field(service, "bound")) {
                    f.ask(r, 1_000_000);
                }
                int before = service.generation();
                while (service.generation() == before) {
                    p.setDeadline(System.nanoTime() + wait * 1_000_000L);
                    SymBool q = f.fresh(r);
                    long begin = System.nanoTime();
                    PathSolver.Answer a = p.sat(q);
                    long millis = (System.nanoTime() - begin) / 1_000_000;
                    assertTrue(millis < wait + 3_000, millis + " ms");
                    assertTrue(a == UNKNOWN || a == (holds(q, f.values) ? SAT : UNSAT), "WRONG " + a);
                    count[a == UNKNOWN ? 0 : 1]++;
                    if (a == UNKNOWN) {
                        break;
                    }
                }
                p.clearDeadline();
                f.ask(r, 1);
                f.ask(r, 1);
            }
        }
        System.out.println("DEADLINE at the bound: unknown " + count[0] + ", answered " + count[1]);
        assertTrue(count[0] > 0);
    }

    /** More formulas are needed than the bound: the context is replaced once at most, not at each question. */
    @Test
    void t58e_manyNeededFormulas() throws Exception {
        try (PathSolver p = new PathSolver()) {
            SolverService service = (SolverService) field(p, "service");
            Fixed f = new Fixed(p, 60_000, 0, new Random(5));
            assertEquals(SAT, p.sat());
            assertTrue(size(service) > 110_000, "" + size(service));
            int before = service.generation();
            Random r = new Random(6);
            for (int i = 0; i < 20; i++) {
                f.askForAll(r);
            }
            assertTrue(service.generation() - before <= 1, service.generation() - before + " replacements");
        }
    }

    private static long size(SolverService s) throws Exception {
        return ((Map<?, ?>) field(s, "formulas")).size() + ((Map<?, ?>) field(s, "variables")).size();
    }

    /** Different questions without end, in a small heap. */
    @Test
    void t58d_differentQuestionsKeepTheMemory() throws Exception {
        S2Support.Child c =
                S2Support.child(300, List.of("-Xmx96m"), S2ReleaseTest.Grow.class, "different", "5", "100000");
        c.ok("\nDONE");
        List<Integer> resident = java.util.regex.Pattern.compile("resident (\\d+) MB").matcher(c.out()).results()
                .map(m -> Integer.parseInt(m.group(1))).toList();
        assertEquals(6, resident.size());
        assertTrue(resident.get(5) - resident.get(1) < 300, resident + " MB");
    }

    /** For long runs by hand, in a JVM of its own. */
    static final class Cross {
        private Cross() {}

        /**
         * Prints OK if no answer was wrong.
         *
         * @param args seed, questions, the numbers of kept conditions of the contexts
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            int[] sizes = java.util.Arrays.stream(args).skip(2).mapToInt(Integer::parseInt).toArray();
            System.out.println(cross(Long.parseLong(args[0]), Integer.parseInt(args[1]), sizes) + S2Support.natives()
                    + "\nOK");
        }
    }

    // ---- a full heap

    /** One question that needs more memory than there is, asked of the solver thread. */
    static final class Full {
        private Full() {}

        /**
         * Prints what the call that meets the error gets, and the later ones.
         *
         * @param args the length of a chain of additions
         */
        public static void main(String[] args) {
            PathSolver p = new PathSolver();
            p.reset(v("x").gt(0), List.of());
            SymInt t = v("x");
            for (int i = 0; i < Integer.parseInt(args[0]); i++) {
                t = t.plus(1);
            }
            for (int i = 0; i < 3; i++) {
                long begin = System.nanoTime();
                String got;
                try {
                    got = "ANSWER " + p.sat(t.gt(0)) + " " + p.unknownReason();
                } catch (Failure e) {
                    got = "FAILURE " + (e.getCause() instanceof OutOfMemoryError);
                }
                System.out.println("\nFULL " + i + " " + got + " " + (System.nanoTime() - begin) / 1_000_000 + " ms");
            }
            long begin = System.nanoTime();
            p.close();
            System.out.println("CLOSED " + p.terminated() + " " + (System.nanoTime() - begin) / 1_000_000 + " ms");
        }
    }

    /** F7: a real OutOfMemoryError is a Failure with this cause, long before the limit of 60 s. */
    @Test
    void t62_aFullHeap() throws Exception {
        for (int megabytes : new int[] {48, 96, 192}) {
            S2Support.Child c = S2Support.child(120, List.of("-XX:+UseSerialGC", "-Xmx" + megabytes + "m"), Full.class,
                    "" + megabytes * 4_000);
            c.ok("FULL 0 FAILURE true ");
            c.ok("FULL 1 FAILURE true ");
            c.ok("FULL 2 FAILURE true ");
            c.ok("CLOSED true ");
            assertTrue(c.millis() < 30_000, c.millis() + " ms");
        }
    }

    // ---- errors in the calling thread

    /** What the solver holds, read inside: the numbers of conditions and levels, and the last condition. */
    private record Held(long number, int kept, int marks, SymBool last) {
        static Held of(PathSolver p) throws Exception {
            Object state = field(p, "state");
            List<?> kept = (List<?>) field(state, "kept");
            return new Held((long) field(state, "number"), kept.size(), ((List<?>) field(state, "marks")).size(),
                    kept.isEmpty() ? null : (SymBool) kept.get(kept.size() - 1));
        }
    }

    /** An operation and the state after it, in terms of the state before. */
    private record Change(String name, Consumer<PathSolver> run, int kept, int marks) {}

    /** Many levels in a full heap, so that a push needs memory that can be missing. */
    private static int levels(int size) {
        return size > 100 ? size : 0;
    }

    private static List<Change> changes(int size) {
        List<MpLabel.Constraint> next = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            next.add(c(v("x").eq(i - size), false));
        }
        next.add(c(v("x").eq(2), true));
        int levels = levels(size);
        return List.of(new Change("reset", p -> p.reset(TRUE, next), size + 2, 0),
                new Change("assert", p -> p.assertBranch(v("y").eq(3), true), size + 4, levels + 1),
                new Change("push", PathSolver::push, size + 3, levels + 2),
                new Change("pop", PathSolver::pop, size + 2, levels),
                new Change("sat", p -> p.sat(v("x").eq(1)), size + 3, levels + 1),
                new Change("branches", p -> p.branches(v("x").eq(1)), size + 3, levels + 1));
    }

    /** {@code size + 2} conditions with x = 1, and one on a level. */
    private static Held prepare(PathSolver p, int size) throws Exception {
        List<MpLabel.Constraint> kept = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            kept.add(c(v("x").eq(i - size), false));
        }
        kept.add(c(v("x").eq(1), true));
        p.reset(TRUE, kept);
        for (int i = 0; i < levels(size); i++) {
            p.push();
        }
        p.push();
        p.assertBranch(v("z").eq(1), true);
        return Held.of(p);
    }

    /** How often a question was not noticed any more after an error in the caller of an earlier one. */
    private static int deaf;

    /** The old state or the new one, the lock is free, and the answers fit. Returns whether it is the new one. */
    private static boolean verify(PathSolver p, Held old, Change c, boolean ask) throws Exception {
        Held now = Held.of(p);
        boolean changed = !now.equals(old);
        if (changed) {
            assertEquals(List.of(c.kept, c.marks), List.of(now.kept, now.marks), c.name + ": " + now);
        }
        ReentrantLock turn = (ReentrantLock) field(field(p, "service"), "turn");
        assertTrue(!turn.isLocked(), c.name + ": the lock is still held: " + turn);
        if (ask) {
            int x = changed && c.name.equals("reset") ? 2 : 1;
            PathSolver.Answer a = bounded(() -> p.sat(now.number, v("x").ne(x)));
            if (a == UNKNOWN && c.name.matches("sat|branches")) {
                // F9: the thread sleeps although the queue is not empty.
                deaf++;
                return changed;
            }
            assertEquals(UNSAT, a, c.name);
            assertEquals(SAT, bounded(() -> p.sat(now.number, v("x").eq(x))), c.name);
        }
        return changed;
    }

    /** Runs {@code body} at the {@code k}-th stack frame from the end of the stack. */
    static void deep(Runnable body, int[] k) {
        try {
            deep(body, k);
        } catch (StackOverflowError e) {
            if (k[0] < 0 || k[0]-- > 0) {
                throw e;
            }
            body.run();
        }
    }

    /** The stack ends at every point inside each operation, frame by frame. */
    @Test
    void t63a_stackOverflowInTheCaller() throws Exception {
        S2Support.Child c = S2Support.child(400, List.of(), Deep.class);
        c.out().lines().filter(l -> l.startsWith("STACK sat") || l.startsWith("STACK branches")
                || l.startsWith("LEFT")).forEach(System.out::println);
        c.ok("\nOK");
    }

    /** The body of 63a, in a JVM of its own: before the repair of F9 some solver threads never ended. */
    static final class Deep {
        private Deep() {}

        /**
         * Prints OK if the old or the new state was found each time.
         *
         * @param args none
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            overflows();
            long end = System.nanoTime() + 5_000_000_000L;
            while (!S2Support.solverThreads().isEmpty() && System.nanoTime() < end) {
                Thread.sleep(5);
            }
            int left = S2Support.solverThreads().size();
            System.out.println("LEFT after close: " + left);
            assertEquals(0, left);
            System.out.println("\nOK");
        }
    }

    private static void overflows() throws Exception {
        for (Change c : changes(5)) {
            // Loads the classes: an error while a class is loaded would be another subject.
            try (PathSolver p = new PathSolver()) {
                Held old = prepare(p, 5);
                p.sat();
                c.run.accept(p);
                verify(p, old, c, true);
            }
            deaf = 0;
            int errors = 0;
            int leaked = 0;
            int applied = 0;
            int inARow = 0;
            for (int k = 0; inARow < 40 && k < 3_000; k++) {
                PathSolver p = new PathSolver(1_000, 500);
                try {
                    boolean[] failed = new boolean[1];
                    Held[] old = new Held[1];
                    int[] left = {k};
                    Throwable[] other = new Throwable[1];
                    Thread t = new Thread(null, () -> {
                        try {
                            old[0] = prepare(p, 5);
                            p.sat();
                            deep(() -> c.run.accept(p), left);
                        } catch (StackOverflowError e) {
                            failed[0] = true;
                        } catch (Throwable e) {
                            other[0] = e;
                        }
                    }, "s2-deep", 300_000);
                    t.start();
                    t.join(30_000);
                    assertTrue(!t.isAlive(), "hangs");
                    errors += failed[0] ? 1 : 0;
                    inARow = failed[0] || other[0] != null ? 0 : inARow + 1;
                    if (other[0] != null) {
                        System.out.println("STACK " + c.name + " " + k + ": " + other[0]);
                    }
                    ReentrantLock turn = (ReentrantLock) field(field(p, "service"), "turn");
                    if (turn.isLocked()) {
                        leaked++;
                        System.out.println("STACK " + c.name + " " + k + ": LOCK HELD " + turn);
                        continue;
                    }
                    applied += verify(p, old[0], c, true) && failed[0] ? 1 : 0;
                } finally {
                    p.close();
                }
            }
            System.out.println("STACK " + c.name + ": errors " + errors + ", of them applied " + applied
                    + ", lock held for ever " + leaked + ", solver thread not woken any more " + deaf);
            assertTrue(errors > 0, c.name);
            assertEquals(0, leaked, c.name);
            assertEquals(0, deaf, c.name);
        }
    }

    /** The stack ends at every frame of close: it can be repeated, and then the thread ends. */
    @Test
    void t63c_stackOverflowInClose() throws Exception {
        S2Support.child(300, List.of(), Close.class).ok("\nOK");
    }

    /** The body of 63c. */
    static final class Close {
        private Close() {}

        /**
         * Prints OK if a second close ended the thread each time.
         *
         * @param args none
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            new PathSolver().close();
            int errors = 0;
            int inARow = 0;
            for (int k = 0; inARow < 40 && k < 3_000; k++) {
                PathSolver p = new PathSolver(1_000, 500);
                assertEquals(SAT, p.sat(v("x").eq(1)));
                boolean[] failed = new boolean[1];
                int[] left = {k};
                Thread t = new Thread(null, () -> {
                    try {
                        deep(p::close, left);
                    } catch (StackOverflowError e) {
                        failed[0] = true;
                    }
                }, "s2-deep", 300_000);
                t.start();
                t.join(30_000);
                assertTrue(!t.isAlive(), "hangs at " + k);
                errors += failed[0] ? 1 : 0;
                inARow = failed[0] ? 0 : inARow + 1;
                p.close();
                long end = System.nanoTime() + 2_000_000_000L;
                while (!p.terminated() && System.nanoTime() < end) {
                    Thread.sleep(1);
                }
                assertTrue(p.terminated(), "the thread goes on after " + k + ", first close failed: " + failed[0]);
            }
            System.out.println("CLOSE errors " + errors + "\nOK");
            assertTrue(errors > 5);
        }
    }

    /** The heap ends at many points inside each operation. */
    static final class Heap {
        /** A field: a local variable is no longer reachable after its last use. */
        private static volatile Object[] blocks;

        private Heap() {}

        /**
         * Prints OK if the old or the new state was found each time.
         *
         * @param args the number of kept conditions
         * @throws Exception never
         */
        public static void main(String[] args) throws Exception {
            int size = Integer.parseInt(args[0]);
            List<Change> all = changes(size);
            try (PathSolver p = new PathSolver()) {
                for (Change c : all.subList(0, 4)) {
                    // The first use links lambdas; without memory for that the JVM throws an InternalError.
                    prepare(p, size);
                    c.run.accept(p);
                    int errors = 0;
                    int applied = 0;
                    int most = c.name.equals("reset") ? 40 * size / 1024 + 400 : 12 * size / 1024 + 50;
                    int step = Math.max(1, most / 60);
                    for (int free = 0; free < most; free += step) {
                        Held old = prepare(p, size);
                        boolean failed = squeeze(() -> c.run.accept(p), free);
                        errors += failed ? 1 : 0;
                        boolean changed = verify(p, old, c, free / step % 8 == 0);
                        applied += failed && changed ? 1 : 0;
                        assertTrue(failed || changed || c.name.startsWith("sat"), c.name + " did nothing");
                    }
                    System.out.println("HEAP " + c.name + ": errors " + errors + ", of them applied " + applied);
                    assertTrue(errors > 5, c.name + " " + errors);
                }
            }
            System.out.println("OK");
        }

        /** Runs {@code body} with about so many KB left; whether it met an OutOfMemoryError. */
        private static boolean squeeze(Runnable body, int kilobytes) {
            blocks = new Object[100_000];
            int n = 0;
            for (int size = 1 << 20; size >= 1 << 10; size >>= 2) {
                try {
                    while (true) {
                        blocks[n] = new byte[size - 16];
                        n++;
                    }
                } catch (OutOfMemoryError e) {
                    // full for this size
                }
            }
            // The last ones are of 1 KB each, if there are enough of them; otherwise larger ones go.
            for (int left = kilobytes; left > 0 && n > 0; n--) {
                left -= ((byte[]) blocks[n - 1]).length / 1000;
                blocks[n - 1] = null;
            }
            try {
                body.run();
                return false;
            } catch (OutOfMemoryError | InternalError e) {
                return true;
            } finally {
                blocks = null;
            }
        }
    }

    @Test
    void t63b_outOfMemoryInTheCaller() throws Exception {
        S2Support.child(400, List.of("-XX:+UseSerialGC", "-Xmx32m"), Heap.class, "4000").ok("\nOK");
    }
}
