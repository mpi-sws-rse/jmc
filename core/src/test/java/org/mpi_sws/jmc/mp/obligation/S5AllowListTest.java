package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mpi_sws.jmc.mp.obligation.S5AllowListTest.Tools.clock;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What a transition may call of the JDK: S5-TESTS.md 16 (AL1 to AL3). Each program is a class of its own, because the
 * code of a machine is looked at as a whole.
 */
@SuppressWarnings({"deprecation", "removal", "unused", "StringEquality"})
class S5AllowListTest {

    private record Row(String what, StateMachine machine) {}

    private static void refused(List<Row> rows) {
        List<String> wrong = new ArrayList<>();
        for (Row row : rows) {
            Map<String, Integer> n = new TreeMap<>();
            for (int i = 0; i < 40; i++) {
                Report r = S5ScanTest.run(row.machine(), 1);
                n.merge(r.answer().name() + (r.executions() == 0 ? "" : " after runs"), 1, Integer::sum);
            }
            if (!n.equals(Map.of("UNSUPPORTED", 40))) {
                wrong.add(row.what() + " " + n);
                System.out.println("S5 HOLE " + row.what() + " runs=40: " + n);
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void al1_identity() {
        refused(List.of(
                new Row("hashCode of an Object", new P000()),
                new Row("toString of an Object", new P001()),
                new Row("hashCode of an own class", new P002()),
                new Row("toString of an own class", new P003()),
                new Row("super.hashCode", new P004()),
                new Row("Objects.hashCode", new P005()),
                new Row("String.valueOf", new P006()),
                new Row("concatenation", new P007()),
                new Row("StringBuilder.append", new P008()),
                new Row("toString of a list", new P009()),
                new Row("hashCode of a list", new P010()),
                new Row("Arrays.hashCode", new P011()),
                new Row("hashCode of a record", new P012()),
                new Row("toString of a record", new P013()),
                new Row("hashCode of an enum", new P014()),
                new Row("hashCode of a Class", new P015()),
                new Row("hashCode of an array", new P016()),
                new Row("hashCode of a lambda", new P017())));
    }

    @Test
    void al1_orderOfHashedCollections() {
        refused(List.of(
                new Row("HashSet of own objects", new P018()),
                new Row("HashMap with own keys", new P019()),
                new Row("HashSet of enum constants", new P020()),
                new Row("HashSet of classes", new P021()),
                new Row("Set.of", new P022()),
                new Row("Map.of", new P023()),
                new Row("Collectors.toSet", new P024())));
    }

    @Test
    void al1_settings() {
        refused(List.of(
                new Row("String.format", new P025()),
                new Row("toUpperCase", new P026()),
                new Row("Locale.getDefault", new P027()),
                new Row("ZoneId.systemDefault", new P028()),
                new Row("TimeZone.getDefault", new P029()),
                new Row("getBytes", new P030()),
                new Row("new String of bytes", new P031()),
                new Row("Charset.defaultCharset", new P032()),
                new Row("System.getProperty", new P033()),
                new Row("System.getProperties", new P034()),
                new Row("System.getenv", new P035()),
                new Row("System.lineSeparator", new P036()),
                new Row("String.format with %n", new P037()),
                new Row("Integer.getInteger", new P038()),
                new Row("Boolean.getBoolean", new P039()),
                new Row("Long.getLong", new P040())));
    }

    @Test
    void al1_theProcess() {
        refused(List.of(
                new Row("availableProcessors", new P041()),
                new Row("maxMemory", new P042()),
                new Row("name of the thread", new P043()),
                new Row("hash of the thread", new P044()),
                new Row("stack trace", new P045()),
                new Row("file", new P046()),
                new Row("Files", new P047()),
                new Row("WeakReference", new P048()),
                new Row("WeakHashMap", new P049()),
                new Row("System.gc", new P050()),
                new Row("System.in", new P051()),
                new Row("ThreadLocal", new P052()),
                new Row("Thread.sleep", new P053())));
    }

    @Test
    void al2_order() {
        refused(List.of(
                new Row("List.sort with a lambda", new P054()),
                new Row("List.sort with a method reference", new P055()),
                new Row("Collections.sort with an object", new P056()),
                new Row("Arrays.sort", new P057()),
                new Row("compareTo by Collections.sort", new P058()),
                new Row("compareTo by TreeMap", new P059()),
                new Row("compareTo by TreeSet", new P060()),
                new Row("compareTo by PriorityQueue", new P061()),
                new Row("compareTo by Collections.max", new P062()),
                new Row("Comparator.comparing", new P063()),
                new Row("Stream.sorted", new P064())));
    }

    @Test
    void al2_equalsHashToString() {
        refused(List.of(
                new Row("equals by contains", new P065()),
                new Row("equals by indexOf", new P066()),
                new Row("equals by Objects.equals", new P067()),
                new Row("equals by equals of a list", new P068()),
                new Row("equals of a record", new P069()),
                new Row("equals by Object", new P070()),
                new Row("hashCode by HashMap", new P071()),
                new Row("hashCode by Objects.hash", new P072()),
                new Row("hashCode of a record", new P073()),
                new Row("hashCode by Object", new P074()),
                new Row("toString by String.valueOf", new P075()),
                new Row("toString by StringBuilder", new P076()),
                new Row("toString by concatenation", new P077()),
                new Row("toString by a record", new P078()),
                new Row("toString by a list", new P079()),
                new Row("toString by Objects.toString", new P080()),
                new Row("CharSequence by String.join", new P081()),
                new Row("CharSequence by contentEquals", new P082())));
    }

    @Test
    void al2_functions() {
        refused(List.of(
                new Row("computeIfAbsent", new P083()),
                new Row("merge", new P084()),
                new Row("Optional.map", new P085()),
                new Row("Optional.orElseGet", new P086()),
                new Row("Stream.map", new P087()),
                new Row("IntStream.map", new P088()),
                new Row("forEach", new P089()),
                new Row("replaceAll", new P090()),
                new Row("removeIf", new P091()),
                new Row("Map.forEach", new P092()),
                new Row("Arrays.setAll", new P093()),
                new Row("Integer.getInteger by Supplier", new P094()),
                new Row("Function.andThen", new P095()),
                new Row("Objects.requireNonNullElseGet", new P096()),
                new Row("AtomicInteger.updateAndGet", new P097()),
                new Row("String.transform", new P098())));
    }

    @Test
    void al2_ownObjects() {
        refused(List.of(
                new Row("Iterable", new P099()),
                new Row("Iterable.forEach", new P100()),
                new Row("AbstractList", new P101()),
                new Row("AbstractList in new ArrayList", new P102()),
                new Row("own list by Collections.unmodifiableList", new P103()),
                new Row("close", new P104()),
                new Row("getMessage by toString", new P105()),
                new Row("subclass of HashMap", new P106()),
                new Row("subclass of a Number", new P107()),
                new Row("static initialiser", new P108()),
                new Row("interface with a constant", new P109())));
    }

    @Test
    void al3_strings() {
        for (Row row : List.of(
                new Row("switch over a string", new P110()),
                new Row("hashCode of a string", new P111()))) {
            Report r = S5ScanTest.run(row.machine(), 1);
            assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), row.what() + ": " + r);
        }
    }

    /** Not a requirement: the texts for the users' guide. A right program never fails. */
    @Test
    void al3_measured() {
        for (Row row : List.of(
                new Row("record, components", new P112()),
                new Row("record, equals", new P113()),
                new Row("record, hashCode", new P114()),
                new Row("record, toString", new P115()),
                new Row("for over List.of", new P116()),
                new Row("for over an array", new P117()),
                new Row("ArrayList", new P118()),
                new Row("ArrayList of a list", new P119()),
                new Row("List.copyOf", new P120()),
                new Row("addAll", new P121()),
                new Row("Collections.sort", new P122()),
                new Row("List.contains", new P123()),
                new Row("toString of a list", new P124()),
                new Row("LinkedHashMap, iteration", new P125()),
                new Row("catch of Exception", new P126()),
                new Row("catch of Throwable", new P127()),
                new Row("message of an exception", new P128()),
                new Row("toString of a state", new P129()),
                new Row("hashCode of a state", new P130()),
                new Row("new Random(42)", new P131()),
                new Row("Arrays.asList", new P132()),
                new Row("LinkedList", new P133()),
                new Row("ArrayDeque", new P134()),
                new Row("HashMap with string keys, get", new P135()),
                new Row("HashMap with string keys, iteration", new P136()),
                new Row("TreeMap with string keys", new P137()),
                new Row("Map.of, get", new P138()),
                new Row("Set.of, contains", new P139()),
                new Row("stream", new P140()),
                new Row("String.format", new P141()),
                new Row("\"\" + int", new P142()),
                new Row("StringBuilder", new P143()),
                new Row("substring and parseInt", new P144()),
                new Row("boxing", new P145()),
                new Row("Math.max", new P146()),
                new Row("Math.floorMod", new P147()),
                new Row("switch over an enum", new P148()),
                new Row("ordinal and name of an enum", new P149()),
                new Row("values of an enum", new P150()),
                new Row("valueOf of an enum", new P151()),
                new Row("EnumMap", new P152()),
                new Row("Optional", new P153()),
                new Row("Objects.equals", new P154()),
                new Row("Objects.requireNonNull", new P155()),
                new Row("exception", new P156()),
                new Row("assert", new P157()),
                new Row("interned string", new P158()),
                new Row("text block", new P159()),
                new Row("BigInteger", new P160()),
                new Row("instanceof and cast", new P161()),
                new Row("lambda of the machine", new P162()),
                new Row("Arrays.fill and copyOf", new P163()),
                new Row("BitSet", new P164()),
                new Row("assertion of the API", new P165()))) {
            Report r = S5ScanTest.run(row.machine(), 1);
            String text = r.toString();
            System.out.println("S5 GUIDE " + row.what() + ": " + r.answer().name()
                    + (r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS ? "" : " | " + text.replaceAll("\\R", " ")));
            assertNotEquals(Answer.FAILED, r.answer(), row.what() + ": " + r);
            assertNotEquals(Answer.INTERNAL_ERROR, r.answer(), row.what() + ": " + r);
        }
    }

    /** What the programs use. */
    static final class Tools {
        static int clock() {
            return (int) (System.nanoTime() >>> 4) & 1;
        }

        static int compare(Integer a, Integer b) {
            return clock() == 0 ? -1 : 1;
        }
    }

    private static final class Bare {}

    private static final class CallsSuper {
        @Override
        public int hashCode() {
            return super.hashCode() + 1;
        }
    }

    private record Pair(Object first, int second) {}

    private record Point(int x, int y) {}

    private enum Side { LEFT, RIGHT }

    private static final class Order implements java.util.Comparator<Integer> {
        @Override
        public int compare(Integer a, Integer b) {
            return Tools.compare(a, b);
        }
    }

    /** Each method that the JDK calls on an object reads the clock. */
    private static final class Late implements Comparable<Late> {
        final int n;

        Late(int n) {
            this.n = n;
        }

        @Override
        public int compareTo(Late other) {
            return clock() == 0 ? -1 : 1;
        }

        @Override
        public boolean equals(Object other) {
            return clock() == 0;
        }

        @Override
        public int hashCode() {
            return clock();
        }

        @Override
        public String toString() {
            return clock() == 0 ? "a" : "bc";
        }
    }

    private static final class Chars implements CharSequence {
        @Override
        public int length() {
            return clock() + 1;
        }

        @Override
        public char charAt(int index) {
            return 'a';
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return this;
        }

        @Override
        public String toString() {
            return clock() == 0 ? "a" : "bc";
        }
    }

    private static final class Numbers implements Iterable<Integer> {
        @Override
        public Iterator<Integer> iterator() {
            return List.of(clock()).iterator();
        }
    }

    private static final class Late1 extends java.util.AbstractList<Integer> {
        @Override
        public Integer get(int index) {
            return clock();
        }

        @Override
        public int size() {
            return 1;
        }
    }

    private record Closes(int[] n) implements AutoCloseable {
        @Override
        public void close() {
            n[0] = clock();
        }
    }

    private static final class Fails extends RuntimeException {
        private static final long serialVersionUID = 1L;

        @Override
        public String getMessage() {
            return clock() == 0 ? "a" : "bc";
        }
    }

    private static final class Table extends HashMap<String, Integer> {
        private static final long serialVersionUID = 1L;

        @Override
        public Integer getOrDefault(Object key, Integer other) {
            return clock();
        }
    }

    private static final class Own extends Number {
        private static final long serialVersionUID = 1L;

        @Override
        public int intValue() {
            return clock();
        }

        @Override
        public long longValue() {
            return clock();
        }

        @Override
        public float floatValue() {
            return clock();
        }

        @Override
        public double doubleValue() {
            return clock();
        }
    }

    private static final class Begins {
        static final int N = clock();
    }

    private interface WithConstant {
        int N = clock();

        default int m() {
            return N;
        }
    }

    private static final class BeginsHere implements WithConstant {}

    private static final class Finalized {
        static int count;

        @Override
        protected void finalize() {
            count++;
        }
    }

    private static final class P000 extends S5Loop {
        P000() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Object().hashCode();
        }
    }

    private static final class P001 extends S5Loop {
        P001() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Object().toString().hashCode();
        }
    }

    private static final class P002 extends S5Loop {
        P002() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Bare().hashCode();
        }
    }

    private static final class P003 extends S5Loop {
        P003() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Bare().toString().hashCode();
        }
    }

    private static final class P004 extends S5Loop {
        P004() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new CallsSuper().hashCode();
        }
    }

    private static final class P005 extends S5Loop {
        P005() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Objects.hashCode(new Bare());
        }
    }

    private static final class P006 extends S5Loop {
        P006() {
            super("wrong");
        }

        @Override
        protected int number() {
            return String.valueOf(new Bare()).hashCode();
        }
    }

    private static final class P007 extends S5Loop {
        P007() {
            super("wrong");
        }

        @Override
        protected int number() {
            return ("" + new Bare()).hashCode();
        }
    }

    private static final class P008 extends S5Loop {
        P008() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new StringBuilder().append(new Bare()).toString().hashCode();
        }
    }

    private static final class P009 extends S5Loop {
        P009() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(new Bare()).toString().hashCode();
        }
    }

    private static final class P010 extends S5Loop {
        P010() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(new Bare()).hashCode();
        }
    }

    private static final class P011 extends S5Loop {
        P011() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Arrays.hashCode(new Object[] {new Bare()});
        }
    }

    private static final class P012 extends S5Loop {
        P012() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Pair(new Bare(), 1).hashCode();
        }
    }

    private static final class P013 extends S5Loop {
        P013() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Pair(new Bare(), 1).toString().hashCode();
        }
    }

    private static final class P014 extends S5Loop {
        P014() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Side.LEFT.hashCode() >>> 3;
        }
    }

    private static final class P015 extends S5Loop {
        P015() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Bare.class.hashCode();
        }
    }

    private static final class P016 extends S5Loop {
        P016() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new int[1].hashCode();
        }
    }

    private static final class P017 extends S5Loop {
        P017() {
            super("wrong");
        }

        @Override
        protected int number() {
            Runnable r = () -> { };
            return r.hashCode();
        }
    }

    private static final class P018 extends S5Loop {
        P018() {
            super("wrong");
        }

        @Override
        protected int number() {
            Bare[] b = {new Bare(), new Bare()};
            return new HashSet<>(Arrays.asList(b)).iterator().next() == b[0] ? 1 : 0;
        }
    }

    private static final class P019 extends S5Loop {
        P019() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<Bare, Integer> m = new HashMap<>();
            m.put(new Bare(), 0);
            m.put(new Bare(), 1);
            return m.values().iterator().next();
        }
    }

    private static final class P020 extends S5Loop {
        P020() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new HashSet<>(List.of(Side.LEFT, Side.RIGHT)).iterator().next().ordinal();
        }
    }

    private static final class P021 extends S5Loop {
        P021() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new HashSet<Class<?>>(List.of(Bare.class, Pair.class)).iterator().next() == Bare.class ? 1 : 0;
        }
    }

    private static final class P022 extends S5Loop {
        P022() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Set.of(1, 2).iterator().next();
        }
    }

    private static final class P023 extends S5Loop {
        P023() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Map.of(1, 1, 2, 2).keySet().iterator().next();
        }
    }

    private static final class P024 extends S5Loop {
        P024() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(new Bare(), new Bare()).stream().collect(java.util.stream.Collectors.toSet())
                    .toString().hashCode();
        }
    }

    private static final class P025 extends S5Loop {
        P025() {
            super("wrong");
        }

        @Override
        protected int number() {
            return String.format("%,d", 1000).length();
        }
    }

    private static final class P026 extends S5Loop {
        P026() {
            super("wrong");
        }

        @Override
        protected int number() {
            return "i".toUpperCase().length();
        }
    }

    private static final class P027 extends S5Loop {
        P027() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Locale.getDefault().hashCode();
        }
    }

    private static final class P028 extends S5Loop {
        P028() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.time.ZoneId.systemDefault().hashCode();
        }
    }

    private static final class P029 extends S5Loop {
        P029() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.TimeZone.getDefault().getRawOffset();
        }
    }

    private static final class P030 extends S5Loop {
        P030() {
            super("wrong");
        }

        @Override
        protected int number() {
            return "\u00e4".getBytes().length;
        }
    }

    private static final class P031 extends S5Loop {
        P031() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new String(new byte[] {-28}).length();
        }
    }

    private static final class P032 extends S5Loop {
        P032() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.nio.charset.Charset.defaultCharset().hashCode();
        }
    }

    private static final class P033 extends S5Loop {
        P033() {
            super("wrong");
        }

        @Override
        protected int number() {
            return System.getProperty("user.dir").length();
        }
    }

    private static final class P034 extends S5Loop {
        P034() {
            super("wrong");
        }

        @Override
        protected int number() {
            return System.getProperties().size();
        }
    }

    private static final class P035 extends S5Loop {
        P035() {
            super("wrong");
        }

        @Override
        protected int number() {
            return System.getenv().size();
        }
    }

    private static final class P036 extends S5Loop {
        P036() {
            super("wrong");
        }

        @Override
        protected int number() {
            return System.lineSeparator().length();
        }
    }

    private static final class P037 extends S5Loop {
        P037() {
            super("wrong");
        }

        @Override
        protected int number() {
            return "%n".formatted().length();
        }
    }

    private static final class P038 extends S5Loop {
        P038() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Integer.getInteger("s5", 0);
        }
    }

    private static final class P039 extends S5Loop {
        P039() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Boolean.getBoolean("s5") ? 1 : 0;
        }
    }

    private static final class P040 extends S5Loop {
        P040() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Long.getLong("s5", 0L).intValue();
        }
    }

    private static final class P041 extends S5Loop {
        P041() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Runtime.getRuntime().availableProcessors();
        }
    }

    private static final class P042 extends S5Loop {
        P042() {
            super("wrong");
        }

        @Override
        protected int number() {
            return (int) Runtime.getRuntime().maxMemory();
        }
    }

    private static final class P043 extends S5Loop {
        P043() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Thread.currentThread().getName().hashCode();
        }
    }

    private static final class P044 extends S5Loop {
        P044() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Thread.currentThread().hashCode();
        }
    }

    private static final class P045 extends S5Loop {
        P045() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Throwable().getStackTrace().length;
        }
    }

    private static final class P046 extends S5Loop {
        P046() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.io.File("s5").exists() ? 1 : 0;
        }
    }

    private static final class P047 extends S5Loop {
        P047() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.nio.file.Files.exists(java.nio.file.Path.of("s5")) ? 1 : 0;
        }
    }

    private static final class P048 extends S5Loop {
        P048() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.lang.ref.WeakReference<>(new Bare()).get() == null ? 1 : 0;
        }
    }

    private static final class P049 extends S5Loop {
        P049() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.WeakHashMap<>(Map.of(new Bare(), 1)).size();
        }
    }

    private static final class P050 extends S5Loop {
        P050() {
            super("wrong");
        }

        @Override
        protected int number() {
            System.gc();
            return 0;
        }
    }

    private static final class P051 extends S5Loop {
        P051() {
            super("wrong");
        }

        @Override
        protected int number() {
            return System.in.hashCode();
        }
    }

    private static final class P052 extends S5Loop {
        P052() {
            super("wrong");
        }

        @Override
        protected int number() {
            return ThreadLocal.withInitial(() -> 1).get();
        }
    }

    private static final class P053 extends S5Loop {
        P053() {
            super("wrong");
        }

        @Override
        protected int number() {
            try {
                Thread.sleep(0);
            } catch (InterruptedException e) {
                return 1;
            }
            return 0;
        }
    }

    private static final class P054 extends S5Loop {
        P054() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>(List.of(0, 1));
            l.sort((a, b) -> clock());
            return l.get(0);
        }
    }

    private static final class P055 extends S5Loop {
        P055() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>(List.of(0, 1));
            l.sort(Tools::compare);
            return l.get(0);
        }
    }

    private static final class P056 extends S5Loop {
        P056() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>(List.of(0, 1));
            java.util.Collections.sort(l, new Order());
            return l.get(0);
        }
    }

    private static final class P057 extends S5Loop {
        P057() {
            super("wrong");
        }

        @Override
        protected int number() {
            Integer[] l = {0, 1};
            Arrays.sort(l, new Order());
            return l[0];
        }
    }

    private static final class P058 extends S5Loop {
        P058() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Late> l = new ArrayList<>(List.of(new Late(0), new Late(1)));
            java.util.Collections.sort(l);
            return l.get(0).n;
        }
    }

    private static final class P059 extends S5Loop {
        P059() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<Late, Integer> m = new java.util.TreeMap<>();
            m.put(new Late(0), 0);
            m.put(new Late(1), 1);
            return m.values().iterator().next();
        }
    }

    private static final class P060 extends S5Loop {
        P060() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.TreeSet<>(List.of(new Late(0), new Late(1))).first().n;
        }
    }

    private static final class P061 extends S5Loop {
        P061() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.PriorityQueue<>(List.of(new Late(0), new Late(1))).peek().n;
        }
    }

    private static final class P062 extends S5Loop {
        P062() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Collections.max(List.of(new Late(0), new Late(1))).n;
        }
    }

    private static final class P063 extends S5Loop {
        P063() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>(List.of(0, 1));
            l.sort(java.util.Comparator.comparing(x -> clock()));
            return l.get(0);
        }
    }

    private static final class P064 extends S5Loop {
        P064() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(new Late(0), new Late(1)).stream().sorted().findFirst().get().n;
        }
    }

    private static final class P065 extends S5Loop {
        P065() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(new Late(0)).contains(new Late(1)) ? 1 : 0;
        }
    }

    private static final class P066 extends S5Loop {
        P066() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Arrays.asList(new Late(0)).indexOf(new Late(1));
        }
    }

    private static final class P067 extends S5Loop {
        P067() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Objects.equals(new Late(0), new Late(1)) ? 1 : 0;
        }
    }

    private static final class P068 extends S5Loop {
        P068() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(new Late(0)).equals(List.of(new Late(1))) ? 1 : 0;
        }
    }

    private static final class P069 extends S5Loop {
        P069() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Pair(new Late(0), 1).equals(new Pair(new Late(1), 1)) ? 1 : 0;
        }
    }

    private static final class P070 extends S5Loop {
        P070() {
            super("wrong");
        }

        @Override
        protected int number() {
            Object o = new Late(0);
            return o.equals("") ? 1 : 0;
        }
    }

    private static final class P071 extends S5Loop {
        P071() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<Late, Integer> m = new HashMap<>();
            m.put(new Late(0), 0);
            return m.containsKey(new Late(0)) ? 1 : 0;
        }
    }

    private static final class P072 extends S5Loop {
        P072() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Objects.hash(new Late(0));
        }
    }

    private static final class P073 extends S5Loop {
        P073() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Pair(new Late(0), 1).hashCode();
        }
    }

    private static final class P074 extends S5Loop {
        P074() {
            super("wrong");
        }

        @Override
        protected int number() {
            Object o = new Late(0);
            return o.hashCode();
        }
    }

    private static final class P075 extends S5Loop {
        P075() {
            super("wrong");
        }

        @Override
        protected int number() {
            return String.valueOf(new Late(0)).length();
        }
    }

    private static final class P076 extends S5Loop {
        P076() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new StringBuilder().append(new Late(0)).length();
        }
    }

    private static final class P077 extends S5Loop {
        P077() {
            super("wrong");
        }

        @Override
        protected int number() {
            return ("" + new Late(0)).length();
        }
    }

    private static final class P078 extends S5Loop {
        P078() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Pair(new Late(0), 1).toString().length();
        }
    }

    private static final class P079 extends S5Loop {
        P079() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(new Late(0)).toString().length();
        }
    }

    private static final class P080 extends S5Loop {
        P080() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Objects.toString(new Late(0)).length();
        }
    }

    private static final class P081 extends S5Loop {
        P081() {
            super("wrong");
        }

        @Override
        protected int number() {
            return String.join("", new Chars()).length();
        }
    }

    private static final class P082 extends S5Loop {
        P082() {
            super("wrong");
        }

        @Override
        protected int number() {
            return "a".contentEquals(new Chars()) ? 1 : 0;
        }
    }

    private static final class P083 extends S5Loop {
        P083() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new HashMap<String, Integer>().computeIfAbsent("a", k -> clock());
        }
    }

    private static final class P084 extends S5Loop {
        P084() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<String, Integer> m = new HashMap<>(Map.of("a", 1));
            return m.merge("a", 1, (a, b) -> clock());
        }
    }

    private static final class P085 extends S5Loop {
        P085() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Optional.of(1).map(x -> clock()).get();
        }
    }

    private static final class P086 extends S5Loop {
        P086() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Optional.<Integer>empty().orElseGet(() -> clock());
        }
    }

    private static final class P087 extends S5Loop {
        P087() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(1).stream().map(x -> clock()).findFirst().get();
        }
    }

    private static final class P088 extends S5Loop {
        P088() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.stream.IntStream.of(1).map(x -> clock()).sum();
        }
    }

    private static final class P089 extends S5Loop {
        P089() {
            super("wrong");
        }

        @Override
        protected int number() {
            int[] n = new int[1];
            List.of(1).forEach(x -> n[0] = clock());
            return n[0];
        }
    }

    private static final class P090 extends S5Loop {
        P090() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>(List.of(0));
            l.replaceAll(x -> clock());
            return l.get(0);
        }
    }

    private static final class P091 extends S5Loop {
        P091() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>(List.of(0));
            l.removeIf(x -> clock() == 1);
            return l.size();
        }
    }

    private static final class P092 extends S5Loop {
        P092() {
            super("wrong");
        }

        @Override
        protected int number() {
            int[] n = new int[1];
            Map.of(1, 1).forEach((k, v) -> n[0] = clock());
            return n[0];
        }
    }

    private static final class P093 extends S5Loop {
        P093() {
            super("wrong");
        }

        @Override
        protected int number() {
            int[] n = new int[1];
            Arrays.setAll(n, i -> clock());
            return n[0];
        }
    }

    private static final class P094 extends S5Loop {
        P094() {
            super("wrong");
        }

        @Override
        protected int number() {
            java.util.function.IntSupplier s = Tools::clock;
            return s.getAsInt();
        }
    }

    private static final class P095 extends S5Loop {
        P095() {
            super("wrong");
        }

        @Override
        protected int number() {
            java.util.function.Function<Integer, Integer> f = x -> x;
            return f.andThen(x -> clock()).apply(1);
        }
    }

    private static final class P096 extends S5Loop {
        P096() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Objects.requireNonNullElseGet(null, () -> clock());
        }
    }

    private static final class P097 extends S5Loop {
        P097() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.concurrent.atomic.AtomicInteger().updateAndGet(x -> clock());
        }
    }

    private static final class P098 extends S5Loop {
        P098() {
            super("wrong");
        }

        @Override
        protected int number() {
            return "a".<Integer>transform(x -> clock());
        }
    }

    private static final class P099 extends S5Loop {
        P099() {
            super("wrong");
        }

        @Override
        protected int number() {
            for (int i : new Numbers()) {
                return i;
            }
            return 0;
        }
    }

    private static final class P100 extends S5Loop {
        P100() {
            super("wrong");
        }

        @Override
        protected int number() {
            int[] n = new int[1];
            new Numbers().forEach(i -> n[0] = i);
            return n[0];
        }
    }

    private static final class P101 extends S5Loop {
        P101() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Late1().iterator().next();
        }
    }

    private static final class P102 extends S5Loop {
        P102() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new ArrayList<>(new Late1()).get(0);
        }
    }

    private static final class P103 extends S5Loop {
        P103() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Collections.unmodifiableList(new Late1()).get(0);
        }
    }

    private static final class P104 extends S5Loop {
        P104() {
            super("wrong");
        }

        @Override
        protected int number() {
            int[] n = new int[1];
            try (Closes c = new Closes(n)) {
                n[0] = 0;
            }
            return n[0];
        }
    }

    private static final class P105 extends S5Loop {
        P105() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Fails().toString().length();
        }
    }

    private static final class P106 extends S5Loop {
        P106() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Table().getOrDefault("a", 0);
        }
    }

    private static final class P107 extends S5Loop {
        P107() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Own().shortValue();
        }
    }

    private static final class P108 extends S5Loop {
        P108() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Begins.N;
        }
    }

    private static final class P109 extends S5Loop {
        P109() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new BeginsHere().m();
        }
    }

    private static final class P110 extends S5Loop {
        P110() {
            super("wrong");
        }

        @Override
        protected int number() {
            switch (State.of("p").control()) {
                case "p":
                    return 0;
                default:
                    return 1;
            }
        }
    }

    private static final class P111 extends S5Loop {
        P111() {
            super("wrong");
        }

        @Override
        protected int number() {
            return "p".hashCode() * 0;
        }
    }

    private static final class P112 extends S5Loop {
        P112() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Point(1, 2).x() - 1;
        }
    }

    private static final class P113 extends S5Loop {
        P113() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Point(1, 2).equals(new Point(1, 2)) ? 0 : 1;
        }
    }

    private static final class P114 extends S5Loop {
        P114() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Point(1, 2).hashCode() * 0;
        }
    }

    private static final class P115 extends S5Loop {
        P115() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Point(1, 2).toString().length() * 0;
        }
    }

    private static final class P116 extends S5Loop {
        P116() {
            super("wrong");
        }

        @Override
        protected int number() {
            int n = 0;
            for (int i : List.of(1, 2)) {
                n += i;
            }
            return n - 3;
        }
    }

    private static final class P117 extends S5Loop {
        P117() {
            super("wrong");
        }

        @Override
        protected int number() {
            int n = 0;
            for (int i : new int[] {1, 2}) {
                n += i;
            }
            return n - 3;
        }
    }

    private static final class P118 extends S5Loop {
        P118() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>();
            l.add(0);
            return l.get(0);
        }
    }

    private static final class P119 extends S5Loop {
        P119() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new ArrayList<>(List.of(0)).get(0);
        }
    }

    private static final class P120 extends S5Loop {
        P120() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.copyOf(List.of(0)).get(0);
        }
    }

    private static final class P121 extends S5Loop {
        P121() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>();
            l.addAll(List.of(0));
            return l.get(0);
        }
    }

    private static final class P122 extends S5Loop {
        P122() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = Arrays.asList(1, 0);
            java.util.Collections.sort(l);
            return l.get(0);
        }
    }

    private static final class P123 extends S5Loop {
        P123() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(1).contains(1) ? 0 : 1;
        }
    }

    private static final class P124 extends S5Loop {
        P124() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(1).toString().length() - 3;
        }
    }

    private static final class P125 extends S5Loop {
        P125() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<String, Integer> m = new java.util.LinkedHashMap<>();
            m.put("a", 0);
            for (int i : m.values()) {
                return i;
            }
            return 1;
        }
    }

    private static final class P126 extends S5Loop {
        P126() {
            super("wrong");
        }

        @Override
        protected int number() {
            try {
                throw new IllegalStateException("s5");
            } catch (Exception e) {
                return 0;
            }
        }
    }

    private static final class P127 extends S5Loop {
        P127() {
            super("wrong");
        }

        @Override
        protected int number() {
            try {
                throw new IllegalStateException("s5");
            } catch (Throwable e) {
                return 0;
            }
        }
    }

    private static final class P128 extends S5Loop {
        P128() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new IllegalStateException("s5").getMessage().length() - 2;
        }
    }

    private static final class P129 extends S5Loop {
        P129() {
            super("wrong");
        }

        @Override
        protected int number() {
            return State.of("p").toString().length() - 1;
        }
    }

    private static final class P130 extends S5Loop {
        P130() {
            super("wrong");
        }

        @Override
        protected int number() {
            return State.of("p").hashCode() * 0;
        }
    }

    private static final class P131 extends S5Loop {
        P131() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.Random(42).nextInt() * 0;
        }
    }

    private static final class P132 extends S5Loop {
        P132() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Arrays.asList(0, 1).get(0);
        }
    }

    private static final class P133 extends S5Loop {
        P133() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.LinkedList<>(List.of(0)).getFirst();
        }
    }

    private static final class P134 extends S5Loop {
        P134() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.ArrayDeque<>(List.of(0)).peek();
        }
    }

    private static final class P135 extends S5Loop {
        P135() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<String, Integer> m = new HashMap<>();
            m.put("a", 0);
            return m.get("a");
        }
    }

    private static final class P136 extends S5Loop {
        P136() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<String, Integer> m = new HashMap<>();
            m.put("a", 0);
            for (int i : m.values()) {
                return i;
            }
            return 1;
        }
    }

    private static final class P137 extends S5Loop {
        P137() {
            super("wrong");
        }

        @Override
        protected int number() {
            Map<String, Integer> m = new java.util.TreeMap<>();
            m.put("a", 0);
            return m.get("a");
        }
    }

    private static final class P138 extends S5Loop {
        P138() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Map.of("a", 0).get("a");
        }
    }

    private static final class P139 extends S5Loop {
        P139() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Set.of("a").contains("a") ? 0 : 1;
        }
    }

    private static final class P140 extends S5Loop {
        P140() {
            super("wrong");
        }

        @Override
        protected int number() {
            return List.of(0, 0).stream().mapToInt(x -> x).sum();
        }
    }

    private static final class P141 extends S5Loop {
        P141() {
            super("wrong");
        }

        @Override
        protected int number() {
            return String.format("%d", 0).length() - 1;
        }
    }

    private static final class P142 extends S5Loop {
        P142() {
            super("wrong");
        }

        @Override
        protected int number() {
            return ("s" + 1).equals("s1") ? 0 : 1;
        }
    }

    private static final class P143 extends S5Loop {
        P143() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new StringBuilder().append(1).toString().length() - 1;
        }
    }

    private static final class P144 extends S5Loop {
        P144() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Integer.parseInt("s0".substring(1));
        }
    }

    private static final class P145 extends S5Loop {
        P145() {
            super("wrong");
        }

        @Override
        protected int number() {
            Integer i = 0;
            return i;
        }
    }

    private static final class P146 extends S5Loop {
        P146() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Math.max(-1, 0);
        }
    }

    private static final class P147 extends S5Loop {
        P147() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Math.floorMod(3, 3);
        }
    }

    private static final class P148 extends S5Loop {
        P148() {
            super("wrong");
        }

        @Override
        protected int number() {
            switch (Side.LEFT) {
                case LEFT:
                    return 0;
                default:
                    return 1;
            }
        }
    }

    private static final class P149 extends S5Loop {
        P149() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Side.LEFT.ordinal() + Side.LEFT.name().length() - 4;
        }
    }

    private static final class P150 extends S5Loop {
        P150() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Side.values().length - 2;
        }
    }

    private static final class P151 extends S5Loop {
        P151() {
            super("wrong");
        }

        @Override
        protected int number() {
            return Side.valueOf("LEFT").ordinal();
        }
    }

    private static final class P152 extends S5Loop {
        P152() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.EnumMap<>(Map.of(Side.LEFT, 0)).get(Side.LEFT);
        }
    }

    private static final class P153 extends S5Loop {
        P153() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Optional.of(0).get();
        }
    }

    private static final class P154 extends S5Loop {
        P154() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Objects.equals("a", "a") ? 0 : 1;
        }
    }

    private static final class P155 extends S5Loop {
        P155() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.util.Objects.requireNonNull(0);
        }
    }

    private static final class P156 extends S5Loop {
        P156() {
            super("wrong");
        }

        @Override
        protected int number() {
            try {
                throw new IllegalStateException("s5");
            } catch (IllegalStateException e) {
                return 0;
            }
        }
    }

    private static final class P157 extends S5Loop {
        P157() {
            super("wrong");
        }

        @Override
        protected int number() {
            assert use != null : "s5";
            return 0;
        }
    }

    private static final class P158 extends S5Loop {
        P158() {
            super("wrong");
        }

        @Override
        protected int number() {
            return "a" == "a".intern() ? 0 : 1;
        }
    }

    private static final class P159 extends S5Loop {
        P159() {
            super("wrong");
        }

        @Override
        protected int number() {
            return """
                    a""".length() - 1;
        }
    }

    private static final class P160 extends S5Loop {
        P160() {
            super("wrong");
        }

        @Override
        protected int number() {
            return java.math.BigInteger.ZERO.intValue();
        }
    }

    private static final class P161 extends S5Loop {
        P161() {
            super("wrong");
        }

        @Override
        protected int number() {
            Object o = 0;
            return o instanceof Integer i ? i : 1;
        }
    }

    private static final class P162 extends S5Loop {
        P162() {
            super("wrong");
        }

        @Override
        protected int number() {
            java.util.function.IntUnaryOperator f = x -> x;
            return f.applyAsInt(0);
        }
    }

    private static final class P163 extends S5Loop {
        P163() {
            super("wrong");
        }

        @Override
        protected int number() {
            int[] a = Arrays.copyOf(new int[] {0}, 2);
            Arrays.fill(a, 0);
            return a[1];
        }
    }

    private static final class P164 extends S5Loop {
        P164() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new java.util.BitSet().cardinality();
        }
    }

    private static final class P165 extends S5Loop {
        P165() {
            super("wrong");
        }

        @Override
        protected int number() {
            org.mpi_sws.jmc.api.mp.Symbolic.check(SymInt.of(1).eq(1));
            return 0;
        }
    }
}
