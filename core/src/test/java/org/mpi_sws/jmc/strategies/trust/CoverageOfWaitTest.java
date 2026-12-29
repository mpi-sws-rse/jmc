package org.mpi_sws.jmc.strategies.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

/** The graph that coverage is measured with has the order in which a monitor is given up for a wait. */
public class CoverageOfWaitTest {

    private final Object monitor = new Object();
    private final ExecutionGraphSimulator graph = new ExecutionGraphSimulator(true);

    private void report(JmcRuntimeEvent.Type type, long task) {
        graph.updateEvent(
                new JmcRuntimeEvent.Builder()
                        .type(type)
                        .taskId(task)
                        .param("object", monitor)
                        .param("instance", monitor)
                        .param("owner", "Lock")
                        .param("name", JmcReentrantLock.MONITOR)
                        .param("startedBy", 1L)
                        .build());
    }

    /** Task 1 waits, task 2 notifies it, and task 3 has the monitor before or after the wait begins. */
    private String run(boolean waitsFirst) {
        graph.reset();
        for (long task = 1; task <= 3; task++) {
            report(JmcRuntimeEvent.Type.START_EVENT, task);
        }
        if (waitsFirst) {
            report(JmcRuntimeEvent.Type.WAIT_EVENT, 1);
        }
        report(JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT, 3);
        if (!waitsFirst) {
            report(JmcRuntimeEvent.Type.WAIT_EVENT, 1);
        }
        report(JmcRuntimeEvent.Type.NOTIFY_ALL_EVENT, 2);
        report(JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT, 2);
        report(JmcRuntimeEvent.Type.WAKEUP_EVENT, 1);
        report(JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT, 1);
        return graph.getCoverageGraph().toString();
    }

    @Test
    void orderOfTheWait() {
        String first = run(true);
        assertEquals(first, run(true));
        assertNotEquals(first, run(false));
    }
}
