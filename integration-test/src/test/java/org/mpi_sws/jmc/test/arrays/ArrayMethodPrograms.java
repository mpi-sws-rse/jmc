package org.mpi_sws.jmc.test.arrays;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import scala.jmctest.GenericArrays;

/** Calls of methods of the JDK that use the elements of an array of the program. */
class ArrayMethodPrograms {

    private ArrayMethodPrograms() {}

    static class Info {
        String[] lines;
    }

    static class OwnList extends ArrayList<String> {}

    /** As ThrowableInformation of log4j 1.2: shows the array first and lets the library fill it then. */
    private static String[] lines(Info info, String how) {
        if (info.lines != null) {
            return switch (how) {
                case "copyOf" -> Arrays.copyOf(info.lines, 1);
                case "ownToArray" -> {
                    String[] copy = new String[1];
                    System.arraycopy(info.lines, 0, copy, 0, 1);
                    yield copy;
                }
                default -> info.lines.clone();
            };
        }
        List<String> source = how.equals("ownToArray") ? new OwnList() : new ArrayList<>();
        source.add("a");
        info.lines = new String[1];
        switch (how) {
            case "arraycopy" -> System.arraycopy(new String[] {"a"}, 0, info.lines, 0, 1);
            case "fill" -> Arrays.fill(info.lines, "a");
            case "setAll" -> Arrays.setAll(info.lines, i -> "a" + i);
            case "ownToArray" -> ((OwnList) source).toArray(info.lines);
            default -> source.toArray(info.lines);
        }
        return info.lines;
    }

    static void published(String how) {
        Info info = new Info();
        Thread other = new Thread(() -> look(lines(info, how)));
        other.start();
        look(lines(info, how));
        try {
            other.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void look(String[] seen) {
        if (seen[0] == null) {
            throw new AssertionError("empty");
        }
    }

    /** Calls of methods that JMC does not know; the array is one that other code can have. */
    static void unknown(String how) {
        String[] words = {"b", "a"};
        byte[] bytes = {1, 2};
        switch (how) {
            case "asList" -> Arrays.asList(words);
            case "read" -> new java.io.ByteArrayInputStream(bytes);
            case "format" -> String.format("%s %s", (Object[]) words);
            case "reflection" -> java.lang.reflect.Array.get(words, 0);
            case "reference" -> {
                java.util.function.Function<String[], List<String>> f = Arrays::asList;
            }
            case "assigned" -> {
                String[][] kept = new String[1][];
                Arrays.asList(kept[0] = words);
            }
            case "deep" -> Arrays.deepToString(new String[][] {words});
            case "enum" -> Register.ONE.increment();
            case "handle" -> setByHandle();
            case "string reference" -> {
                java.util.function.Function<char[], String> f = String::new;
            }
            case "copy reference" -> {
                Copy c = System::arraycopy;
            }
            case "enum copy" -> Register.ONE.copy();
            case "enum text" -> Register.ONE.text();
            case "enum reference" -> Register.ONE.reference();
            case "enum alias" -> Register.ONE.alias();
            case "enum choice" -> Register.ONE.choice();
            case "scala last" -> GenericArrays.first(words);
            case "scala below one" -> GenericArrays.at(words, 0);
            case "scala below a long" -> GenericArrays.at(words, 0L);
            case "scala two" -> GenericArrays.any("a", words, "c");
            case "scala inherited" -> new OwnArrays().second(words);
            case "enum scala" -> Register.ONE.scala();
            case "enum initializer" -> Kept.X.name();
            case "enum constructor" -> Copied.X.name();
            case "choice" -> Arrays.asList(bytes[0] == 1 ? words : new String[] {"c"});
            default -> throw new IllegalArgumentException(how);
        }
    }

    /** The library gets the array once, before the only execution of a check that sees no conflict. */
    static class View {
        static final Integer[] CELL = {0};
        static final List<Integer> LIST = Arrays.asList(CELL);
    }

    static void view() {
        List<Integer> list = View.LIST;
        Thread other = new Thread(() -> list.set(0, 1));
        other.start();
        Integer seen = View.CELL[0];
        join(other);
    }

    static class OwnArrays extends GenericArrays {}

    interface Copy {
        void copy(Object from, int i, Object to, int j, int n);
    }

    /** The library gets the array in the initializer. */
    enum Kept {
        X;

        static final Integer[] CELL = {0};
        static final List<Integer> LIST = Arrays.asList(CELL);
    }

    /** The library copies the elements and forgets the array. */
    enum Copied {
        X("a", "b");

        final List<String> names;

        Copied(String... names) {
            this.names = List.of(names);
        }
    }

    enum Colour {
        RED,
        GREEN
    }

    /** Beside the enum: a use of an array in a field of the enum is refused. */
    static class Cells {
        static final int[] cell = new int[1];
    }

    enum Register {
        ONE;

        Object scala() {
            return GenericArrays.at(new String[] {"a"}, 0);
        }

        void copy() {
            System.arraycopy(new int[1], 0, Cells.cell, 0, 1);
        }

        String text() {
            char[] text = {'a'};
            return new String(text);
        }

        Object reference() {
            java.util.function.Function<String[], List<String>> f = Arrays::asList;
            return f;
        }

        void alias() {
            int[] a;
            if ((a = Cells.cell) != null) {
                a[0] = 1;
            }
        }

        List<String> choice() {
            String[] words = {"a", "b"};
            return Arrays.asList(words.length == 2 ? words : new String[] {"x"});
        }

        void increment() {
            Cells.cell[0]++;
        }

        /** Uses no array that another thread can have. */
        static Register named(String name) {
            for (Register r : values()) {
                if (r.name().equals(name)) {
                    return r;
                }
            }
            throw new IllegalArgumentException(String.format("%s of %s", name, "Register"));
        }
    }

    static void setByHandle() {
        VarHandle element = MethodHandles.arrayElementVarHandle(int[].class);
        element.setVolatile(new int[1], 0, 1);
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One array is equal to itself, whatever another thread does to it. */
    static void equalToItself() {
        int[] a = {0};
        Thread other = new Thread(() -> a[0] = 1);
        other.start();
        boolean equal = Arrays.equals(a, a);
        join(other);
        if (!equal) {
            throw new AssertionError("not equal");
        }
    }

    /** Sorting writes no element that stays the same. */
    static void sortsWhatIsSorted() {
        int[] a = {1, 2};
        Thread other = new Thread(() -> a[0] = 0);
        other.start();
        Arrays.sort(a);
        join(other);
        if (a[0] != 0) {
            throw new AssertionError("the write is lost");
        }
    }

    /** The other thread reads the first copied element and changes the second one before it is copied. */
    static void copyInSteps(Set<Integer> seen) {
        int[] a = {1, 1};
        int[] b = {0, 0};
        Thread other =
                new Thread(
                        () -> {
                            if (b[0] == 1) {
                                a[1] = 5;
                            }
                        });
        other.start();
        System.arraycopy(a, 0, b, 0, 2);
        join(other);
        seen.add(b[1]);
    }

    /** The arrays of these calls are made for the call. */
    static void known() {
        Arrays.asList("a", "b");
        List<String> none = List.of();
        Arrays.asList(none.isEmpty() ? new String[] {"c"} : new String[] {"d", "e"});
        Arrays.asList("a", none.isEmpty() ? "f" : "g");
        Arrays.asList(new String[0]);
        String.format(
                "%s %s",
                "a",
                1);
        List.of("a", "b").toArray(new String[0]);
        Arrays.asList((Object[]) new String[] {"a"});
        Register.named("ONE");
        Arrays.asList(Colour.values());
        Arrays.asList("a,b".split(","));
        GenericArrays.any("a", "b", "c");
        GenericArrays.first(new int[1]);
        new java.io.ByteArrayInputStream("a".getBytes());
        String.format("%s", Arrays.copyOf(new Object[] {"a"}, 1));
        new String(new byte[2]);
        char[] text = {'a'};
        new String(text);
        String.valueOf(new char[] {'a'});
    }

    /** What the calls return and leave in the arrays, by name. */
    static Map<String, String> results() {
        Map<String, String> r = new LinkedHashMap<>();
        {
            Object[] a = {"a", "b", "c"};
            String[] b = Arrays.copyOf(a, 2, String[].class);
            r.put("typed copyOf", Arrays.toString(b) + b.getClass());
            r.put("typed range", Arrays.toString(Arrays.copyOfRange(a, 1, 4, String[].class)));
        }
        {
            int[] a = {3, 1, 2};
            int[] b = a.clone();
            r.put("int clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("int copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("int range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("int sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("int sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("int arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, 7);
            r.put("int fill", Arrays.toString(a));
            Arrays.fill(a, 7);
            r.put("int filled", Arrays.toString(a));
        }
        {
            long[] a = {3, 1, 2};
            long[] b = a.clone();
            r.put("long clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("long copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("long range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("long sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("long sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("long arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, 7L);
            r.put("long fill", Arrays.toString(a));
            Arrays.fill(a, 7L);
            r.put("long filled", Arrays.toString(a));
        }
        {
            float[] a = {3, 1, 2};
            float[] b = a.clone();
            r.put("float clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("float copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("float range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("float sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("float sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("float arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, 7f);
            r.put("float fill", Arrays.toString(a));
            Arrays.fill(a, 7f);
            r.put("float filled", Arrays.toString(a));
        }
        {
            double[] a = {3, 1, 2};
            double[] b = a.clone();
            r.put("double clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("double copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("double range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("double sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("double sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("double arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, 7d);
            r.put("double fill", Arrays.toString(a));
            Arrays.fill(a, 7d);
            r.put("double filled", Arrays.toString(a));
        }
        {
            char[] a = {'c', 'a', 'b'};
            char[] b = a.clone();
            r.put("char clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("char copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("char range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("char sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("char sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("char arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, 'z');
            r.put("char fill", Arrays.toString(a));
            Arrays.fill(a, 'z');
            r.put("char filled", Arrays.toString(a));
        }
        {
            short[] a = {3, 1, 2};
            short[] b = a.clone();
            r.put("short clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("short copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("short range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("short sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("short sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("short arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, (short) 7);
            r.put("short fill", Arrays.toString(a));
            Arrays.fill(a, (short) 7);
            r.put("short filled", Arrays.toString(a));
        }
        {
            byte[] a = {3, 1, 2};
            byte[] b = a.clone();
            r.put("byte clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("byte copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("byte range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("byte sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("byte sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("byte arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, (byte) 7);
            r.put("byte fill", Arrays.toString(a));
            Arrays.fill(a, (byte) 7);
            r.put("byte filled", Arrays.toString(a));
        }
        {
            boolean[] a = {true, false, true};
            boolean[] b = a.clone();
            r.put("boolean clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("boolean copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("boolean range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("boolean arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, false);
            r.put("boolean fill", Arrays.toString(a));
            Arrays.fill(a, false);
            r.put("boolean filled", Arrays.toString(a));
        }
        {
            String[] a = {"c", "a", "b"};
            String[] b = a.clone();
            r.put("String clone", Arrays.toString(b) + (a != b) + Arrays.equals(a, b) + (Arrays.hashCode(a) == Arrays.hashCode(b)));
            r.put("String copyOf", Arrays.toString(Arrays.copyOf(a, 4)) + Arrays.toString(Arrays.copyOf(a, 2)));
            r.put("String range", Arrays.toString(Arrays.copyOfRange(a, 1, 5)));
            Arrays.sort(a, 0, 2);
            r.put("String sort", Arrays.toString(a));
            Arrays.sort(a);
            r.put("String sorted", Arrays.toString(a) + Arrays.equals(a, b));
            System.arraycopy(a, 0, a, 1, 2);
            r.put("String arraycopy", Arrays.toString(a));
            Arrays.fill(a, 1, 2, "z");
            r.put("String fill", Arrays.toString(a));
            Arrays.fill(a, "z");
            r.put("String filled", Arrays.toString(a));
        }
        String[] words = {"c", "a", "b"};
        Arrays.sort(words, Collections.reverseOrder());
        r.put("order", Arrays.toString(words));
        Arrays.sort(words, 1, 3, Comparator.naturalOrder());
        r.put("order of a part", Arrays.toString(words));
        int[] ints = new int[3];
        long[] longs = new long[3];
        double[] doubles = new double[3];
        String[] objects = new String[3];
        Arrays.setAll(ints, i -> 2 * i);
        Arrays.setAll(longs, i -> 3L * i);
        Arrays.setAll(doubles, i -> i / 2.0);
        Arrays.setAll(objects, i -> "s" + i);
        r.put("setAll", Arrays.toString(ints) + Arrays.toString(longs) + Arrays.toString(doubles));
        r.put("setAll of objects", objects[0] + " " + objects[2]);
        r.put("setAll store", thrown(() -> Arrays.setAll((Object[]) new String[1], i -> i)));
        r.put("setAll null", thrown(() -> Arrays.setAll(ints, null)));
        List<String> list = new ArrayList<>(List.of("x", "y"));
        String[] larger = {"1", "2", "3", "4"};
        r.put("toArray larger", (list.toArray(larger) == larger) + Arrays.toString(larger));
        r.put("toArray smaller", Arrays.toString(list.toArray(new String[0])));
        char[] chars = {'a', 'b', 'c', 'd'};
        "xyz".getChars(0, 2, chars, 1);
        new StringBuilder("uv").getChars(1, 2, chars, 0);
        r.put("chars", new String(chars) + String.valueOf(chars) + String.copyValueOf(chars));
        r.put("bytes", new String(new byte[] {65, 66}));
        int[] shifted = {1, 2, 3, 4};
        System.arraycopy(shifted, 0, shifted, 1, 3);
        System.arraycopy(new int[] {8, 9}, 0, shifted, 0, 0);
        r.put("shifted up", Arrays.toString(shifted));
        System.arraycopy(shifted, 1, shifted, 0, 3);
        r.put("shifted down", Arrays.toString(shifted));
        r.put("no array to copy", thrown(() -> System.arraycopy("a", 0, shifted, 0, 0)));
        r.put("other type", thrown(() -> System.arraycopy(new long[1], 0, shifted, 0, 1)));
        r.put("negative length", thrown(() -> System.arraycopy(shifted, 0, shifted, 0, -1)));
        r.put("too long", thrown(() -> System.arraycopy(shifted, 1, shifted, 0, Integer.MAX_VALUE)));
        double[] zeros = {0.0, -0.0, Double.NaN, -1};
        Arrays.sort(zeros);
        r.put("zeros", Arrays.toString(zeros) + Arrays.equals(zeros, zeros.clone()));
        r.put("lengths", "" + Arrays.equals(new int[1], new int[2]) + Arrays.equals(shifted, null));
        r.put("deep", Arrays.toString(new int[][] {{1}, {2}}.clone()[1]));
        r.put("bounds", thrown(() -> System.arraycopy(chars, 0, chars, 3, 2)));
        r.put("store", thrown(() -> System.arraycopy(new Object[] {1}, 0, new String[1], 0, 1)));
        r.put("toArray type", thrown(() -> list.toArray(new Integer[2])));
        r.put("fill range", thrown(() -> Arrays.fill(chars, 2, 1, 'q')));
        r.put("no array", thrown(() -> Arrays.sort((int[]) null)));
        r.put("no list", thrown(() -> list.toArray((String[]) null)));
        r.put("no text", Arrays.toString((int[]) null) + Arrays.equals((int[]) null, null));
        return r;
    }

    private static String thrown(Runnable call) {
        try {
            call.run();
            return "nothing";
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName();
        }
    }
}
