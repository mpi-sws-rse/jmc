package org.mpi_sws.jmc.test.statics;

import java.lang.reflect.Field;

/**
 * Programs for {@link ReflectionTest}, which use classes by {@code Class.forName} and by {@link
 * Field}. This class has no static field.
 */
final class ReflectionPrograms {

    private ReflectionPrograms() {}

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

    /** Its initialiser leaves a note. */
    static final class Named {
        static int x = initial();

        private Named() {}

        private static int initial() {
            InitialiserLog.note("initialiser");
            return 3;
        }
    }

    /** How a program looks up {@link Named}. */
    private interface Lookup {
        Class<?> find(String name) throws ClassNotFoundException;
    }

    /** Looks the class up by its name only. */
    static void forName() {
        lookUpAndRead(name -> Class.forName(name));
    }

    /** Looks the class up with a loader, and asks for its initialisation or not. */
    static void forNameWithLoader(boolean initialise) {
        ClassLoader loader = ReflectionPrograms.class.getClassLoader();
        lookUpAndRead(name -> Class.forName(name, initialise, loader));
    }

    /** Notes the end of the lookup, and then the static field, which it reads and changes. */
    private static void lookUpAndRead(Lookup lookup) {
        InitialiserLog.note("before");
        try {
            if (lookup.find(Named.class.getName()) != Named.class) {
                throw new AssertionError("another class");
            }
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
        InitialiserLog.note("found");
        InitialiserLog.note("x is " + Named.x);
        Named.x = 8;
        race();
    }

    /** Static fields of several types, and one that no program writes. */
    static final class Statics {
        static Object object = "initial";
        static int number = 5;
        static long wide = 0x0123456789ABCDEFL;
        static double real = 2.5;
        static boolean flag = true;
        static int other = initialOther();

        private Statics() {}

        private static int initialOther() {
            return 6;
        }
    }

    /** Has a static final field that is no constant. */
    static final class Fixed {
        static final Object FIXED = new Object();

        private Fixed() {}
    }

    /** Instance fields of several types. */
    static final class Instance {
        Object object = "initial";
        int number = 5;
        long wide = 0x0123456789ABCDEFL;
        double real = 2.5;
        boolean flag = true;
    }

    private static Field field(Class<?> type, String name) {
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads a field by the method for its type. */
    private static Object read(Class<?> type, Object object, String name) {
        Field field = field(type, name);
        try {
            switch (name) {
                case "number":
                    return field.getInt(object);
                case "wide":
                    return field.getLong(object);
                case "real":
                    return field.getDouble(object);
                case "flag":
                    return field.getBoolean(object);
                default:
                    return field.get(object);
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Writes a new value to a field by the method for its type. */
    private static void write(Class<?> type, Object object, String name) {
        Field field = field(type, name);
        try {
            switch (name) {
                case "number":
                    field.setInt(object, 9);
                    break;
                case "wide":
                    field.setLong(object, 0x7EDCBA9876543210L);
                    break;
                case "real":
                    field.setDouble(object, -0.125);
                    break;
                case "flag":
                    field.setBoolean(object, false);
                    break;
                default:
                    field.set(object, "written");
                    break;
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Reads a static field directly. */
    private static Object direct(String name) {
        switch (name) {
            case "number":
                return Statics.number;
            case "wide":
                return Statics.wide;
            case "real":
                return Statics.real;
            case "flag":
                return Statics.flag;
            default:
                return Statics.object;
        }
    }

    /** Returns a static field as reflection, the first use of its class, finds it; changes it. */
    static Object readsFirst(String name) {
        Object found = read(Statics.class, null, name);
        write(Statics.class, null, name);
        race();
        return found;
    }

    /** As {@link #readsFirst}, by the method that returns an object for every type. */
    static Object readsBoxedFirst() {
        try {
            Object found = field(Statics.class, "number").get(null);
            Statics.number = 9;
            race();
            return found;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a static field by reflection, the first use of its class.
     *
     * @return the field as a direct read finds it, and a field that is not written
     */
    static String writesFirst(String name) {
        write(Statics.class, null, name);
        String found = direct(name) + " " + Statics.other;
        Statics.other = 7;
        race();
        return found;
    }

    /** Reads, writes and reads directly each instance field of a new object. */
    static String instanceFields() {
        Instance object = new Instance();
        String found = "";
        for (String name : new String[] {"object", "number", "wide", "real", "flag"}) {
            found += read(Instance.class, object, name) + " ";
            write(Instance.class, object, name);
        }
        race();
        return found
                + object.object
                + " "
                + object.number
                + " "
                + object.wide
                + " "
                + object.real
                + " "
                + object.flag;
    }

    /** Its initialiser leaves a note, and it has an instance field. */
    static final class Untouched {
        static int x = initial();
        int number = 1;

        private Untouched() {}

        private static int initial() {
            InitialiserLog.note("initialiser");
            return 3;
        }
    }

    /** Reads and writes an instance field without an object, which fails; notes each failure. */
    static void instanceFieldWithoutObject() {
        Field field = field(Untouched.class, "number");
        try {
            field.getInt(null);
        } catch (NullPointerException e) {
            InitialiserLog.note("read fails");
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        try {
            field.setInt(null, 2);
        } catch (NullPointerException e) {
            InitialiserLog.note("write fails");
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        InitialiserLog.note("x is " + Untouched.x);
        race();
    }

    /** Writes a static final field by reflection, and returns what comes of it. */
    static String writesFinal() {
        Object before = Fixed.FIXED;
        String outcome;
        try {
            field(Fixed.class, "FIXED").set(null, "written");
            outcome = "no exception";
        } catch (IllegalAccessException e) {
            outcome = "IllegalAccessException";
        }
        return outcome + (Fixed.FIXED == before ? ", same object" : ", other object");
    }

    /** Its initialiser leaves a note, and it has a static final field that is no constant. */
    static final class NotedFixed {
        static final Object FIXED = initial();

        private NotedFixed() {}

        private static Object initial() {
            InitialiserLog.note("initialiser");
            return "initial";
        }
    }

    /** Fails to write a static final field by reflection, the first use of its class. */
    static void writesFinalFirst() {
        InitialiserLog.note("before");
        try {
            field(NotedFixed.class, "FIXED").set(null, "written");
        } catch (IllegalAccessException e) {
            InitialiserLog.note("write fails");
        }
        InitialiserLog.note("found " + NotedFixed.FIXED);
        race();
    }

    /** Fields for the question which of them are set again. */
    static final class Mixed {
        static final int CONSTANT = 3;
        static final Object FIXED = new Object();
        static int assigned = 4;
        static int unassigned;
        int instance;
    }

    /** An interface with a field that is no constant. */
    interface WithField {
        Object FIELD = new Object();
    }
}
