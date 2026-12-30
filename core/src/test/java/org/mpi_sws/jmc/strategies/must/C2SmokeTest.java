package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.mpi_sws.jmc.mp.events.MpLabel.Constraint;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.solver.SMTSolverTypes;
import org.mpi_sws.jmc.solver.SymbolicSolverSingletonFactory;
import org.mpi_sws.jmc.solver.incremental.IncrementalSolver;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;
import org.mpi_sws.jmc.strategies.must.PathSolver.Failure;
import org.mpi_sws.jmc.strategies.must.PathSolver.Solution;
import org.mpi_sws.jmc.strategies.must.PathSolver.Stale;
import org.mpi_sws.jmc.strategies.must.PathSolver.Validity;
import org.sosy_lab.java_smt.api.IntegerFormulaManager;
import org.sosy_lab.java_smt.api.NumeralFormula.IntegerFormula;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Smoke tests of {@link PathSolver}. */
@Timeout(120)
class C2SmokeTest {

    private static final SymBool TRUE = SymBool.of(true);
    private final SymInt x = SymInt.variable("x");
    private final SymInt y = SymInt.variable("y");

    @Test
    void answersAndLevels() {
        try (PathSolver s = new PathSolver()) {
            assertEquals(Answer.SAT, s.sat());
            assertEquals(new Branches(Answer.SAT, Answer.SAT), s.branches(x.gt(0)));
            s.assertBranch(x.gt(0), true);
            assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(x.lt(0)));
            s.push();
            s.assertBranch(x.le(1), false);
            assertEquals(Validity.VALID, s.entails(x.ge(2)));
            s.pop();
            assertEquals(Validity.INVALID, s.entails(x.ge(2)));
            assertThrows(IllegalStateException.class, s::pop);
            assertEquals(Validity.VALID, s.entails(x.lt(x.plus(1))));
            assertEquals(Validity.VALID, s.entails(x.times(3).minus(x).negate().eq(x.times(-2))));
            assertEquals(Answer.UNSAT, s.sat(x.times(2).eq(y.times(2).plus(1))));
        }
    }

    @Test
    void resetAgreesWithSteps() {
        SymBool[] questions = {x.gt(5), x.lt(5), x.eq(y), y.gt(7), x.plus(y).le(11), x.eq(5).or(y.ne(6))};
        List<Constraint> kept = List.of(new Constraint(x.gt(4), true), new Constraint(y.le(x), false),
                new Constraint(y.lt(8), true));
        try (PathSolver steps = new PathSolver(); PathSolver other = new PathSolver()) {
            other.assertBranch(x.lt(0), true);
            other.push();
            steps.assertBranch(x.lt(100), true);
            for (int n = 0; n <= kept.size(); n++) {
                if (n > 0) {
                    steps.assertBranch(kept.get(n - 1).formula(), kept.get(n - 1).taken());
                }
                other.reset(x.lt(100), kept.subList(0, n));
                for (SymBool q : questions) {
                    assertEquals(steps.branches(q), other.branches(q), n + ": " + q);
                }
            }
            PathSolver scratch = steps.newContext(TRUE, List.of(new Constraint(x.gt(200), true)));
            assertEquals(Answer.SAT, scratch.sat());
            assertEquals(Answer.UNSAT, steps.sat(x.gt(200)));
            scratch.close();
            assertThrows(Failure.class, scratch::sat);
            assertEquals(Answer.SAT, steps.sat());
            // contradiction: a state like any other
            other.reset(x.lt(0), List.of(new Constraint(x.lt(0), false)));
            assertEquals(new Branches(Answer.UNSAT, Answer.UNSAT), other.branches(y.gt(0)));
        }
    }

    @Test
    void modelsAndNames() {
        BigInteger big = BigInteger.TWO.pow(200).add(BigInteger.ONE);
        SymBool all = x.eq(SymInt.of(big)).and(y.eq(x.times(big)));
        String[] names = {"42", " ", "true", "a b", "|a b|", "a|b", "a\\b", "v0", "v1", "and", "é", "e\u0301",
            "k!0", "\n"};
        for (int i = 0; i < names.length; i++) {
            all = all.and(SymInt.variable(names[i]).eq(i));
        }
        try (PathSolver s = new PathSolver()) {
            s.assertBranch(SymInt.variable("other").gt(3), true);
            s.reset(all, List.of());
            Solution m = s.model(SymInt.variable("free").eq(SymInt.variable("free")));
            assertEquals(Answer.SAT, m.answer());
            assertEquals(big, m.values().get("x"));
            assertEquals(big.multiply(big), m.values().get("y"));
            assertTrue(m.values().containsKey("free"));
            for (int i = 0; i < names.length; i++) {
                assertEquals(BigInteger.valueOf(i), m.values().get(names[i]), names[i]);
            }
            assertEquals(names.length + 3, m.values().size());
            assertEquals(new Solution(Answer.UNSAT, new java.util.TreeMap<>()), s.model(x.lt(0)));
        }
    }

    /**
     * The time of the first question is that of Z3, which needs four times as long for a chain of twice the length: its
     * own table of terms has few different hash codes for such a chain. That is about 25 s on an idle machine, and 40 s
     * and more on a busy one. So its time limit is wide, and the work of the solver's own code for it is tested without
     * a clock: how often it looks at a node, and that its table does not depend on Z3's hash codes. The other questions
     * have the ordinary limit.
     */
    @Test
    @Timeout(600)
    void deepAndSharedTerms() throws Exception {
        SymInt chain = x;
        SymInt wide = x;
        SymInt doubled = x;
        SymBool conditions = x.ge(0);
        for (int i = 0; i < 100_000; i++) {
            chain = i % 3 == 0 ? chain.negate().negate() : i % 3 == 1 ? chain.plus(1) : SymInt.of(1).plus(chain);
            conditions = i % 3 == 0 ? conditions.and(x.ge(-i % 50))
                    : i % 3 == 1 ? conditions.or(x.eq(y)) : conditions.not();
        }
        SymBool conjunction = x.ge(0);
        for (int i = 0; i < 2_000; i++) {
            conjunction = conjunction.and(x.ge(-i));
            wide = wide.plus(SymInt.variable("n" + i));
        }
        for (int i = 0; i < 40; i++) {
            doubled = doubled.plus(doubled);
        }
        try (PathSolver s = new PathSolver(300_000)) {
            AtomicInteger looks = new AtomicInteger();
            s.before(SolverService.Place.TRANSLATION, looks::incrementAndGet);
            long t = System.nanoTime();
            assertEquals(Validity.VALID, s.entails(chain.eq(x.plus(66_666))), s::unknownReason);
            lap("chain, " + looks + " looks,", t);
            // Each step of the chain has two nodes. A node with operands is looked at again when they are translated.
            assertTrue(looks.get() >= 200_000 && looks.get() <= 3 * 200_000, looks + " looks at 200000 nodes");
            Map<?, ?> formulas = (Map<?, ?>) S2StaleTest.field(S2StaleTest.field(s, "service"), "formulas");
            long hashes = formulas.keySet().stream().mapToInt(Object::hashCode).distinct().count();
            assertTrue(formulas.size() > 50_000 && hashes > formulas.size() / 2,
                    hashes + " different hash codes of " + formulas.size() + " formulas");
        }
        try (PathSolver s = new PathSolver()) {
            long t = System.nanoTime();
            assertEquals(Validity.VALID, s.entails(doubled.eq(x.times(1L << 40))), s::unknownReason);
            t = lap("doubled", t);
            Branches b = s.branches(conditions);
            assertTrue(b.whenTrue() != Answer.UNKNOWN && b.whenFalse() != Answer.UNKNOWN, s::unknownReason);
            t = lap("conditions " + b, t);
            assertEquals(new Branches(Answer.SAT, Answer.SAT), s.branches(conjunction), s::unknownReason);
            t = lap("conjunction", t);
            assertEquals(Answer.SAT, s.model(wide.eq(7)).answer(), s::unknownReason);
            lap("wide", t);
        }
    }

    private static long lap(String what, long since) {
        long now = System.nanoTime();
        System.out.println("C2 " + what + " ms " + (now - since) / 1_000_000);
        return now;
    }

    @Test
    void unknownKeepsTheState() {
        try (PathSolver s = new PathSolver(300, 2_000)) {
            PathSolver second = s.newContext(x.lt(0), List.of());
            s.assertBranch(x.gt(0), true);
            assertEquals(Answer.UNSAT, second.sat(x.gt(0)));
            s.injectUnknown(1);
            assertEquals(new Branches(Answer.UNSAT, Answer.UNKNOWN), s.branches(x.lt(0)));
            assertTrue(s.unknownReason().contains("injected"), s.unknownReason());
            assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(x.lt(0)));
            assertEquals(Answer.UNSAT, second.sat(x.gt(0)));
            s.beforeQuery(() -> Thread.sleep(600));
            assertEquals(Validity.UNKNOWN, s.entails(x.gt(0)));
            s.beforeQuery(null);
            assertEquals(Validity.VALID, s.entails(x.gt(0)), s::unknownReason);
            assertEquals(Answer.UNSAT, second.sat(x.gt(0)));
        }
    }

    /** A time-out while a deep term is kept: the context is replaced, and the solver stays usable. */
    @Test
    void unknownWithDeepKeptTerms() {
        SymInt left = x;
        SymInt right = x;
        SymBool nested = x.gt(0);
        for (int i = 0; i < 20_000; i++) {
            left = left.plus(1);
            right = SymInt.of(1).plus(right);
            nested = i < 8_000 ? nested.and(x.gt(-i)) : nested;
        }
        for (SymBool deep : List.of(left.gt(20_000), right.gt(20_000), nested)) {
            try (PathSolver s = new PathSolver(20_000)) {
                s.assertBranch(deep, true);
                assertEquals(Answer.SAT, s.sat());
                for (int i = 0; i < 3; i++) {
                    long t = System.nanoTime();
                    s.injectUnknown(0);
                    assertEquals(Answer.UNKNOWN, s.sat());
                    t = lap("unknown", t);
                    assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(x.le(0)), s::unknownReason);
                    lap("next two", t);
                }
                long t = System.nanoTime();
                s.close();
                lap("close", t);
                assertTrue(s.terminated());
            }
        }
    }

    /** The conditions take longer to assert than limit and grace: unknown, but never a failure. */
    @Test
    void slowAssertionIsNoFailure() throws Exception {
        try (PathSolver s = new PathSolver(300, 200)) {
            s.assertBranch(x.gt(0), true);
            CountDownLatch release = new CountDownLatch(1);
            s.before(SolverService.Place.ASSERTION, release::await);
            for (int i = 0; i < 3; i++) {
                assertEquals(Answer.UNKNOWN, s.sat());
                s.assertBranch(y.gt(i), true);
            }
            s.before(SolverService.Place.ASSERTION, null);
            release.countDown();
            assertEquals(Answer.UNSAT, s.sat(x.le(0)), s::unknownReason);
            assertEquals(Answer.UNSAT, s.sat(y.le(2)));
            assertEquals(Answer.SAT, s.sat(y.eq(3)));
        }
    }

    /** Stuck in a query: failures as long as it lasts, then usable with the same conditions. */
    @Test
    void usableAfterAStuckQuery() throws Exception {
        try (PathSolver s = new PathSolver(200, 200)) {
            s.assertBranch(x.gt(0), true);
            CountDownLatch release = new CountDownLatch(1);
            s.beforeQuery(release::await);
            assertEquals(Answer.UNKNOWN, s.sat());
            assertThrows(Failure.class, s::sat);
            assertThrows(Failure.class, () -> s.assertBranch(x.lt(0), true));
            s.beforeQuery(null);
            release.countDown();
            Thread.sleep(1_000);
            assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(x.le(0)), s::unknownReason);
        }
    }

    /** An exception at each place, at each of its occurrences: unknown, and no condition is lost. */
    @Test
    void faultsAtEachPlace() {
        for (SolverService.Place place : SolverService.Place.values()) {
            for (int skip = 0; skip < 12; skip++) {
                try (PathSolver s = new PathSolver()) {
                    s.assertBranch(x.gt(0), true);
                    s.push();
                    s.assertBranch(x.lt(3), true);
                    int[] left = {skip};
                    s.before(place, () -> {
                        if (left[0]-- == 0) {
                            throw new IllegalStateException("injected fault");
                        }
                    });
                    Answer first = s.model(x.gt(1)).answer();
                    assertEquals(left[0] < 0 ? Answer.UNKNOWN : Answer.SAT, first, place + " " + skip);
                    assertEquals(left[0] < 0, ("" + s.unknownReason()).contains("injected fault"));
                    s.before(place, null);
                    assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(x.le(0)), place + " " + skip);
                    assertEquals(Answer.UNSAT, s.sat(x.ge(3)));
                    s.pop();
                    assertEquals(BigInteger.valueOf(3), s.model(x.eq(3)).values().get("x"));
                    assertEquals(Answer.UNSAT, s.sat(x.le(0)));
                }
            }
        }
    }

    /** A query that Z3 itself does not end in time: a system of 0-1 equations (market split). */
    @Test
    void timeLimitInsideZ3() {
        java.util.Random random = new java.util.Random(1);
        SymBool hard = TRUE;
        for (int row = 0; row < 6; row++) {
            SymInt sum = SymInt.of(0);
            long total = 0;
            for (int i = 0; i < 50; i++) {
                SymInt v = SymInt.variable("b" + i);
                int c = random.nextInt(100);
                total += c;
                sum = sum.plus(v.times(c));
                hard = row == 0 ? hard.and(v.ge(0)).and(v.le(1)) : hard;
            }
            hard = hard.and(sum.eq(total / 2));
        }
        try (PathSolver s = new PathSolver(1_000, 20_000)) {
            s.assertBranch(x.gt(0), true);
            long t = System.nanoTime();
            assertEquals(Answer.UNKNOWN, s.sat(hard));
            lap("hard " + s.unknownReason(), t);
            assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(x.lt(0)), s::unknownReason);
        }
    }

    @Test
    void closeAndFaults() throws Exception {
        PathSolver s = new PathSolver();
        s.beforeQuery(() -> {
            throw new StackOverflowError("injected");
        });
        assertThrows(Failure.class, s::sat);
        s.beforeQuery(null);
        assertThrows(Failure.class, s::sat);
        s.close();
        s.close();
        assertTrue(s.terminated());
        assertThrows(Failure.class, () -> s.assertBranch(x.gt(0), true));

        // The solver thread hangs: unknown, then failures; and a close that ends a waiting call.
        CountDownLatch release = new CountDownLatch(1);
        PathSolver hanging = new PathSolver(200, 200);
        hanging.beforeQuery(release::await);
        assertEquals(Answer.UNKNOWN, hanging.sat());
        assertThrows(Failure.class, hanging::sat);
        hanging.close();
        PathSolver waiting = new PathSolver(60_000, 200);
        CountDownLatch entered = new CountDownLatch(1);
        waiting.beforeQuery(() -> {
            entered.countDown();
            release.await();
        });
        CompletableFuture<Answer> call = CompletableFuture.supplyAsync(waiting::sat);
        entered.await();
        waiting.close();
        assertTrue(assertThrows(Exception.class, call::get).getCause() instanceof Failure);
        release.countDown();
    }

    @Test
    void threadsAndInterrupt() {
        try (PathSolver s = new PathSolver()) {
            s.assertBranch(x.gt(0), true);
            List<CompletableFuture<Void>> all = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                int n = i;
                all.add(CompletableFuture.runAsync(() -> {
                    for (int j = 0; j < 50; j++) {
                        assertEquals(n == 0 ? Answer.UNSAT : Answer.SAT, s.sat(x.eq(n)));
                        assertEquals(BigInteger.valueOf(n + 1), s.model(x.eq(n + 1)).values().get("x"));
                    }
                }));
            }
            all.forEach(CompletableFuture::join);
            Thread.currentThread().interrupt();
            assertEquals(Answer.UNSAT, s.sat(x.eq(0)));
            assertTrue(Thread.interrupted());
            long t = System.nanoTime();
            for (int i = 0; i < 1000; i++) {
                s.push();
                s.pop();
            }
            t = lap("2000 calls without a query", t);
            for (int i = 0; i < 1000; i++) {
                s.sat(x.eq(i));
            }
            t = lap("1000 queries", t);
            for (int i = 0; i < 1000; i++) {
                s.reset(x.gt(0), List.of(new Constraint(y.gt(x), true)));
                s.sat(x.eq(i));
            }
            lap("1000 resets with a query", t);
        }
    }

    /** A number of an earlier reset is refused, and so is a call without one if another thread made the last reset. */
    @Test
    void outdatedCalls() {
        try (PathSolver s = new PathSolver(); PathSolver other = s.newContext(TRUE, List.of())) {
            CompletableFuture.runAsync(() -> s.assertBranch(x.gt(0), true)).join();
            long first = s.reset(x.gt(0), List.of());
            long second = s.reset(x.gt(1), List.of());
            List<Executable> calls = List.of(() -> s.assertBranch(first, x.gt(9), true), () -> s.push(first),
                    () -> s.pop(first), () -> s.sat(first), () -> s.sat(first, TRUE), () -> s.branches(first, TRUE),
                    () -> s.entails(first, TRUE), () -> s.model(first, TRUE), () -> other.sat(second),
                    () -> CompletableFuture.runAsync(() -> assertThrows(Stale.class, s::pop)).join());
            calls.subList(0, 9).forEach(c -> assertThrows(Stale.class, c));
            assertDoesNotThrow(calls.get(9));
            CompletableFuture.runAsync(() -> {
                assertThrows(Stale.class, s::sat);
                s.push(second);
                s.assertBranch(second, x.lt(3), true);
                assertEquals(Validity.VALID, s.entails(second, x.eq(2)));
                assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(second, x.eq(1)));
                s.pop(second);
                assertEquals(BigInteger.TEN, s.model(second, x.eq(10)).values().get("x"));
                assertEquals(Answer.SAT, s.sat(second));
            }).join();
            assertEquals(Answer.SAT, s.sat(x.eq(10)));
        }
    }

    /** The deadline shortens the limit, also of a question that Z3 does not decide; later ones cost nothing. */
    @Test
    void deadline() {
        try (PathSolver s = new PathSolver()) {
            s.assertBranch(x.gt(0), true);
            s.setDeadline(System.nanoTime() + 300_000_000L);
            long begin = System.nanoTime();
            assertEquals(Answer.UNKNOWN, s.sat(S2Support.pigeons(13, 12)));
            lap("question at the deadline " + s.unknownReason(), begin);
            begin = System.nanoTime();
            for (int i = 0; i < 1000; i++) {
                assertEquals(new Branches(Answer.UNKNOWN, Answer.UNKNOWN), s.branches(x.gt(0)));
            }
            lap("1000 questions after it", begin);
            assertEquals("the deadline has passed", s.unknownReason());
            s.assertBranch(x.lt(2), true);
            s.clearDeadline();
            assertEquals(Validity.VALID, s.entails(x.eq(1)), s::unknownReason);
        }
    }

    /** A close ends a call at once that waits behind a request that was given up; a closed context gives no answer. */
    @Test
    void closeEndsWaitingCalls() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        PathSolver s = new PathSolver(60_000, 200);
        PathSolver context = s.newContext(TRUE, List.of());
        CountDownLatch entered = new CountDownLatch(1);
        s.beforeQuery(() -> {
            entered.countDown();
            release.await();
        });
        CompletableFuture<Answer> late = CompletableFuture.supplyAsync(() -> context.reset(TRUE, List.of()) > 0
                ? context.sat() : null);
        entered.await();
        context.close();
        release.countDown();
        assertTrue(assertThrows(Exception.class, late::get).getCause() instanceof Failure);
        s.beforeQuery(null);
        assertEquals(Answer.SAT, s.sat());

        CountDownLatch again = new CountDownLatch(1);
        s.before(SolverService.Place.TRANSLATION, again::await);
        s.setDeadline(System.nanoTime() + 100_000_000L);
        assertEquals(Answer.UNKNOWN, s.sat());
        s.clearDeadline();
        CompletableFuture<Answer> waiting = CompletableFuture.supplyAsync(s::sat);
        Thread.sleep(200);
        long begin = System.nanoTime();
        s.close();
        assertTrue(assertThrows(Exception.class, () -> waiting.get(5, TimeUnit.SECONDS)).getCause() instanceof Failure);
        lap("close with a waiting call", begin);
        again.countDown();
    }

    /** More formulas than a context keeps, in two contexts with different conditions. */
    @Test
    void largeContexts() {
        try (PathSolver s = new PathSolver(); PathSolver other = s.newContext(x.lt(0), List.of())) {
            s.reset(x.gt(50), List.of(new Constraint(y.gt(x), true)));
            for (int i = 0; i < 80_000; i++) {
                assertEquals(i > 50 ? Answer.SAT : Answer.UNSAT, s.sat(x.eq(i)), s::unknownReason);
                if (i % 8 == 0) {
                    assertEquals(Answer.UNSAT, other.sat(x.eq(i)), other::unknownReason);
                }
            }
        }
    }

    /** Both solvers in one JVM, in turn and at the same time. */
    @Test
    void besideTheLegacySolver() throws Exception {
        IncrementalSolver legacy = SymbolicSolverSingletonFactory.getIncrementalSolver(SMTSolverTypes.Z3);
        IntegerFormulaManager ints = legacy.getFmgr().getIntegerFormulaManager();
        IntegerFormula v = ints.makeVariable("x");
        for (int round = 0; round < 3; round++) {
            try (PathSolver s = new PathSolver()) {
                s.assertBranch(x.gt(0), true);
                CompletableFuture<Void> mine = CompletableFuture.runAsync(() -> {
                    for (int i = 0; i < 200; i++) {
                        assertEquals(new Branches(Answer.UNSAT, Answer.SAT), s.branches(x.lt(0)));
                    }
                    s.injectUnknown(0);
                    assertEquals(Answer.UNKNOWN, s.sat());
                    assertEquals(Answer.UNSAT, s.sat(x.lt(0)));
                });
                for (int i = 0; i < 200; i++) {
                    legacy.prover.push();
                    legacy.prover.addConstraint(ints.lessThan(v, ints.makeNumber(0)));
                    assertTrue(!legacy.prover.isUnsat());
                    legacy.prover.addConstraint(ints.greaterThan(v, ints.makeNumber(i)));
                    assertTrue(legacy.prover.isUnsat());
                    legacy.prover.pop();
                }
                mine.get();
            }
            assertTrue(!legacy.prover.isUnsat());
        }
        assertEquals(Map.of(), legacy.getSymIntVariableMap());
    }
}
