package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.halted;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** The halt at a backward revisit that deletes a condition, and programs that just avoid it. S3-TESTS, section 7. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3HaltTest {

    private static final SymInt ONE = SymInt.of(1);

    private static S3Support.Proc sendTo(int receiver) {
        return c -> c.send(receiver, ONE);
    }

    /** The receiver, a worker with a condition, and a sender, at the positions of {@code o}. */
    static S3Support.Prog three(List<Integer> o) {
        S3Support.Proc[] p = new S3Support.Proc[3];
        p[o.get(0)] = c -> c.tryRecv();
        p[o.get(1)] = c -> c.eval(X.gt(0));
        p[o.get(2)] = sendTo(o.get(0));
        return prog("H1" + o, p);
    }

    static S3Support.Prog h4() {
        return prog("H4", c -> {
            c.eval(X.gt(0));
            c.tryRecv();
        }, sendTo(0));
    }

    static S3Support.Prog h5() {
        return prog("H5", c -> c.tryRecv(), c -> {
            c.eval(X.gt(0));
            c.send(0, ONE);
        });
    }

    static S3Support.Prog h9() {
        return prog("H9", c -> {
            c.tryRecv();
            if (c.choose(2) == 1) {
                c.eval(X.gt(0));
            }
        }, sendTo(0));
    }

    /** Between the ids: the condition is deleted in one order only. */
    @Test
    void h1_h2_theSixOrders() {
        for (List<Integer> o : S3Support.orders(3)) {
            if (o.equals(List.of(0, 1, 2))) {
                halted(three(o));
            } else {
                count(three(o), 4, 0);
            }
        }
    }

    @Test
    void h3_h4_h5_neighboursOfR9() {
        count(prog("H3", sendTo(1), c -> {
            c.tryRecv();
            c.eval(X.gt(0));
        }), 4, 0);
        count(h4(), 4, 0);
        count(h5(), 4, 0);
    }

    @Test
    void h6_h7_h8_aBlockingReceive() {
        S3Support.Proc receiver = c -> {
            c.recv();
            c.eval(X.gt(0));
        };
        halted(prog("H6", sendTo(1), receiver, sendTo(1)));
        count(prog("H7", sendTo(1), c -> {
            c.recv(m -> m.from() == 0);
            c.eval(X.gt(0));
        }, sendTo(1)), 2, 0);
        count(prog("H8", sendTo(2), sendTo(2), receiver), 4, 0);
    }

    @Test
    void h9_anotherEventRulesTheRevisitOut() {
        count(h9(), 6, 0);
    }

    @Test
    void h10_threeGraphs_haltsLater() {
        S3Support.Run r = halted(prog("H10", c -> {
            c.tryRecv();
            c.eval(X.gt(0));
        }, c -> {
            if (!c.eval(X.gt(0))) {
                c.send(0, ONE);
            }
        }));
        assertEquals(2, r.started, r.text());
        assertEquals(1, r.s.distinctCompleteGraphs(), r.text());
    }

    @Test
    void h11_theProgramsOfC4() {
        S3Support.Proc worker = c -> {
            c.eval(X.gt(0));
            c.eval(X.lt(0));
        };
        halted(prog("H11/two", c -> c.tryRecv(), worker, sendTo(0)));
        halted(prog("H11/retained", c -> c.tryRecv(), worker, c -> {
            c.eval(X.le(0));
            c.send(0, ONE);
        }));
    }

    @Test
    void h12_theProgramCatchesTheHalt() {
        S3Support.Run r = halted(prog("H12", c -> {
            c.tryRecv();
            try {
                c.eval(X.gt(0));
            } catch (Throwable t) {
                // the program goes on
            }
        }, c -> {
            try {
                c.send(0, ONE);
            } catch (Throwable t) {
                // the program goes on
            }
        }));
        assertEquals(0, r.s.distinctCompleteGraphs(), r.text());
    }
}
