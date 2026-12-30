package org.mpi_sws.jmc.strategies.must;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

/**
 * Pseudo-random programs with fixed seeds, against {@link C5Oracle}: the same executions, each once, SAFE only without a
 * reachable failure, UNSAFE only for a failure at the prefix that was executed. Guards look at values, roles and
 * container classes. The environment variable {@code C5_FUZZ_COUNT} gives another number of programs per test.
 */
class C5FuzzTest {

    private static void run(String model, String kind, boolean debug) throws Exception {
        String count = System.getenv("C5_FUZZ_COUNT");
        List<String> names = IntStream.range(0, count == null ? 25 : Integer.parseInt(count))
                .mapToObj(i -> "random/" + i + "/" + model + "/" + kind).toList();
        if (debug) {
            C5Jvm.expect(names);
        } else {
            C5Jvm.expectOff(names);
        }
    }

    @Test
    void withoutFailuresAsyn() throws Exception {
        run("asyn", "ok", true);
    }

    @Test
    void withoutFailuresP2p() throws Exception {
        run("p2p", "ok", true);
    }

    @Test
    void withFailuresAsyn() throws Exception {
        run("asyn", "fail", true);
    }

    @Test
    void withFailuresP2p() throws Exception {
        run("p2p", "fail", true);
    }

    @Test
    void withoutFailuresAsynOff() throws Exception {
        run("asyn", "ok", false);
    }

    @Test
    void withoutFailuresP2pOff() throws Exception {
        run("p2p", "ok", false);
    }

    @Test
    void withFailuresAsynOff() throws Exception {
        run("asyn", "fail", false);
    }

    @Test
    void withFailuresP2pOff() throws Exception {
        run("p2p", "fail", false);
    }
}
