package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcFieldAccess;

class FieldAccessCallsTest {

    private static final String HARMLESS = "HARMLESS_IN_UNSAFE";

    private static Object value(Class<?> type) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(HARMLESS);
        field.setAccessible(true);
        return field.get(null);
    }

    /** The agent judges a direct call of {@code Unsafe}, the runtime a call by a handle. */
    @Test
    void sameMethodsForACallAndAHandle() throws ReflectiveOperationException {
        assertEquals(value(FieldAccessCalls.class), value(JmcFieldAccess.class));
    }
}
