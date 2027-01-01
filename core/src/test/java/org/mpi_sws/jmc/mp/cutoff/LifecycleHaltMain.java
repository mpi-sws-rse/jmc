package org.mpi_sws.jmc.mp.cutoff;

import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.util.concurrent.locks.LockSupport;

/**
 * A child JVM that the tool itself ends. Before the run it leaves everything that could hinder the end: a shutdown hook
 * that hangs, a thread that is no daemon and never ends, and much output. The thread waits without a time limit; with
 * the second argument {@link #LOOPS} it runs for ever, and then no run is SAFE.
 */
public final class LifecycleHaltMain {

    /** Number of the lines printed before the result; far more than the buffer of a pipe. */
    static final int LINES = 20_000;

    /** Second argument: the thread that never ends runs, instead of waiting. */
    static final String LOOPS = "loops";

    /** The name of the thread that never ends. */
    static final String THREAD = "never-ends";

    private LifecycleHaltMain() {}

    /**
     * Runs the case.
     *
     * @param args the name of the case, and {@link #LOOPS} or nothing
     */
    public static void main(String[] args) {
        LifecycleCase c = LifecycleCases.byName(args[0]);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("SHUTDOWN-HOOK-RAN");
            LifecycleObs.loopForever();
        }));
        boolean loops = args.length > 1 && args[1].equals(LOOPS);
        new Thread(loops ? LifecycleObs::loopForever : LifecycleHaltMain::waitForever, THREAD).start();
        for (int i = 0; i < LINES; i++) {
            System.out.println("filler " + i + " " + "x".repeat(60));
        }
        LifecycleBridge.runAndHalt(c.init, LifecycleAdapter.setting(c));
        System.out.println("AFTER-HALT");
    }

    private static void waitForever() {
        while (true) {
            LockSupport.park();
        }
    }
}
