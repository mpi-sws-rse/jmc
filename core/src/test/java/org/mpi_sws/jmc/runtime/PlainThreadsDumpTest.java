package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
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

    private static boolean goOn(String threads) {
        return VirtualThreads.goOn("4711\n2026-12-30T01:46:31Z\n21\n\n#1 \"main\"\n      Main.main(M.java:1)\n\n" + threads,
                99, new TreeSet<>(), new String[1]);
    }

    /** The numbers of the kernel, as Java 17, 21 and 25 print them. */
    @Test
    void theNumbersOfTheKernel() {
        assertEquals(
                Map.of(12L, 0x169L, 13L, 1517501L, 14L, 77L, 15L, 78L, 16L, 79L),
                Sleepers.numbers(
                        "\"a\" #12 prio=5 os_prio=0 cpu=0.10ms elapsed=1.00s tid=0x01 nid=0x169 waiting on condition  [0x0]\n"
                                + "   java.lang.Thread.State: WAITING (parking)\n\n"
                                + "\"b \" #9 c\" #13 [1517501] daemon prio=5 os_prio=0 tid=0x02 nid=1517501 waiting\n\n"
                                + "\"c\" #14 [77] prio=5 os_prio=0 tid=0x03 nid=77 waiting\n\n"
                                + "\"with a\nline break\" #15 [78] prio=5 os_prio=0 tid=0x03 nid=78 waiting\n\n"
                                + "\"carrier\" #16 [79] daemon prio=5 os_prio=0 tid=0x05  [0x0]\n   Carrying virtual thread #24\n\n"
                                + "\"VM Thread\" os_prio=0 cpu=2ms tid=0x04 nid=0x16a runnable\n"));
    }

    private static PlainThreads.Look ofTheJvm(String... classes) {
        StackTraceElement[] stack = new StackTraceElement[classes.length];
        for (int i = 0; i < classes.length; i++) {
            boolean jdk = classes[i].startsWith("java.") || classes[i].startsWith("sun.");
            stack[i] = new StackTraceElement(null, jdk ? "java.base" : null, null, classes[i], "m", null, -1);
        }
        return PlainThreads.lookAtOneOfTheJvm(stack);
    }

    /** From Java 25 on, or so, the JDK starts its threads for channels and files in a group of the JVM. */
    @Test
    void threadsOfTheJvm() {
        PlainThreads.Look goesOn = PlainThreads.Look.GOES_ON;
        PlainThreads.Look leftOut = PlainThreads.Look.LEFT_OUT;
        assertEquals(leftOut, ofTheJvm());
        assertEquals(leftOut, ofTheJvm("java.lang.Object", "java.lang.ref.ReferenceQueue", "java.lang.ref.Finalizer"));
        assertEquals(leftOut, ofTheJvm("sun.nio.ch.EPoll", "sun.nio.ch.EPollPoller", "sun.nio.ch.Poller", "java.lang.Thread"));
        assertEquals(goesOn, ofTheJvm("sun.nio.ch.EPoll", "sun.nio.ch.EPollPort$EventHandlerTask", "java.lang.Thread"));
        assertEquals(goesOn, ofTheJvm("sun.nio.fs.LinuxNativeDispatcher", "sun.nio.fs.LinuxWatchService$Poller"));
        assertEquals(goesOn, ofTheJvm("java.lang.Thread", "java.lang.ProcessHandleImpl$1", "java.lang.Thread"));
        assertEquals(goesOn, ofTheJvm("java.lang.Thread", "library.Resource", "java.lang.ref.Finalizer"));
        assertEquals(
                null,
                ofTheJvm(
                        "java.util.concurrent.locks.LockSupport",
                        "java.util.concurrent.ScheduledThreadPoolExecutor$DelayedWorkQueue",
                        "java.util.concurrent.ThreadPoolExecutor"));
    }

    /** The first line ends with {@code end}. */
    private static void assertCountsAs(boolean expected, String end, String stack) {
        assertEquals(expected, goOn("#22 \"v\" virtual" + end + "\n" + stack + "\n"));
        assertEquals(expected, goOn("#22 \"a \" b\" virtual" + end + "\n" + stack + "\n#23 \"p\"\n"));
    }

    @Test
    void java21HasNoState() {
        assertCountsAs(false, "", PARKED);
        assertCountsAs(true, "", SLEEPS);
        assertCountsAs(true, "", ACCEPTS);
        assertCountsAs(true, "", PROCESS);
        assertCountsAs(true, "", "");
    }

    @Test
    void java25HasTheState() {
        assertCountsAs(false, " WAITING 2025-10-01T10:00:00Z", PARKED);
        assertCountsAs(true, " TIMED_WAITING 2025-10-01T10:00:00Z", PARKED);
        assertCountsAs(true, " WAITING 2025-10-01T10:00:00Z", ACCEPTS);
        assertCountsAs(true, " RUNNABLE 2025-10-01T10:00:00Z", "");
    }

    @Test
    void otherThreadsDoNot() {
        assertEquals(false, goOn(""));
        assertEquals(false, goOn("#30 \"p\" RUNNABLE 2025-10-01T10:00:00Z\n" + SLEEPS));
        assertEquals(
                false,
                goOn("#40 \"SubPoller-0\" virtual WAITING 2025-10-01T10:00:00Z\n"
                        + PARKED
                        + "    at java.base/sun.nio.ch.Poller.subPollerLoop(Poller.java:248)\n"));
        assertEquals(false, goOn("#99 \"the thread that looks\" virtual\n" + SLEEPS));
    }

    @Test
    void anUnknownDumpExcludesNothing() {
        assertEquals(true, goOn("#22 \"a\nb\" virtual\n" + PARKED));
        assertEquals(true, goOn("#22 [v] virtual\n" + PARKED));
        assertEquals(true, VirtualThreads.goOn("", 99, new TreeSet<>(), new String[1]));
        assertEquals(true, VirtualThreads.goOn("{ \"threadDump\": {} }", 99, new TreeSet<>(), new String[1]));
    }
}
