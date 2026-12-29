package org.mpi_sws.jmc.test.outside;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Static fields that a set-up and a check use. Each class is used by one test. */
public class OutsideStaticsPrograms {

    static class Written {
        static int limit = 1;
    }

    static class WrittenObject {
        static String name = "a";
    }

    static class Listeners {
        static final List<String> ALL = new ArrayList<>();
    }

    static class ReflectedFinal {
        static final List<String> ALL = new ArrayList<>();
    }

    static class Reflected {
        static List<String> all = new ArrayList<>();
    }

    /** The size of the list in the static field, which is read by reflection. */
    private static int sizeByReflection(Class<?> owner, String name) {
        try {
            return ((List<?>) owner.getDeclaredField(name).get(null)).size();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static class Lock {
        static final ReentrantLock LOCK = new ReentrantLock();
    }

    static class Count {
        static final AtomicInteger COUNT = new AtomicInteger();
    }

    static class Cells {
        static final int[] CELLS = {1, 2};
    }

    static class Parent {
        static List<String> inherited = new ArrayList<>();
    }

    static class Child extends Parent {}

    /** An object as Scala and Kotlin have them, with state. */
    static class Single {
        static final Single INSTANCE = new Single();
        int calls;
    }

    static class Kept {
        static List<Integer> buffer = new ArrayList<>();
    }

    static class View {
        static final List<String> ALL = new ArrayList<>();
        static final List<String> VIEW = Collections.unmodifiableList(ALL);
        static int size = 1;
    }

    static class User {
        static final ThreadLocal<String> USER = new ThreadLocal<>();
    }

    static class Mark {
        static final Object NONE = new Object();
    }

    static class Empty {
        static final Object[] CELLS = {};
    }

    static class Bound {
        static final MethodHandle SIZE = sizeOf(new ArrayList<>());
    }

    /** The write through the handle is no access that the agent sees. */
    static class Handle {
        static int limit = 1;
        static final VarHandle LIMIT = limitHandle();
    }

    static class Setter {
        static int limit = 1;
        static final MethodHandle LIMIT = limitSetter();
    }

    static class Days {
        static final LocalDate[] DAYS = {LocalDate.MIN};
    }

    /** JMC does not set the fields of an interface again. */
    interface Names {
        List<String> ALL = new ArrayList<>();
    }

    static class BeforeSuper {
        static int limit = 1;
    }

    static class Worker extends Holder {
        Worker() {
            super(BeforeSuper.limit);
        }
    }

    static class Holder {
        final int value;

        Holder(int value) {
            this.value = value;
        }
    }

    record Point(int x, String name, List<Integer> more) {}

    static class Constants {
        static final String TEXT = String.valueOf(1);
        static final Integer NUMBER = Integer.valueOf(1000);
        static final Point POINT = new Point(1, "a", List.of(1, 2));
        static final Supplier<String> SUPPLIER = () -> "a";
        static final Object NOTHING = null;
        static final MethodHandle LENGTH = length();
        static final VarHandle ELEMENT = MethodHandles.arrayElementVarHandle(int[].class);
        static int primitive = 3;
    }

    /** The same object for every call, as a library gives loggers. */
    static class Logs {
        static final Logger LOG = Logger.getLogger("outside");
    }

    /** Uses the list of another class only in its initializer, which runs again. */
    static class Registers {
        static {
            Registered.NAMES.add("a");
        }

        static void touch() {}
    }

    static class Registered {
        static final List<String> NAMES = new ArrayList<>();

        static void touch() {}
    }

    static class WrittenByEnum {
        static int limit = 1;

        static int set() {
            limit = 3;
            return 3;
        }
    }

    enum Writer {
        ONE;

        static final int SET = WrittenByEnum.set();
    }

    /** Runs again, but the initializer of the enum that it uses does not. */
    static class UsesWriter {
        static int number = Writer.SET;
    }

    static class WrittenByInterface {
        static int limit = 1;

        static int set() {
            limit = 3;
            return 3;
        }
    }

    interface WritingInterface {
        int SET = WrittenByInterface.set();
    }

    enum Colour {
        RED,
        GREEN
    }

    static class Unused {
        static final List<String> LIST = new ArrayList<>();
        static int number = 2;
    }

    static void setUp(String how) {
        switch (how) {
            case "written" -> Written.limit = 3;
            case "written object" -> WrittenObject.name = "b";
            case "listeners" -> Listeners.ALL.add("a");
            case "enum initializer" -> require(UsesWriter.number == 3);
            case "interface initializer" -> require(WritingInterface.SET == 3);
            case "reflected final" -> ReflectedFinal.ALL.add("a");
            case "reflected" -> Reflected.all.add("a");
            case "lock" -> {
                Lock.LOCK.lock();
                Lock.LOCK.unlock();
            }
            case "atomic" -> Count.COUNT.incrementAndGet();
            case "array" -> Cells.CELLS[0] = 3;
            case "inherited" -> Child.inherited.add("a");
            case "object" -> Single.INSTANCE.calls++;
            case "view" -> View.ALL.add("a");
            case "local" -> User.USER.set("a");
            case "mark" -> new Holder(Mark.NONE.hashCode());
            case "empty" -> new Holder(Empty.CELLS.length);
            case "bound" -> new Holder(Bound.SIZE.hashCode());
            case "handle" -> Handle.LIMIT.set(3);
            case "setter" -> new Holder(Setter.LIMIT.hashCode());
            case "days" -> Days.DAYS[0] = LocalDate.MAX;
            case "interface" -> Names.ALL.add("a");
            case "before super" -> BeforeSuper.limit = 3;
            case "constants" -> constants();
            case "log" -> Logs.LOG.isLoggable(Level.FINE);
            case "initializer" -> {
                Registered.touch();
                Registers.touch();
            }
            case "switch" -> number(Colour.GREEN);
            case "unused" -> {
                Unused.LIST.add("a");
                Unused.number = 3;
            }
            default -> throw new IllegalArgumentException(how);
        }
    }

    static void check(String how) {
        switch (how) {
            case "written" -> require(Written.limit == 3);
            case "written object" -> require(WrittenObject.name.equals("b"));
            case "listeners" -> require(Listeners.ALL.size() == 1);
            case "enum initializer" -> require(WrittenByEnum.limit == 3);
            case "interface initializer" -> require(WrittenByInterface.limit == 3);
            case "reflected final" -> require(sizeByReflection(ReflectedFinal.class, "ALL") == 1);
            case "reflected" -> require(sizeByReflection(Reflected.class, "all") == 1);
            case "lock" -> Lock.LOCK.lock();
            case "atomic" -> require(Count.COUNT.get() == 1);
            case "array" -> require(Cells.CELLS[0] == 3);
            case "inherited" -> require(Parent.inherited.size() == 1);
            case "object" -> require(Single.INSTANCE.calls == 1);
            case "view" -> require(View.size == 1 && View.VIEW.size() == 1);
            case "local" -> require("a".equals(User.USER.get()));
            case "mark" -> new Holder(Mark.NONE.hashCode());
            case "empty" -> new Holder(Empty.CELLS.length);
            case "bound" -> new Holder(Bound.SIZE.hashCode());
            case "handle" -> require((int) Handle.LIMIT.get() == 3);
            case "setter" -> new Holder(Setter.LIMIT.hashCode());
            case "days" -> require(Days.DAYS[0] == LocalDate.MAX);
            case "interface" -> require(!Names.ALL.isEmpty());
            case "before super" -> require(new Worker().value == 3);
            case "constants" -> constants();
            case "log" -> Logs.LOG.isLoggable(Level.FINE);
            case "initializer" -> require(Registered.NAMES.size() == 1);
            case "switch" -> require(number(Colour.GREEN) == 2);
            case "unused" -> {}
            default -> throw new IllegalArgumentException(how);
        }
    }

    private static void constants() {
        require(Constants.TEXT.equals("1") && Constants.NUMBER == 1000 && Constants.POINT.x() == 1);
        require(Constants.SUPPLIER.get().equals("a") && Constants.NOTHING == null);
        require(Constants.primitive == 3);
        require(Constants.LENGTH != null && Constants.ELEMENT != null);
    }

    private static MethodHandle length() {
        try {
            return MethodHandles.lookup()
                    .findVirtual(String.class, "length", MethodType.methodType(int.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static VarHandle limitHandle() {
        try {
            return MethodHandles.lookup().findStaticVarHandle(Handle.class, "limit", int.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MethodHandle limitSetter() {
        try {
            return MethodHandles.lookup().findStaticSetter(Setter.class, "limit", int.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MethodHandle sizeOf(List<String> list) {
        try {
            return MethodHandles.lookup()
                    .findVirtual(List.class, "size", MethodType.methodType(int.class))
                    .bindTo(list);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int number(Colour colour) {
        return switch (colour) {
            case RED -> 1;
            case GREEN -> 2;
        };
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new AssertionError("the set-up is lost");
        }
    }

    /** The set-up keeps the object and changes nothing. */
    static List<Integer> keep() {
        return Kept.buffer;
    }

    static void useBoth(List<Integer> old) {
        old.add(1);
        require(Kept.buffer.contains(1));
    }

    /** In another thread, whose own exceptions do not fail a check. */
    static void readInAThread() {
        Thread thread = new Thread(() -> Written.limit++);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
