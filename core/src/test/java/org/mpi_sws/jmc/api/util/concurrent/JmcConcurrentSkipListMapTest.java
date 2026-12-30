package org.mpi_sws.jmc.api.util.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The replacement must not inherit a method that would work on the superclass's own, empty map. */
public class JmcConcurrentSkipListMapTest {

    @Test
    public void everyPublicMethodIsOverridden() {
        List<String> inherited = new ArrayList<>();
        for (Method method : JmcConcurrentSkipListMap.class.getMethods()) {
            if (method.getDeclaringClass() != JmcConcurrentSkipListMap.class
                    && method.getDeclaringClass() != Object.class
                    && !Modifier.isStatic(method.getModifiers())) {
                inherited.add(method.toString());
            }
        }
        assertEquals(List.of(), inherited);
    }
}
