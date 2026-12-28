package org.mpi_sws.jmc.checker;

/**
 * Child-JVM scenarios of {@link ResetFailureAfterIterationTest} that record a class as not
 * instrumented, which lasts for the life of the JVM. One scenario per JVM. Output: one {@code
 * KEY=value} line per fact, then {@code DONE=1}.
 */
public final class ResetFaultScenarios {

    /** Not instantiable. */
    private ResetFaultScenarios() {}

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
     * Runs one scenario: {@code during} (the iteration records the class and ends normally),
     * {@code inReset} (the reset records it, then fails), {@code afterFailure} (the iteration
     * records it, then fails its assertion); the reset always fails with an
     * {@code IllegalStateException("reset fault")}.
     *
     * @param args the scenario name
     * @throws Exception if the run cannot be set up
     */
    public static void main(String[] args) throws Exception {
        ResetFaultHarness.clear();
        Throwable t;
        switch (args[0]) {
            case "during":
                ResetFaultHarness.fault = i -> {
                    throw new IllegalStateException("reset fault");
                };
                t = ResetFaultHarness.run(ResetFaultHarness::recordNotInstrumented, 3);
                break;
            case "inReset":
                ResetFaultHarness.fault = i -> {
                    ResetFaultHarness.recordNotInstrumented();
                    throw new IllegalStateException("reset fault");
                };
                t = ResetFaultHarness.run(() -> { }, 3);
                break;
            case "afterFailure":
                ResetFaultHarness.fault = i -> {
                    throw new IllegalStateException("reset fault");
                };
                t = ResetFaultHarness.run(() -> {
                    ResetFaultHarness.recordNotInstrumented();
                    throw new AssertionError("program check");
                }, 3);
                break;
            default:
                throw new IllegalArgumentException(args[0]);
        }
        fact("THROWN", t == null ? "none" : t.getClass().getName());
        Throwable cause = t == null ? null : t.getCause();
        fact("CAUSE", cause == null ? "none" : cause.getClass().getName());
        fact("CAUSE_MESSAGE", cause == null ? "none" : cause.getMessage());
        fact("RESETS", ResetFaultHarness.RESETS.size());
        fact("DONE", "1");
        System.exit(0);
    }
}
