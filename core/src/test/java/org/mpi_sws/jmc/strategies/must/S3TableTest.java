package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.halted;
import static org.mpi_sws.jmc.strategies.must.S3Support.logs;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** The table of step C3 (DESIGN-P1, section 12), with the logs and the number of questions. S3-TESTS, section 1. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3TableTest {

    @Test
    void r1_oneCondition() {
        S3Support.Run r = count(prog("R1", c -> c.eval(X.gt(0))), 2, 0, 1);
        assertEquals(List.of("[t]", "[f]"), r.logs(), "the true side first");
    }

    @Test
    void r2_twoThresholds() {
        logs(count(prog("R2", c -> {
            c.eval(X.gt(0));
            c.eval(X.gt(1));
        }), 3, 0, 3), "[tt]", "[tf]", "[ff]");
    }

    @Test
    void r3_twoSides() {
        logs(count(prog("R3", c -> {
            c.eval(X.gt(0));
            c.eval(X.lt(0));
        }), 3, 0, 3), "[tf]", "[ft]", "[ff]");
    }

    @Test
    void r4_valid() {
        logs(count(prog("R4", c -> c.eval(X.lt(X.plus(1)))), 1, 0, 1), "[t]");
    }

    @Test
    void r5_assume() {
        logs(count(prog("R5", c -> {
            c.assume(X.gt(0));
            c.eval(X.lt(0));
        }), 1, 1, 2), "[A+f]", "[A]");
    }

    @Test
    void r6_base() {
        S3Support.Run r = count(prog("R6", c -> c.eval(X.lt(0))), new S3Support.Setup().base(X.gt(0)), 1, 0);
        logs(r, "[f]");
        assertEquals(3, r.questions, "the base, and two");
    }

    @Test
    void r7_payload() {
        logs(count(prog("R7", c -> c.send(1, X), c -> c.eval(c.recv().first().gt(0))), 2, 0, 1),
                "[s, ?0.0t]", "[s, ?0.0f]");
    }

    @Test
    void r8_twoProcesses() {
        logs(count(prog("R8", c -> c.eval(X.gt(0)), c -> c.eval(X.gt(0))), 2, 0, 3), "[t, t]", "[f, f]");
    }

    @Test
    void r9_deletedCondition() {
        S3Support.Run r = halted(prog("R9", c -> {
            c.tryRecv();
            c.eval(X.gt(0));
        }, c -> c.send(0, SymInt.of(1))));
        assertEquals(1, r.started, "in the first iteration: " + r.text());
        assertEquals(0, r.s.distinctCompleteGraphs(), r.text());
    }
}
