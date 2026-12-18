package org.mpi_sws.jmc.test.stress;

import java.lang.reflect.Method;
import java.util.Set;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.integrations.junit5.descriptors.JmcClassTestDescriptor;
import org.mpi_sws.jmc.integrations.junit5.descriptors.JmcMethodTestDescriptor;

/**
 * Runs JMC test methods outside Gradle, one JVM per call, as the JMC test engine runs them (the same
 * descriptors, so the same configuration from the method and class annotations). Used by the stress
 * runner to start many checks without a Gradle invocation each.
 *
 * <p>Usage: {@code StressMain <class> <method> [<method> ...]}; every method is one check, run in
 * order in this JVM. Printed per check: {@code CHECK <i> START threads=<n> <names>} (the live threads
 * before the check), then {@code CHECK <i> RESULT pass|fail <exception class> <message> |
 * <counters>} with a snapshot of the reach counters taken when the line is printed. After the last
 * check it shuts down the pools that programs added (in one helper thread, joined at most 30 s) and
 * prints {@code POOLS n=<pools>}, then waits at most 10 s for every registered program thread to end
 * and prints {@code THREADS registered=<n> alive=<n> <name:state> ...}. The exit status is 0 when
 * every check passed, 1 otherwise; the JVM exits right after the last line.
 */
@JmcIgnoreInstrumentation
public final class StressMain {

    private StressMain() {}

    /**
     * Runs the checks.
     *
     * @param args the class name, then one or more method names
     * @throws Exception if the class or a method cannot be found
     */
    public static void main(String[] args) throws Exception {
        Class<?> cls = Class.forName(args[0]);
        EngineDescriptor engine = new EngineDescriptor(UniqueId.forEngine("jmc-stress"), "stress");
        JmcClassTestDescriptor classDescriptor = new JmcClassTestDescriptor(cls, engine, false);
        boolean allPassed = true;
        for (int i = 1; i < args.length; i++) {
            StressMarks.setCheck(i);
            Set<Thread> live = Thread.getAllStackTraces().keySet();
            StringBuilder names = new StringBuilder();
            for (Thread t : live) {
                names.append(' ').append(t.getName().replace(' ', '_'));
            }
            System.out.println("CHECK " + i + " START threads=" + live.size() + names);
            Method m = cls.getDeclaredMethod(args[i]);
            String result;
            try {
                new JmcMethodTestDescriptor(m, classDescriptor).execute();
                result = "pass";
            } catch (Throwable t) {
                Throwable c = t;
                while (c.getCause() != null && c.getCause() != c) {
                    c = c.getCause();
                }
                result = "fail " + c.getClass().getName() + " "
                        + String.valueOf(c.getMessage()).replace('\n', ' ');
                allPassed = false;
            }
            System.out.println("CHECK " + i + " RESULT " + result + " | " + StressMarks.snapshot());
            System.out.flush();
        }
        System.out.println(StressMarks.shutdownPools(30_000L));
        System.out.println(StressMarks.joinThreads(10_000L));
        System.out.flush();
        System.exit(allPassed ? 0 : 1);
    }
}
