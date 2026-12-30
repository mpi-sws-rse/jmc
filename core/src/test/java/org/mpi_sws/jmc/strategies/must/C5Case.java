package org.mpi_sws.jmc.strategies.must;

import java.util.List;
import java.util.function.Consumer;

/** One run of the tool in a JVM of its own, with the expected result, derived from DESIGN-A.md. */
final class C5Case {
    static final String SAFE = "SAFE";
    static final String UNSAFE = "UNSAFE";

    final String name;
    /** The verdicts allowed: SAFE, UNSAFE, or the reason of an UNKNOWN; {@code *} for any UNKNOWN. */
    final List<String> verdicts;
    final Runnable init;

    /** The program if the oracle applies to it: its behaviour is the same in every iteration. */
    C5Program program;
    int complete = -1;
    int blocked = -1;
    long process = -1;
    String failureClass;
    /** Must be among the missing conditions of the certificate. */
    List<String> missing = List.of();
    C5Recorder.Hook hook = C5Recorder.NO_HOOK;
    /** The engine's graph is changed by the hook, so the recorder's findings are not used. */
    boolean tampered;
    /** Whether the debug checks of the engine are on; off is the configuration that is measured. */
    boolean debug = true;
    /** With the debug checks, also {@code jmc.must.checkPrefixes}; off for damaged clocks, which it finds first. */
    boolean prefixChecks = true;
    /** If not empty, the engine is made wrong, and the case is right iff differences with these texts are found. */
    List<String> noticedBy = List.of();
    int bombAt;
    C5Probe.Mode mode = C5Probe.Mode.THROW;
    long iterationMillis = 60_000;
    long drainMillis = 10_000;
    /** For a run that ends by its limit: the bound of 4.2, without the slack of the machine; 0 for none. */
    long bound;
    List<String> jvmArgs = List.of();
    /** Further differences after the run. */
    Consumer<Check> check = c -> {};
    /** The call may be refused by an exception instead, before anything runs. */
    boolean mayThrow;

    /** Begins a difference which says that the run did not meet the situation that the case is about. */
    static final String NOT_REACHED = "CASE NOT REACHED: ";

    /** What {@link #check} sees. */
    record Check(CutoffRun.Result result, C5Recorder recorder, List<String> differences) {
        /** A precondition of the case; if it does not hold, the run is no evidence for or against the engine. */
        void reached(boolean holds, String otherwise) {
            if (!holds) {
                differences.add(NOT_REACHED + otherwise);
            }
        }

        void expect(boolean holds, String what) {
            if (!holds) {
                differences.add(what);
            }
        }
    }

    C5Case(String name, Runnable init, String... verdicts) {
        this.name = name;
        this.init = init;
        this.verdicts = List.of(verdicts);
    }

    /** A case whose verdict, counts and executions come from the oracle. */
    static C5Case oracle(String name, C5Program program) {
        C5Case c = new C5Case(name, program.init());
        c.program = program;
        return c;
    }

    C5Case counts(int completeCount, int blockedCount) {
        complete = completeCount;
        blocked = blockedCount;
        return this;
    }

    C5Case failure(long task, Class<?> thrown) {
        process = task;
        failureClass = thrown.getName();
        return this;
    }

    C5Case failureClass(Class<?> thrown) {
        failureClass = thrown.getName();
        return this;
    }

    C5Case hook(C5Recorder.Hook h) {
        hook = h;
        return this;
    }

    C5Case tamper(C5Recorder.Hook h) {
        tampered = true;
        return hook(h);
    }

    C5Case missing(String... names) {
        missing = List.of(names);
        return this;
    }

    C5Case limits(long iteration, long drain) {
        iterationMillis = iteration;
        drainMillis = drain;
        // 4.2: the limit, one poll of the caller, the wait for the gate and that for the threads.
        bound = iteration + 50 + 2 * drain;
        return this;
    }

    C5Case bomb(C5Probe.Mode m, int at) {
        mode = m;
        bombAt = at;
        return this;
    }

    C5Case check(Consumer<Check> c) {
        check = c;
        return this;
    }

}
