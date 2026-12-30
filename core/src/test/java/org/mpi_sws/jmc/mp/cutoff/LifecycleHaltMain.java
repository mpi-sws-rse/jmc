package org.mpi_sws.jmc.mp.cutoff;

import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

/**
 * A child JVM that the tool itself ends. Before the run it leaves everything that could hinder the end: a shutdown hook
 * that hangs, a thread that is no daemon and never ends, and much output.
 */
public final class LifecycleHaltMain {

    /** Number of the lines printed before the result; far more than the buffer of a pipe. */
    static final int LINES = 20_000;

    private LifecycleHaltMain() {}

    /**
     * Runs the case.
     *
     * @param args the name of the case
     */
    public static void main(String[] args) {
        LifecycleCase c = LifecycleCases.byName(args[0]);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("SHUTDOWN-HOOK-RAN");
            LifecycleObs.loopForever();
        }));
        new Thread(LifecycleObs::loopForever, "never-ends").start();
        for (int i = 0; i < LINES; i++) {
            System.out.println("filler " + i + " " + "x".repeat(60));
        }
        LifecycleBridge.runAndHalt(c.init, LifecycleAdapter.setting(c));
        System.out.println("AFTER-HALT");
    }
}
