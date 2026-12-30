package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.expectError;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runStateRaw;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcArrays;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Memory written by the clean-up code of a process that the strategy has ended.
 *
 * <p>Main's final request ends the daemons that still wait, by an exception thrown from their receive. A {@code
 * finally} block or a handler of such a daemon then runs, although the program would wait there for ever. A flag that
 * it sets must not be read by main after {@code MpProcess.runMain}: main would see a value that no execution of the
 * program produces, and a check that has to fail would pass. The strategy refuses such a read if the accesses are
 * reported to it.
 *
 * <p>These tests run without the agent, so the programs report their accesses themselves, through the methods that
 * instrumented code calls. No access is a decision.
 *
 * <p>Main is task 1, the first daemon or process is task 2, and so on. With big steps the answer to the final request
 * is the only decision. With every step a decision main runs until each daemon has started and to its final request,
 * each daemon runs to its receive, and then the request is answered. Main's code after {@code runMain} runs without a
 * further decision, so an error there is found on that path, in the first execution, with as many states as decisions.
 */
class StateCleanupMemoryTest {

    private static String readValuesBefore;

    /** As with the agent option of this name: accesses to array elements are events. */
    @BeforeAll
    static void arrayElementsAreEvents() {
        readValuesBefore = System.getProperty("jmc.agent.readValues");
        System.setProperty("jmc.agent.readValues", "true");
    }

    @AfterAll
    static void restore() {
        if (readValuesBefore == null) {
            System.clearProperty("jmc.agent.readValues");
        } else {
            System.setProperty("jmc.agent.readValues", readValuesBefore);
        }
    }

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    /** The owner that the events name for a field. */
    private static final String OWNER = "Owner";

    /**
     * The class that the events name for a static field. The strategy accepts a write of main to a static field only
     * if the class is registered with a static initializer. The agent registers a class in its initializer; here it is
     * done by hand.
     */
    static final class Statics {

        /** What the agent adds: the runtime calls it before each execution. */
        static void $staticInitExplicit() {}
    }

    @BeforeAll
    static void registerStatics() {
        JmcRuntimeUtils.registerStaticInitializedClass(Statics.class);
    }

    // ------------------------------------------------------------------ memory

    /** A flag, initially false, whose accesses are reported as those of instrumented code. */
    interface Flag {
        void write(boolean v);

        boolean read();

        /** The place as the error names it. */
        String place();
    }

    /** A field of an object. */
    private static final class Field implements Flag {
        private final Object object;
        private final String owner;
        private final String name;
        private final boolean[] value;

        Field(Object object, String owner, String name, boolean[] value) {
            this.object = object;
            this.owner = owner;
            this.name = name;
            this.value = value;
        }

        @Override
        public void write(boolean v) {
            JmcRuntimeUtils.writeEventWithoutYield(object, v, owner, name, "Z");
            value[0] = v;
            JmcRuntime.yield();
        }

        @Override
        public boolean read() {
            JmcRuntimeUtils.readEventWithoutYield(object, owner, name, "Z");
            boolean v = value[0];
            JmcRuntime.yield();
            return v;
        }

        @Override
        public String place() {
            return owner + "." + name;
        }
    }

    /** An element of an array. */
    private record Element(boolean[] array, int index) implements Flag {
        @Override
        public void write(boolean v) {
            JmcArrays.storeByte(array, index, v ? 1 : 0);
        }

        @Override
        public boolean read() {
            return JmcArrays.loadByte(array, index) != 0;
        }

        @Override
        public String place() {
            return JmcArrays.OWNER + "." + index;
        }
    }

    /** What the flag is. */
    enum Kind {
        /** A field of an object. */
        FIELD,
        /** A static field: the event names no object. */
        STATIC,
        /** An element of an array. */
        ARRAY;

        Flag flag() {
            return switch (this) {
                case FIELD -> field(new Object(), "done");
                case STATIC -> field(null, "done");
                case ARRAY -> new Element(new boolean[2], 0);
            };
        }
    }

    private static Flag field(Object object, String name) {
        return new Field(object, object == null ? Statics.class.getName() : OWNER, name, new boolean[1]);
    }

    // ------------------------------------------------------------------ programs

    private static void receive() {
        Channel.recv(P2P);
    }

    /** Waits for ever; {@code cleanup} runs when the wait is ended. */
    private static void waiting(Runnable cleanup) {
        try {
            receive();
        } finally {
            cleanup.run();
        }
    }

    /** {@code runMain} with one daemon (task 2) that waits for ever, and then {@code after} as the rest of main. */
    private static Runnable oneDaemon(Runnable cleanup, Runnable after) {
        return () -> {
            MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> waiting(cleanup)));
            after.run();
        };
    }

    /** As {@link #oneDaemon}, with two daemons (tasks 2 and 3). The final request ends task 3 first. */
    private static Runnable twoDaemons(Runnable cleanup2, Runnable cleanup3, Runnable after) {
        return () -> {
            MpProcess.runMain(() -> {
                MpProcess.spawnDaemon(() -> waiting(cleanup2));
                MpProcess.spawnDaemon(() -> waiting(cleanup3));
            });
            after.run();
        };
    }

    /** A program that makes its memory anew in each execution. */
    private static <T> Runnable with(Supplier<T> memory, Consumer<T> program) {
        return () -> program.accept(memory.get());
    }

    /** Main's check that the daemon has finished, which it has in no execution. */
    private static void requireDone(Flag done) {
        if (!done.read()) {
            throw new AssertionError("daemon not done");
        }
    }

    // ------------------------------------------------------------------ checks

    /** The refusal of main's read. */
    private static String refusal(String place, long writer) {
        return "task 1 read " + place + ", which process " + writer + " wrote after the check had ended it (in a"
                + " finally block, or in a handler that caught the end); that write is no part of an execution of the"
                + " program, so the value is not one the program produces. A process must not pass results to another"
                + " task through memory";
    }

    /** The given tasks run, in this order. */
    private static List<Decision> runs(long... tasks) {
        List<Decision> path = new ArrayList<>();
        for (long t : tasks) {
            path.add(Decision.run(t));
        }
        return path;
    }

    /** The path up to the {@code answers}-th answer to the final request; {@code event}: the steps before the first. */
    private static List<Decision> toAnswer(Options o, List<Decision> event, int answers) {
        List<Decision> path = new ArrayList<>(o.granularity() == Granularity.BIG_STEP ? List.of() : event);
        for (int i = 0; i < answers; i++) {
            path.add(Decision.drain(1));
        }
        return path;
    }

    private static StateRun run(String label, Runnable program, Options o, List<String> f) throws Exception {
        int dead = WATCH.count();
        StateRun r = runStateRaw(label + " " + o.granularity() + "/" + o.store(), program, o);
        if (!WATCH.since(dead).isEmpty()) {
            f.add(r.label() + ": the scheduler logged " + WATCH.since(dead));
        }
        return r;
    }

    /** The program fails with {@code message} in its first execution, on {@code path}, which replays to the error. */
    private static void fails(String label, Runnable program, Options o, String message, List<Decision> path,
            List<String> f) throws Exception {
        StateRun r = run(label, program, o, f);
        Search q = r.s().search();
        if (r.thrown() == null || q.iterations() != 1 || q.states() != path.size()
                || q.transitions() != path.size()) {
            f.add(r.label() + ": derived an error in execution 1 after " + path.size() + " states; " + r.describe());
        }
        f.addAll(expectError(r, program, true, o, message, path));
    }

    /** {@link #fails} in every mode, after {@code runMain}; {@code event}: the steps before the final request. */
    private static void failsAfterRunMain(String label, Runnable program, String message, List<Decision> event,
            List<String> f) throws Exception {
        for (Options o : MODES) {
            fails(label, program, o, message, toAnswer(o, event, 1), f);
        }
    }

    /** The program passes in every mode, with the numbers, terminal states and graphs of {@code plain}. */
    private static void likePlain(String label, Runnable program, Runnable plain, long bigStates, long eventStates,
            List<String> f) throws Exception {
        for (Options o : MODES) {
            StateRun p = run(label + ", plain", plain, o, f);
            StateRun r = run(label, program, o, f);
            long states = o.granularity() == Granularity.BIG_STEP ? bigStates : eventStates;
            if (p.status() != Search.Status.COMPLETE || p.thrown() != null
                    || (states > 0 && p.s().search().states() != states)) {
                f.add(p.label() + ": derived COMPLETE with " + states + " states; " + p.describe());
            }
            if (r.thrown() != null || r.s().errorMessage() != null || !r.numbers().equals(p.numbers())
                    || !r.s().terminalStates().equals(p.s().terminalStates()) || !r.complete().equals(p.complete())
                    || !r.blocked().equals(p.blocked())) {
                f.add(r.label() + ": differs from the plain program: " + r.describe() + " vs " + p.describe());
            }
        }
    }

    // ------------------------------------------------------------------ refused

    /**
     * Main reads the flag that the ended daemon has set, in a {@code finally} block or in a handler that catches the
     * end and returns: refused, whatever kind of memory the flag is.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void readOfCleanupWrite_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        for (Kind k : Kind.values()) {
            String message = refusal(k.flag().place(), 2);
            failsAfterRunMain("finally, " + k, with(k::flag, done -> oneDaemon(() -> done.write(true),
                    () -> requireDone(done)).run()), message, runs(1, 1, 2), f);
            failsAfterRunMain("handler, " + k, with(k::flag, done -> {
                MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
                    try {
                        receive();
                    } catch (HaltTaskException e) {
                        done.write(true);
                    }
                }));
                requireDone(done);
            }), message, runs(1, 1, 2), f);
        }
        report(f);
    }

    /** The daemon sets the flag after its receive, which never returns: main's own check fails. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void withoutCleanup_mainFails() throws Exception {
        List<String> f = new ArrayList<>();
        for (Kind k : Kind.values()) {
            failsAfterRunMain("no clean-up, " + k, with(k::flag, done -> {
                MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
                    receive();
                    done.write(true);
                }));
                requireDone(done);
            }), "assertion error: daemon not done", runs(1, 1, 2), f);
        }
        report(f);
    }

    /** Two ended daemons set the flag. The final request ends task 3 first, so task 2 wrote it last and is named. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void twoCleanupWrites_nameTheLastWriter() throws Exception {
        List<String> f = new ArrayList<>();
        for (Kind k : Kind.values()) {
            failsAfterRunMain("two writers, " + k, with(k::flag, done -> twoDaemons(() -> done.write(true),
                    () -> done.write(true), () -> requireDone(done)).run()), refusal(k.flag().place(), 2),
                    runs(1, 1, 1, 2, 3), f);
        }
        report(f);
    }

    /**
     * In a {@code runMain} inside another one main raises the final request twice. The read is refused between the two
     * and after both.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void readInNestedRunMain_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        String message = refusal(OWNER + ".done", 2);
        for (Options o : MODES) {
            fails("read between two requests", with(Kind.FIELD::flag, done -> MpProcess.runMain(
                    oneDaemon(() -> done.write(true), () -> requireDone(done)))), o, message,
                    toAnswer(o, runs(1, 1, 2), 1), f);
            fails("read after two requests", with(Kind.FIELD::flag, done -> {
                MpProcess.runMain(oneDaemon(() -> done.write(true), () -> {}));
                requireDone(done);
            }), o, message, toAnswer(o, runs(1, 1, 2), 2), f);
        }
        report(f);
    }

    /** Declares the fields. */
    static class Named {
        boolean done;
        static boolean shared;
    }

    /** Inherits the fields of {@link Named}. */
    static final class SubNamed extends Named {}

    /** Declares a field of the same name as {@link Named}, which hides the inherited one. */
    static final class Hiding extends Named {
        boolean done;
    }

    /** The owner that instrumented code names for a field used through a class. */
    private static String owner(Class<?> c) {
        return c.getName().replace('.', '/');
    }

    /**
     * Instrumented code names as the owner of a field the class through which it uses the field. The daemon writes an
     * inherited field through the subclass and main reads it through the class that declares it, or the other way
     * round: one field, so the read is refused, under the name that main's access gives. The same for a static field.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void inheritedFieldUnderTwoOwners_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        for (boolean isStatic : List.of(false, true)) {
            String name = isStatic ? "shared" : "done";
            for (boolean bySubclass : List.of(true, false)) {
                Class<?> writer = bySubclass ? SubNamed.class : Named.class;
                Class<?> reader = bySubclass ? Named.class : SubNamed.class;
                failsAfterRunMain(name + " written through " + writer.getSimpleName(), () -> {
                    Object object = isStatic ? null : new SubNamed();
                    boolean[] value = new boolean[1];
                    Flag written = new Field(object, owner(writer), name, value);
                    Flag read = new Field(object, owner(reader), name, value);
                    oneDaemon(() -> written.write(true), () -> requireDone(read)).run();
                }, refusal(reader.getName() + "." + name, 2), runs(1, 1, 2), f);
            }
        }
        report(f);
    }

    /** An object with two fields named done: the daemon sets the one its class declares; main uses both. */
    private static Runnable hidingProgram(BiConsumer<Flag, Flag> mains) {
        return () -> {
            Object object = new Hiding();
            Flag hidden = new Field(object, owner(Named.class), "done", new boolean[1]);
            Flag hiding = new Field(object, owner(Hiding.class), "done", new boolean[1]);
            oneDaemon(() -> hiding.write(true), () -> mains.accept(hidden, hiding)).run();
        };
    }

    /**
     * An object with two fields of one name, the second declared in a subclass. The daemon writes the second. Main may
     * read the first. Main's write to the first does not make the second a value of the program: a read of it is still
     * refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void hiddenField_isAnotherPlace() throws Exception {
        List<String> f = new ArrayList<>();
        likePlain("reads the hidden field", hidingProgram((hidden, hiding) -> {
            if (hidden.read()) {
                throw new AssertionError("nobody has set the hidden field");
            }
        }), oneDaemon(() -> {}, () -> {}), 2, 6, f);
        failsAfterRunMain("writes the hidden field", hidingProgram((hidden, hiding) -> {
            hidden.write(false);
            requireDone(hiding);
        }), refusal(Hiding.class.getName() + ".done", 2), runs(1, 1, 2), f);
        report(f);
    }

    /**
     * The clean-up code sets the flag by an operation that reads and writes in one action, which is reported as a read
     * event that says what it writes. The operation writes, so main's read is refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void updateByCleanupCode_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        failsAfterRunMain("update", () -> {
            Object object = new Object();
            boolean[] value = new boolean[1];
            Flag done = new Field(object, OWNER, "done", value);
            oneDaemon(() -> {
                JmcRuntimeUtils.updateEventWithoutYield(object, OWNER, "done", "Z", v -> true, v -> true);
                value[0] = true;
                JmcRuntime.yield();
            }, () -> requireDone(done)).run();
        }, refusal(OWNER + ".done", 2), runs(1, 1, 2), f);
        report(f);
    }

    /**
     * The clean-up code updates the flag only if it is set, which it is not, so nothing is written. Whether an update
     * writes is not known to the strategy, which takes it for a write: main's read is refused although its value is one
     * of the program. That is the documented, safe side.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void updateThatChangesNothing_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        failsAfterRunMain("update without a write", with(Object::new, object -> {
            Flag done = field(object, "done");
            oneDaemon(() -> update(object), () -> requireDone(done)).run();
        }), refusal(OWNER + ".done", 2), runs(1, 1, 2), f);
        report(f);
    }

    /**
     * Main updates the flag that the clean-up code has set, without a write, and then reads it. The update itself reads
     * the flag, so it is refused, and it does not make the flag one of the program.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void updateByMain_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        failsAfterRunMain("update by main", with(Object::new, object -> {
            Flag done = field(object, "done");
            oneDaemon(() -> done.write(true), () -> {
                update(object);
                requireDone(done);
            }).run();
        }), refusal(OWNER + ".done", 2), runs(1, 1, 2), f);
        report(f);
    }

    /** An update of the field done that reads it and writes nothing. */
    private static void update(Object object) {
        JmcRuntimeUtils.updateEventWithoutYield(object, OWNER, "done", "Z", v -> false, v -> true);
        JmcRuntime.yield();
    }

    /**
     * The daemon (task 2) creates another one (task 3) and starts it only in its clean-up code; task 3 would set the
     * flag. In the program task 3 never starts, and here it is stopped at its start, before its code runs: the flag
     * is not written, and the check reports what the program does without that write, main's failed assertion.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemonThatCleanupCodeStarts_doesNotRun() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable program = with(Kind.FIELD::flag, done -> {
            MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
                MpProcess.Pending created = MpProcess.createDaemon();
                waiting(() -> created.start(() -> done.write(true)));
            }));
            requireDone(done);
        });
        for (Options o : MODES) {
            StateRun r = run("daemon started by clean-up code", program, o, f);
            if (r.thrown() == null || r.s().errorMessage() == null
                    || !r.s().errorMessage().contains("daemon not done")) {
                f.add(r.label() + ": expected main's failed assertion; " + r.describe());
            }
        }
        report(f);
    }

    // ------------------------------------------------------------------ accepted

    /**
     * Main reads other memory than the clean-up code writes: nothing, another field of the object, the field of that
     * name in another object, another element of the array, the same element of another array, a static field of the
     * name of the object's field. The numbers are those of the program without clean-up code: 2 states with big steps
     * (before the answer, and the final one), 6 with every step a decision.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void readOfOtherMemory_isAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable plain = oneDaemon(() -> {}, () -> {});
        for (Kind k : Kind.values()) {
            likePlain("private write, " + k, with(k::flag, own -> oneDaemon(() -> own.write(true), () -> {}).run()),
                    plain, 2, 6, f);
        }
        likePlain("other places", () -> {
            Object object = new Object();
            boolean[] array = new boolean[2];
            Flag written = field(object, "done");
            List<Flag> others = List.of(field(object, "other"), field(new Object(), "done"), field(null, "done"),
                    new Element(array, 1), new Element(new boolean[2], 0));
            oneDaemon(() -> {
                written.write(true);
                new Element(array, 0).write(true);
            }, () -> {
                for (Flag other : others) {
                    if (other.read()) {
                        throw new AssertionError("a place nobody wrote is set");
                    }
                }
            }).run();
        }, plain, 2, 6, f);
        report(f);
    }

    /** Main writes the flag after {@code runMain} and then reads its own value: accepted. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void readAfterMainHasOverwritten_isAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        for (Kind k : Kind.values()) {
            likePlain("overwritten, " + k, with(k::flag, flag -> oneDaemon(() -> flag.write(true), () -> {
                flag.write(false);
                if (flag.read()) {
                    throw new AssertionError("not the value main wrote");
                }
            }).run()), oneDaemon(() -> {}, () -> {}), 2, 6, f);
        }
        report(f);
    }

    /**
     * The clean-up code of task 3 sets the flag, and that of task 2, which is ended after it, reads it, as task 3 does
     * itself: neither read is one of the program. Big steps: 2 states.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void readByCleanupCode_isAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        for (Kind k : Kind.values()) {
            likePlain("read by clean-up code, " + k, with(k::flag, flag -> twoDaemons(flag::read, () -> {
                flag.write(true);
                flag.read();
            }, () -> {}).run()), twoDaemons(() -> {}, () -> {}, () -> {}), 2, 0, f);
        }
        report(f);
    }

    /**
     * Clean-up code with many accesses in a row, in two daemons ended by the final request and in two processes ended
     * at a blocked final state: after each access the task pauses, and it must be resumed each time, or the run would
     * not end. Big steps: 2 states, and 1.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void manyAccessesByCleanupCode_end() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable plain = twoDaemons(() -> {}, () -> {}, () -> {});
        Consumer<Flag> many = flag -> {
            for (int i = 0; i < 500; i++) {
                flag.write(!flag.read());
            }
        };
        likePlain("many accesses, final request", with(Kind.FIELD::flag, flag -> twoDaemons(() -> many.accept(flag),
                () -> many.accept(flag), () -> {}).run()), plain, 2, 0, f);
        likePlain("many accesses, blocked", with(Kind.FIELD::flag, flag -> twoProcessesBlocked(
                () -> many.accept(flag))), () -> twoProcessesBlocked(() -> {}), 1, 0, f);
        report(f);
    }

    /** Two processes and main wait for ever. */
    private static void twoProcessesBlocked(Runnable cleanup) {
        MpProcess.runMain(() -> {
            MpProcess.spawn("p", () -> waiting(cleanup));
            MpProcess.spawn("q", () -> waiting(cleanup));
            receive();
        });
    }

    // ------------------------------------------------------------------ static initialisers

    /**
     * Loads the classes below whose names begin with Init itself, and all others as usual. Each run of a program uses a
     * loader of its own, so that the static initialisers run in each run. A class whose static field main writes
     * registers itself with the runtime, as the agent makes it do; the runtime then calls its {@code
     * $staticInitExplicit} before each execution after that.
     */
    private static final class Fresh extends ClassLoader {
        private static final String PREFIX = StateCleanupMemoryTest.class.getName() + "$Init";

        Fresh() {
            super(StateCleanupMemoryTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(PREFIX)) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c != null) {
                    return c;
                }
                try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    byte[] b = in.readAllBytes();
                    return defineClass(name, b, 0, b.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }

        static Object make(Class<?> c) {
            try {
                Constructor<?> made = new Fresh().loadClass(c.getName()).getDeclaredConstructor();
                made.setAccessible(true);
                return made.newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** One daemon, whose clean-up code is the class's {@code run}; main fails unless {@code getAsBoolean} holds. */
    private static Runnable initProgram(Class<?> c) {
        return initProgram(c, true);
    }

    /** {@link #initProgram(Class)}, or the same program without the clean-up code. */
    private static Runnable initProgram(Class<?> c, boolean cleanup) {
        return with(() -> Fresh.make(c), x -> oneDaemon(cleanup ? (Runnable) x : () -> {}, () -> {
            if (!((BooleanSupplier) x).getAsBoolean()) {
                throw new AssertionError("daemon not done");
            }
        }).run());
    }

    /** Reports accesses to fields of type boolean. */
    static final class InitReport {
        static void write(Object object, Class<?> c, String name) {
            JmcRuntimeUtils.writeEventWithoutYield(object, true, c.getName().replace('.', '/'), name, "Z");
            JmcRuntime.yield();
        }

        static boolean read(boolean value, Object object, Class<?> c, String name) {
            JmcRuntimeUtils.readEventWithoutYield(object, c.getName().replace('.', '/'), name, "Z");
            JmcRuntime.yield();
            return value;
        }
    }

    /** Shared by the programs. */
    static final class InitShared {
        static boolean done;

        static {
            JmcRuntimeUtils.registerStaticInitializedClass(InitShared.class);
        }

        static void $staticInitExplicit() {}

        static void set() {
            InitReport.write(null, InitShared.class, "done");
            done = true;
        }

        static boolean get() {
            return InitReport.read(done, null, InitShared.class, "done");
        }
    }

    /** Its initialiser sets its own field. */
    static final class InitConstant {
        static boolean on;

        static {
            JmcRuntimeUtils.registerStaticInitializedClass(InitConstant.class);
            InitReport.write(null, InitConstant.class, "on");
            on = true;
        }

        static void $staticInitExplicit() {}

        static boolean get() {
            return InitReport.read(on, null, InitConstant.class, "on");
        }
    }

    /** Both use the class. */
    static final class InitConstantProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitConstant.get();
        }

        @Override
        public boolean getAsBoolean() {
            return InitConstant.get();
        }
    }

    /** Its constructor sets a field. */
    static final class InitSettings {
        boolean on;
        int count;

        InitSettings() {
            InitReport.write(this, InitSettings.class, "on");
            on = true;
        }
    }

    /** Its initialiser creates an object and an array and fills them. */
    static final class InitHolder {
        static InitSettings settings;
        static boolean[] array;

        static {
            JmcRuntimeUtils.registerStaticInitializedClass(InitHolder.class);
            InitSettings made = new InitSettings();
            InitReport.write(null, InitHolder.class, "settings");
            settings = made;
            boolean[] filled = new boolean[1];
            JmcArrays.storeByte(filled, 0, 1);
            InitReport.write(null, InitHolder.class, "array");
            array = filled;
        }

        static void $staticInitExplicit() {}

        static boolean get() {
            InitSettings s = settings;
            InitReport.read(true, null, InitHolder.class, "settings");
            boolean[] a = array;
            InitReport.read(true, null, InitHolder.class, "array");
            return InitReport.read(s.on, s, InitSettings.class, "on") && JmcArrays.loadByte(a, 0) != 0;
        }
    }

    /** Both use the class. */
    static final class InitHolderProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitHolder.get();
        }

        @Override
        public boolean getAsBoolean() {
            return InitHolder.get();
        }
    }

    /** Its initialiser sets a static field of another class. */
    static final class InitSideEffect {
        static {
            InitShared.set();
        }

        static void use() {}
    }

    /** Main reads the other class only. */
    static final class InitSideEffectProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitSideEffect.use();
        }

        @Override
        public boolean getAsBoolean() {
            return InitShared.get();
        }
    }

    /** Its initialiser throws. */
    static final class InitThrows {
        static {
            Integer.parseInt("none");
        }

        static void use() {}
    }

    /** The clean-up code sets the flag after it has caught the error of the initialiser. */
    static final class InitThrowsProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            try {
                InitThrows.use();
            } catch (ExceptionInInitializerError e) {
                InitShared.set();
            }
        }

        @Override
        public boolean getAsBoolean() {
            return InitShared.get();
        }
    }

    /** Its initialiser copies the flag to its own field. */
    static final class InitCopy {
        static boolean seen;

        static {
            JmcRuntimeUtils.registerStaticInitializedClass(InitCopy.class);
            boolean v = InitShared.get();
            InitReport.write(null, InitCopy.class, "seen");
            seen = v;
        }

        static void $staticInitExplicit() {}

        static boolean get() {
            return InitReport.read(seen, null, InitCopy.class, "seen");
        }
    }

    /** The clean-up code sets the flag and then uses the class; main reads the copy. */
    static final class InitCopyProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitShared.set();
            InitCopy.get();
        }

        @Override
        public boolean getAsBoolean() {
            return InitCopy.get();
        }
    }

    /** Its initialiser changes an object that main has made before. */
    static final class InitChange {
        static {
            InitReport.write(InitChangeProgram.existing, InitSettings.class, "on");
            InitChangeProgram.existing.on = true;
        }

        static void use() {}
    }

    /** Main makes an object, which is not set, and reads it at the end. */
    static final class InitChangeProgram implements Runnable, BooleanSupplier {
        static InitSettings existing;

        InitChangeProgram() {
            existing = new InitSettings();
            existing.on = false;
        }

        @Override
        public void run() {
            InitChange.use();
        }

        @Override
        public boolean getAsBoolean() {
            return InitReport.read(existing.on, existing, InitSettings.class, "on");
        }
    }

    /**
     * The clean-up code is the first to use a class, so it runs the static initialiser. What the initialiser gives to a
     * static field of its class, to an object it makes and to an array it makes is what main would get by using the
     * class first: main's reads are accepted.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void initialValues_areAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable plain = oneDaemon(() -> {}, () -> {});
        likePlain("own static field", initProgram(InitConstantProgram.class), plain, 2, 6, f);
        likePlain("object and array", initProgram(InitHolderProgram.class), plain, 2, 6, f);
        report(f);
    }

    /**
     * An initialiser that the clean-up code runs changes an object that main has made before. In the program main never
     * uses the class, so its object stays unset and its test fails. The check accepts the read and passes: a documented
     * limit, a pass that should fail, because a write to an object under an initialiser is not told apart from the
     * filling of a new object.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void initialiserChangingExistingObject_isNotNoticed() throws Exception {
        List<String> f = new ArrayList<>();
        likePlain("existing object", initProgram(InitChangeProgram.class), oneDaemon(() -> {}, () -> {}), 2, 6, f);
        report(f);
    }

    /**
     * In the clean-up code, an initialiser sets a static field of another class, or an initialiser throws and the
     * clean-up code goes on and sets the flag: writes like any other, and main's read is refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void otherWritesAroundInitialisers_areRefused() throws Exception {
        List<String> f = new ArrayList<>();
        String message = refusal(InitShared.class.getName() + ".done", 2);
        failsAfterRunMain("other class", initProgram(InitSideEffectProgram.class), message, runs(1, 1, 2), f);
        failsAfterRunMain("initialiser throws", initProgram(InitThrowsProgram.class), message, runs(1, 1, 2), f);
        report(f);
    }

    /**
     * The clean-up code sets the flag and then uses a class whose initialiser copies the flag to its own field. In the
     * program main runs that initialiser, which copies false, and main's test fails. So the copy is no initial value of
     * the program, and main's read of it is refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void initialValueFromCleanupWrite_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        failsAfterRunMain("copy", initProgram(InitCopyProgram.class), refusal(InitCopy.class.getName() + ".seen", 2),
                runs(1, 1, 2), f);
        report(f);
    }

    /** The clean-up code sets a field of its own object, reads it back, and then uses the class. */
    static final class InitReadBackProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitSettings own = new InitSettings();
            InitReport.read(own.on, own, InitSettings.class, "on");
            InitConstant.get();
        }

        @Override
        public boolean getAsBoolean() {
            return InitConstant.get();
        }
    }

    /** The clean-up code counts to two in its own object, and then uses the class. */
    static final class InitCountProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitSettings own = new InitSettings();
            for (int i = 0; i < 2; i++) {
                int n = own.count;
                InitReport.read(true, own, InitSettings.class, "count");
                InitReport.write(own, InitSettings.class, "count");
                own.count = n + 1;
            }
            InitConstant.get();
        }

        @Override
        public boolean getAsBoolean() {
            return InitConstant.get();
        }
    }

    /** The clean-up code sets a field of its own object, and then uses the class. */
    static final class InitWriteOnlyProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            new InitSettings();
            InitConstant.get();
        }

        @Override
        public boolean getAsBoolean() {
            return InitConstant.get();
        }
    }

    /** Its initialiser records the thread that runs it. */
    static final class InitThread {
        static Thread creator;

        static {
            JmcRuntimeUtils.registerStaticInitializedClass(InitThread.class);
            InitReport.write(null, InitThread.class, "creator");
            creator = Thread.currentThread();
        }

        static void $staticInitExplicit() {}

        static Thread get() {
            Thread t = creator;
            InitReport.read(true, null, InitThread.class, "creator");
            return t;
        }
    }

    /** Main requires that another thread has initialised the class. */
    static final class InitThreadProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitThread.get();
        }

        @Override
        public boolean getAsBoolean() {
            return InitThread.get() != Thread.currentThread();
        }
    }

    /** Main sets the flag and requires that the class has copied the value before that. */
    static final class InitEarlyCopyProgram implements Runnable, BooleanSupplier {
        @Override
        public void run() {
            InitCopy.get();
        }

        @Override
        public boolean getAsBoolean() {
            InitShared.set();
            return !InitCopy.get();
        }
    }

    /**
     * Pins a documented limit, a false alarm. The clean-up code reads back what it wrote to an object of its own, and
     * is then the first to use a class with an ordinary initial value. Main's test of that value holds in the
     * program, with the clean-up code and without it. But a process that has read what clean-up code wrote may have
     * copied it, so none of its later initialisers is excused, and main's read is refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void initialValueAfterReadBack_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        String message = refusal(InitConstant.class.getName() + ".on", 2);
        Runnable plain = oneDaemon(() -> {}, () -> {});
        for (Class<?> c : List.of(InitReadBackProgram.class, InitCountProgram.class)) {
            likePlain(c.getSimpleName() + ", no clean-up", initProgram(c, false), plain, 2, 6, f);
            failsAfterRunMain(c.getSimpleName(), initProgram(c), message, runs(1, 1, 2), f);
        }
        report(f);
    }

    /** The clean-up code writes to its own object and does not read it back: the initial value is accepted. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void initialValueWithoutReadBack_isAccepted() throws Exception {
        List<String> f = new ArrayList<>();
        likePlain("no read-back", initProgram(InitWriteOnlyProgram.class), oneDaemon(() -> {}, () -> {}), 2, 6, f);
        report(f);
    }

    /** Passes with the clean-up code and fails without it, as the program does: a documented limit. */
    private static void passesButShouldFail(Class<?> c, List<String> f) throws Exception {
        failsAfterRunMain(c.getSimpleName() + ", no clean-up", initProgram(c, false),
                "assertion error: daemon not done", runs(1, 1, 2), f);
        likePlain(c.getSimpleName(), initProgram(c), oneDaemon(() -> {}, () -> {}), 2, 6, f);
    }

    /**
     * Pins a documented limit, a pass that should fail. An initialiser records its thread. In the program main runs it,
     * so main's test that another thread did fails. In the check the clean-up code has run it before, on the daemon's
     * thread. The record counts as an ordinary initial value, main's test holds, and the check passes.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void initialiserRecordingItsThread_isNotNoticed() throws Exception {
        List<String> f = new ArrayList<>();
        passesButShouldFail(InitThreadProgram.class, f);
        report(f);
    }

    /**
     * Pins a documented limit, a pass that should fail. An initialiser copies a flag. In the program main sets the flag
     * and then runs the initialiser, which copies true, so main's test that the copy is false fails. In the check the
     * clean-up code has run the initialiser before main set the flag. The copy counts as an ordinary initial value,
     * main's test holds, and the check passes.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void initialiserCopyingTooEarly_isNotNoticed() throws Exception {
        List<String> f = new ArrayList<>();
        passesButShouldFail(InitEarlyCopyProgram.class, f);
        report(f);
    }

    // ------------------------------------------------------------------ while the execution is being ended

    /**
     * p (task 2) waits for ever, and main waits as well and reads the flag when it is ended itself, after p. The
     * outcome is settled by then, so the read is no error: one blocked final state, 1 state with big steps and 5 with
     * every step a decision. The same if q (task 3) sends a {@code cd} message, for which the search starts again with
     * clocks.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void readAtBlockedFinalState_isNoError() throws Exception {
        List<String> f = new ArrayList<>();
        for (Kind k : Kind.values()) {
            for (boolean cd : List.of(false, true)) {
                likePlain((cd ? "restart, " : "blocked, ") + k, with(k::flag, flag -> blocked(cd,
                        () -> flag.write(true), flag::read)), () -> blocked(cd, () -> {}, () -> {}), 1, cd ? 0 : 5, f);
            }
        }
        report(f);
    }

    private static void blocked(boolean cd, Runnable cleanup, Runnable mains) {
        MpProcess.runMain(() -> {
            MpProcess.spawn("p", () -> waiting(cleanup));
            if (cd) {
                MpProcess.spawn("q", () -> Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1)));
            }
            waiting(mains);
        });
    }

    /**
     * q (task 3) fails; then p (task 2) is ended and sets the flag, and main catches the error it gets at its receive
     * and reads the flag. The error stays q's failure. Big steps: no decision. Every step a decision: main runs until p
     * and until q have started and to its receive, p to its receive, and q fails.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void readAfterAnError_keepsTheError() throws Exception {
        List<String> f = new ArrayList<>();
        for (Kind k : Kind.values()) {
            Runnable program = with(k::flag, flag -> MpProcess.runMain(() -> {
                MpProcess.spawn("p", () -> waiting(() -> flag.write(true)));
                MpProcess.spawn("q", () -> {
                    throw new AssertionError("boom");
                });
                try {
                    receive();
                } catch (HaltExecutionException e) {
                    flag.read();
                }
            }));
            for (Options o : MODES) {
                fails("error first, " + k, program, o, "process 3 failed: java.lang.AssertionError: boom",
                        o.granularity() == Granularity.BIG_STEP ? List.of() : runs(1, 1, 1, 2, 3), f);
            }
        }
        report(f);
    }
}
