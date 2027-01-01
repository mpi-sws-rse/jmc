package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.objectweb.asm.ClassReader;

/** An enum is marked only for arrays that another thread can have. */
class UntrackedArraysTest {

    enum Harmless {
        RED,
        GREEN;

        int sum() {
            int sum = Arrays.asList(values()).size() + Arrays.asList("a").size();
            sum += Arrays.asList("a,b".split(",")).size();
            sum += new ByteArrayInputStream("a".getBytes()).available();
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

    enum StoreAfterPublication {
        ONE;

        static int[] cell;

        void set() {
            (cell = new int[1])[0] = 5;
        }
    }

    enum StoredAndCast {
        ONE;

        static String[] cell;

        Object keep() {
            return Arrays.asList((Object[]) (cell = new String[1]));
        }
    }

    enum StoredInOneBranch {
        ONE;

        static Object[] cell;

        Object keep(boolean c) {
            return Arrays.asList(c ? (cell = new Object[1]) : new Object[1]);
        }
    }

    /** An enum written by hand gives everybody the same array. */
    static final class Level {
        static final Level[] ALL = {new Level()};

        static Level[] values() {
            return ALL;
        }
    }

    enum UsesLevels {
        ONE;

        Object keep() {
            return Arrays.asList(Level.values());
        }
    }

    static class Cache {
        Object[] cells = {};

        Object[] values() {
            return Arrays.copyOf(cells, 1);
        }

        @Override
        protected void finalize() {}
    }

    enum SharedOrNew {
        ONE;

        static SharedOrNew[] shared;

        SharedOrNew first(boolean c) {
            SharedOrNew[] a = c ? shared : SharedOrNew.values();
            return a[0];
        }
    }

    enum ParameterOrValues {
        ONE;

        ParameterOrValues first(ParameterOrValues[] p) {
            if (p == null) {
                p = ParameterOrValues.values();
            }
            return p[0];
        }
    }

    enum ParameterOrNew {
        ONE;

        Object keep(Object[] p, boolean c) {
            return Arrays.asList(c ? p : new Object[1]);
        }
    }

    enum ReadsAnotherInALoop {
        ONE;

        static int count;

        static {
            for (Level level : Level.ALL) {
                count++;
            }
        }
    }

    enum ReadsAnother {
        ONE;

        static final Level FIRST = Level.ALL[0];
    }

    private static byte[] classFile(Class<?> type) throws IOException {
        String name = type.getName();
        try (InputStream in =
                type.getResourceAsStream(name.substring(name.lastIndexOf('.') + 1) + ".class")) {
            return in.readAllBytes();
        }
    }

    private static ClassHierarchy hierarchy(byte[] file) {
        return new ClassHierarchy(
                new ClassReader(file),
                UntrackedArraysTest.class.getClassLoader(),
                name -> false,
                name -> null);
    }

    private static byte[] note(byte[] file) {
        return JmcUntrackedArrays.note(file, InstrumentationLevel.FULL, hierarchy(file), true);
    }

    /** The arrays are the elements of the sequence, so no parameter shows them. */
    @Test
    void scalaConcatenatesArrays() throws IOException {
        assertTrue(
                JmcArrayCalls.isUnknown(
                        hierarchy(classFile(Harmless.class)),
                        "scala/Array$",
                        "concat",
                        "(Lscala/collection/immutable/Seq;Lscala/reflect/ClassTag;)Ljava/lang/Object;",
                        true,
                        false));
    }

    @Test
    void arraysOfTheMethodItselfAreNotMarked() throws IOException {
        byte[] file = classFile(Harmless.class);
        assertSame(file, note(file));
    }

    @Test
    void othersAreMarked() throws IOException {
        for (Class<?> type :
                List.of(
                        Stored.class,
                        Alias.class,
                        StoreAfterPublication.class,
                        StoredAndCast.class,
                        StoredInOneBranch.class,
                        UsesLevels.class,
                        Cache.class,
                        SharedOrNew.class,
                        ParameterOrValues.class,
                        ParameterOrNew.class,
                        ReadsAnotherInALoop.class,
                        ReadsAnother.class)) {
            byte[] file = classFile(type);
            assertNotSame(file, note(file), type.getName());
        }
    }
}
