package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.logs;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Symbolic values in messages. S3-TESTS, section 3. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3PayloadTest {

    /** A forwards x to B, which decides and forwards to C, which decides; at the positions a, b, c. */
    private static S3Support.Prog chain(String name, int bound, int a, int b, int c) {
        S3Support.Proc[] p = new S3Support.Proc[3];
        p[a] = x -> x.send(b, X);
        p[b] = x -> {
            SymInt m = x.recv().first();
            x.eval(m.gt(0));
            x.send(c, m.plus(1));
        };
        p[c] = x -> x.eval(x.recv().first().gt(bound));
        return prog(name, p);
    }

    @Test
    void y1_y2_y3_aThirdProcess() {
        count(chain("Y1", 1, 0, 1, 2), 2, 0, 3);
        for (List<Integer> o : S3Support.orders(3)) {
            count(chain("Y2" + o, 2, o.get(0), o.get(1), o.get(2)), 3, 0);
        }
    }

    @Test
    void y4_aPair() {
        logs(count(prog("Y4", c -> c.send(1, X, Y), c -> {
            S3Support.Msg m = c.recv();
            c.eval(m.v().get(0).gt(m.v().get(1)));
            c.eval(m.v().get(0).gt(0));
        }), 4, 0, 3), "[s, ?0.0tt]", "[s, ?0.0tf]", "[s, ?0.0ft]", "[s, ?0.0ff]");
    }

    @Test
    void y5_twoSenders() {
        count(prog("Y5", c -> c.send(2, X), c -> c.send(2, Y), c -> {
            SymInt m = c.recv().first();
            SymInt k = c.recv().first();
            c.eval(m.gt(k));
        }), 4, 0, 2);
    }

    @Test
    void y6_y7_nonBlocking() {
        S3Support.Proc receiver = c -> {
            S3Support.Msg m = c.tryRecv();
            if (m != null) {
                c.eval(m.first().gt(0));
            }
        };
        logs(count(prog("Y6", c -> c.send(1, X), receiver), 3, 0, 1), "[s, _]", "[s, 0.0t]", "[s, 0.0f]");
        logs(count(prog("Y7", receiver, c -> c.send(0, X)), 3, 0, 1), "[_, s]", "[1.0t, s]", "[1.0f, s]");
    }

    @Test
    void y8_theSameSymbolTwice() {
        S3Support.Proc receiver = c -> c.eval(c.recv().first().gt(0));
        logs(count(prog("Y8", c -> {
            c.send(1, X);
            c.send(2, X);
        }, receiver, receiver), 2, 0, 3), "[ss, ?0.0t, ?0.1t]", "[ss, ?0.0f, ?0.1f]");
    }

    @Test
    void y9_betweenSends() {
        S3Support.Prog p = prog("Y9", c -> {
            c.send(1, X);
            c.eval(X.gt(0));
            c.send(1, X.plus(1));
        }, c -> {
            c.recv();
            c.recv();
        });
        count(p, 4, 0);
        count(p.p2p(), 2, 0);
    }

    @Test
    void y10_theConditionIsBeforeTheSend() {
        logs(count(prog("Y10", c -> {
            if (c.eval(X.gt(0))) {
                c.send(1, X);
            }
        }, c -> c.check(c.recv().first().gt(0), "m")), 1, 1), "[ts, ?0.0C+]", "[f, ?]");
    }

    /** The last row of the table of C4; with a named symbol nothing symbolic is deleted. */
    @Test
    void y11_aKeptConditionInThePrefixOfTheSend() {
        for (boolean workerFirst : new boolean[] {false, true}) {
            int receiver = workerFirst ? 1 : 0;
            S3Support.Proc r = c -> {
                S3Support.Msg m = c.tryRecv();
                if (m != null) {
                    c.check(m.first().gt(0), "m");
                }
            };
            S3Support.Proc w = c -> {
                if (c.eval(X.gt(0))) {
                    c.send(receiver, X);
                }
            };
            count(workerFirst ? prog("Y11/w", w, r) : prog("Y11/r", r, w), 3, 0);
        }
    }

    /** A payload with a list, an optional and a record. */
    record Box(List<SymInt> l, Optional<Inner> o) implements MpMessage {}

    /** A part of a payload. */
    record Inner(SymInt value) {}

    @Test
    void y12_nestedPayload() throws Exception {
        MustStrategy s = MustStrategy.create(1L, S3Support.REPORT, "z3");
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> s).numIterations(100)
                .reportPath(S3Support.REPORT).build()).check(new JmcFunctionalTestTarget("Y12",
                        () -> MpProcess.runMain(() -> {
                            MpProcess.Pending b = MpProcess.create("b");
                            MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(CommunicationModel.ASYN,
                                    b.tid(), new Box(List.of(X, Y), Optional.of(new Inner(X.plus(Y))))));
                            MpProcess.Handle h = b.start(() -> {
                                Box m = (Box) Channel.recv(CommunicationModel.ASYN);
                                boolean first = Symbolic.eval(m.l().get(0).gt(0));
                                boolean second = Symbolic.eval(m.l().get(1).gt(0));
                                boolean sum = Symbolic.eval(m.o().orElseThrow().value().gt(0));
                                assertTrue(!first || !second || sum);
                            });
                            a.await();
                            h.await();
                        })));
        assertNull(s.unknown());
        // tt: the sum is positive; tf and ft: both; ff: it is not
        assertEquals(6, s.distinctCompleteGraphs());
        assertEquals(6, s.iterations());
        assertTrue(s.exhausted());
    }

    @Test
    void y13_aDaemon() {
        count(prog("Y13", c -> {
            c.eval(c.recv().first().gt(0));
            c.recv();
        }, c -> c.send(0, X)).daemon(0), 2, 0, 1);
    }
}
