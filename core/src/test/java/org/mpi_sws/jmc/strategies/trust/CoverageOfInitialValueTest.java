package org.mpi_sws.jmc.strategies.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

/** Coverage is measured of a program that reads a location before anything is written there. */
public class CoverageOfInitialValueTest {

    private final Object object = new Object();
    private final ExecutionGraphSimulator graph = new ExecutionGraphSimulator(true);

    private void report(JmcRuntimeEvent.Type type, long task) {
        graph.updateEvent(
                new JmcRuntimeEvent.Builder()
                        .type(type)
                        .taskId(task)
                        .param("instance", object)
                        .param("owner", "Owner")
                        .param("name", "field")
                        .param("startedBy", 1L)
                        .build());
    }

    /** Task 1 reads the field, before or after task 2 writes it. */
    private String run(boolean readsFirst) {
        graph.reset();
        report(JmcRuntimeEvent.Type.START_EVENT, 1);
        report(JmcRuntimeEvent.Type.START_EVENT, 2);
        if (readsFirst) {
            report(JmcRuntimeEvent.Type.READ_EVENT, 1);
        }
        report(JmcRuntimeEvent.Type.WRITE_EVENT, 2);
        if (!readsFirst) {
            report(JmcRuntimeEvent.Type.READ_EVENT, 1);
        }
        return graph.getCoverageGraph().toString();
    }

    @Test
    void readOfTheInitialValue() {
        String first = run(true);
        assertEquals(first, run(true));
        assertNotEquals(first, run(false));
    }
}
