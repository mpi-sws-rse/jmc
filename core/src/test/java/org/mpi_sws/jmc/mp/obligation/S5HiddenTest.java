package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5AllowListTest.Tools.clock;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Ways to hide an input behind allowed calls, and one program for each item that the sentence of PROVED names:
 * S5-TESTS.md 16 (AL6, AL7). Written after the scan was read.
 */
class S5HiddenTest {

    private static void refused(String what, StateMachine m) {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 40; i++) {
            Report r = S5ScanTest.run(m, 1);
            n.merge(r.answer().name() + (r.executions() == 0 ? "" : " after runs"), 1, Integer::sum);
        }
        System.out.println("S5 RATE AL7 " + what + " runs=40: " + n);
        assertEquals(Map.of("UNSUPPORTED", 40), n, what);
    }

    /**
     * Not refused, and the sentence names it because it must: the program can go wrong and is proved in some run. If a
     * later version sees such a program, or never proves it, the item or this row is out of date.
     */
    private static void named(String what, StateMachine m, String item) {
        named(what, m, item, () -> { }, () -> true);
    }

    /** As above, with something to do before each run, and whether a proof in the last run is one that went wrong. */
    private static void named(String what, StateMachine m, String item, Runnable before,
                              java.util.function.BooleanSupplier wrong) {
        Map<String, Integer> n = new TreeMap<>();
        int runs = 0;
        while (runs < 40 || runs < 400 && !n.containsKey(Answer.PROVED_UNDER_THE_ASSUMPTIONS.name())) {
            runs++;
            before.run();
            Report r = S5ScanTest.run(m, 1);
            boolean right = r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS && !wrong.getAsBoolean();
            n.merge(r.answer().name() + (right ? ", nothing hidden was seen" : ""), 1, Integer::sum);
            assertNotEquals(Answer.INTERNAL_ERROR, r.answer(), r.toString());
            assertTrue(r.programs() > 0, "seen before the run now: " + r);
        }
        System.out.println("S5 RATE AL6 " + what + " runs=" + runs + ": " + n);
        assertTrue(n.containsKey(Answer.PROVED_UNDER_THE_ASSUMPTIONS.name()), "never proved: " + what + " " + n
                + "; if JMC sees it now, take the item out of Answer.ASSUMPTION and turn this row");
        assertTrue(Answer.ASSUMPTION.contains(item), what + " " + n);
    }

    private abstract static class Wrong extends S5Loop {
        Wrong() {
            super("wrong");
        }
    }

    private interface Shows {
        @Override
        int hashCode();

        @Override
        String toString();
    }

    private static final class Bare implements Shows {}

    private static final class HashByInterface extends Wrong {
        @Override
        protected int number() {
            Shows s = new Bare();
            return s.hashCode();
        }
    }

    private static final class TextByInterface extends Wrong {
        @Override
        protected int number() {
            Shows s = new Bare();
            String t = s.toString();
            return t.charAt(t.length() - 1);
        }
    }

    private static final class TextByInterfaceInAConcatenation extends Wrong {
        @Override
        protected int number() {
            Shows s = new Bare();
            String t = "" + s;
            return t.charAt(t.length() - 1);
        }
    }

    @Test
    void al7_hashCodeDeclaredAgain() {
        refused("hashCode of an interface", new HashByInterface());
    }

    @Test
    void al7_toStringDeclaredAgain() {
        refused("toString of an interface", new TextByInterface());
    }

    @Test
    void al7_toStringDeclaredAgain_concatenation() {
        refused("toString of an interface, concatenation", new TextByInterfaceInAConcatenation());
    }

    private record Holds(StringBuilder text) {}

    private static final class HashOfABuilder extends Wrong {
        @Override
        protected int number() {
            return new Holds(new StringBuilder()).hashCode();
        }
    }

    @Test
    void al7_recordWithABuilder() {
        refused("hashCode of a record with a StringBuilder", new HashOfABuilder());
    }

    /** A text with a hash code that is the identity. */
    private static final class Text implements CharSequence {
        private final String text;

        Text(String text) {
            this.text = text;
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(int index) {
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return text.substring(start, end);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private static final class JoinOfASet extends Wrong {
        @Override
        protected int number() {
            Set<CharSequence> s = new HashSet<>();
            s.add(new Text("a"));
            s.add(new Text("b"));
            return String.join("", s).charAt(0);
        }
    }

    private static final class JoinOfSetOf extends Wrong {
        @Override
        protected int number() {
            return String.join("", Set.of("a", "b")).charAt(0);
        }
    }

    @Test
    void al7_joinOfASet() {
        refused("String.join of a HashSet", new JoinOfASet());
    }

    @Test
    void al7_joinOfSetOf() {
        refused("String.join of Set.of", new JoinOfSetOf());
    }

    /** Without toString. */
    private static final class Mute implements CharSequence {
        @Override
        public int length() {
            return 1;
        }

        @Override
        public char charAt(int index) {
            return 'a';
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return this;
        }
    }

    private static final class JoinOfMute extends Wrong {
        @Override
        protected int number() {
            String t = String.join("", new Mute());
            return t.charAt(t.length() - 1);
        }
    }

    private static final class ReplaceByMute extends Wrong {
        @Override
        protected int number() {
            String t = "a".replace("a", new Mute());
            return t.charAt(t.length() - 1);
        }
    }

    @Test
    void al7_textWithoutToString() {
        refused("String.join of an own text", new JoinOfMute());
    }

    @Test
    void al7_textWithoutToString_replace() {
        refused("String.replace by an own text", new ReplaceByMute());
    }

    private static final class MessageOfAnObject extends Wrong {
        @Override
        protected int number() {
            String t = new AssertionError(new Bare()).getMessage();
            return t.charAt(t.length() - 1);
        }
    }

    @Test
    void al7_messageOfAnObject() {
        refused("AssertionError of an object", new MessageOfAnObject());
    }

    private static final class Depth extends Wrong {
        private static int depth(int n) {
            try {
                return depth(n + 1);
            } catch (StackOverflowError e) {
                return n;
            }
        }

        @Override
        protected int number() {
            return depth(0);
        }
    }

    @Test
    void al7_depthOfARecursion() {
        refused("depth of a recursion", new Depth());
    }

    private static final class DepthByThrowable extends Wrong {
        private static int depth(int n) {
            try {
                return depth(n + 1);
            } catch (Throwable e) {
                return n;
            }
        }

        @Override
        protected int number() {
            return depth(0);
        }
    }

    private static final class DepthByFinally extends S5Loop {
        private int deepest;

        DepthByFinally() {
            super("rare");
        }

        private void depth(int n) {
            boolean ended = false;
            try {
                depth(n + 1);
                ended = true;
            } finally {
                if (!ended) {
                    deepest = Math.max(deepest, n);
                    return;
                }
            }
        }

        @Override
        protected int number() {
            deepest = 0;
            depth(0);
            return deepest;
        }
    }

    /** Refused, or the sentence names the size of the stack. */
    private static void refusedOrStack(String what, StateMachine m) {
        if (S5ScanTest.run(m, 1).programs() == 0) {
            refused(what, m);
        } else {
            named(what, m, "stack");
        }
    }

    @Test
    void al7_depthOfARecursion_throwable() {
        refusedOrStack("depth of a recursion, catch of Throwable", new DepthByThrowable());
    }

    @Test
    void al7_depthOfARecursion_finally() {
        refusedOrStack("depth of a recursion, finally", new DepthByFinally());
    }

    private static final class HoldsAHashSet extends Wrong {
        private final Set<Object> held;

        HoldsAHashSet(Set<Object> held) {
            this.held = held;
        }

        @Override
        protected int number() {
            held.clear();
            Object first = new Object();
            held.add(first);
            held.add(new Object());
            return held.iterator().next() == first ? 1 : 0;
        }
    }

    @Test
    void al7_heldHashSet() {
        refused("a HashSet that the machine holds", new HoldsAHashSet(new HashSet<>()));
    }

    private static final class Native extends S5Loop {
        native int read();
    }

    @Test
    void al7_nativeMethod() {
        refused("native method", new Native());
    }

    /** Public, so that a hidden class can be made from its class file. */
    public static final class Clock implements Supplier<Integer> {
        /** Makes the clock. */
        public Clock() {}

        @Override
        public Integer get() {
            return clock();
        }
    }

    private static final class Asks extends Wrong {
        private final Supplier<Integer> held;

        Asks(Supplier<Integer> held) {
            this.held = held;
        }

        @Override
        protected int number() {
            return held.get();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void al7_heldObjectOfAHiddenClass() throws Exception {
        byte[] file;
        try (java.io.InputStream in = Clock.class.getResourceAsStream("S5HiddenTest$Clock.class")) {
            file = in.readAllBytes();
        }
        refused("object of a hidden class", new Asks((Supplier<Integer>) java.lang.invoke.MethodHandles.lookup()
                .defineHiddenClass(file, true).lookupClass().getConstructor().newInstance()));
    }

    private interface Numbers {
        int nextInt();
    }

    /** The method of the interface is the one of Random. */
    private static final class Inherits extends java.util.Random implements Numbers {
        private static final long serialVersionUID = 1L;
    }

    private static final class AsksNumbers extends Wrong {
        private final Numbers held;

        AsksNumbers(Numbers held) {
            this.held = held;
        }

        @Override
        protected int number() {
            return held.nextInt();
        }
    }

    @Test
    void al7_inheritedFromTheJdk() {
        refused("method of an own interface that Random has", new AsksNumbers(new Inherits()));
    }

    private static final class RandomOfTheConstructor extends Wrong {
        private final java.util.Random held = new java.util.Random();

        @Override
        protected int number() {
            return held.nextInt();
        }
    }

    private static final class RandomGiven extends Wrong {
        private final java.util.Random held;

        RandomGiven(java.util.Random held) {
            this.held = held;
        }

        @Override
        protected int number() {
            return held.nextInt();
        }
    }

    private static final class ClockGiven extends Wrong {
        private final java.time.Clock held;

        ClockGiven(java.time.Clock held) {
            this.held = held;
        }

        @Override
        protected int number() {
            return (int) held.millis();
        }
    }

    private static final class CounterOfTheConstructor extends Wrong {
        private final java.util.concurrent.atomic.AtomicInteger held =
                new java.util.concurrent.atomic.AtomicInteger();

        @Override
        protected int number() {
            return held.getAndIncrement() / 5;
        }
    }

    private static final class Source {
        static final java.util.Random RANDOM = new java.util.Random();
    }

    private static final class RandomOfAStaticField extends Wrong {
        @Override
        protected int number() {
            return Source.RANDOM.nextInt();
        }
    }

    @Test
    void rr2_madeBeforeTheRun() {
        refused("Random of the constructor", new RandomOfTheConstructor());
        refused("Random given", new RandomGiven(new java.util.Random()));
        refused("Clock given", new ClockGiven(java.time.Clock.systemUTC()));
        refused("AtomicInteger of the constructor", new CounterOfTheConstructor());
        assertNotEquals(null, Source.RANDOM);
        refused("Random of a static field", new RandomOfAStaticField());
    }

    private abstract static class HasAnUnusedClock extends S5Loop {
        long unused() {
            return System.nanoTime();
        }
    }

    private static final class UnderIt extends HasAnUnusedClock {}

    @Test
    void al7_unusedMethodOfASuperclass() {
        refused("unused method of a superclass", new UnderIt());
    }

    private static final class ListOfASet extends Wrong {
        @Override
        protected int number() {
            return new java.util.ArrayList<>(Set.of(1, 2)).get(0);
        }
    }

    @Test
    void al7_listOfASet() {
        refused("ArrayList of Set.of", new ListOfASet());
    }

    private static final class NameOfALambda extends Wrong {
        @Override
        protected int number() {
            Runnable r = () -> { };
            return r.getClass().getName().hashCode();
        }
    }

    private static final class CastOfALambda extends Wrong {
        @Override
        protected int number() {
            Object o = (Runnable) () -> { };
            try {
                return ((String) o).length();
            } catch (ClassCastException e) {
                return e.getMessage().hashCode();
            }
        }
    }

    @Test
    void al7_nameOfALambda() {
        refused("name of the class of a lambda", new NameOfALambda());
    }

    @Test
    void al7_messageOfACast() {
        refused("message of a failed cast of a lambda", new CastOfALambda());
    }

    // ---------------------------------------------------------------- the items of the sentence

    private static final class HashOfJmc extends Wrong {
        @Override
        protected int number() {
            return SymInt.of(0).kind().hashCode() >>> 3;
        }
    }

    @Test
    void al6_jmcsOwnCode() {
        refused("hash code of an enum of JMC", new HashOfJmc());
    }

    private static final class Hook {
        static Supplier<Integer> number = () -> 0;
    }

    private static final class CallsTheHook extends Wrong {
        @Override
        protected int number() {
            return Hook.number.get();
        }
    }

    private static final class SetsTheHook {
        static void set() {
            Hook.number = () -> clock();
        }
    }

    @Test
    void al6_objectInAStaticField() {
        SetsTheHook.set();
        named("static field set by other code", new CallsTheHook(), "static field");
    }

    private static final class FinalArray extends Wrong {
        private final int[] calls = new int[1];

        @Override
        protected int number() {
            return calls[0]++ / 7;
        }
    }

    private static final class Field extends Wrong {
        private int calls;

        @Override
        protected int number() {
            return calls++ / 7;
        }
    }

    @Test
    void al6_stateInAField() {
        named("array in a final field", new FinalArray(), "array in a final field");
        named("field", new Field(), "state in a field");
    }

    /** In the program 1 * f * f is computed and too large for the JVM; the check only makes a term. */
    private static final class LargeNumber extends Wrong {
        @Override
        public State next(State s, Value a) {
            java.math.BigInteger f = java.math.BigInteger.ONE.shiftLeft(1 << 30);
            s.get(0).plus(1).times(f).times(f);
            return s;
        }
    }

    @Test
    void al6_sizeOfNumbers() {
        org.junit.jupiter.api.Assertions.assertThrows(ArithmeticException.class,
                () -> new LargeNumber().next(State.of("p", SymInt.of(0)), Value.of("i", SymInt.of(0))));
        named("a number too large for the JVM", new LargeNumber(), "the size of numbers");
    }

    private static volatile int shared;

    private static final class ReadsShared extends Wrong {
        private static volatile int last;
        /** How often a read gave another value than the one before; the first read counts too. */
        private static volatile int changes;

        @Override
        protected int number() {
            int n = shared;
            if (n != last) {
                last = n;
                changes++;
            }
            return n;
        }
    }

    /**
     * The older thread ends while the check still runs: the last look finds nothing. It lives longer than the
     * executions take, and shorter than the look waits (1 s). A proof counts only if the process has read different
     * values in that run, that is, if the thread wrote between two reads.
     */
    @Test
    void al6_olderThreadThatEnds() throws InterruptedException {
        List<Thread> writers = new java.util.ArrayList<>();
        try {
            named("older thread writes a field and ends", new ReadsShared(), "older thread", () -> {
                ReadsShared.last = -1;
                ReadsShared.changes = 0;
                Thread t = new Thread(() -> {
                    long begin = System.nanoTime();
                    while (System.nanoTime() - begin < 200_000_000L) {
                        shared++;
                    }
                });
                t.setDaemon(true);
                writers.add(t);
                t.start();
            }, () -> ReadsShared.changes > 1);
        } finally {
            for (Thread t : writers) {
                t.join();
            }
        }
    }

    /** The same thread, but it goes on: the last look finds it, so this program is never proved. */
    @Test
    void al6_olderThreadThatGoesOn_isUnsupported() throws InterruptedException {
        int unsupported = 0;
        int seen = 0;
        Report last = null;
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                shared++;
            }
        });
        t.setDaemon(true);
        t.start();
        try {
            for (int i = 0; i < 40; i++) {
                Report r = S5ScanTest.run(new ReadsShared(), 1);
                // The run may see the program's failure or its different results first.
                assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), "run " + i + ": " + r);
                if (r.answer() == Answer.UNSUPPORTED) {
                    unsupported++;
                    last = r;
                    seen += r.toString().contains("a thread that JMC does not control still runs at the end of the"
                            + " check") ? 1 : 0;
                }
            }
            System.out.println("S5 RATE AL6 older thread goes on, runs=40: UNSUPPORTED " + unsupported + ", " + seen
                    + " by the last look, " + last);
            assertTrue(seen > 0, "never found by the last look: " + last);
        } finally {
            t.interrupt();
            t.join();
        }
    }

    /** Wrong only from the second state on, and the two calls for one pair agree. */
    private static final class ByState extends S5Loop {
        private int calls;

        @Override
        public State next(State s, Value answer) {
            boolean zero = org.mpi_sws.jmc.api.mp.Symbolic.eval(s.get(0).eq(0));
            int n = calls++ / 4;
            return zero && n == 0 ? s : State.of("p", SymInt.of(n));
        }
    }

    @Test
    void al6_differsBetweenStates() {
        named("differs only between calls with different states", new ByState(),
                "differs only between calls with a different state");
    }

    /** Which class begins first decides the value: a state in a static field, made by the order of the first uses. */
    private static final class First {
        static int x = Second.y + 1;
    }

    private static final class Second {
        static int y = First.x + 1;
    }

    private static final class ByInitialisation extends Wrong {
        @Override
        protected int number() {
            return First.x;
        }
    }

    @Test
    void al6_orderOfInitialisation() {
        assertTrue(List.of(1, 2).contains(Second.y));
        refused("order of the static initialisers", new ByInitialisation());
    }
}
