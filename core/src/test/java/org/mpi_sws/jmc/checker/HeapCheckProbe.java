package org.mpi_sws.jmc.checker;

import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;

import java.util.ArrayList;
import java.util.List;

/**
 * A check for {@link CheckerHeapCheckTest}, run in a JVM of its own with a small heap. Arguments: the strategy; the
 * number of choices with two answers that main makes, which gives two to that power executions; {@code kept} or
 * {@code garbage}; megabytes per execution. With {@code kept} the program holds on to what it allocates in every
 * execution, so the heap fills as the check goes on; with {@code garbage} it drops it at once. A fifth argument
 * {@code fail} makes main fail an assertion in every execution; a sixth is the bound on iterations.
 */
public final class HeapCheckProbe {

    private static final List<byte[]> KEPT = new ArrayList<>();

    private HeapCheckProbe() {}

    public static void main(String[] args) throws Exception {
        int choices = Integer.parseInt(args[1]);
        boolean kept = args[2].equals("kept");
        int megabytes = Integer.parseInt(args[3]);
        boolean fail = args.length > 4 && args[4].equals("fail");
        int bound = args.length > 5 ? Integer.parseInt(args[5]) : 0;
        long start = System.nanoTime();
        System.out.println("maxMemory " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
        try {
            JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                    .strategyType(args[0]).numIterations(bound).timeout(java.time.Duration.ofMinutes(4)).seed(1L)
                    .reportPath("build/test-results/heap-check-probe").build())
                    .check(new JmcFunctionalTestTarget("heap", () -> MpProcess.runMain(() -> {
                        for (int i = 0; i < choices; i++) {
                            Nondet.chooseIndex(2);
                        }
                        byte[] block = new byte[megabytes << 20];
                        block[block.length - 1] = 1;
                        if (kept) {
                            KEPT.add(block);
                        }
                        if (fail) {
                            throw new AssertionError("bug of the program");
                        }
                    })));
            System.out.println("TOTAL=" + report.getTotalIterations());
            System.out.println("ERROR=" + report.getErrorMessage());
            System.out.println("INCOMPLETE=" + report.getIncomplete());
        } catch (Throwable t) {
            System.out.println("THROWN=" + t);
        }
        System.out.println("MILLIS=" + (System.nanoTime() - start) / 1_000_000);
        System.out.println("DONE");
    }
}
