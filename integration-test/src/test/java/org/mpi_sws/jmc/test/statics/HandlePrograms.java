package org.mpi_sws.jmc.test.statics;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Programs for {@link HandleLimitsTest}. This class has no static field. */
final class HandlePrograms {

    private HandlePrograms() {}

    /** An object with a field that two tasks use. */
    static final class Cell {
        int value;
    }

    /** Has a thread and main add one to a new object: several executions up to equivalence. */
    private static void race() {
        Cell cell = new Cell();
        Runnable add = () -> cell.value = cell.value + 1;
        Thread thread = new Thread(add);
        thread.start();
        add.run();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** No program uses it but by a handle. */
    static final class OnlyByHandle {
        static int x = 5;

        private OnlyByHandle() {}
    }

    /** Is read by a handle, and then written directly. */
    static final class ReadByHandle {
        static int x = 5;

        private ReadByHandle() {}
    }

    /** Is written by a handle, and then read directly. */
    static final class WrittenByHandle {
        static int x = 5;

        private WrittenByHandle() {}
    }

    private static int read(Class<?> type) {
        try {
            MethodHandle getter = MethodHandles.lookup().findStaticGetter(type, "x", int.class);
            return (int) getter.invokeExact();
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads a static field by a handle, the only use of its class. The JVM gives 5. */
    static int readsOnlyByHandle() {
        int found = read(OnlyByHandle.class);
        race();
        return found;
    }

    /** Reads a static field by a handle, and then writes 9 to it. The JVM gives 5. */
    static int readsByHandleAndWrites() {
        int found = read(ReadByHandle.class);
        ReadByHandle.x = 9;
        race();
        return found;
    }

    /** Writes 9 to a static field by a handle, and then reads it. The JVM gives 9. */
    static int writesByHandle() {
        try {
            VarHandle handle =
                    MethodHandles.lookup()
                            .findStaticVarHandle(WrittenByHandle.class, "x", int.class);
            handle.set(9);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        int found = WrittenByHandle.x;
        race();
        return found;
    }
}
