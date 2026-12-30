package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.PlainThreads.Look;
import org.mpi_sws.jmc.runtime.PlainThreads.Sleepers;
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
                99, new TreeSet<>(), new String[1]);
    }

    /** The numbers of the kernel, as Java 17, 21 and 25 print them. */
    @Test
    void theNumbersOfTheKernel() {
        assertEquals(
                Map.of(12L, 0x169L, 13L, 1517501L, 14L, 77L),
                Sleepers.numbers(
                        "\"a\" #12 prio=5 os_prio=0 cpu=0.10ms elapsed=1.00s tid=0x01 nid=0x169 waiting on condition  [0x0]\n"
                                + "   java.lang.Thread.State: WAITING (parking)\n\n"
                                + "\"b \" #9 c\" #13 [1517501] daemon prio=5 os_prio=0 tid=0x02 nid=1517501 waiting\n\n"
                                + "\"c\" #14 [77] prio=5 os_prio=0 tid=0x03 nid=77 waiting\n\n"
                                + "\"VM Thread\" os_prio=0 cpu=2ms tid=0x04 nid=0x16a runnable\n"));
    }

    /** The first line ends with {@code end}. */
    private static void assertCountsAs(Look expected, String end, String stack) {
        assertEquals(expected, look("#22 \"v\" virtual" + end + "\n" + stack + "\n"));
        assertEquals(expected, look("#22 \"a \" b\" virtual" + end + "\n" + stack + "\n#23 \"p\"\n"));
    }

    @Test
    void java21HasNoState() {
        assertCountsAs(Look.AT_REST, "", PARKED);
        assertCountsAs(Look.GOES_ON, "", SLEEPS);
        assertCountsAs(Look.GOES_ON, "", ACCEPTS);
        assertCountsAs(Look.GOES_ON, "", PROCESS);
        assertCountsAs(Look.GOES_ON, "", "");
    }

    @Test
    void java25HasTheState() {
        assertCountsAs(Look.AT_REST, " WAITING 2025-10-01T10:00:00Z", PARKED);
        assertCountsAs(Look.GOES_ON, " TIMED_WAITING 2025-10-01T10:00:00Z", PARKED);
        assertCountsAs(Look.GOES_ON, " WAITING 2025-10-01T10:00:00Z", ACCEPTS);
        assertCountsAs(Look.GOES_ON, " RUNNABLE 2025-10-01T10:00:00Z", "");
    }

    @Test
    void otherThreadsDoNot() {
        assertEquals(Look.LEFT_OUT, look(""));
        assertEquals(Look.LEFT_OUT, look("#30 \"p\" RUNNABLE 2025-10-01T10:00:00Z\n" + SLEEPS));
        assertEquals(
                Look.LEFT_OUT,
                look("#40 \"SubPoller-0\" virtual WAITING 2025-10-01T10:00:00Z\n"
                        + PARKED
                        + "    at java.base/sun.nio.ch.Poller.subPollerLoop(Poller.java:248)\n"));
        assertEquals(Look.LEFT_OUT, look("#99 \"the thread that looks\" virtual\n" + SLEEPS));
    }

    @Test
    void anUnknownDumpExcludesNothing() {
        assertEquals(Look.GOES_ON, look("#22 \"a\nb\" virtual\n" + PARKED));
        assertEquals(Look.GOES_ON, look("#22 [v] virtual\n" + PARKED));
        assertEquals(Look.GOES_ON, VirtualThreads.look("", 99, new TreeSet<>(), new String[1]));
        assertEquals(Look.GOES_ON, VirtualThreads.look("{ \"threadDump\": {} }", 99, new TreeSet<>(), new String[1]));
    }
}
