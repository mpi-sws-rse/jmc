package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S3Support.Z;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.logs;
import static org.mpi_sws.jmc.strategies.must.S3Support.orders;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.math.BigInteger;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Many conditions, forced ones, and conditions in several processes in each order of the ids. S3-TESTS, section 2. */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3DepthTest {

    private static S3Support.Proc all(SymBool... formulas) {
        return c -> List.of(formulas).forEach(c::eval);
    }

    private static SymInt big(int exponent) {
        return SymInt.of(BigInteger.ONE.shiftLeft(exponent));
    }

    @Test
    void b1_independent() {
        for (int n = 1; n <= 7; n++) {
            int k = n;
            count(prog("B1/" + n, c -> {
                for (int i = 0; i < k; i++) {
                    c.eval(SymInt.variable("x" + i).gt(0));
                }
            }), 1 << n, 0, (1 << n) - 1);
        }
    }

    @Test
    void b2_thresholds() {
        for (int n : new int[] {1, 2, 3, 4, 5, 6, 7, 8, 40}) {
            count(prog("B2/" + n, c -> {
                for (int i = 0; i < n; i++) {
                    c.eval(X.gt(i));
                }
            }), n + 1, 0, n * (n + 1) / 2);
        }
    }

    @Test
    void b3_thresholdsInOtherOrders() {
        for (int n = 1; n <= 8; n++) {
            int k = n;
            count(prog("B3/" + n, c -> {
                for (int i = k - 1; i >= 0; i--) {
                    c.eval(X.gt(i));
                }
            }), n + 1, 0);
        }
        count(prog("B3/mixed", all(X.gt(3), X.gt(0), X.gt(4), X.gt(1), X.gt(2))), 6, 0);
    }

    @Test
    void b4_b5_b6_oneSide() {
        logs(count(prog("B4", all(X.gt(0).and(X.lt(0)))), 1, 0, 1), "[f]");
        logs(count(prog("B5", all(X.gt(0).or(X.le(0)))), 1, 0, 1), "[t]");
        logs(count(prog("B6", all(X.eq(X), X.ne(X))), 1, 0, 2), "[tf]");
    }

    @Test
    void b7_b8_askedAgain() {
        logs(count(prog("B7", all(X.gt(0), X.gt(0), X.gt(0))), 2, 0, 5), "[ttt]", "[fff]");
        logs(count(prog("B8", all(X.gt(0), X.gt(0).not(), X.plus(1).gt(1))), 2, 0, 5), "[tft]", "[ftf]");
    }

    @Test
    void b9_b10_integers() {
        logs(count(prog("B9", all(X.times(2).eq(1))), 1, 0, 1), "[f]");
        logs(count(prog("B10", all(X.plus(X).eq(Y), Y.eq(3))), 3, 0, 3), "[tf]", "[ft]", "[ff]");
    }

    @Test
    void b11_b12_largeNumbers() {
        logs(count(prog("B11", all(X.gt(Integer.MAX_VALUE).and(X.lt(1L << 31)))), 1, 0, 1), "[f]");
        logs(count(prog("B12", all(X.gt(big(63)), X.gt(big(64)))), 3, 0, 3), "[tt]", "[tf]", "[ff]");
    }

    @Test
    void b13_constantsRaiseNoEvent() {
        logs(count(prog("B13", all(SymBool.of(true), X.gt(0), SymInt.of(1).lt(0))), 2, 0, 1), "[ttf]", "[tff]");
    }

    @Test
    void b14_nested() {
        count(prog("B14", c -> {
            if (c.eval(X.gt(0))) {
                c.eval(Y.gt(0));
            } else {
                c.eval(Y.gt(0));
                c.eval(Z.gt(0));
            }
        }), 6, 0, 5);
    }

    private static void inAllOrders(String name, int complete, SymBool... formulas) {
        for (List<Integer> order : orders(formulas.length)) {
            count(prog(name + order, order.stream().map(i -> all(formulas[i])).toArray(S3Support.Proc[]::new)),
                    complete, 0);
        }
    }

    @Test
    void o1_o2_thresholdsInProcesses() {
        inAllOrders("O1", 3, X.gt(0), X.gt(1));
        inAllOrders("O2", 4, X.gt(0), X.gt(1), X.gt(2));
    }

    @Test
    void o3_o4_o5_processes() {
        inAllOrders("O3", 3, X.gt(0), X.lt(0), X.eq(0));
        inAllOrders("O4", 6, X.gt(0), Y.gt(0), X.gt(Y));
        inAllOrders("O5", 4, X.gt(0), Y.gt(0));
    }
}
