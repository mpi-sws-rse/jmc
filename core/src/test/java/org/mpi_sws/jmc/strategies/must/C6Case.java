package org.mpi_sws.jmc.strategies.must;

import java.util.List;
import java.util.function.Consumer;

/** One run of the tool in a JVM of its own, with cutoffs on. What is expected comes from {@link C6Oracle} or by hand. */
final class C6Case {
    final String name;
    final Runnable init;
    /** The program for the oracle. It has the executions of {@link #init}, also if the oracle gives no verdict. */
    final C5Program program;

    /** The verdicts allowed: SAFE, UNSAFE, a reason, {@code *} for any UNKNOWN; if empty, those of the oracle. */
    List<String> verdicts = List.of();
    /** For a program that the oracle cannot finish: its automaton, which then gives the verdict. */
    C6Machine machine;
    C6Oracle.Mode mode = C6Oracle.Mode.DECLARED;
    /** The event budget; negative for the default one. */
    long maxEvents = -1;
    C6Programs.Hand hand;
    C5Recorder.Hook hook = C5Recorder.NO_HOOK;
    /** The hook changes data or answers of the engine, so the recorder's findings are not used. */
    boolean tampered;
    boolean debug = true;
    boolean prefixChecks = true;
    /** Whether to keep the end graphs; {@code null}: nothing is said. */
    Boolean keep;
    int bombAt;
    C5Probe.Mode bomb = C5Probe.Mode.THROW;
    long iterationMillis = 60_000;
    long drainMillis = 10_000;
    /** The bound of 4.2 for a run that ends by a limit, without the slack of the machine; 0 for none. */
    long bound;
    List<String> missing = List.of();
    Consumer<Check> check = c -> { };

    record Check(CutoffRun.Result result, C5Recorder recorder, List<String> differences) {
        /** A precondition of the case; if it does not hold, the run is no evidence. */
        void reached(boolean holds, String otherwise) {
            if (!holds) {
                differences.add(C5Case.NOT_REACHED + otherwise);
            }
        }

        void expect(boolean holds, String what) {
            if (!holds) {
                differences.add(what);
            }
        }
    }

    C6Case(String name, C5Program program) {
        this(name, program, program.init());
    }

    C6Case(String name, C5Program program, Runnable init) {
        this.name = name;
        this.program = program;
        this.init = init;
    }

    C6Case verdict(String... allowed) {
        verdicts = List.of(allowed);
        return this;
    }

    C6Case hand(C6Programs.Hand h) {
        hand = h;
        return this;
    }

    C6Case mode(C6Oracle.Mode m) {
        mode = m;
        return this;
    }

    C6Case budget(long events) {
        maxEvents = events;
        return this;
    }

    C6Case hook(C5Recorder.Hook h) {
        hook = h;
        return this;
    }

    C6Case tamper(C5Recorder.Hook h) {
        tampered = true;
        return hook(h);
    }

    C6Case missing(String... names) {
        missing = List.of(names);
        return this;
    }

    C6Case limits(long iteration, long drain) {
        iterationMillis = iteration;
        drainMillis = drain;
        bound = iteration + 50 + 2 * drain;
        return this;
    }

    C6Case check(Consumer<Check> c) {
        check = c;
        return this;
    }
}
