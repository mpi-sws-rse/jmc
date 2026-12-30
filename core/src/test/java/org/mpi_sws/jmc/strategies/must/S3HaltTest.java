package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Backward revisits that delete a condition, and programs that just avoid it. S3-TESTS, section 7. Up to C3 the first
 * ones halted; since C4 the count is the number of pairs of sources and possible outcomes.
 */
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

    /** Between the ids: the condition is deleted in one order only. 2 sources x 2 outcomes in all. */
    @Test
    void h1_h2_theSixOrders() {
        for (List<Integer> o : S3Support.orders(3)) {
            count(three(o), 4, 0);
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
        // 2 sources x 2 outcomes; the other message is not read.
        count(prog("H6", sendTo(1), receiver, sendTo(1)), 4, 0);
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

    /** The message is sent only if x <= 0: 1 for x > 0, and 2 sources for x <= 0. */
    @Test
    void h10_threeGraphs() {
        count(prog("H10", c -> {
            c.tryRecv();
            c.eval(X.gt(0));
        }, c -> {
            if (!c.eval(X.gt(0))) {
                c.send(0, ONE);
            }
        }), 3, 0);
    }

    /** 2 sources x 3 pairs of outcomes (tf, ft, ff); the condition x <= 0 of the second program follows from them. */
    @Test
    void h11_theProgramsOfC4() {
        S3Support.Proc worker = c -> {
            c.eval(X.gt(0));
            c.eval(X.lt(0));
        };
        count(prog("H11/two", c -> c.tryRecv(), worker, sendTo(0)), 6, 0);
        count(prog("H11/retained", c -> c.tryRecv(), worker, c -> {
            c.eval(X.le(0));
            c.send(0, ONE);
        }), 6, 0);
    }

    @Test
    void h12_theProgramCatchesAll_nothingIsThrown() {
        count(prog("H12", c -> {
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
        }), 4, 0);
    }
}
