package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmcagentfixtures.outside.Programs;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;

/**
 * Checks of programs with classes outside the agent's packages. Run only by {@link
 * OutsideUseAgentTest}, one scenario per JVM. Output: one {@code KEY=value} line per fact, then
 * {@code DONE=1}. For each check the facts are its outcome, {@code pass} or the message of the
 * exception, and the number of executions that were started.
 */
public final class OutsideUseScenarios {

    /** The iteration budget of a check. */
    static final int BUDGET = 5;

    /** Executions started by the running check. */
    private static int started;

    /** Not instantiable. */
    private OutsideUseScenarios() {}

    /**
     * Runs one scenario.
     *
     * @param args the name of the scenario
     */
    public static void main(String[] args) {
        try {
            fact("MODE", System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY));
            switch (args[0]) {
                case "name":
                    check("FIRST", Programs::nameIsSet);
                    break;
                case "name-then-counter":
                    check("FIRST", Programs::nameIsSet);
                    check("SECOND", Programs::countsFromEleven);
                    break;
                case "limit":
                    check("FIRST", Programs::limitIsNotOne);
                    break;
                case "not-loaded":
                    check("FIRST", () -> Programs.bothReadTheSame(false));
                    break;
                case "second-execution":
                    check("FIRST", () -> Programs.bothReadTheSame(started > 1));
                    break;
                case "counter":
                    check("FIRST", Programs::countsFromEleven);
                    break;
                case "color":
                    check("FIRST", Programs::colorIsRed);
                    break;
                case "optional":
                    check(
                            "FIRST",
                            () -> {
                                Programs.countsFromEleven();
                                if (!"7".equals(callOptional("present"))) {
                                    throw new AssertionError("wrong value");
                                }
                            });
                    fact("ABSENT", callOptional("absent"));
                    break;
                default:
                    throw new IllegalArgumentException(args[0]);
            }
            fact("DONE", "1");
            System.exit(0);
        } catch (Throwable t) {
            fact("UNCAUGHT", t.getClass().getName() + ": " + t.getMessage());
            t.printStackTrace(System.out);
            System.out.flush();
            System.exit(3);
        }
    }

    /**
     * Prints a fact.
     *
     * @param key the key
     * @param value the value
     */
    private static void fact(String key, Object value) {
        System.out.println(key + "=" + String.valueOf(value).replace('\n', ' '));
        System.out.flush();
    }

    /**
     * Checks a program and prints the outcome.
     *
     * @param id the prefix of the facts
     * @param program the program
     * @throws Exception if the check cannot be set up
     */
    private static void check(String id, JmcFunctionalTestTarget.Target program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(BUDGET)
                        .seed(1L)
                        .reportPath(Files.createTempDirectory("jmc-outside-use").toString())
                        .build();
        started = 0;
        String outcome;
        try {
            new JmcModelChecker(config)
                    .check(
                            new JmcFunctionalTestTarget(
                                    id,
                                    () -> {
                                        started++;
                                        program.invoke();
                                    }));
            outcome = "pass";
        } catch (JmcCheckerException e) {
            outcome = e.getMessage();
        }
        fact(id, outcome);
        fact(id + "_STARTED", started);
    }

    /**
     * Calls a method of the outside class that {@link OutsideUseAgentTest} writes.
     *
     * @param method the name of the method
     * @return its result as text, or the name of the class of what it threw
     */
    private static String callOptional(String method) {
        try {
            Class<?> user = Class.forName(OutsideUseAgentTest.OPTIONAL_USER);
            return String.valueOf(user.getMethod(method).invoke(null));
        } catch (InvocationTargetException e) {
            return e.getCause().getClass().getName();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
