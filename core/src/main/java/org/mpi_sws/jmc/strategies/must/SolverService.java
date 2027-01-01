package org.mpi_sws.jmc.strategies.must;

import com.microsoft.z3.Native;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.sosy_lab.common.ShutdownManager;
import org.sosy_lab.common.configuration.Configuration;
import org.sosy_lab.common.configuration.InvalidConfigurationException;
import org.sosy_lab.common.log.LogManager;
import org.sosy_lab.java_smt.SolverContextFactory;
import org.sosy_lab.java_smt.api.BooleanFormula;
import org.sosy_lab.java_smt.api.BooleanFormulaManager;
import org.sosy_lab.java_smt.api.Formula;
import org.sosy_lab.java_smt.api.IntegerFormulaManager;
import org.sosy_lab.java_smt.api.NumeralFormula.IntegerFormula;
import org.sosy_lab.java_smt.api.ProverEnvironment;
import org.sosy_lab.java_smt.api.SolverContext;
import org.sosy_lab.java_smt.api.SolverContext.ProverOptions;
import org.sosy_lab.java_smt.api.SolverException;
import org.sosy_lab.java_smt.basicimpl.AbstractFormulaManager;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The thread behind {@link PathSolver}, and the only one that uses its Z3 context. It is a plain daemon thread, not a
 * task of JMC. One exception: the end of a time limit and {@link #close} interrupt Z3 from the calling thread, first
 * through JavaSMT's {@link ShutdownManager}, which is made for that, and then with {@link Native#interrupt}. A context
 * that was interrupted is replaced by a new one.
 *
 * <p>The stack of a caller can end anywhere. An overflow inside a lock operation can leave the lock taken for ever, or
 * free while the threads that wait for it sleep. So a caller first makes sure that enough stack is left
 * ({@link #room}), and besides nobody waits for a lock without a limit: a lock that seems lost makes the solver broken.
 */
final class SolverService {

    /** Runs before the work at a {@link Place}, for tests. */
    interface Hook {
        /** Throws what the work is to throw. */
        void run() throws Exception;
    }

    /** Where a {@link Hook} can run. */
    enum Place {
        /** Before each node of a term or condition is translated, also those of the kept conditions. */
        TRANSLATION,
        /** Before each condition is given to the prover, kept or asked; its level is open then. */
        ASSERTION,
        /** Before each query to Z3. */
        QUERY,
        /** Before a solution is read. */
        MODEL
    }

    private static final class Request<T> {
        private final Callable<T> body;
        /** The result; null if there will be none. Null, because completing with it needs no memory. */
        private final CompletableFuture<T> done = new CompletableFuture<>();
        /** Whether its caller no longer waits for it, or its time limit has ended. */
        private volatile boolean late;
        /** When its time limit ends, as a value of {@link System#nanoTime}. */
        private final long end;

        Request(Callable<T> body, long limitMillis) {
            this.body = body;
            this.end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMillis);
        }
    }

    /**
     * An operation and its operands. The operands are formulas from {@link #formulas} and compared by identity. The
     * hash codes of JavaSMT's formulas are not usable: they are Z3's, and those of the terms of a long chain of
     * negations, for example, are nearly all the same.
     */
    private static final class Key {
        private final Enum<?> kind;
        private final Object value;
        private final Formula left;
        private final Formula right;

        Key(Enum<?> kind, Object value, Formula left, Formula right) {
            this.kind = kind;
            this.value = value;
            this.left = left;
            this.right = right;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && kind == k.kind && left == k.left && right == k.right
                    && Objects.equals(value, k.value);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * kind.hashCode() + Objects.hashCode(value)) + System.identityHashCode(left))
                    + System.identityHashCode(right);
        }
    }

    /** Z3 recurses for some deep formulas, and an overflow in native code ends the JVM. Only used pages take memory. */
    private static final long STACK_BYTES = 1L << 29;

    /** The least time for the start, which loads the native library. */
    private static final long START_MILLIS = 60_000;

    /** How often it is tested whether an interrupt is possible and needed. */
    private static final long RETRY_MILLIS = 20;

    /** How long the thread sleeps at most. It is woken for a request, but an error in the caller can prevent that. */
    private static final long IDLE_NANOS = 100_000_000;

    /** The number of formulas up to which a context is never replaced because of its size. */
    private static final int MANY_FORMULAS = 100_000;

    /** Calls of {@link #room}: at least 12 kB of stack if they are compiled, about 100 kB if not. */
    private static final int ROOM = 1_000;

    /** How long a caller waits for its turn before it looks whether that can still come. It loses its place then. */
    private static final long TURN_NANOS = 1_000_000_000;

    /** How long the solver thread waits for {@link #contextLock}, which a caller holds only for an interrupt. */
    private static final long CONTEXT_NANOS = 2_000_000_000;

    /** The most that one sleep in this wait counts, however long the JVM was stopped in it. */
    private static final long CONTEXT_SLEEP_NANOS = 100_000_000;

    private final long limitMillis;
    private final long graceMillis;
    /** When all time limits end, as a value of {@link System#nanoTime}; null for never. */
    private volatile Long deadline;
    private final Thread thread;
    /** Held by the caller being served. */
    private final ReentrantLock turn = new ReentrantLock(true);
    /** Counts the callers that got their turn. Written under {@link #turn}. */
    private volatile long turns;
    /**
     * Accessed under its own monitor for adding, so that no request comes after a close. The queue has no lock that an
     * error in a caller could leave locked.
     */
    private final Queue<Request<?>> requests = new ConcurrentLinkedQueue<>();
    private final CompletableFuture<Object> ended = new CompletableFuture<>();
    private volatile Request<?> current;
    private volatile boolean closed;
    /** Why requests are no longer served, apart from a close; {@code null} if they are. */
    private volatile Throwable broken;
    private final Map<Place, Hook> hooks = new ConcurrentHashMap<>();
    /** Whether the thread runs a query to Z3. */
    private volatile boolean querying;
    /** The last request whose caller has given up during a query. */
    private volatile Request<?> abandoned;

    /** Held while the context is replaced or interrupted, so that no context is interrupted that is being deleted. */
    private final ReentrantLock contextLock = new ReentrantLock();
    /** Written by the solver thread under {@link #contextLock}. */
    private ShutdownManager shutdown;
    /** Z3's own handle of the context, 0 if there is none. Written like {@link #shutdown}. */
    private long environment;

    // The rest is used by the solver thread only.
    private SolverContext context;
    private int generation;
    /** The open provers, each with the conditions it holds. */
    private final Map<ProverEnvironment, List<SymBool>> provers = new IdentityHashMap<>();
    /**
     * The solver's variable of each name. Its name in the solver is made up: JavaSMT refuses some names, and Z3 uses
     * some itself.
     */
    private final Map<String, IntegerFormula> variables = new HashMap<>();
    /**
     * Every formula made in the context, by the way it was made. So a term that is asked again, also as new objects, is
     * not made again. And no formula becomes unreachable before the context is closed: JavaSMT would release its
     * reference to the Z3 term then, and it does so between making a term and referring to it, which could be the same
     * term. The close releases all references.
     */
    private final Map<Key, Formula> formulas = new HashMap<>();
    /** Whether the context is to be replaced before the next use. */
    private boolean stale;
    /** The number of formulas above which {@link #isTooLarge} looks at the context. */
    private long bound = MANY_FORMULAS;

    SolverService(long limitMillis, long graceMillis) {
        this(limitMillis, graceMillis, thread -> { });
    }

    /**
     * Starts the thread.
     *
     * @param beforeStart gets the thread before its start and may only mark it: it must not start, change or keep it.
     *     The thread runs no code of the program: a term holds only JMC's classes and numbers of the JDK
     */
    SolverService(long limitMillis, long graceMillis, Consumer<Thread> beforeStart) {
        if (limitMillis <= 0 || graceMillis <= 0) {
            throw new IllegalArgumentException("a time limit must be positive");
        }
        this.limitMillis = limitMillis;
        this.graceMillis = graceMillis;
        thread = new Thread(null, this::serve, "jmc-path-solver", STACK_BYTES, false);
        thread.setDaemon(true);
        room(ROOM);
        try {
            beforeStart.accept(thread);
            thread.start();
            call(() -> {
                renew();
                return true;
            }, null, Math.max(limitMillis, START_MILLIS));
        } catch (PathSolver.Failure e) {
            stop();
            throw new PathSolver.Failure("the path solver cannot be started: " + e.getCause(), e.getCause());
        } catch (Throwable t) {
            stop();
            throw t;
        }
    }

    // ---- the callers' side

    /**
     * Has {@code body} run by the solver thread. If it does not end in time, Z3 is interrupted. If it does not end then
     * either, the caller gives up: the result is that of {@code late}, or a failure if that is null. The thread goes on
     * with its work, and the next request waits for it, within its own limit. Only a query to Z3 that goes on makes
     * further requests fail at once. After the deadline nothing is run, and the result is that of {@code late}.
     */
    <T> T call(Callable<T> body, Function<String, T> late) {
        return together(() -> {
            checkUsable();
            Long end = deadline;
            if (end == null) {
                return call(body, late, limitMillis);
            }
            long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
            return left <= 0 ? late.apply("the deadline has passed") : call(body, late, Math.min(left, limitMillis));
        });
    }

    private <T> T call(Callable<T> body, Function<String, T> late, long limit) {
        return together(() -> {
            Request<T> request = new Request<>(body, limit);
            try {
                synchronized (requests) {
                    checkUsable();
                    requests.add(request);
                }
                LockSupport.unpark(thread);
                return result(request, late, limit);
            } finally {
                // After an error in this thread the request can still be there. Nobody waits for it.
                request.late = true;
            }
        });
    }

    private <T> T result(Request<T> request, Function<String, T> late, long limit) {
        boolean inTime = await(request.done, limit);
        if (!inTime) {
            // Also ends a request that has not begun, whose context is not the one that is interrupted now.
            request.late = true;
            inTime = interrupt(request.done, "the time limit of " + limit + " ms");
        }
        if (!inTime) {
            if (querying) {
                abandoned = request;
            }
            if (request.done.complete(null) && !closed && broken == null) {
                String reason = "no reaction within " + graceMillis + " ms after the time limit of " + limit + " ms";
                if (late == null) {
                    throw failure(new TimeoutException(reason));
                }
                return late.apply(reason);
            }
        }
        T result = request.done.join();
        if (closed || result == null) {
            throw failure(broken);
        }
        return result;
    }

    void setDeadline(Long nanoTime) {
        deadline = nanoTime;
    }

    /** Serves the caller of {@code calls}, which may use {@link #call}, and no other one in between. */
    <T> T together(Supplier<T> calls) {
        if (Thread.currentThread() == thread) {
            throw new IllegalStateException("a request from the solver thread");
        }
        if (turn.isHeldByCurrentThread()) {
            return calls.get();
        }
        room(ROOM);
        try {
            awaitTurn();
            return calls.get();
        } finally {
            if (turn.isHeldByCurrentThread()) {
                turn.unlock();
            }
        }
    }

    /**
     * Uses some stack and gives it back. If the stack is too short, it ends here, where nothing has been done, and not
     * in a lock operation, or in the {@code finally} block that is to release the lock. The first use of an operation
     * in a JVM can need more, since it loads classes; the {@code finally} block and {@link #awaitTurn} are there for
     * that.
     */
    private static int room(int calls) {
        return calls == 0 ? 0 : room(calls - 1) + 1;
    }

    /**
     * Waits for the turn of this caller. After a close or a fault it gives up. It also gives up if the lock is held by
     * the same caller for much longer than two questions can take, the most that is asked in one turn. An attempt
     * never counts for more than its length, so that it does no harm if the whole JVM is stopped for a while.
     */
    private void awaitTurn() {
        boolean interrupted = false;
        try {
            long seen = turns;
            long waited = 0;
            while (true) {
                long begin = System.nanoTime();
                boolean mine = false;
                try {
                    mine = turn.tryLock(TURN_NANOS, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
                // The second attempt ignores the queue, whose first thread may be asleep or dead.
                if (mine || turn.tryLock()) {
                    turns++;
                    return;
                }
                if (closed || broken != null) {
                    throw failure(broken);
                }
                waited += Math.min(System.nanoTime() - begin, TURN_NANOS);
                if (seen != turns) {
                    seen = turns;
                    waited = 0;
                } else if (waited / 3 - TimeUnit.MILLISECONDS.toNanos(graceMillis) - 3 * TURN_NANOS
                        > TimeUnit.MILLISECONDS.toNanos(limitMillis)) {
                    broken = new IllegalStateException("a caller did not give back its turn");
                    throw failure(broken);
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Throws the failure that a request would get now. */
    void checkUsable() {
        if (closed || broken != null) {
            throw failure(broken);
        }
        Request<?> stuck = abandoned;
        if (stuck != null && stuck == current) {
            throw failure(new TimeoutException("no reaction in a query to Z3 whose time limit has ended"));
        }
    }

    /** Has {@code body} run at some time, unless the thread ends before. */
    void post(Runnable body) {
        synchronized (requests) {
            if (!closed) {
                requests.add(new Request<>(() -> {
                    body.run();
                    return null;
                }, limitMillis));
            }
        }
        LockSupport.unpark(thread);
    }

    /**
     * Ends the thread, and waits for it for a limited time. Requests that have not begun fail at once; one that does
     * not end fails after that time.
     */
    void close() {
        room(ROOM);
        stop();
        failWaiting();
        if (!interrupt(ended, "the path solver is closed")) {
            Request<?> stuck = current;
            if (stuck != null) {
                stuck.done.complete(null);
            }
        }
    }

    /** Fails the requests that have not begun. None is added later, since the service is closed or broken. */
    private void failWaiting() {
        synchronized (requests) {
            for (Request<?> r = requests.poll(); r != null; r = requests.poll()) {
                r.done.complete(null);
            }
        }
    }

    boolean terminated() {
        return ended.isDone();
    }

    void before(Place place, Hook hook) {
        if (hook == null) {
            hooks.remove(place);
        } else {
            hooks.put(place, hook);
        }
    }

    void injectUnknown(int skip) {
        int[] left = {skip};
        before(Place.QUERY, () -> {
            if (left[0]-- == 0) {
                throw new SolverException("injected unknown");
            }
        });
    }

    private void stop() {
        synchronized (requests) {
            closed = true;
        }
        LockSupport.unpark(thread);
    }

    private PathSolver.Failure failure(Throwable cause) {
        return closed ? new PathSolver.Failure("the path solver is closed", cause)
                : new PathSolver.Failure("the path solver has failed: " + cause, cause);
    }

    /**
     * Interrupts Z3, and waits for {@code done} at most the grace time. Z3 forgets an interrupt that comes just when a
     * query begins, and then ignores its own limit too ({@link #limitQuery}), so a query that goes on is interrupted
     * again, up to three times. Not more often: each call also reads the error state of the context, which the solver
     * thread writes when the query ends.
     */
    private boolean interrupt(CompletableFuture<?> done, String reason) {
        long now = System.nanoTime();
        long end = now + TimeUnit.MILLISECONDS.toNanos(graceMillis);
        long next = now;
        boolean sent = false;
        while (!done.isDone() && now < end) {
            if (now >= next && (!sent || querying) && contextLock.tryLock()) {
                try {
                    if (shutdown != null) {
                        next = now + TimeUnit.MILLISECONDS.toNanos(graceMillis) / 4;
                        if (sent) {
                            if (environment != 0) {
                                Native.interrupt(environment);
                            }
                        } else {
                            // JavaSMT interrupts Z3 for the first request only.
                            sent = true;
                            shutdown.requestShutdown(reason);
                        }
                    }
                } catch (RuntimeException e) {
                    // The interrupt was sent. This is an error of the solver thread, which sees it itself. It is a
                    // Z3Exception; with that name here, a missing Z3 could not be reported as a Failure.
                } finally {
                    contextLock.unlock();
                }
            }
            await(done, RETRY_MILLIS);
            now = System.nanoTime();
        }
        return done.isDone();
    }

    /** Waits for the end, normal or not; {@code false} if the time is over. An interrupt stays pending. */
    private static boolean await(CompletableFuture<?> done, long millis) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    done.get(end - System.nanoTime(), TimeUnit.NANOSECONDS);
                    return true;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    return true;
                } catch (TimeoutException e) {
                    return done.isDone();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ---- the solver thread

    private void serve() {
        try {
            for (Request<?> r = next(); r != null; r = next()) {
                current = r;
                run(r);
                current = null;
            }
        } catch (Throwable t) {
            // Perhaps there is no memory left. The rest needs hardly any, and frees most of what this object holds.
            broken = t;
            formulas.clear();
        }
        try {
            closeContext();
        } catch (Throwable t) {
            // The context is lost; the callers are to be told nevertheless.
        } finally {
            Request<?> last = current;
            if (last != null) {
                last.done.complete(null);
            }
            failWaiting();
            ended.complete(null);
        }
    }

    private static <T> void run(Request<T> request) throws Exception {
        request.done.complete(request.body.call());
    }

    /** Waits for a request; null after a close. */
    private Request<?> next() {
        while (!closed) {
            Request<?> request = requests.poll();
            if (request != null) {
                return request;
            }
            LockSupport.parkNanos(this, IDLE_NANOS);
            // Nobody has a reason to interrupt this thread; it could not sleep then.
            Thread.interrupted();
        }
        return null;
    }

    void runHook(Place place) throws Exception {
        Hook h = hooks.get(place);
        if (h != null) {
            h.run();
        }
    }

    boolean unsatisfiable(ProverEnvironment prover) throws Exception {
        querying = true;
        try {
            runHook(Place.QUERY);
            limitQuery();
            // Not only to save time. If an interrupt came while the conditions were translated or asserted, the query
            // can answer SAT for a contradiction (seen in a test without this line): an assertion may be missing. The
            // same line protects each query of branches and that of model. An interrupt that comes between it and the
            // query may be forgotten, which does no harm: the assertions are complete then.
            checkStopped();
            return prover.isUnsat();
        } finally {
            querying = false;
        }
    }

    /**
     * Has Z3 itself end the next query a quarter of the grace time after the limit of the request. Usually an interrupt
     * comes first; this is for a query whose caller got an error, so that nobody interrupts it. The parameter belongs
     * to this context, not to all of Z3.
     */
    private void limitQuery() {
        long left = TimeUnit.NANOSECONDS.toMillis(current.end - System.nanoTime()) + graceMillis / 4;
        Native.updateParamValue(environment, "timeout", Long.toString(Math.max(1, Math.min(left, Integer.MAX_VALUE))));
    }

    /** Counts the contexts. A prover of an earlier one is closed. */
    int generation() {
        return generation;
    }

    /** A new prover. {@code asserted} is the list of the conditions it holds; the caller keeps it up to date. */
    ProverEnvironment newProver(List<SymBool> asserted) {
        ProverEnvironment prover = context.newProverEnvironment(ProverOptions.GENERATE_MODELS);
        provers.put(prover, asserted);
        return prover;
    }

    void discard(ProverEnvironment prover) {
        if (provers.remove(prover) != null) {
            try {
                prover.close();
            } catch (RuntimeException e) {
                stale = true;
            }
        }
    }

    /** Throws an exception if the request is to end. */
    void checkStopped() throws InterruptedException {
        shutdown.getNotifier().shutdownIfNecessary();
        checkLate();
    }

    private void checkLate() throws InterruptedException {
        if (closed || current.late) {
            throw new InterruptedException("the time limit has ended or the path solver is closed");
        }
    }

    void setStale() {
        stale = true;
    }

    /**
     * Replaces the context if a request failed in it, if it was interrupted, which it stays, or if it is too large.
     *
     * @param needed the conditions of the next question
     */
    void renewIfStale(List<SymBool> needed) throws InterruptedException {
        checkLate();
        if (stale || shutdown.getNotifier().shouldShutdown() || isTooLarge(needed)) {
            renew();
        }
    }

    /**
     * Whether most formulas of the context are no longer needed. A replacement makes the needed ones again, at most two
     * for each node, so it is worth it only after at least as many others were made; and the nodes are counted only
     * when the number of formulas has doubled since the last count.
     */
    private boolean isTooLarge(List<SymBool> needed) throws InterruptedException {
        long size = formulas.size() + variables.size();
        if (size <= bound) {
            return false;
        }
        List<SymBool> all = new ArrayList<>(needed);
        provers.values().forEach(all::addAll);
        long nodes = nodes(all).size();
        bound = Math.max(MANY_FORMULAS, 4 * nodes);
        return size > 2 * nodes;
    }

    void renew() {
        lockContext();
        try {
            closeContext();
            generation++;
            shutdown = ShutdownManager.create();
            // With this option JavaSMT releases all formulas when it closes the context. Z3 needs time for a context
            // that is deleted with unreleased ones: about their number times their depth.
            Configuration config = Configuration.builder().setOption("solver.z3.usePhantomReferences", "true").build();
            context = SolverContextFactory.createSolverContext(config, LogManager.createNullLogManager(),
                    shutdown.getNotifier(), SolverContextFactory.Solvers.Z3);
            environment = (Long) ((AbstractFormulaManager<?, ?, ?, ?>) context.getFormulaManager()).getEnvironment();
            stale = false;
        } catch (InvalidConfigurationException e) {
            throw new IllegalStateException("no Z3 context", e);
        } finally {
            contextLock.unlock();
        }
    }

    /**
     * Without the lock the context cannot be deleted: another thread may be interrupting it. The sleeps are added up by
     * their length, since each new request ends one early.
     */
    private void lockContext() {
        long waited = 0;
        while (!contextLock.tryLock()) {
            if (waited > CONTEXT_NANOS) {
                // An error, so that this thread ends and the callers get a failure.
                throw new AssertionError("a caller did not give back the Z3 context");
            }
            long begin = System.nanoTime();
            LockSupport.parkNanos(this, 1_000_000);
            Thread.interrupted();
            waited += Math.min(System.nanoTime() - begin, CONTEXT_SLEEP_NANOS);
        }
    }

    private void closeContext() {
        lockContext();
        try {
            for (ProverEnvironment prover : List.copyOf(provers.keySet())) {
                discard(prover);
            }
            variables.clear();
            if (context != null) {
                context.close();
            }
        } finally {
            formulas.clear();
            context = null;
            shutdown = null;
            environment = 0;
            contextLock.unlock();
        }
    }

    Translation newTranslation() {
        return new Translation();
    }

    /** The variables that occur in conditions, all of them translated in this context, by name. */
    Map<String, IntegerFormula> variablesOf(List<SymBool> conditions) throws InterruptedException {
        Map<String, IntegerFormula> found = new HashMap<>();
        for (Object node : nodes(conditions)) {
            if (node instanceof SymInt t && t.kind() == SymInt.Kind.VARIABLE) {
                found.put(t.name(), Objects.requireNonNull(variables.get(t.name()), t.name()));
            }
        }
        return found;
    }

    /** All terms and conditions that occur in conditions, each object once. */
    private Set<Object> nodes(List<SymBool> conditions) throws InterruptedException {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Object> open = new ArrayDeque<>(conditions);
        while (!open.isEmpty()) {
            checkStopped();
            Object node = open.pop();
            if (seen.add(node)) {
                open.addAll(node instanceof SymInt t ? operands(t) : operands((SymBool) node));
            }
        }
        return seen;
    }

    private static List<Object> operands(SymInt t) {
        return switch (t.kind()) {
            case CONSTANT, VARIABLE -> List.of();
            case NEGATION, MULTIPLE -> List.of(t.left());
            case SUM, DIFFERENCE -> List.of(t.left(), t.right());
        };
    }

    private static List<Object> operands(SymBool c) {
        return switch (c.kind()) {
            case CONSTANT -> List.of();
            case NOT -> List.of(c.left());
            case AND, OR -> List.of(c.left(), c.right());
            case EQUAL, LESS, LESS_EQUAL -> List.of(c.leftTerm(), c.rightTerm());
        };
    }

    /**
     * Translates conditions. Each object is translated once, however often it occurs, and nothing recurses. The nodes
     * are compared by identity; Z3 itself keeps equal formulas once.
     */
    final class Translation {
        private final BooleanFormulaManager booleans = context.getFormulaManager().getBooleanFormulaManager();
        private final IntegerFormulaManager integers = context.getFormulaManager().getIntegerFormulaManager();
        private final Map<Object, Formula> done = new IdentityHashMap<>();
        private final ArrayDeque<Object> open = new ArrayDeque<>();

        BooleanFormula of(SymBool condition) throws Exception {
            open.push(condition);
            while (!open.isEmpty()) {
                checkStopped();
                Object node = open.peek();
                if (!done.containsKey(node)) {
                    runHook(Place.TRANSLATION);
                    // Null if an operand is still missing; it is on the stack then.
                    Formula f = node instanceof SymInt t ? term(t) : condition((SymBool) node);
                    if (f == null) {
                        continue;
                    }
                    done.put(node, f);
                }
                open.pop();
            }
            return (BooleanFormula) done.get(condition);
        }

        private Formula term(SymInt t) {
            return switch (t.kind()) {
                case CONSTANT -> number(t.value());
                case VARIABLE -> variable(t.name());
                case NEGATION -> ready(t.left())
                        ? made(t.kind(), null, t.left(), null, () -> integers.negate(integer(t.left()))) : null;
                case MULTIPLE -> ready(t.left()) ? made(t.kind(), t.value(), t.left(), null,
                        () -> integers.multiply(number(t.value()), integer(t.left()))) : null;
                case SUM -> ready(t.left(), t.right()) ? made(t.kind(), null, t.left(), t.right(),
                        () -> integers.add(integer(t.left()), integer(t.right()))) : null;
                case DIFFERENCE -> ready(t.left(), t.right()) ? made(t.kind(), null, t.left(), t.right(),
                        () -> integers.subtract(integer(t.left()), integer(t.right()))) : null;
            };
        }

        private Formula condition(SymBool c) {
            return switch (c.kind()) {
                case CONSTANT -> made(c.kind(), c.constantValue(), null, null,
                        () -> booleans.makeBoolean(c.constantValue()));
                case NOT -> ready(c.left())
                        ? made(c.kind(), null, c.left(), null, () -> booleans.not(bool(c.left()))) : null;
                case AND -> ready(c.left(), c.right()) ? made(c.kind(), null, c.left(), c.right(),
                        () -> booleans.and(bool(c.left()), bool(c.right()))) : null;
                case OR -> ready(c.left(), c.right()) ? made(c.kind(), null, c.left(), c.right(),
                        () -> booleans.or(bool(c.left()), bool(c.right()))) : null;
                case EQUAL -> ready(c.leftTerm(), c.rightTerm()) ? made(c.kind(), null, c.leftTerm(), c.rightTerm(),
                        () -> integers.equal(integer(c.leftTerm()), integer(c.rightTerm()))) : null;
                case LESS -> ready(c.leftTerm(), c.rightTerm()) ? made(c.kind(), null, c.leftTerm(), c.rightTerm(),
                        () -> integers.lessThan(integer(c.leftTerm()), integer(c.rightTerm()))) : null;
                case LESS_EQUAL -> ready(c.leftTerm(), c.rightTerm())
                        ? made(c.kind(), null, c.leftTerm(), c.rightTerm(),
                                () -> integers.lessOrEquals(integer(c.leftTerm()), integer(c.rightTerm()))) : null;
            };
        }

        private IntegerFormula number(BigInteger value) {
            return (IntegerFormula) made(SymInt.Kind.CONSTANT, value, null, null, () -> integers.makeNumber(value));
        }

        private IntegerFormula integer(SymInt translated) {
            return (IntegerFormula) done.get(translated);
        }

        private BooleanFormula bool(SymBool translated) {
            return (BooleanFormula) done.get(translated);
        }

        /** The formula of an operation on translated operands, or null for none; made only the first time. */
        private Formula made(Enum<?> kind, Object value, Object left, Object right, Supplier<Formula> maker) {
            Key key = new Key(kind, value, done.get(left), done.get(right));
            Formula formula = formulas.get(key);
            if (formula == null) {
                formula = maker.get();
                formulas.put(key, formula);
            }
            return formula;
        }

        /** Whether all operands are translated; those that are not are put on the stack. */
        private boolean ready(Object... operands) {
            boolean ready = true;
            for (Object operand : operands) {
                if (!done.containsKey(operand)) {
                    open.push(operand);
                    ready = false;
                }
            }
            return ready;
        }

        private IntegerFormula variable(String name) {
            return variables.computeIfAbsent(name, n -> integers.makeVariable("v" + variables.size()));
        }
    }
}
