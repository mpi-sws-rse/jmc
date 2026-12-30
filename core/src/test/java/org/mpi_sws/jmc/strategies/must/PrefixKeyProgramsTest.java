package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mpi_sws.jmc.strategies.must.KeyGraph.NONE;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Keys and cutoffs on the executions of the programs of {@code DESIGN-A.md} section 8 and 10.3 and {@code T0.md}
 * sections 7 and 12.5. Every graph is written down event by event. The expected values below were derived from these
 * two documents before the implementation was read.
 *
 * <p>Notation: {@code (d, w)} is a process key, its last counted declaration and the events after it; RAW does not
 * count the declaration made after the last event, DECLARED does.
 *
 * <p><b>Request/reply.</b> Client {@code i}: {@code loop { checkpoint(h); send Req(i); receive }}; server (task 3):
 * {@code loop { checkpoint(s); receive Req(i); send Ack(i) to i }}. Metadata: initial(client) = h, after its send
 * none, after its receive h; initial(server) = s, after its receive none, after its send s. Steps: {@code qi} client
 * i sends, {@code ri} the server receives from i, {@code ai} it answers i, {@code ki} client i receives the answer.
 *
 * <p><b>X2</b> is this with one client. RAW: q1 (h snd | start | Req); r1 (h snd | s rcv | -); a1 (h snd | s rcv snd
 * | Ack); k1 (h snd rcv | s rcv snd | -); q1 (h snd | s rcv snd | Req); r1 = the value of the first r1, a cutoff:
 * event 6, the only one. DECLARED: the values of q1, r1, a1 are new; k1 is (h, empty | s, empty | -), the value of
 * the empty graph: event 4 is the only cutoff.
 *
 * <p><b>Two clients, RAW.</b> A service is of type A if the other client was not served before, else of type B; a
 * server receive is a cutoff iff an earlier service has the same client and type. Terminal words and numbers of
 * events: 11, 22: 7; 122, 211: 11; 1211, 1212, 2122, 2121: 15; the last server receive is the only cutoff. Different
 * values in all eight graphs, with the empty graph: 1 + 2 (first requests) + 4 rows * 2 types * 2 clients = 19, for
 * asyn and p2p.
 *
 * <p><b>Two clients, DECLARED.</b> Words 12 and 21, 8 events, cutoffs k1 and k2: the first has the value of the empty
 * graph, the second that of the first ack send (a witness in another process). Different values in both graphs: the
 * empty graph 1, first requests 2, first receive and first ack 2 * 2, second receive 2, second ack 1 under asyn (the
 * two acks are a multiset) and 2 under p2p (one sequence per sender): 10 and 11.
 *
 * <p><b>Ping-pong</b> ({@code T0.md} 7.1), task 1 {@code loop { cp(a); send p; receive }}, task 2 {@code loop {
 * cp(c); receive; receive non-blocking; send q }}. RAW: only the seventh event, the second receive of p, is a cutoff.
 * DECLARED: the fifth event, the receive of q, has the value of the empty graph and is the only cutoff of its
 * execution. Without the non-blocking receive: the sixth and the fourth event.
 *
 * <p>Mutants killed here: comparison with e itself (every test); witnesses in the same process only, initial key
 * ignored (DECLARED tests); after of the last event counted in RAW ({@code x2Raw*}); pending messages omitted, or in
 * the wrong order ({@code *DistinctValues*}).
 */
class PrefixKeyProgramsTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final long SERVER = 3;

    /** One execution of request/reply, built from its steps. */
    private static final class Run {
        final KeyGraph g;
        final List<EventKey> events = new ArrayList<>();
        private final EventKey[] request = new EventKey[3];
        private final EventKey[] ack = new EventKey[3];

        Run(CommunicationModel model, int clients, String steps) {
            g = new KeyGraph(model);
            for (int i = 1; i <= clients; i++) {
                g.initial(i, "h");
            }
            g.initial(SERVER, "s");
            for (String step : steps.split(" ")) {
                int i = step.charAt(1) - '0';
                switch (step.charAt(0)) {
                    case 'q' -> events.add(request[i] = g.send(i, SERVER, new KeyGraph.Msg("req", Tid.of(i)), NONE));
                    case 'r' -> events.add(g.recv(SERVER, request[i], NONE));
                    case 'a' -> events.add(ack[i] = g.send(SERVER, i, new KeyGraph.Msg("ack", null), "s"));
                    case 'k' -> events.add(g.recv(i, ack[i], "h"));
                    default -> throw new IllegalArgumentException(step);
                }
            }
        }

        /** The 1-based positions, in the order of the steps, of the events that are cutoffs. */
        List<Integer> cutoffs(KeyMode mode) {
            return positions(g, events, mode);
        }
    }

    private static List<Integer> positions(KeyGraph g, List<EventKey> events, KeyMode mode) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            KeyGraph.Verdict v = g.verdict(events.get(i), mode);
            assertNotEquals(KeyGraph.Verdict.UNKNOWN, v, "all metadata is known at event " + (i + 1));
            assertNotEquals(KeyGraph.Verdict.INCONSISTENT, v, "the declarations are right at event " + (i + 1));
            if (v == KeyGraph.Verdict.CUTOFF) {
                out.add(i + 1);
            }
        }
        return out;
    }

    private static final String W11 = "q1 r1 a1 k1 q1 r1 q2";
    private static final String W22 = "q2 r2 a2 k2 q2 r2 q1";
    private static final String W122 = "q1 r1 a1 k1 q1 q2 r2 a2 k2 q2 r2";
    private static final String W211 = "q2 r2 a2 k2 q2 q1 r1 a1 k1 q1 r1";
    private static final String W1211 = "q1 r1 a1 k1 q1 q2 r2 a2 k2 q2 r1 a1 k1 q1 r1";
    private static final String W1212 = "q1 r1 a1 k1 q1 q2 r2 a2 k2 q2 r1 a1 k1 q1 r2";
    private static final String W2122 = "q2 r2 a2 k2 q2 q1 r1 a1 k1 q1 r2 a2 k2 q2 r2";
    private static final String W2121 = "q2 r2 a2 k2 q2 q1 r1 a1 k1 q1 r2 a2 k2 q2 r1";
    private static final String D12 = "q1 r1 a1 k1 q2 r2 a2 k2";
    private static final String D21 = "q2 r2 a2 k2 q1 r1 a1 k1";

    /** The clients the server served, read from the reads-from edges of the graph, and the events of 3, 1 and 2. */
    private static void assertShape(Run run, String services, Integer... eventsOfServerAnd1And2) {
        Graph g = run.g.graph();
        StringBuilder served = new StringBuilder();
        for (Graph.Node n : g.task(SERVER)) {
            if (n.isRecv()) {
                served.append(n.rf.tid());
            }
        }
        assertEquals(services, served.toString());
        assertEquals(List.of(eventsOfServerAnd1And2),
                List.of(g.task(SERVER).size(), g.task(1).size(), g.task(2).size()));
    }

    /** The numbers of events of each process are those of the table in {@code T0.md} 7.2. */
    private static void word(String steps, String services, int server, int client1, int client2, int cutoff) {
        for (CommunicationModel model : List.of(ASYN, P2P)) {
            Run run = new Run(model, 2, steps);
            assertShape(run, services, server, client1, client2);
            assertEquals(List.of(cutoff), run.cutoffs(KeyMode.RAW), model + " " + steps);
        }
    }

    // ---- X2

    @Test
    void x2RawIsCutAtTheSixthEvent() {
        for (CommunicationModel model : List.of(ASYN, P2P)) {
            assertEquals(List.of(6), new Run(model, 1, "q1 r1 a1 k1 q1 r1").cutoffs(KeyMode.RAW));
        }
    }

    @Test
    void x2RawTable() {
        Run x = new Run(ASYN, 1, "q1 r1 a1 k1 q1 r1");
        List<Object> keys = new ArrayList<>();
        keys.add(x.g.emptyKey(KeyMode.RAW));
        x.events.forEach(e -> keys.add(x.g.key(e, KeyMode.RAW)));
        for (int i = 0; i < keys.size(); i++) {
            for (int j = 0; j < i; j++) {
                assertEquals(j == 2 && i == 6, keys.get(i).equals(keys.get(j)), "rows " + j + " and " + i);
            }
        }
    }

    @Test
    void x2DeclaredIsCutAtTheFourthEvent() {
        for (CommunicationModel model : List.of(ASYN, P2P)) {
            assertEquals(List.of(4), new Run(model, 1, "q1 r1 a1 k1").cutoffs(KeyMode.DECLARED));
        }
    }

    @Test
    void x2DeclaredTable() {
        Run x = new Run(ASYN, 1, "q1 r1 a1 k1");
        List<Object> keys = new ArrayList<>();
        keys.add(x.g.emptyKey(KeyMode.DECLARED));
        x.events.forEach(e -> keys.add(x.g.key(e, KeyMode.DECLARED)));
        for (int i = 0; i < keys.size(); i++) {
            for (int j = 0; j < i; j++) {
                assertEquals(j == 0 && i == 4, keys.get(i).equals(keys.get(j)), "rows " + j + " and " + i);
            }
        }
    }

    // ---- ping-pong

    private static List<Integer> pingPong(
            CommunicationModel model, boolean nonBlocking, boolean toTheEnd, KeyMode mode) {
        KeyGraph g = new KeyGraph(model).initial(1, "a").initial(2, "c");
        KeyGraph.Msg p = new KeyGraph.Msg("p", null);
        KeyGraph.Msg q = new KeyGraph.Msg("q", null);
        List<EventKey> es = new ArrayList<>();
        EventKey ping = g.send(1, 2, p, NONE);
        es.add(ping);
        es.add(g.recv(2, ping, NONE));
        if (nonBlocking) {
            es.add(g.bottom(2, NONE));
        }
        EventKey pong = g.send(2, 1, q, "c");
        es.add(pong);
        es.add(g.recv(1, pong, "a"));
        if (toTheEnd) {
            EventKey second = g.send(1, 2, p, NONE);
            es.add(second);
            es.add(g.recv(2, second, NONE));
        }
        return positions(g, es, mode);
    }

    @Test
    void pingPongWithNonBlockingReceiveRaw() {
        assertEquals(List.of(7), pingPong(ASYN, true, true, KeyMode.RAW));
        assertEquals(List.of(7), pingPong(P2P, true, true, KeyMode.RAW));
    }

    @Test
    void pingPongWithNonBlockingReceiveDeclared() {
        assertEquals(List.of(5), pingPong(ASYN, true, false, KeyMode.DECLARED));
        assertEquals(List.of(5), pingPong(P2P, true, false, KeyMode.DECLARED));
    }

    @Test
    void pingPongWithoutNonBlockingReceiveRaw() {
        assertEquals(List.of(6), pingPong(ASYN, false, true, KeyMode.RAW));
        assertEquals(List.of(6), pingPong(P2P, false, true, KeyMode.RAW));
    }

    @Test
    void pingPongWithoutNonBlockingReceiveDeclared() {
        assertEquals(List.of(4), pingPong(ASYN, false, false, KeyMode.DECLARED));
        assertEquals(List.of(4), pingPong(P2P, false, false, KeyMode.DECLARED));
    }

    // ---- request/reply, two clients

    /** The last server receive is event 6; client 2's first request, event 7, is still unread. */
    @Test
    void rawWord11() {
        word(W11, "11", 3, 3, 1, 6);
    }

    @Test
    void rawWord22() {
        word(W22, "22", 3, 1, 3, 6);
    }

    @Test
    void rawWord122() {
        word(W122, "122", 5, 3, 3, 11);
    }

    @Test
    void rawWord211() {
        word(W211, "211", 5, 3, 3, 11);
    }

    @Test
    void rawWord1211() {
        word(W1211, "1211", 7, 5, 3, 15);
    }

    @Test
    void rawWord1212() {
        word(W1212, "1212", 7, 5, 3, 15);
    }

    @Test
    void rawWord2122() {
        word(W2122, "2122", 7, 3, 5, 15);
    }

    @Test
    void rawWord2121() {
        word(W2121, "2121", 7, 3, 5, 15);
    }

    @Test
    void declaredWords12And21() {
        for (CommunicationModel model : List.of(ASYN, P2P)) {
            Run first1 = new Run(model, 2, D12);
            assertShape(first1, "12", 4, 2, 2);
            assertEquals(List.of(4, 8), first1.cutoffs(KeyMode.DECLARED), model + " 12");
            Run first2 = new Run(model, 2, D21);
            assertShape(first2, "21", 4, 2, 2);
            assertEquals(List.of(4, 8), first2.cutoffs(KeyMode.DECLARED), model + " 21");
        }
    }

    private static int distinct(CommunicationModel model, KeyMode mode, List<String> words) {
        Set<Object> keys = new HashSet<>();
        for (String w : words) {
            Run run = new Run(model, 2, w);
            keys.add(run.g.emptyKey(mode));
            run.events.forEach(e -> keys.add(run.g.key(e, mode)));
        }
        return keys.size();
    }

    @Test
    void rawDistinctValuesOfTheEightWords() {
        List<String> words = List.of(W11, W22, W122, W211, W1211, W1212, W2122, W2121);
        assertEquals(19, distinct(ASYN, KeyMode.RAW, words));
        assertEquals(19, distinct(P2P, KeyMode.RAW, words));
    }

    @Test
    void declaredDistinctValuesOfTheTwoWords() {
        assertEquals(10, distinct(ASYN, KeyMode.DECLARED, List.of(D12, D21)));
        assertEquals(11, distinct(P2P, KeyMode.DECLARED, List.of(D12, D21)));
    }
}
