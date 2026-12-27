package org.mpi_sws.jmc.mp.cutoff;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;

/**
 * The child JVM: runs one {@link LifecycleCase}, prints one result line, flushes and halts. Nothing of the program is
 * formatted here, except the texts of {@link LifecycleObs}.
 */
public final class LifecycleChildMain {

    private LifecycleChildMain() {}

    /**
     * Runs the case.
     *
     * @param args the name of the case
     */
    public static void main(String[] args) {
        LifecycleCase c = LifecycleCases.byName(args[0]);
        if (c.debugLog) {
            Configurator.setAllLevels("", Level.DEBUG);
            // control: a debug statement of the runtime's logger does format its arguments
            boolean[] formatted = new boolean[1];
            LogManager.getLogger("org.mpi_sws.jmc.runtime.JmcRuntime").debug("debug log is on {}", new Object() {
                @Override
                public String toString() {
                    formatted[0] = true;
                    return "";
                }
            });
            if (!formatted[0]) {
                LifecycleObs.obs(LifecycleObs.BAD + "debug-log-is-off");
            }
        }
        LeftoverBeforeReset.prepare();
        long start = System.nanoTime();
        LifecycleCase.Result r;
        try {
            r = c.driver != null ? c.driver.call() : LifecycleAdapter.run(c);
        } catch (IllegalStateException e) {
            r = LifecycleCase.Result.refused(String.valueOf(e.getMessage()));
        } catch (Throwable t) {
            t.printStackTrace();
            System.err.flush();
            Runtime.getRuntime().halt(99);
            return;
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println();
        System.out.println(String.join("\t", LifecycleJvm.RESULT, r.verdict().name(), clean(r.reason()),
                clean(r.failureClass()), Long.toString(ms), Long.toString(LifecycleObs.processThreads()),
                Long.toString(LifecycleObs.aliveProcessThreads()), clean(String.join(",", LifecycleObs.seen())),
                Long.toString(r.complete()), Long.toString(r.blocked()), clean(r.missing()), clean(r.detail())));
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(LifecycleJvm.exitCode(r.verdict()));
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ");
    }
}
