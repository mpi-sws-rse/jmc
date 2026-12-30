package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.split.TypedGraphEncoding;

import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.function.UnaryOperator;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/** Symbolic terms inside messages of {@code must} (DESIGN-P1, section 6). */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1PayloadTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;

    /** A term. */
    @Tag("Val")
    record Val(SymInt v) implements MpMessage {}

    /** A term, a formula and a thread id. */
    record Addressed(Tid who, SymInt v, SymBool f) implements MpMessage {}

    /** A class with its own {@code equals}. */
    static final class Own implements MpMessage {
        final SymInt v;

        Own(SymInt v) {
            this.v = v;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Own w && w.v.equals(v);
        }

        @Override
        public int hashCode() {
            return v.hashCode();
        }
    }

    /** The same without {@code equals}. */
    static final class Identity implements MpMessage {
        final SymInt v;

        Identity(SymInt v) {
            this.v = v;
        }
    }

    private static SymInt x() {
        return SymInt.variable("x");
    }

    // ------------------------------------------------------------------ mapTids

    private static Object mapTids(Object v, boolean strict) throws ReflectiveOperationException {
        Method m = MustStrategy.class.getDeclaredMethod("mapTids", Object.class, UnaryOperator.class, boolean.class);
        m.setAccessible(true);
        UnaryOperator<Tid> next = t -> Tid.of(t.raw() + 1);
        return m.invoke(null, v, next, strict);
    }

    /** C1, C2, C3. */
    @Test
    void mapTids_keepsTheTerms() throws Exception {
        SymInt deep = x();
        for (int i = 0; i < 1000; i++) {
            deep = deep.plus(1);
        }
        SymBool f = deep.lt(3);
        for (boolean strict : new boolean[] {false, true}) {
            for (Object same : new Object[] {x(), deep, f, SymBool.of(true), new Val(deep), new Own(deep),
                List.of(deep, x()), Set.of(deep), Optional.of(f), List.of(new Val(x()))}) {
                assertSame(same, mapTids(same, strict));
            }
            Addressed a = new Addressed(Tid.of(4), deep, f);
            Addressed b = (Addressed) mapTids(a, strict);
            assertNotSame(a, b);
            assertEquals(Tid.of(5), b.who());
            assertSame(deep, b.v());
            assertSame(f, b.f());
        }
    }

    /** The keys of the cutoff test compare a term by its own {@code equals}. */
    @Test
    void valueKeys_compareTermsByStructure() {
        assertEquals(ValueKey.of(new Val(x().plus(1))), ValueKey.of(new Val(x().plus(1))));
        assertEquals(ValueKey.of(new Val(x().plus(1))).hashCode(), ValueKey.of(new Val(x().plus(1))).hashCode());
        assertNotEquals(ValueKey.of(new Val(x().plus(1))), ValueKey.of(new Val(SymInt.of(1).plus(x()))));
    }

    // ------------------------------------------------------------------ runs

    /** Two senders, one message each; the receiver takes both, so there are two executions. */
    private static S1RefusalTest.Run twoSenders(String name, IntFunction<MpMessage> message) {
        AtomicInteger iteration = new AtomicInteger();
        return S1RefusalTest.must(name, r -> MpProcess.runMain(() -> {
            int n = iteration.incrementAndGet();
            MpProcess.Handle receiver = MpProcess.spawn("receiver", () -> {
                Channel.recv(ASYN);
                Channel.recv(ASYN);
            });
            MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(ASYN, receiver.tid(), message.apply(n)));
            MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(ASYN, receiver.tid(), message.apply(-n)));
            a.await();
            b.await();
            receiver.await();
        }));
    }

    private static void twoExecutions(S1RefusalTest.Run r) {
        assertNull(r.thrown, r.text());
        assertTrue(r.strategy.exhausted(), r.text());
        assertEquals(2, r.strategy.distinctCompleteGraphs(), r.text());
        assertEquals(0, r.strategy.distinctBlockedGraphs(), r.text());
        assertEquals(2, r.strategy.iterations(), r.text());
    }

    private static void drift(S1RefusalTest.Run r) {
        assertTrue(S1RefusalTest.chain(r.thrown).contains("replay drift"), r.text());
        assertEquals(1, r.strategy.distinctCompleteGraphs(), "the drifting iteration is not counted: " + r.text());
    }

    /** C4: replay finds the terms equal that the program builds anew. */
    @Test
    void symbolicMessage_isReplayed() {
        twoExecutions(twoSenders("terms", n -> new Val(n > 0 ? x().plus(1) : x().times(3).negate())));
    }

    /** C5: another structure with the same meaning is another message. */
    @Test
    void anotherStructure_isDrift() {
        drift(twoSenders("structure", n -> new Val(Math.abs(n) == 1 ? x().plus(1) : SymInt.of(1).plus(x()))));
    }

    /** C6. */
    @Test
    void ownClass_byItsEquals() {
        twoExecutions(twoSenders("own", n -> new Own(x().plus(n > 0 ? 1 : 2))));
        drift(twoSenders("identity", n -> new Identity(x().plus(n > 0 ? 1 : 2))));
    }

    /** A guard that compares terms by {@code equals} selects by structure. */
    @Test
    void guard_onATerm() {
        S1RefusalTest.Run r = S1RefusalTest.must("guard-term", q -> MpProcess.runMain(() -> {
            MpProcess.Handle receiver = MpProcess.spawn("receiver",
                    () -> Channel.recv(ASYN, m -> ((Val) m).v().equals(x().plus(1))));
            MpProcess.spawn("a", () -> {
                Channel.send(ASYN, receiver.tid(), new Val(SymInt.of(1).plus(x())));
                Channel.send(ASYN, receiver.tid(), new Val(x().plus(1)));
            }).await();
            receiver.await();
        }));
        assertNull(r.thrown, r.text());
        assertEquals(1, r.strategy.distinctCompleteGraphs(), r.text());
        assertEquals(0, r.strategy.distinctBlockedGraphs(), r.text());
    }

    // ------------------------------------------------------------------ C7: files

    @Test
    void export_andSplit_refuseATerm() {
        MustStrategy export = new MustStrategy(1L, "build/test-results/s1-payload", List.of("receiver", "a"),
                List.of("receiver", "a"));
        S1RefusalTest.Run r = S1RefusalTest.must(export, "export-term", q -> MpProcess.runMain(() -> {
            MpProcess.Handle receiver = MpProcess.spawn("receiver", () -> Channel.recv(ASYN));
            MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(ASYN, receiver.tid(), new Val(x())));
            a.await();
            receiver.await();
        }));
        assertTrue(S1RefusalTest.chain(r.thrown).contains("not encodable: " + SymInt.class.getName()), r.text());
        for (Object v : List.of(new Val(x()), x(), x().lt(1), List.of(x()))) {
            IllegalArgumentException e =
                    assertThrows(IllegalArgumentException.class, () -> TypedGraphEncoding.value(v, t -> "t" + t));
            assertTrue(e.getMessage().contains("mp.symbolic.Sym"), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ C8: places where a term cannot stand

    private static boolean compiles(Path dir, String name, String statement) throws IOException {
        Path file = dir.resolve(name + ".java");
        Files.writeString(file, "import org.mpi_sws.jmc.api.mp.*; import org.mpi_sws.jmc.mp.events.*;"
                + " import org.mpi_sws.jmc.mp.symbolic.*; class " + name
                + " { void f(SymInt x, SymBool b, Tid t, MpMessage m, CommunicationModel c) { " + statement + " } }");
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        StringWriter out = new StringWriter();
        try (StandardJavaFileManager files = javac.getStandardFileManager(null, null, null)) {
            return javac.getTask(out, files, null, List.of("-proc:none", "-d", dir.toString(), "-cp",
                    System.getProperty("java.class.path")), null, files.getJavaFileObjects(file)).call();
        }
    }

    @Test
    void aTerm_isNoDestination_noBound_noCondition(@TempDir Path dir) throws IOException {
        assertTrue(compiles(dir, "Ok", "Channel.send(c, t, m); Nondet.chooseIndex(2); if (x.equals(x)) { }"),
                "the control");
        assertFalse(compiles(dir, "Dst", "Channel.send(c, x, m);"));
        assertFalse(compiles(dir, "Msg", "Channel.send(c, t, x);"), "a bare term is no message");
        assertFalse(compiles(dir, "Bound", "Nondet.chooseIndex(x);"));
        assertFalse(compiles(dir, "Id", "Tid.of(x);"));
        assertFalse(compiles(dir, "Cond", "if (b) { }"));
        assertFalse(compiles(dir, "Assume", "MpProcess.assume(b);"));
        assertFalse(compiles(dir, "Guard", "Channel.recv(c, v -> b);"));
    }
}
