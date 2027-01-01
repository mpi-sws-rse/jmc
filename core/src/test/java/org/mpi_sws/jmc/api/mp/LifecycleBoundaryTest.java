package org.mpi_sws.jmc.api.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The boundary of the failure protocol (DESIGN-A.md 4.5, items R1 and R2 of 10.4), without a cutoff run. Expected
 * results derived from the design before the implementation was read.
 *
 * <pre>
 * INVENTORY  The public members are those of the table of 4.5, plus MpHarnessAccess, which can only read. A new public
 *            member fails the test until it is classified.
 * MARKS      callOpen: a call has begun and has not completed normally. callFailed: a call began while callOpen was
 *            true. So after any number of normal calls both are false, under every strategy, also for operations that
 *            use another one (no nesting). After a failed call: (true, false). After a normal call that follows it:
 *            (false, true), and callFailed stays.
 * ORDER      Every operation asks refuseCallInEvaluation() before it looks up the task: on the scheduler thread, where
 *            there is no current task, the answer true gives the refusal, not "No current task", and exactly one
 *            question.
 * </pre>
 */
class LifecycleBoundaryTest {

    private static final CommunicationModel M = CommunicationModel.ASYN;
    private static final String REPORT = "build/test-results/cutoff-lifecycle/boundary";

    record Msg(int n) implements MpMessage {}

    // ------------------------------------------------------------------ INVENTORY

    /** Name to number of overloads of the public methods that the class itself declares. */
    private static Map<String, Integer> publicMethods(Class<?> c) {
        Map<String, Integer> names = new TreeMap<>();
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers()) && !m.isSynthetic()) {
                names.merge(m.getName(), 1, Integer::sum);
            }
        }
        return names;
    }

    @Test
    void inventory_membersAreThoseOfTheTable() {
        assertEquals(new TreeMap<>(Map.of("send", 2, "recv", 8, "tryRecv", 8)), publicMethods(Channel.class));
        assertEquals(new TreeMap<>(Map.of("choose", 1, "chooseBoolean", 1, "chooseIndex", 1)),
                publicMethods(Nondet.class));
        assertEquals(new TreeMap<>(Map.of("eval", 1, "check", 2, "assume", 1)), publicMethods(Symbolic.class));
        assertEquals(new TreeMap<>(Map.of("runMain", 1, "spawnDaemon", 1, "create", 1, "createDaemon", 1,
                "assume", 1, "checkpoint", 1, "self", 1, "spawn", 2)), publicMethods(MpProcess.class));
        assertEquals(new TreeMap<>(Map.of("tid", 1, "start", 1)), publicMethods(MpProcess.Pending.class));
        assertEquals(new TreeMap<>(Map.of("tid", 1, "await", 1)), publicMethods(MpProcess.Handle.class));
        Map<String, Integer> thread = new TreeMap<>();
        for (String n : List.of("start", "run", "join1", "getTaskId", "failure", "newEpoch", "reportAssertion",
                "isMpDaemon", "role", "toString", "setStaleWaitMillis",
                // Each only reads a field. The first says no more than whether MpHarnessAccess.current() is null.
                "runsAProcess", "staleWaitMillis",
                // Only looks at the class of the strategy.
                "stopsAtAssumptions")) {
            thread.put(n, 1);
        }
        assertEquals(thread, publicMethods(MpThread.class));
        assertEquals(new TreeMap<>(Map.of("sendNotified", 1, "recvNotified", 1)), publicMethods(Monitors.class));
        assertEquals(new TreeMap<>(Map.of("check", 4)), publicMethods(JmcAssert.class));
        assertEquals(new TreeMap<>(Map.of("current", 1)), publicMethods(MpHarnessAccess.class));
        List<Integer> constructors = Stream.of(MpThread.class.getDeclaredConstructors())
                .filter(c -> Modifier.isPublic(c.getModifiers())).map(Constructor::getParameterCount).sorted().toList();
        assertEquals(List.of(1, 2, 2), constructors, "public constructors of MpThread");
        for (Class<?> c : List.of(Channel.class, Nondet.class, Symbolic.class, MpProcess.class,
                MpProcess.Pending.class, MpProcess.Handle.class, MpHarnessAccess.class)) {
            assertEquals(0, c.getConstructors().length, "public constructors of " + c.getSimpleName());
        }
    }

    @Test
    void inventory_noOtherPublicClassInThePackage() throws Exception {
        URI root = MpProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        TreeSet<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.list(Path.of(root).resolve("org/mpi_sws/jmc/api/mp"))) {
            for (Path f : files.toList()) {
                String n = f.getFileName().toString();
                if (!n.endsWith(".class") || n.contains("$") || n.equals("package-info.class")) {
                    continue;
                }
                Class<?> c = Class.forName("org.mpi_sws.jmc.api.mp." + n.replace(".class", ""), false,
                        MpProcess.class.getClassLoader());
                if (Modifier.isPublic(c.getModifiers())) {
                    found.add(c.getSimpleName());
                }
            }
        }
        assertEquals(new TreeSet<>(List.of("Channel", "Monitors", "MpHarnessAccess", "MpProcess", "MpThread", "Nondet",
                "Symbolic", "Visibility")), found);
    }

    /** The public classes of a package, nested ones included, as in "Mutex$Lock"; and the class objects. */
    private static Map<String, Class<?>> publicClasses(String pkg) throws Exception {
        URI root = MpProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        Map<String, Class<?>> found = new TreeMap<>();
        try (Stream<Path> files = Files.list(Path.of(root).resolve(pkg.replace('.', '/')))) {
            for (Path f : files.toList()) {
                String n = f.getFileName().toString();
                if (!n.endsWith(".class") || n.equals("package-info.class")) {
                    continue;
                }
                Class<?> c = Class.forName(pkg + "." + n.replace(".class", ""), false,
                        MpProcess.class.getClassLoader());
                boolean visible = !c.isAnonymousClass() && !c.isLocalClass();
                for (Class<?> d = c; d != null; d = d.getEnclosingClass()) {
                    visible &= Modifier.isPublic(d.getModifiers());
                }
                if (visible) {
                    found.put(n.replace(".class", ""), c);
                }
            }
        }
        return found;
    }

    @Test
    void inventory_nestedPublicClasses() throws Exception {
        assertEquals(new TreeSet<>(List.of("Channel", "Monitors", "Monitors$Notification",
                "Monitors$Notification$Recv", "Monitors$Notification$Send", "MpHarnessAccess",
                "MpHarnessAccess$BodyEnd", "MpHarnessAccess$Snapshot", "MpProcess", "MpProcess$Handle",
                "MpProcess$Pending", "MpThread", "Nondet", "Symbolic", "Visibility")),
                new TreeSet<>(publicClasses("org.mpi_sws.jmc.api.mp").keySet()));
        Map<String, Integer> snapshot = new TreeMap<>();
        for (String n : List.of("taskId", "iteration", "callOpen", "callFailed", "end", "thrown", "toString")) {
            snapshot.put(n, 1);
        }
        assertEquals(snapshot, publicMethods(MpHarnessAccess.Snapshot.class));
        assertEquals(0, MpHarnessAccess.Snapshot.class.getConstructors().length);
    }

    /**
     * The notifications of {@link Monitors} are not in the table of 4.5. They are of kind P: messages without a call of
     * JMC. So they need no mark. Each record has only the members that the compiler generates, and its class file names
     * no class of JMC but the message types; the latter also finds a call in a hand-written constructor or accessor.
     */
    @Test
    void inventory_notificationsArePureMessages() throws Exception {
        assertTrue(MpMessage.class.isAssignableFrom(Monitors.Notification.class), "a notification is a message");
        assertEquals(0, Monitors.Notification.class.getDeclaredMethods().length, "methods of Notification");
        for (Class<?> c : List.of(Monitors.Notification.Send.class, Monitors.Notification.Recv.class)) {
            assertTrue(Monitors.Notification.class.isAssignableFrom(c), c + " is a notification");
            pureMessage(c);
        }
    }

    /** A record with generated members only, whose class file names no class of JMC that can do anything. */
    private static void pureMessage(Class<?> c) throws Exception {
        assertTrue(c.isRecord() && MpMessage.class.isAssignableFrom(c), c + " is a message");
        Map<String, Integer> generated = new TreeMap<>(Map.of("equals", 1, "hashCode", 1, "toString", 1));
        for (RecordComponent component : c.getRecordComponents()) {
            generated.put(component.getName(), 1);
        }
        Map<String, Integer> declared = new TreeMap<>();
        Stream.of(c.getDeclaredMethods()).filter(m -> !m.isSynthetic())
                .forEach(m -> declared.merge(m.getName(), 1, Integer::sum));
        assertEquals(generated, declared, "methods of " + c);
        assertEquals(1, c.getDeclaredConstructors().length, "constructors of " + c);
        assertEquals(0, c.getDeclaredClasses().length, "member classes of " + c);

        TreeSet<String> named = new TreeSet<>();
        URI root = MpProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        byte[] file = Files.readAllBytes(Path.of(root).resolve(c.getName().replace('.', '/') + ".class"));
        Matcher names = Pattern.compile("org/mpi_sws/jmc/[\\w/$]+")
                .matcher(new String(file, StandardCharsets.ISO_8859_1));
        while (names.find()) {
            named.add(names.group());
        }
        // the class file was read: a record names its own class
        assertTrue(named.contains(c.getName().replace('.', '/')), named + " of " + c);
        // the message types, the tag of a message, and the class itself with those around it
        String outer = c.getName().replace('.', '/').replaceAll("\\$.*", "");
        named.removeAll(List.of("org/mpi_sws/jmc/mp/events/MpMessage", "org/mpi_sws/jmc/mp/events/Tid",
                "org/mpi_sws/jmc/mp/summary/Tag", "org/mpi_sws/jmc/api/mp/sync/SyncReply", outer,
                c.getName().replace('.', '/')));
        named.removeIf(n -> n.startsWith("org/mpi_sws/jmc/api/mp/Monitors$Notification"));
        assertEquals(new TreeSet<String>(), named, "other classes of JMC named by " + c);
    }

    /** Kind D in the table of 4.5, "all of api.mp.sync", except the records, which are messages without code. */
    @Test
    void inventory_sync() throws Exception {
        Map<String, Class<?>> found = publicClasses("org.mpi_sws.jmc.api.mp.sync");
        assertEquals(new TreeSet<>(List.of("AtomicBoolean", "AtomicBoolean$Op", "AtomicBoolean$Reply",
                "AtomicInteger", "AtomicInteger$Op", "AtomicInteger$Reply", "AtomicReference", "AtomicReference$Op",
                "AtomicReference$Reply", "Mutex", "Mutex$Lock", "Mutex$TryLock", "Mutex$Unlock", "Mutex$Reply",
                "Notify", "Notify$NotifyOne", "Notify$Notified", "Notify$Reply")), new TreeSet<>(found.keySet()));
        List<String> atomic = List.of("create", "create", "get", "set", "compareAndSet", "compareAndExchange",
                "getAndSet", "tid");
        List<String> integer = new ArrayList<>(atomic);
        integer.addAll(List.of("getAndAdd", "getAndIncrement"));
        Map<String, List<String>> expected = Map.of("AtomicBoolean", atomic, "AtomicReference", atomic,
                "AtomicInteger", integer,
                "Mutex", List.of("create", "create", "lock", "tryLock", "unlock", "tid"),
                "Notify", List.of("create", "create", "notifyOne", "notified", "tid"));
        for (Map.Entry<String, Class<?>> e : found.entrySet()) {
            String name = e.getKey();
            Class<?> c = e.getValue();
            if (name.contains("$")) {
                pureMessage(c);
                continue;
            }
            Map<String, Integer> methods = new TreeMap<>();
            expected.get(name).forEach(m -> methods.merge(m, 1, Integer::sum));
            assertEquals(methods, publicMethods(c), name);
            assertEquals(0, c.getConstructors().length, "public constructors of " + name);
        }
    }

    // ------------------------------------------------------------------ MARKS

    private static void check(SchedulingStrategy s, int iterations, Runnable main) throws Exception {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random")
                .strategyConstructor(c -> s).numIterations(iterations).seed(1L).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("boundary", main::run));
    }

    /** The marks of the calling process: open, failed. */
    private static String marks() {
        MpThread t = MpThread.current();
        return t.callOpen() + "," + t.callFailed();
    }

    /** Every entry of kind B and L, and entries that use them, in one process; the marks after each. */
    private static Runnable allEntries(List<String> wrong, List<String> passed) {
        return () -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {
            Map<String, Runnable> calls = new LinkedHashMap<>();
            Tid me = MpProcess.self();
            Predicate<MpMessage> any = m -> true;
            MpProcess.Pending[] pending = new MpProcess.Pending[1];
            MpProcess.Handle[] handle = new MpProcess.Handle[1];
            Mutex[] mutex = new Mutex[1];
            calls.put("self", MpProcess::self);
            calls.put("send", () -> Channel.send(M, me, new Msg(1)));
            calls.put("recv", () -> Channel.recv(M, Msg.class, m -> m.n() == 1));
            calls.put("send-visibility", () -> Channel.send(M, Visibility.INVISIBLE, me, new Msg(2)));
            calls.put("recv-guard", () -> Channel.recv(M, any));
            calls.put("tryRecv", () -> Channel.tryRecv(M));
            calls.put("chooseIndex", () -> Nondet.chooseIndex(2));
            calls.put("chooseIndex-1", () -> Nondet.chooseIndex(1));
            calls.put("choose", () -> Nondet.choose(List.of(1, 2)));
            calls.put("assume-true", () -> MpProcess.assume(true));
            calls.put("eval-constant", () -> Symbolic.eval(SymBool.of(false)));
            calls.put("check-constant", () -> Symbolic.check(SymBool.of(true)));
            calls.put("assume-constant", () -> Symbolic.assume(SymBool.of(true)));
            calls.put("checkpoint", () -> MpProcess.checkpoint(1));
            calls.put("create", () -> pending[0] = MpProcess.create("c"));
            calls.put("pending-tid", () -> pending[0].tid());
            calls.put("start", () -> handle[0] = pending[0].start(() -> { }));
            calls.put("handle-tid", () -> handle[0].tid());
            calls.put("await", () -> handle[0].await());
            calls.put("spawn", () -> MpProcess.spawn(() -> { }).await());
            calls.put("mutex-create", () -> mutex[0] = Mutex.create(M, false));
            calls.put("mutex-lock", () -> mutex[0].lock());
            calls.put("mutex-unlock", () -> mutex[0].unlock());
            calls.put("JmcAssert", () -> JmcAssert.check(true));
            calls.forEach((name, call) -> {
                call.run();
                if (!marks().equals("false,false")) {
                    wrong.add(name + " " + marks());
                }
            });
            passed.add("end");
        }).await());
    }

    private static void marksStayClear(SchedulingStrategy s, int iterations) throws Exception {
        List<String> wrong = Collections.synchronizedList(new ArrayList<>());
        List<String> passed = Collections.synchronizedList(new ArrayList<>());
        check(s, iterations, allEntries(wrong, passed));
        assertTrue(!passed.isEmpty(), "the process reached its end");
        assertEquals(List.of(), wrong, "marks after normal calls");
    }

    @Test
    void marks_normalCalls_clearUnderMpRandom() throws Exception {
        marksStayClear(new MpRandomSchedulingStrategy(5L, REPORT), 20);
    }

    @Test
    void marks_normalCalls_clearUnderMustModeOff() throws Exception {
        marksStayClear(new MustStrategy(5L, REPORT), 50);
    }

    /** The marks are used only under a strategy that judges failures; the two tests above cannot fail without them. */
    @Test
    void marks_normalCalls_clearUnderATrustedStrategy() throws Exception {
        marksStayClear(new Evaluating(), 20);
    }

    @Test
    void marks_failedCall_isRemembered() throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        check(new Evaluating(), 1, () -> MpProcess.spawn("p", () -> {
            Tid me = MpProcess.self();
            seen.add("start " + marks());
            fails(() -> Channel.send(null, me, new Msg(1)));
            seen.add("failed " + marks());
            MpProcess.self();
            seen.add("normal " + marks());
            Channel.send(M, me, new Msg(1));
            Channel.recv(M);
            seen.add("later " + marks());
        }).await());
        assertEquals(List.of("start false,false", "failed true,false", "normal false,true", "later false,true"), seen);
    }

    /** Each operation with a null argument inside its bracket leaves the mark; the others, outside, do not. */
    @Test
    void marks_nullArguments_insideAndOutside() throws Exception {
        Map<String, Boolean> expected = new LinkedHashMap<>();
        Map<String, Runnable> calls = new LinkedHashMap<>();
        Tid dst = Tid.of(2);
        put(expected, calls, true, "send model", () -> Channel.send(null, dst, new Msg(1)));
        put(expected, calls, true, "send dst", () -> Channel.send(M, null, new Msg(1)));
        put(expected, calls, true, "send value", () -> Channel.send(M, dst, null));
        put(expected, calls, true, "recv model", () -> Channel.recv(null));
        put(expected, calls, true, "recv guard", () -> Channel.recv(M, (Predicate<MpMessage>) null));
        put(expected, calls, true, "tryRecv model", () -> Channel.tryRecv(null));
        put(expected, calls, true, "tryRecv guard", () -> Channel.tryRecv(M, (Predicate<MpMessage>) null));
        put(expected, calls, true, "spawn body", () -> MpProcess.spawn("r", null));
        put(expected, calls, true, "spawn role", () -> MpProcess.spawn(null, () -> { }));
        put(expected, calls, true, "spawnDaemon body", () -> MpProcess.spawnDaemon(null));
        put(expected, calls, true, "create role", () -> MpProcess.create(null));
        put(expected, calls, false, "send visibility", () -> Channel.send(M, null, dst, new Msg(1)));
        put(expected, calls, false, "recv visibility", () -> Channel.recv(M, (Visibility) null));
        put(expected, calls, false, "recv type", () -> Channel.recv(M, (Class<Msg>) null));
        put(expected, calls, false, "tryRecv type", () -> Channel.tryRecv(M, (Class<Msg>) null));
        put(expected, calls, false, "chooseIndex 0", () -> Nondet.chooseIndex(0));
        put(expected, calls, false, "choose null", () -> Nondet.choose(null));
        put(expected, calls, false, "choose empty", () -> Nondet.choose(List.of()));
        put(expected, calls, false, "eval null", () -> Symbolic.eval(null));
        put(expected, calls, false, "check null", () -> Symbolic.check(null));
        put(expected, calls, false, "assume null", () -> Symbolic.assume(null));
        Map<String, Boolean> seen = Collections.synchronizedMap(new LinkedHashMap<>());
        // one process for each call, one after the other: every process starts with clear marks
        check(new Evaluating(), 1, () -> calls.forEach((name, call) ->
                MpProcess.spawn(name, () -> {
                    fails(call);
                    seen.put(name, MpThread.current().callOpen());
                }).await()));
        assertEquals(expected, new LinkedHashMap<>(seen));
    }

    private static void put(Map<String, Boolean> expected, Map<String, Runnable> calls, boolean marked, String name,
                            Runnable call) {
        expected.put(name, marked);
        calls.put(name, call);
    }

    private static void fails(Runnable call) {
        try {
            call.run();
        } catch (NullPointerException | IllegalArgumentException e) {
            return;
        }
        throw new IllegalStateException("the call did not fail");
    }

    // ------------------------------------------------------------------ ORDER

    /** mp-random that runs the calls once on the scheduler thread, as evaluations; an ordinary strategy otherwise. */
    private static class Evaluating extends MpRandomSchedulingStrategy implements TrustedFailures {
        final Map<String, Runnable> calls = Collections.synchronizedMap(new LinkedHashMap<>());
        final Map<String, String> seen = Collections.synchronizedMap(new LinkedHashMap<>());
        volatile boolean ready;
        private final ThreadLocal<Boolean> evaluating = ThreadLocal.withInitial(() -> false);
        private int asked;

        Evaluating() {
            super(1L, REPORT);
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            if (ready) {
                ready = false;
                evaluating.set(true);
                try {
                    calls.forEach((name, call) -> {
                        asked = 0;
                        String outcome = "returned";
                        try {
                            call.run();
                        } catch (HaltExecutionException e) {
                            outcome = String.valueOf(e.getMessage()).contains("No current task") ? "lookup" : "refused";
                        } catch (Throwable t) {
                            outcome = t.getClass().getSimpleName();
                        }
                        seen.put(name, outcome + " asked " + asked);
                    });
                } finally {
                    evaluating.set(false);
                }
            }
            return super.nextTask();
        }

        @Override
        public boolean active() {
            return evaluating.get();
        }

        @Override
        public boolean usesCheckpoints() {
            return evaluating.get();
        }

        @Override
        public boolean refuseCallInEvaluation() {
            asked++;
            return evaluating.get();
        }

        @Override
        public long iteration() {
            return 1;
        }

        @Override
        public boolean confirm(Object answer) {
            return true;
        }

        @Override
        public boolean iterationEnded(long iteration) {
            return false;
        }

        @Override
        public void toolFault(Fault fault) {
            seen.put("fault", fault.name());
        }
    }

    /** Uses checkpoints; it gets their events itself, and lets them fail if so set. */
    private static final class Declaring extends Evaluating {
        final AtomicInteger declared = new AtomicInteger();
        volatile boolean fails;

        @Override
        public boolean usesCheckpoints() {
            return true;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            if (event.getType() != JmcRuntimeEvent.Type.MP_CHECKPOINT_EVENT) {
                super.updateEvent(event);
                return;
            }
            declared.incrementAndGet();
            if (fails) {
                throw new IllegalStateException("fault: checkpoint");
            }
        }
    }

    /**
     * A checkpoint that reaches the strategy: the marks are clear after a normal return, and open if it failed after it
     * was entered. The other operations with a failure after the entry, tid and self, are in {@code
     * LifecycleVerdictTest.marks_inARun}.
     */
    @Test
    void marks_checkpointThatIsUsed() throws Exception {
        Declaring s = new Declaring();
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        // The program catches the failure of the strategy, and the check still fails with it.
        JmcCheckerException failed = assertThrows(JmcCheckerException.class, () -> check(s, 1,
                () -> MpProcess.spawn("p", () -> {
            MpProcess.checkpoint(1);
            seen.add("normal " + marks());
            s.fails = true;
            try {
                MpProcess.checkpoint(2);
                seen.add("returned");
            } catch (RuntimeException e) {
                seen.add("failed " + marks());
            }
        }).await()));
        assertTrue(failed.getMessage().contains("fault: checkpoint"), failed.getMessage());
        assertEquals(List.of("normal false,false", "failed true,false"), seen);
        assertEquals(2, s.declared.get(), "checkpoints that reached the strategy");
    }

    @Test
    void order_refusalBeforeTheTaskLookup_everyOperation() throws Exception {
        Evaluating s = new Evaluating();
        check(s, 1, () -> {
            MpProcess.Handle h = MpProcess.spawn("h", () -> { });
            MpProcess.Pending p = MpProcess.create("p");
            Tid dst = h.tid();
            s.calls.put("send", () -> Channel.send(M, dst, new Msg(1)));
            s.calls.put("recv", () -> Channel.recv(M));
            s.calls.put("tryRecv", () -> Channel.tryRecv(M));
            s.calls.put("chooseIndex", () -> Nondet.chooseIndex(2));
            s.calls.put("assume", () -> MpProcess.assume(false));
            s.calls.put("eval", () -> Symbolic.eval(SymInt.variable("x").lt(1)));
            s.calls.put("symbolic-check", () -> Symbolic.check(SymInt.variable("x").lt(1)));
            s.calls.put("symbolic-assume", () -> Symbolic.assume(SymInt.variable("x").lt(1)));
            s.calls.put("self", MpProcess::self);
            s.calls.put("checkpoint", () -> MpProcess.checkpoint(1));
            s.calls.put("spawn", () -> MpProcess.spawn(() -> { }));
            s.calls.put("spawnDaemon", () -> MpProcess.spawnDaemon(() -> { }));
            s.calls.put("create", () -> MpProcess.create("q"));
            s.calls.put("createDaemon", MpProcess::createDaemon);
            s.calls.put("pending-tid", p::tid);
            s.calls.put("pending-start", () -> p.start(() -> { }));
            s.calls.put("await", h::await);
            s.ready = true;
            p.start(() -> { }).await();
            h.await();
        });
        Map<String, String> expected = new LinkedHashMap<>();
        s.calls.keySet().forEach(n -> expected.put(n, "refused asked 1"));
        assertEquals(17, expected.size(), "operations tried");
        assertEquals(expected, new LinkedHashMap<>(s.seen));
    }

    /**
     * Each operation refused on the thread of a process, inside an evaluation: the mark is set before the question
     * (4.5, enterCall: "first, before anything can fail") and stays, since the call did not return normally. Kills
     * "mark set after the evaluation refusal" and "mark cleared in a finally", also for tid, self and checkpoint.
     */
    @Test
    void marks_refusedCall_staysOpen_everyOperation() throws Exception {
        Evaluating s = new Evaluating();
        Map<String, String> seen = Collections.synchronizedMap(new LinkedHashMap<>());
        Map<String, String> expected = new LinkedHashMap<>();
        check(s, 1, () -> {
            MpProcess.Handle h = MpProcess.spawn("h", () -> { });
            MpProcess.Pending p = MpProcess.create("p");
            Map<String, Runnable> calls = new LinkedHashMap<>();
            calls.put("send", () -> Channel.send(M, h.tid(), new Msg(1)));
            calls.put("recv", () -> Channel.recv(M));
            calls.put("tryRecv", () -> Channel.tryRecv(M));
            calls.put("chooseIndex", () -> Nondet.chooseIndex(2));
            calls.put("assume", () -> MpProcess.assume(false));
            calls.put("eval", () -> Symbolic.eval(SymInt.variable("x").lt(1)));
            calls.put("symbolic-check", () -> Symbolic.check(SymInt.variable("x").lt(1)));
            calls.put("symbolic-assume", () -> Symbolic.assume(SymInt.variable("x").lt(1)));
            calls.put("self", MpProcess::self);
            calls.put("checkpoint", () -> MpProcess.checkpoint(1));
            calls.put("spawn", () -> MpProcess.spawn(() -> { }));
            calls.put("spawnDaemon", () -> MpProcess.spawnDaemon(() -> { }));
            calls.put("create", () -> MpProcess.create("q"));
            calls.put("createDaemon", MpProcess::createDaemon);
            calls.put("pending-tid", p::tid);
            calls.put("pending-start", () -> p.start(() -> { }));
            calls.put("await", h::await);
            calls.forEach((name, call) -> {
                expected.put(name, "refused true,false");
                MpProcess.spawn(name, () -> {
                    String outcome = "returned";
                    s.evaluating.set(true);
                    try {
                        call.run();
                    } catch (HaltExecutionException e) {
                        outcome = "refused";
                    } finally {
                        s.evaluating.set(false);
                    }
                    seen.put(name, outcome + " " + marks());
                }).await();
            });
            p.start(() -> { }).await();
            h.await();
        });
        assertEquals(17, expected.size(), "operations tried");
        assertEquals(expected, new LinkedHashMap<>(seen));
    }
}
