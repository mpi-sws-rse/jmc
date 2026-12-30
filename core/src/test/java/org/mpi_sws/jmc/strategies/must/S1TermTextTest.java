package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Terms inside payloads: messages about an event contain the text of its payload, which must be short whatever the
 * term; and two terms with one text are still two values.
 */
class S1TermTextTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** A payload with a term; its text is that of a record. */
    record Holder(SymInt term) implements MpMessage {}

    /** A term of 2 to the 40 leaves. */
    private static SymInt huge(String name) {
        SymInt t = SymInt.variable(name);
        for (int i = 0; i < 40; i++) {
            t = t.plus(t);
        }
        return t;
    }

    private static List<SymInt> longOnes(String name) {
        return List.of(huge(name), SymInt.variable(name).plus(
                SymInt.of(BigInteger.ONE.shiftLeft(40_000_000).subtract(BigInteger.ONE))));
    }

    /** The text of an event holds the short text of a term or a condition, and calls no method of the program. */
    @Test
    void textOfAnEvent_isShort() {
        for (SymInt term : longOnes("x")) {
            for (Object value : List.of(term, term.lt(0), term.lt(term).not())) {
                String text = assertTimeoutPreemptively(LIMIT, () -> event(value).toString());
                assertTrue(text.contains("params=" + value + "}"), text.substring(0, Math.min(text.length(), 400)));
                assertTrue(text.length() < 400, "the length: " + text.length());
            }
        }
        AtomicInteger calls = new AtomicInteger();
        Object ofTheProgram = new Object() {
            @Override
            public String toString() {
                return "call " + calls.incrementAndGet();
            }
        };
        assertTrue(event(ofTheProgram).toString().contains("params=" + ofTheProgram.getClass().getName() + "@"));
        assertEquals(0, calls.get(), "a method of the program was called");
    }

    private static JmcRuntimeEvent event(Object value) {
        return new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT).taskId(2L)
                .param("formula", value).build();
    }

    /** The refusal of a send, whose event is written to the error log. */
    @Test
    void refusedSend_underRandomAndPct() {
        // log4j replaces a message whose text cannot be made, and nothing else shows it: so look at the log
        List<String> logged = Collections.synchronizedList(new ArrayList<>());
        AbstractAppender appender = new AbstractAppender("s1-text", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent e) {
                logged.add(e.getMessage().getFormattedMessage());
            }
        };
        appender.start();
        Logger logger = (Logger) LogManager.getLogger("org.mpi_sws.jmc.runtime.JmcRuntime");
        logger.addAppender(appender);
        try {
            refusedSends(logged);
        } finally {
            logger.removeAppender(appender);
        }
    }

    private static void refusedSends(List<String> logged) {
        for (String strategy : List.of("random", "pct")) {
            for (SymInt term : longOnes("x")) {
                String text = assertTimeoutPreemptively(LIMIT, () -> {
                    try {
                        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy)
                                .numIterations(1).reportPath("build/test-results/s1-text").build())
                                .check(new JmcFunctionalTestTarget("send",
                                        () -> Channel.send(ASYN, Tid.of(2), new Holder(term))));
                        return "accepted";
                    } catch (Throwable t) {
                        return S1RefusalTest.chain(t);
                    }
                });
                assertTrue(text.contains("MP_SEND_EVENT is not supported by"), strategy + ": " + text);
                assertTrue(text.length() < 2_000, "the length: " + text.length());
                // JMC calls no toString of the program for this text: an object is given by its class and identity.
                String line = ".*params=DEFAULT, \\S+[.]Tid@\\w+, ASYN, \\S+[$]Holder@\\w+}.*";
                List<String> events = logged.stream().filter(l -> l.startsWith("Failed to update event")).toList();
                assertTrue(!events.isEmpty() && events.stream().allMatch(l -> l.matches(line)), () -> strategy + ": "
                        + events.stream().map(l -> l.substring(0, Math.min(l.length(), 400))).toList());
                logged.clear();
            }
        }
    }

    /** The first execution sends the first term; the next one repeats it and sends the second one instead. */
    private static S1RefusalTest.Run drift(String name, MpMessage first, MpMessage second) {
        AtomicInteger executions = new AtomicInteger();
        return S1RefusalTest.must(name, r -> {
            MpMessage m = executions.incrementAndGet() == 1 ? first : second;
            MpProcess.runMain(() -> {
                MpProcess.Pending q = MpProcess.create("q");
                MpProcess.spawn("p", () -> {
                    Channel.send(ASYN, q.tid(), m);
                    Nondet.chooseIndex(2);
                }).await();
                q.start(() -> Channel.recv(ASYN)).await();
            });
        });
    }

    /** The message names both sends, the recorded one and the new one. */
    @Test
    void driftMessage_underMust() {
        S1RefusalTest.Run small = drift("drift-small", new Holder(SymInt.of(1)), new Holder(SymInt.of(2)));
        String of = S1RefusalTest.chain(small.thrown);
        assertTrue(of.contains("must: replay drift: ") && of.contains("Holder[term=1]")
                && of.contains("Holder[term=2]"), of);
        List<SymInt> a = longOnes("a");
        List<SymInt> b = longOnes("b");
        for (int i = 0; i < a.size(); i++) {
            Holder first = new Holder(a.get(i));
            Holder second = new Holder(b.get(i));
            S1RefusalTest.Run r = assertTimeoutPreemptively(LIMIT, () -> drift("drift-long", first, second));
            String text = S1RefusalTest.chain(r.thrown);
            assertTrue(text.contains("must: replay drift: ") && !text.contains("OutOfMemory"), text);
            assertTrue(text.contains(first.toString()) && text.contains(second.toString()), text);
            assertTrue(text.length() < 10_000, "the length: " + text.length());
            assertEquals(small.thrown.getClass(), r.thrown.getClass());
            assertEquals(small.strategy.failureKind(), r.strategy.failureKind());
        }
    }

    /** Two unequal terms with one text and one hash code; a comparison by either would take them as equal. */
    private static List<Holder> alike() {
        SymInt front = huge("x");
        Holder a = new Holder(front.plus(SymInt.variable("Aa")));
        Holder b = new Holder(front.plus(SymInt.variable("BB")));
        assertEquals(a.toString(), b.toString());
        assertEquals(a.hashCode(), b.hashCode());
        return List.of(a, b);
    }

    @Test
    void oneText_twoLabelsAndTwoGraphs() {
        Holder a = alike().get(0);
        Holder b = alike().get(1);
        assertNotEquals(a, b);
        assertNotEquals(new MpLabel.Send(ASYN, Tid.of(3), a), new MpLabel.Send(ASYN, Tid.of(3), b));
        assertNotEquals(new MpLabel.Constraint(a.term().lt(0), true), new MpLabel.Constraint(b.term().lt(0), true));
        for (int kind = 0; kind < 2; kind++) {
            List<Graph> graphs = new ArrayList<>();
            for (Holder h : List.of(a, b, alike().get(0))) {
                Graph g = new Graph();
                g.append(2, kind == 0 ? new MpLabel.Send(ASYN, Tid.of(3), h)
                        : new MpLabel.Constraint(h.term().lt(0), true), null);
                graphs.add(g);
            }
            assertEquals(graphs.get(0).toString(), graphs.get(1).toString(), "one text");
            assertNotEquals(graphs.get(0).toExecutionGraph().canon(), graphs.get(1).toExecutionGraph().canon());
            assertEquals(graphs.get(0).toExecutionGraph().canon(), graphs.get(2).toExecutionGraph().canon(), "the control: an equal term built again");
        }
    }

    @Test
    void oneText_theRunDistinguishesThem() {
        Holder a = alike().get(0);
        Holder b = alike().get(1);
        List<String> got = Collections.synchronizedList(new ArrayList<>());
        S1RefusalTest.Run r = S1RefusalTest.must("one-text", x -> MpProcess.runMain(() -> {
            MpProcess.Handle q = MpProcess.spawn("q", () -> {
                MpMessage only = Channel.recv(ASYN, m -> m.equals(b));
                MpMessage other = Channel.recv(ASYN);
                got.add((only.equals(b) && !only.equals(a) ? "b" : "wrong")
                        + (other.equals(a) && !other.equals(b) ? "a" : "wrong"));
            });
            MpProcess.spawn("p", () -> Channel.send(ASYN, q.tid(), a)).await();
            MpProcess.spawn("p", () -> Channel.send(ASYN, q.tid(), b)).await();
            q.await();
        }));
        assertEquals("none", S1RefusalTest.chain(r.thrown));
        assertTrue(!got.isEmpty() && got.stream().allMatch("ba"::equals), got.toString());
        // the replay compares the terms, not their texts
        String drift = S1RefusalTest.chain(drift("drift-one-text", a, b).thrown);
        assertTrue(drift.contains("must: replay drift: "), "the other term was accepted: " + drift);
        assertEquals("none", S1RefusalTest.chain(drift("drift-equal", a, alike().get(0)).thrown), "the control");
    }
}
