package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.failed;
import static org.mpi_sws.jmc.strategies.must.S3Support.logs;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.symbolic.SymBool;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** Conditions beside choices, blocked processes and assertions. S3-TESTS, section 4. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3ChoiceTest {

    @Test
    void n1_n2_n3_oneProcess() {
        count(prog("N1", c -> {
            c.choose(3);
            c.eval(X.gt(0));
        }), 6, 0);
        count(prog("N1r", c -> {
            c.eval(X.gt(0));
            c.choose(3);
        }), 6, 0);
        count(prog("N2", c -> c.choose(c.eval(X.gt(0)) ? 2 : 3)), 5, 0);
        count(prog("N3", c -> {
            c.eval(X.gt(c.choose(3)));
            c.eval(X.gt(1));
        }), 8, 0);
    }

    @Test
    void n4_twoProcesses() {
        S3Support.Proc p = c -> c.choose(2);
        S3Support.Proc q = c -> c.eval(X.gt(0));
        count(prog("N4", p, q), 4, 0);
        count(prog("N4r", q, p), 4, 0);
    }

    @Test
    void n5_n6_aReceiveWithoutAMessage() {
        logs(count(prog("N5", c -> {
            if (c.eval(X.gt(0))) {
                c.recv();
            }
        }), 1, 1), "[t?]", "[f]");
        logs(count(prog("N6", c -> {
            c.eval(X.gt(0));
            c.recv();
        }), 0, 2), "[t?]", "[f?]");
    }

    @Test
    void n7_n8_n9_n10_assumes() {
        S3Support.Proc p = c -> c.assume(X.gt(0));
        S3Support.Proc q = c -> c.eval(X.gt(1));
        logs(count(prog("N7", p, q), 2, 1), "[A+, t]", "[A+, f]", "[A, f]");
        logs(count(prog("N7r", q, p), 2, 1), "[t, A+]", "[f, A+]", "[f, A]");
        logs(count(prog("N8", c -> {
            c.assume(X.gt(0));
            c.assume(X.gt(1));
        }), 1, 2), "[A+A+]", "[A+A]", "[A]");
        logs(count(prog("N9", p, p), 1, 1), "[A+, A+]", "[A, A]");
        S3Support.Run r = count(prog("N10", p, c -> c.assume(X.lt(0))), 0, 3);
        logs(r, "[A+, A]", "[A, A+]", "[A, A]");
    }

    @Test
    void v1_theFailureIsOnTheFalseSide() {
        S3Support.Run r = failed(run(prog("V1", c -> c.check(X.gt(0), "neg")), new S3Support.Setup()), "neg");
        assertEquals(List.of("[C+]", "[C]"), r.logs(), r.text());
        assertNull(r.s.unknown(), r.text());
    }

    @Test
    void v2_theFailureIsOnTheTrueSide() {
        S3Support.Run r = failed(run(prog("V2", c -> {
            if (c.eval(X.gt(0))) {
                JmcAssert.check(false, "pos");
            }
        }), new S3Support.Setup()), "pos");
        assertEquals(List.of("[t]"), r.logs(), r.text());
        assertNull(r.s.unknown(), r.text());
    }

    @Test
    void v3_cannotFail() {
        count(prog("V3", c -> c.check(X.gt(0), "m")), new S3Support.Setup().base(X.gt(0)), 1, 0);
        count(prog("V3b", c -> c.check(X.lt(X.plus(1)), "m")), 1, 0);
    }

    @Test
    void v4_v5_theReceiverChecks() {
        S3Support.Proc b = c -> c.check(c.recv().first().gt(0), "neg");
        S3Support.Run r = failed(run(prog("V4", c -> c.send(1, X), b), new S3Support.Setup()), "neg");
        assertEquals(List.of("[s, ?0.0C+]", "[s, ?0.0C]"), r.logs(), r.text());
        logs(count(prog("V5", c -> {
            c.assume(X.gt(0));
            c.send(1, X);
        }, b), 1, 1), "[A+s, ?0.0C+]", "[A, ?]");
    }

    @Test
    void v6_failedAssertionsAsOutcomes() {
        S3Support.Run r = count(prog("V6", c -> c.check(X.gt(0), "neg")),
                new S3Support.Setup().configure(s -> s.setAssertionsAsErr(true)), 2, 0);
        assertEquals(1, r.s.assertionIterations(), r.text());
        logs(r, "[C+]", "[C]");
    }

    /** Control: a condition that is no variable's leaves the outcome to the program. */
    @Test
    void v7_aConstantThatFails() {
        S3Support.Run r = failed(run(prog("V7", c -> c.check(SymBool.of(false), "constant")), new S3Support.Setup()),
                "constant");
        assertEquals(0, r.questions, r.text());
    }
}
