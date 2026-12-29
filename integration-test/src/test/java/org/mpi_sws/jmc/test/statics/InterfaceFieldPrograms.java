package org.mpi_sws.jmc.test.statics;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Programs that use static fields of interfaces. Such a field is final. Where it holds a list, a
 * program adds one element and returns the size: 1 in Java, in every execution.
 */
final class InterfaceFieldPrograms {

    private InterfaceFieldPrograms() {}

    /** An object with a field that two threads change. */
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

    /** Uses no interface and no static field. Returns 1. */
    static int harmless() {
        race();
        return 1;
    }

    private static int add(List<String> list) {
        list.add("a");
        return list.size();
    }

    /** Fails if the list has an element of an earlier execution. */
    private static int addToEmpty(List<String> list) {
        int size = add(list);
        if (size != 1) {
            throw new AssertionError("size " + size);
        }
        race();
        return size;
    }

    /** Its field holds an object that can change. */
    interface WithList {
        List<String> LIST = new ArrayList<>();
    }

    static int list() {
        return addToEmpty(WithList.LIST);
    }

    /** Has compile-time constants only, and so no initialiser. */
    interface Constants {
        int K = 5;
        String S = "x";

        /** Returns 6. */
        default int next() {
            return K + 1;
        }
    }

    /** Inherits the constants. */
    static final class UsesConstants implements Constants {}

    static String constants() {
        String found = Constants.K + Constants.S + " " + new UsesConstants().next();
        race();
        return found;
    }

    /** Its field cannot change, but is no compile-time constant. */
    interface WithNumber {
        int N = Integer.parseInt("3");
    }

    static int number() {
        int found = WithNumber.N;
        race();
        return found;
    }

    /** The class and the interface below inherit its field. */
    interface Parent {
        List<String> LIST = new ArrayList<>();
    }

    /** Inherits the field of {@link Parent}. */
    static final class Implements implements Parent {}

    /** Inherits the field of {@link Parent}. */
    interface Extends extends Parent {}

    static int throughClass() {
        return addToEmpty(Implements.LIST);
    }

    static int throughInterface() {
        return addToEmpty(Extends.LIST);
    }

    /** Only its default method uses its field. */
    interface ReadsInDefault {
        List<String> LIST = new ArrayList<>();

        /** Adds to the list. */
        default int grow() {
            return addToEmpty(LIST);
        }
    }

    /** Inherits the default method. */
    static final class CallsDefault implements ReadsInDefault {}

    static int inDefaultMethod() {
        return new CallsDefault().grow();
    }

    /** Only its static method uses its field. */
    interface ReadsInStatic {
        List<String> LIST = new ArrayList<>();

        /** Adds to the list. */
        static int grow() {
            return addToEmpty(LIST);
        }
    }

    static int inStaticMethod() {
        return ReadsInStatic.grow();
    }

    /** The creation of an implementing object initialises it; nothing uses its field. */
    interface Unread {
        Object LOCK = new Object();

        /** Returns 1. */
        default int one() {
            return 1;
        }
    }

    /** Inherits the default method. */
    static final class ImplementsUnread implements Unread {}

    static int unread() {
        int found = new ImplementsUnread().one();
        race();
        return found;
    }

    /** The agent leaves it as it is. */
    @JmcIgnoreInstrumentation
    interface Ignored {
        List<String> LIST = new ArrayList<>();
    }

    static int ignored() {
        return add(Ignored.LIST);
    }

    /** Is used by reflection only. */
    interface Reflected {
        List<String> LIST = new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    static int byReflection() {
        try {
            Field field = Reflected.class.getDeclaredField("LIST");
            return add((List<String>) field.get(null));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Is used by an enum only. */
    interface OfEnum {
        List<String> LIST = new ArrayList<>();
    }

    /** The agent leaves an enum as it is. */
    enum Adds {
        ONE;

        int grow() {
            OfEnum.LIST.add("a");
            return OfEnum.LIST.size();
        }
    }

    static int byEnum() {
        return Adds.ONE.grow();
    }

    /** Is used by the initialiser of {@link Initialised} only. */
    interface OfInitialiser {
        List<String> LIST = new ArrayList<>();
    }

    /** Its initialiser adds to the list of the interface. */
    static final class Initialised {
        static int size = grow();

        private static int grow() {
            return add(OfInitialiser.LIST);
        }
    }

    static int byInitialiser() {
        int found = Initialised.size;
        race();
        return found;
    }

    /** Is used outside a check only. */
    interface Outside {
        List<String> LIST = new ArrayList<>();
    }

    static int outside() {
        return Outside.LIST.size();
    }
}
