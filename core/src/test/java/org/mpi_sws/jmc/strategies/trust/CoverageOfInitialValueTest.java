package org.mpi_sws.jmc.strategies.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

/** The simulated graph of a program that reads a location before anything is written there. */
public class CoverageOfInitialValueTest {

    private final Object object = new Object();
    private final ExecutionGraphSimulator graph = new ExecutionGraphSimulator();

    private void report(JmcRuntimeEvent.Type type, long task) {
        report(type, task, object);
    }

    private void report(JmcRuntimeEvent.Type type, long task, Object object) {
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

    /** The read of task 1 has no successor until another task writes the same location. */
    @Test
    void readOfTheInitialValueIsLastUntilAWrite() {
        graph.reset();
        report(JmcRuntimeEvent.Type.START_EVENT, 1);
        report(JmcRuntimeEvent.Type.START_EVENT, 2);
        report(JmcRuntimeEvent.Type.READ_EVENT, 1);
        Event read =
                graph.getAllPoMaxEvents().stream()
                        .filter(EventUtils::isRead)
                        .findFirst()
                        .orElseThrow();
        assertTrue(graph.isFrMax(read));
        report(JmcRuntimeEvent.Type.WRITE_EVENT, 2, new Object());
        assertTrue(graph.isFrMax(read));
        report(JmcRuntimeEvent.Type.WRITE_EVENT, 2);
        assertFalse(graph.isFrMax(read));
    }
}
