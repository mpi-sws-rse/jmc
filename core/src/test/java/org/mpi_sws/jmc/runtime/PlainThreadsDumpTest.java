package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.runtime.PlainThreads.Look;
import org.mpi_sws.jmc.runtime.PlainThreads.VirtualThreads;

/** What a dump of the threads tells of the virtual ones, in the formats of Java 21 and Java 25. */
class PlainThreadsDumpTest {

    private static final String PARKED =
            "      java.base/java.lang.VirtualThread.park(VirtualThread.java:596)\n      Lib.run(Lib.java:5)\n";
    private static final String SLEEPS =
            "      java.base/java.lang.VirtualThread.parkNanos(VirtualThread.java:631)\n      Lib.run(Lib.java:5)\n";
    private static final String ACCEPTS = PARKED + "      java.base/sun.nio.ch.NioSocketImpl.accept(N.java:750)\n";
    private static final String PROCESS = PARKED + "      java.base/java.lang.ProcessImpl.waitFor(P.java:425)\n";

    private static Look look(String threads) {
        return VirtualThreads.look("4711\n2026-12-30T01:46:31Z\n21\n\n#1 \"main\"\n      Main.main(M.java:1)\n\n" + threads,
                99, new String[1]);
    }

    private static String stack(String name) {
        return switch (name) {
            case "parked" -> PARKED;
            case "sleeps" -> SLEEPS;
            case "accepts" -> ACCEPTS;
            case "process" -> PROCESS;
            default -> "";
        };
    }

    @ParameterizedTest
    @CsvSource({
        "'', parked, AT_REST",
        "'', sleeps, GOES_ON",
        "'', accepts, GOES_ON",
        "'', process, GOES_ON",
        "'', none, GOES_ON",
        "' WAITING 2025-10-01T10:00:00Z', parked, AT_REST",
        "' TIMED_WAITING 2025-10-01T10:00:00Z', parked, GOES_ON",
        "' WAITING 2025-10-01T10:00:00Z', accepts, GOES_ON",
        "' RUNNABLE 2025-10-01T10:00:00Z', none, GOES_ON"
    })
    void eachVirtualThreadCounts(String end, String stack, Look expected) {
        assertEquals(expected, look("#22 \"v\" virtual" + end + "\n" + stack(stack) + "\n"));
        assertEquals(expected, look("#22 \"a \" b\" virtual" + end + "\n" + stack(stack) + "\n#23 \"p\"\n"));
    }

    @Test
    void otherThreadsDoNot() {
        assertEquals(Look.LEFT_OUT, look(""));
        assertEquals(Look.LEFT_OUT, look("#30 \"p\" RUNNABLE 2025-10-01T10:00:00Z\n" + SLEEPS));
        assertEquals(Look.LEFT_OUT, look("#99 \"the thread that looks\" virtual\n" + SLEEPS));
    }

    @Test
    void anUnknownDumpExcludesNothing() {
        assertEquals(Look.GOES_ON, look("#22 \"a\nb\" virtual\n" + PARKED));
        assertEquals(Look.GOES_ON, look("#22 [v] virtual\n" + PARKED));
        assertEquals(Look.GOES_ON, VirtualThreads.look("", 99, new String[1]));
        assertEquals(Look.GOES_ON, VirtualThreads.look("{ \"threadDump\": {} }", 99, new String[1]));
    }
}
