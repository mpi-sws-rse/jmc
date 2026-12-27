package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.InstrumentationLevel;

/** An enum is marked only for arrays that another thread can have. */
class UntrackedArraysTest {

    enum Harmless {
        RED,
        GREEN;

        int sum() {
            int sum = Arrays.asList(values()).size() + Arrays.asList("a").size();
            for (Harmless c : values()) {
                sum += c.ordinal();
            }
            for (String s : List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k")) {
                sum += s.length();
            }
            return switch (this) {
                case RED -> sum;
                case GREEN -> sum + 1;
            };
        }
    }

    enum Stored {
        ONE;

        private Object[] cell;

        Object keep() {
            return Arrays.asList(cell = new Object[1]);
        }
    }

    enum Alias {
        ONE;

        private int[] cell;

        void set() {
            int[] a;
            if ((a = cell) != null) {
                a[0] = 1;
            }
        }
    }

    private static byte[] classFile(Class<?> type) throws IOException {
        String name = type.getName();
        try (InputStream in =
                type.getResourceAsStream(name.substring(name.lastIndexOf('.') + 1) + ".class")) {
            return in.readAllBytes();
        }
    }

    private static byte[] note(byte[] file) {
        return JmcUntrackedArrays.note(file, InstrumentationLevel.FULL, null);
    }

    @Test
    void arraysOfTheMethodItselfAreNotMarked() throws IOException {
        byte[] file = classFile(Harmless.class);
        assertSame(file, note(file));
    }

    @Test
    void othersAreMarked() throws IOException {
        for (Class<?> type : List.of(Stored.class, Alias.class)) {
            byte[] file = classFile(type);
            assertNotSame(file, note(file), type.getName());
        }
    }
}
