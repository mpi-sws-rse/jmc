package org.mpi_sws.jmc.test.outside;

/** Static fields that a set-up and a check use, when the agent manages static initialization. */
public class OutsideManagedStaticsPrograms {

    /** Without a static initializer. */
    static class Plain {
        static int limit;
    }

    /** With one; it can be used outside a check only after a check. */
    static class Later {
        static int limit = 1;
    }

    /** Read only through an enum. */
    static class ByEnum {
        static int limit;
    }

    /** Written only by a class that is not instrumented. */
    static class ByOthers {
        static int limit;
    }

    /** Written by reflection. */
    static class Reflected {
        static int limit;
    }

    /** With a list that a set-up gets by reflection. */
    static class Listed {
        static java.util.List<String> all = new java.util.ArrayList<>();
    }

    /** With a field that nothing can write. */
    static class Fixed {
        static final Integer LIMIT = Integer.valueOf(3);
    }

    /** Set to the value it has anyway. */
    static class Counter {
        static int count;
        static Object last;
    }

    /** Gets no instrumentation but the calls for static initialization. */
    enum Mode {
        STRICT;

        int limit() {
            return ByEnum.limit;
        }
    }

    static void setByEnum() {
        ByEnum.limit = 5;
    }

    static int byEnum() {
        return Mode.STRICT.limit();
    }

    static int byOthers() {
        return ByOthers.limit;
    }

    static void setReflected() throws ReflectiveOperationException {
        Reflected.class.getDeclaredField("limit").setInt(null, 5);
    }

    static int reflected() {
        return Reflected.limit;
    }

    @SuppressWarnings("unchecked")
    static void addToTheListByReflection() throws ReflectiveOperationException {
        ((java.util.List<String>) Listed.class.getDeclaredField("all").get(null)).add("a");
    }

    static int listed() {
        return Listed.all.size();
    }

    static void failToSetFixed() throws ReflectiveOperationException {
        Fixed.class.getDeclaredField("LIMIT").set(null, 5);
    }

    static int fixed() {
        return Fixed.LIMIT;
    }

    static int readByReflection() {
        try {
            return ByEnum.class.getDeclaredField("limit").getInt(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void resetCounter(int count) {
        Counter.count = count;
        Counter.last = null;
    }

    static void count() {
        Counter.count++;
        Counter.last = Counter.count;
        if (Counter.count != 1) {
            throw new AssertionError("count " + Counter.count);
        }
    }

    static void setPlain() {
        Plain.limit = 5;
    }

    static int plain() {
        return Plain.limit;
    }

    static void setLater() {
        Later.limit = 5;
    }

    static int later() {
        return Later.limit;
    }
}
