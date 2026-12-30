package org.mpi_sws.jmc.test.statics;

import java.util.ArrayList;
import java.util.List;

/**
 * Programs with a class whose static initialiser reads a field of an interface. Each strategy has
 * classes of its own, in a subclass, since the JVM initialises them once.
 */
abstract class InterfaceReadByInitialiserPrograms {

    /** Returns the programs with the classes of the strategy. */
    static InterfaceReadByInitialiserPrograms of(String strategy) {
        switch (strategy) {
            case "random":
                return new UnderRandom();
            case "pct":
                return new UnderPct();
            case "trust":
                return new UnderTrust();
            default:
                throw new IllegalArgumentException(strategy);
        }
    }

    /** The interface whose list is copied. */
    abstract Class<?> lists();

    /** Adds to the list through a class that has copied the reference. Java gives 1. */
    abstract int addsThroughTheCopy();

    /** As {@link #addsThroughTheCopy}, through a class that has copied the copy. */
    abstract int addsThroughTheSecondCopy();

    /** The interface to whose list an initialiser adds. */
    abstract Class<?> filled();

    /** Returns the size that the initialiser has found after it added. Java gives 1. */
    abstract int addedByTheInitialiser();

    /** Adds one element and returns the size. */
    static int add(List<String> list) {
        list.add("a");
        return list.size();
    }

    /** An object with a field that two threads change. */
    static final class Cell {
        int value;
    }

    /** Has a thread and main add one to a new object: several executions up to equivalence. */
    static void race() {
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

    /** Uses no class with a static initialiser. Returns 1. */
    static int harmless() {
        race();
        return 1;
    }

    /** The classes for the strategy {@code random}. */
    static final class UnderRandom extends InterfaceReadByInitialiserPrograms {

        /** Its field holds a list that can change. */
        interface Lists {
            List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser copies the reference. */
        static final class Copy {
            static List<String> list = Lists.LIST;
        }

        /** Its initialiser copies the copy and names no interface. */
        static final class CopyOfCopy {
            static List<String> list = Copy.list;
        }

        @Override
        Class<?> lists() {
            return Lists.class;
        }

        @Override
        int addsThroughTheCopy() {
            int size = add(Copy.list);
            race();
            return size;
        }

        @Override
        int addsThroughTheSecondCopy() {
            int size = add(CopyOfCopy.list);
            race();
            return size;
        }

        /** Its field holds a list that can change. */
        interface Filled {
            List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser adds to the list of the interface and keeps the size. */
        static final class Size {
            static int size = add(Filled.LIST);
        }

        @Override
        Class<?> filled() {
            return Filled.class;
        }

        @Override
        int addedByTheInitialiser() {
            int size = Size.size;
            race();
            return size;
        }
    }

    /** The classes for the strategy {@code pct}. */
    static final class UnderPct extends InterfaceReadByInitialiserPrograms {

        /** Its field holds a list that can change. */
        interface Lists {
            List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser copies the reference. */
        static final class Copy {
            static List<String> list = Lists.LIST;
        }

        /** Its initialiser copies the copy and names no interface. */
        static final class CopyOfCopy {
            static List<String> list = Copy.list;
        }

        @Override
        Class<?> lists() {
            return Lists.class;
        }

        @Override
        int addsThroughTheCopy() {
            int size = add(Copy.list);
            race();
            return size;
        }

        @Override
        int addsThroughTheSecondCopy() {
            int size = add(CopyOfCopy.list);
            race();
            return size;
        }

        /** Its field holds a list that can change. */
        interface Filled {
            List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser adds to the list of the interface and keeps the size. */
        static final class Size {
            static int size = add(Filled.LIST);
        }

        @Override
        Class<?> filled() {
            return Filled.class;
        }

        @Override
        int addedByTheInitialiser() {
            int size = Size.size;
            race();
            return size;
        }
    }

    /** The classes for the strategy {@code trust}. */
    static final class UnderTrust extends InterfaceReadByInitialiserPrograms {

        /** Its field holds a list that can change. */
        interface Lists {
            List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser copies the reference. */
        static final class Copy {
            static List<String> list = Lists.LIST;
        }

        /** Its initialiser copies the copy and names no interface. */
        static final class CopyOfCopy {
            static List<String> list = Copy.list;
        }

        @Override
        Class<?> lists() {
            return Lists.class;
        }

        @Override
        int addsThroughTheCopy() {
            int size = add(Copy.list);
            race();
            return size;
        }

        @Override
        int addsThroughTheSecondCopy() {
            int size = add(CopyOfCopy.list);
            race();
            return size;
        }

        /** Its field holds a list that can change. */
        interface Filled {
            List<String> LIST = new ArrayList<>();
        }

        /** Its initialiser adds to the list of the interface and keeps the size. */
        static final class Size {
            static int size = add(Filled.LIST);
        }

        @Override
        Class<?> filled() {
            return Filled.class;
        }

        @Override
        int addedByTheInitialiser() {
            int size = Size.size;
            race();
            return size;
        }
    }

    /** Its field holds a list that can change. */
    interface HandedOn {
        List<String> LIST = new ArrayList<>();
    }

    /** Its own initialiser gives an empty list of lists. */
    static final class Store {
        static List<List<String>> all = new ArrayList<>();
    }

    /** Its initialiser puts the list of the interface into the one of {@link Store}. */
    static final class HandsOn {
        static {
            Store.all.add(HandedOn.LIST);
        }

        private HandsOn() {}

        static void use() {}
    }

    /** Adds to the list that the initialiser has put there. Java gives 1. */
    static int addsToHandedOn() {
        HandsOn.use();
        return add(Store.all.get(0));
    }

    /** Is used first by a program, then by an initialiser. */
    interface UsedBefore {
        List<String> LIST = new ArrayList<>();
    }

    /** Its initialiser adds to the list of the interface and keeps the size. */
    static final class InitialisedLater {
        static int size = add(UsedBefore.LIST);
    }

    /** Adds to the list itself. Java gives 1. */
    static int addsDirectly() {
        return add(UsedBefore.LIST);
    }

    /** Uses the class whose initialiser adds to the list. Java gives 1. */
    static int usesInitialisedLater() {
        return InitialisedLater.size;
    }
}
