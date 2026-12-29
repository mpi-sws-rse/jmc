package org.mpi_sws.jmc.strategies.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent.Type;

/** Which tasks wait while a class is initialized. */
class TrackStaticInitTest {

    private final TrackStaticInit tracker = new TrackStaticInit();

    private Set<Long> event(Type type, long task) {
        return tracker.updateEvent(new JmcRuntimeEvent.Builder().type(type).taskId(task).build());
    }

    @BeforeEach
    void twoTasks() {
        event(Type.START_EVENT, 1);
        event(Type.START_EVENT, 2);
    }

    @Test
    void theOthersWaitUntilTheOutermostEnd() {
        assertEquals(Set.of(1L), event(Type.START_STATIC_INIT_EVENT, 1));
        assertEquals(Set.of(1L), event(Type.START_STATIC_INIT_EVENT, 1));
        assertEquals(Set.of(1L), event(Type.END_STATIC_INIT_EVENT, 1));
        assertEquals(Set.of(1L, 2L), event(Type.END_STATIC_INIT_EVENT, 1));
    }

    @Test
    void anEndWithoutABeginStopsTheCheck() {
        endIsRefused(1);
        event(Type.START_STATIC_INIT_EVENT, 1);
        endIsRefused(2);
        event(Type.END_STATIC_INIT_EVENT, 1);
        endIsRefused(1);
    }

    private void endIsRefused(long task) {
        HaltCheckerException stop =
                assertThrows(
                        HaltCheckerException.class, () -> event(Type.END_STATIC_INIT_EVENT, task));
        assertEquals(
                "END_STATIC_INIT_EVENT: task " + task + " has not begun a static initializer",
                stop.getMessage());
        assertFalse(stop.isOkay());
        assertFalse(stop.isTimeout());
    }
}
