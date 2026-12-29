package org.mpi_sws.jmc.test.unmodelled;

import java.io.Serializable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.function.ToIntFunction;
import org.mpi_sws.jmc.api.mp.MpProcess;
import sun.misc.Unsafe;

/** Programs that read and write fields and array elements without a field or array instruction. */
public final class FieldAccessPrograms {

    private FieldAccessPrograms() {}

    /** The shared fields. */
    static class Cell {
        volatile int n;
        final int fixed;
        final int[] a = new int[1];

        Cell(int fixed) {
            this.fixed = fixed;
        }

        int plus(int k) {
            return n + k;
        }
    }

    /** A static field that every execution sets again. */
    static class WithStatic {
        static int shared = 7;
    }

    /** A field of each type. */
    static class Types {
        boolean z = true;
        byte b = 1;
        char c = 'c';
        short s = 3;
        int i = 4;
        long j = 0x0123456789ABCDEFL;
        float f = 1.5f;
        double d = 2.5;
        String o = "text";
    }

    /** A step of a program, which can throw. */
    interface Step {
        void run() throws Throwable;
    }

    static void go(Step step) {
        try {
            step.run();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    static Field field(Class<?> type, String name) {
        try {
            Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    static Unsafe unsafe() {
        try {
            // a final field, whose read by reflection is not refused
            return (Unsafe) field(Unsafe.class, "theUnsafe").get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static VarHandle varHandle() {
        try {
            return MethodHandles.lookup().findVarHandle(Cell.class, "n", int.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static MethodHandle getter() {
        try {
            return MethodHandles.lookup().findGetter(Cell.class, "n", int.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void invokes(MethodHandle getter) {
        go(() -> getter.invoke(new Cell(1)));
    }

    static MethodHandle plus() {
        try {
            return MethodHandles.lookup()
                    .findVirtual(Cell.class, "plus", MethodType.methodType(int.class, int.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs one call; the name is that of the refusal, without what follows a space. */
    static Object call(String name) throws Throwable {
        Cell c = new Cell(5);
        VarHandle v = varHandle();
        switch (name) {
            case "java.lang.invoke.VarHandle.get":
                return (int) v.get(c);
            case "java.lang.invoke.VarHandle.setOpaque":
                v.setOpaque(c, 1);
                return null;
            case "java.lang.invoke.VarHandle.getAcquire":
                return (int) v.getAcquire(c);
            case "java.lang.invoke.VarHandle.getAndAdd":
                return (int) v.getAndAdd(c, 1);
            case "java.lang.invoke.VarHandle.compareAndSet":
                return v.compareAndSet(c, 0, 1);
            case "java.lang.invoke.VarHandle.weakCompareAndSetPlain":
                return v.weakCompareAndSetPlain(c, 0, 1);
            case "java.lang.invoke.VarHandle.compareAndExchange":
                return (int) v.compareAndExchange(c, 0, 1);
            case "java.lang.invoke.VarHandle.toMethodHandle":
                return v.toMethodHandle(VarHandle.AccessMode.GET);
            case "sun.misc.Unsafe.getInt(Object, long)":
                return unsafe().getInt(c, offset());
            case "sun.misc.Unsafe.putIntVolatile(Object, long, int)":
                unsafe().putIntVolatile(c, offset(), 1);
                return null;
            case "sun.misc.Unsafe.compareAndSwapInt(Object, long, int, int)":
                return unsafe().compareAndSwapInt(c, offset(), 0, 1);
            case "sun.misc.Unsafe.getAndAddInt(Object, long, int)":
                return unsafe().getAndAddInt(c, offset(), 1);
            case "java.lang.reflect.Array.getInt(Object, int)":
                return Array.getInt(c.a, 0);
            case "java.lang.reflect.Array.set(Object, int, Object)":
                Array.set(c.a, 0, 1);
                return null;
            case "java.lang.invoke.MethodHandle.invokeExact on a handle to a field":
                return (int) getter().invokeExact(c);
            case "java.lang.invoke.MethodHandle.invoke on a handle to a field":
                return getter().invoke(c);
            case "java.lang.invoke.MethodHandle.invokeWithArguments(Object[]) on a handle to a field":
                return getter().invokeWithArguments(c);
            case "java.lang.invoke.MethodHandle.invokeExact on a handle that is not a direct one to a method":
                return (int) getter().bindTo(c).invokeExact();
            case "java.lang.invoke.MethodHandle.invokeExact on a handle to a method of MethodHandleImpl$ArrayAccessor":
                return (int) MethodHandles.arrayElementGetter(int[].class).invokeExact(c.a, 0);
            case "java.lang.invoke.MethodHandle.invoke on a handle to a method of MethodHandleImpl$ArrayAccessor":
                MethodHandles.arrayElementSetter(Object[].class).invoke(new Object[1], 0, (Object) "x");
                return null;
            case "java.lang.invoke.MethodHandle.invoke on a handle to a method of Field":
                return MethodHandles.lookup()
                        .findVirtual(
                                Field.class, "getInt", MethodType.methodType(int.class, Object.class))
                        .invoke(field(Cell.class, "n"), (Object) c);
            default:
                throw new IllegalArgumentException(name);
        }
    }

    @SuppressWarnings("deprecation")
    private static long offset() {
        return unsafe().objectFieldOffset(field(Cell.class, "n"));
    }

    /** Calls that reach no field that can change. */
    static void harmless() {
        go(
                () -> {
                    Cell c = (Cell) unsafe().allocateInstance(Cell.class);
                    same(0, c.fixed);
                    unsafe().fullFence();
                    MethodHandle size =
                            MethodHandles.lookup()
                                    .findVirtual(Unsafe.class, "addressSize", MethodType.methodType(int.class));
                    same(unsafe().addressSize(), size.invoke(unsafe()));
                    VarHandle.fullFence();
                    same(int.class, varHandle().varType());
                    Cell d = new Cell(5);
                    same(5, field(Cell.class, "fixed").getInt(d));
                    d.n = 1;
                    same(4, (int) plus().invokeExact(d, 3));
                    same(4, plus().invokeWithArguments(d, 3));
                    same(2, Array.getLength(Array.newInstance(int.class, 2)));
                    MethodHandle make =
                            MethodHandles.lookup()
                                    .findConstructor(Cell.class, MethodType.methodType(void.class, int.class));
                    same(6, ((Cell) make.invoke(6)).fixed);
                    // Scala's library does this for its immutable collections
                    MethodHandle fence =
                            MethodHandles.lookup()
                                    .findStatic(VarHandle.class, "releaseFence", MethodType.methodType(void.class));
                    fence.invoke();
                });
    }

    static void same(Object expected, Object found) {
        if (!expected.equals(found)) {
            throw new AssertionError("expected " + expected + ", found " + found);
        }
    }

    private static void run(Runnable... bodies) {
        Thread[] threads = new Thread[bodies.length];
        for (int i = 0; i < bodies.length; i++) {
            threads[i] = new Thread(bodies[i]);
            threads[i].start();
        }
        for (Thread t : threads) {
            go(() -> t.join());
        }
    }

    /** Two threads add one each in two steps; 1 or 2 is left. */
    static int adds(String how) {
        Cell c = new Cell(0);
        Field f = field(Cell.class, "n");
        ToIntFunction<Object> read =
                o -> {
                    try {
                        return f.getInt(o);
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                };
        Runnable add =
                switch (how) {
                    case "direct" -> () -> c.n = c.n + 1;
                    case "reflection" -> () -> go(() -> f.setInt(c, f.getInt(c) + 1));
                    case "boxed" -> () -> go(() -> f.set(c, (Integer) f.get(c) + 1));
                    case "mixed" -> () -> go(() -> f.setInt(c, c.n + 1));
                    case "lambda" -> () -> c.n = read.applyAsInt(c) + 1;
                    default -> throw new IllegalArgumentException(how);
                };
        run(add, add);
        return c.n;
    }

    /** The write is the first access to the field, which only the JVM has set to 0. */
    static int writesFirst(boolean reflection) {
        Cell c = new Cell(0);
        Field f = field(Cell.class, "n");
        int[] found = new int[1];
        run(
                reflection ? () -> go(() -> f.setInt(c, 1)) : () -> c.n = 1,
                () -> {
                    int n = c.n;
                    found[0] = n;
                });
        return found[0];
    }

    static void length() {
        go(() -> same(2, (int) MethodHandles.arrayLength(int[].class).invokeExact(new int[2])));
    }

    /** An array that another thread may change is given to a handle. */
    static void sharedArguments() {
        Object[] arguments = {new Cell(1), 3};
        go(() -> plus().invokeWithArguments(arguments));
    }

    /** The same with a static field, which begins with 7. */
    static int addsToStatic(boolean reflection) {
        Field f = field(WithStatic.class, "shared");
        // Main uses the class first: with jmcManagedStatics=on, trust refuses a first use by one of two threads.
        if (WithStatic.shared != 7) {
            throw new AssertionError("not initialised");
        }
        Runnable add =
                reflection
                        ? () -> go(() -> f.setInt(null, f.getInt(null) + 1))
                        : () -> WithStatic.shared = WithStatic.shared + 1;
        run(add, add);
        return WithStatic.shared;
    }

    /** Each type is read and written, also with the wider types that reflection allows. */
    static String types() {
        Types t = new Types();
        StringBuilder text = new StringBuilder();
        go(
                () -> {
                    Class<?> c = Types.class;
                    text.append(field(c, "z").getBoolean(t)).append(field(c, "z").get(t)).append(' ');
                    text.append(field(c, "b").getByte(t)).append(field(c, "b").getInt(t)).append(' ');
                    text.append(field(c, "c").getChar(t)).append(field(c, "c").getLong(t)).append(' ');
                    text.append(field(c, "s").getShort(t)).append(field(c, "s").getDouble(t)).append(' ');
                    text.append(field(c, "i").getInt(t)).append(field(c, "i").getFloat(t)).append(' ');
                    text.append(field(c, "j").getLong(t)).append(' ');
                    text.append(field(c, "f").getFloat(t)).append(field(c, "f").getDouble(t)).append(' ');
                    text.append(field(c, "d").getDouble(t)).append(' ').append(field(c, "o").get(t)).append(' ');
                    field(c, "z").setBoolean(t, false);
                    field(c, "b").setByte(t, (byte) 9);
                    field(c, "c").setChar(t, 'x');
                    field(c, "s").setByte(t, (byte) 8);
                    field(c, "i").setShort(t, (short) 7);
                    field(c, "j").setInt(t, 6);
                    field(c, "f").setLong(t, 5);
                    field(c, "d").set(t, 4);
                    field(c, "o").set(t, null);
                    text.append(t.z).append(t.b).append(t.c).append(t.s).append(t.i).append(t.j).append(t.f);
                    text.append(t.d).append(t.o);
                });
        return text.toString();
    }

    /** What Java throws comes before any event. */
    static String failures() {
        StringBuilder text = new StringBuilder();
        Step[] steps = {
            () -> field(Cell.class, "n").getInt(null),
            () -> field(Cell.class, "n").getInt("no cell"),
            () -> field(Cell.class, "n").setInt(null, 1),
            () -> field(Cell.class, "n").setInt("no cell", 1),
            () -> field(Cell.class, "n").setLong(new Cell(0), 1L),
            () -> field(Cell.class, "n").set(new Cell(0), null)
        };
        for (Step step : steps) {
            try {
                step.run();
                text.append("nothing ");
            } catch (Throwable e) {
                text.append(e.getClass().getSimpleName()).append(' ');
            }
        }
        return text.toString();
    }

    static void writesFinal() {
        go(() -> field(Cell.class, "fixed").setInt(new Cell(1), 2));
    }

    /** A reference to a method of {@code Field} that can be serialized. */
    interface Reads extends Serializable {
        Object of(Field field, Object object) throws IllegalAccessException;
    }

    static void serializable() {
        Reads reads = Field::get;
        go(() -> reads.of(field(Cell.class, "n"), new Cell(1)));
    }

    /** A process writes a static field that no execution sets again. */
    static class Unset {
        static int shared;
    }

    static void processWritesStatic(boolean reflection) {
        MpProcess.runMain(
                () -> {
                    MpProcess.Handle h =
                            MpProcess.spawn(
                                    "writer",
                                    () -> {
                                        if (reflection) {
                                            go(() -> field(Unset.class, "shared").setInt(null, 1));
                                        } else {
                                            Unset.shared = 1;
                                        }
                                    });
                    h.await();
                });
    }

    /** One call in a process. */
    static void inProcess(String name) {
        MpProcess.runMain(() -> MpProcess.spawn("p", () -> go(() -> call(name))).await());
    }

    /** JMC looks for the method run() of a subclass of Thread by a handle. */
    static class Named extends Thread {
        int ran;

        @Override
        public void run() {
            ran++;
        }
    }

    static void startsSubclass() {
        Named t = new Named();
        t.start();
        go(() -> t.join());
        same(1, t.ran);
    }

    static void processes() {
        MpProcess.runMain(
                () -> {
                    MpProcess.Handle a = MpProcess.spawn("a", () -> {});
                    MpProcess.Handle b = MpProcess.spawn("b", () -> {});
                    a.await();
                    b.await();
                });
    }
}
