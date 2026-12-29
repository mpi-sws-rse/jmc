package org.mpi_sws.jmc.test.unmodelled;

import java.util.Set;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** The checks of {@link FieldAccessTest} for strategies that give the values of reads. */
@JmcIgnoreInstrumentation
public final class FieldAccessReadValues {

    private FieldAccessReadValues() {}

    /** Says what differs from Java and from a field instruction; empty if nothing does. */
    public static String differences(String strategy) throws Exception {
        StringBuilder text = new StringBuilder();
        int direct =
                FieldAccessTest.check(strategy, () -> FieldAccessPrograms.adds("direct")).getTotalIterations();
        for (String how : new String[] {"reflection", "boxed", "mixed", "lambda"}) {
            Set<Object> found = FieldAccessTest.results(strategy, () -> FieldAccessPrograms.adds(how));
            int executions =
                    FieldAccessTest.check(strategy, () -> FieldAccessPrograms.adds(how)).getTotalIterations();
            if (!found.equals(Set.of(1, 2)) || executions != direct) {
                text.append(how).append(": ").append(found).append(", ").append(executions).append(" executions, not ");
                text.append(direct).append("; ");
            }
        }
        for (boolean reflection : new boolean[] {false, true}) {
            Set<Object> found =
                    FieldAccessTest.results(strategy, () -> FieldAccessPrograms.writesFirst(reflection));
            if (!found.equals(Set.of(0, 1))) {
                text.append("write first, reflection ").append(reflection).append(": ").append(found).append("; ");
            }
        }
        Set<Object> types = FieldAccessTest.results(strategy, FieldAccessPrograms::types);
        if (!types.equals(Set.of(FieldAccessTest.TYPES))) {
            text.append(types);
        }
        return text.toString();
    }

    /** The refusals. */
    public static void refusals(String strategy) {
        for (String name :
                new String[] {
                    "java.lang.invoke.VarHandle.compareAndSet",
                    "sun.misc.Unsafe.getInt(Object, long)",
                    "java.lang.invoke.MethodHandle.invokeExact on a handle to a field"
                }) {
            FieldAccessTest.refused(
                    strategy, name, () -> FieldAccessPrograms.go(() -> FieldAccessPrograms.call(name)));
        }
    }
}
