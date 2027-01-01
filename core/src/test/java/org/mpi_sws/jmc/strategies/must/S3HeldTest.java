package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.logs;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * All constraints of the graph are held when an execution starts (DESIGN-P1, section 5). In each program the last
 * process replays its condition after the first one has gone on to a new condition. S3-TESTS, section 6.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3HeldTest {

    private static final S3Support.Proc LAST = c -> c.eval(X.gt(0));

    private static void send(S3Support.Ctx c) {
        c.send(0, SymInt.of(1));
    }

    static S3Support.Prog k1() {
        return prog("K1", c -> {
            c.recv();
            c.choose(2);
            c.eval(X.gt(0));
        }, S3HeldTest::send, LAST);
    }

    static S3Support.Prog k2() {
        return prog("K2", c -> {
            c.recv();
            c.eval(Y.gt(0));
            c.eval(X.gt(0));
        }, S3HeldTest::send, LAST);
    }

    static S3Support.Prog k3() {
        return prog("K3", c -> {
            c.recv();
            c.eval(X.gt(0));
        }, S3HeldTest::send, S3HeldTest::send, LAST);
    }

    /** Process 0 receives from 1, wakes 2 and looks for its message, whose send revisits that receive. */
    static S3Support.Prog k4() {
        return prog("K4", c -> {
            c.recv(m -> m.from() == 1);
            c.send(2, SymInt.of(0));
            if (c.tryRecv(m -> m.from() == 2) != null) {
                c.eval(X.gt(0));
            }
        }, S3HeldTest::send, c -> {
            c.recv();
            send(c);
        }, LAST);
    }

    @Test
    void k1_behindAChoice() {
        logs(count(k1(), 4, 0, 5), "[?1.00t, s, t]", "[?1.01t, s, t]", "[?1.00f, s, f]", "[?1.01f, s, f]");
    }

    @Test
    void k2_behindACondition() {
        logs(count(k2(), 4, 0, 7), "[?1.0tt, s, t]", "[?1.0ft, s, t]", "[?1.0tf, s, f]", "[?1.0ff, s, f]");
    }

    @Test
    void k3_behindTheOtherSource() {
        logs(count(k3(), 4, 0, 5), "[?1.0t, s, s, t]", "[?2.0t, s, s, t]", "[?1.0f, s, s, f]", "[?2.0f, s, s, f]");
    }

    @Test
    void k4_behindABackwardRevisit() {
        logs(count(k4(), 4, 0, 3), "[?1.0s_, s, ?0.0s, t]", "[?1.0s2.0t, s, ?0.0s, t]", "[?1.0s_, s, ?0.0s, f]",
                "[?1.0s2.0f, s, ?0.0s, f]");
    }

    /** Questions by iteration: only the conditions beyond the replayed prefix are asked. */
    @Test
    void k5_noQuestionForTheReplayedPrefix() {
        S3Support.Run r = count(prog("K5", c -> {
            c.eval(X.gt(0));
            c.eval(X.gt(1));
        }), 3, 0, 3);
        assertEquals(Map.of(0, 4, 2, 2), r.perIteration, r.text());
    }
}
