package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/** The programs of S5ScanTest, each in a class of its own (S5-TESTS.md 15). */
public final class S5ScanPrograms {
    private S5ScanPrograms() {}

    /** A direct call in the class of the machine: by the use of the number, and the text that must name it. */
    record Source(Function<String, StateMachine> machine, String text, boolean inTheOrder) {}

    static Map<String, Source> sources() {
        Map<String, Source> m = new LinkedHashMap<>();
        m.put("NewRandom", new Source(NewRandom::new, "Random", true));
        m.put("MathRandom", new Source(MathRandom::new, "random", true));
        m.put("ThreadLocal", new Source(ThreadLocal::new, "ThreadLocalRandom", true));
        m.put("Millis", new Source(Millis::new, "currentTimeMillis", true));
        m.put("Nano", new Source(Nano::new, "nanoTime", true));
        m.put("InstantNow", new Source(InstantNow::new, "Instant", true));
        m.put("LocalNow", new Source(LocalNow::new, "LocalDateTime", true));
        m.put("ClockUtc", new Source(ClockUtc::new, "Clock", true));
        m.put("NewDate", new Source(NewDate::new, "Date", true));
        m.put("SeededByClock", new Source(SeededByClock::new, "nanoTime", true));
        m.put("Secure", new Source(Secure::new, "SecureRandom", false));
        m.put("Splittable", new Source(Splittable::new, "SplittableRandom", false));
        m.put("Uuid", new Source(Uuid::new, "randomUUID", false));
        m.put("StrictRandom", new Source(StrictRandom::new, "random", false));
        m.put("CalendarNow", new Source(CalendarNow::new, "Calendar", false));
        m.put("Identity", new Source(Identity::new, "identityHashCode", false));
        return m;
    }

    static final class NewRandom extends S5Loop {
        NewRandom(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return new java.util.Random().nextInt() >>> 8;
        }
    }

    static final class MathRandom extends S5Loop {
        MathRandom(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return (int) (Math.random() * (1 << 20));
        }
    }

    static final class ThreadLocal extends S5Loop {
        ThreadLocal(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return java.util.concurrent.ThreadLocalRandom.current().nextInt(1 << 20);
        }
    }

    static final class Millis extends S5Loop {
        Millis(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return (int) System.currentTimeMillis() & 0xfffff;
        }
    }

    static final class Nano extends S5Loop {
        Nano(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return (int) (System.nanoTime() >>> 4) & 0xfffff;
        }
    }

    static final class InstantNow extends S5Loop {
        InstantNow(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return java.time.Instant.now().getNano() >>> 10;
        }
    }

    static final class LocalNow extends S5Loop {
        LocalNow(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return java.time.LocalDateTime.now().getNano() >>> 10;
        }
    }

    static final class ClockUtc extends S5Loop {
        ClockUtc(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return (int) java.time.Clock.systemUTC().millis() & 0xfffff;
        }
    }

    static final class NewDate extends S5Loop {
        NewDate(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return (int) new java.util.Date().getTime() & 0xfffff;
        }
    }

    static final class SeededByClock extends S5Loop {
        SeededByClock(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return new java.util.Random(System.nanoTime()).nextInt() >>> 8;
        }
    }

    static final class Secure extends S5Loop {
        Secure(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return new java.security.SecureRandom().nextInt() >>> 8;
        }
    }

    static final class Splittable extends S5Loop {
        Splittable(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return new java.util.SplittableRandom().nextInt() >>> 8;
        }
    }

    static final class Uuid extends S5Loop {
        Uuid(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return java.util.UUID.randomUUID().hashCode() >>> 8;
        }
    }

    static final class StrictRandom extends S5Loop {
        StrictRandom(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return (int) (StrictMath.random() * (1 << 20));
        }
    }

    static final class CalendarNow extends S5Loop {
        CalendarNow(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return (int) java.util.Calendar.getInstance().getTimeInMillis() & 0xfffff;
        }
    }

    static final class Identity extends S5Loop {
        Identity(String use) {
            super(use);
        }

        @Override
        protected int number() {
            return System.identityHashCode(new Object()) >>> 4;
        }
    }

    // SC2: places of a visible call.

    static final class InNext extends S5Loop {
        @Override
        public State next(State s, Value answer) {
            return (System.nanoTime() & 16) == 16 ? State.of("bad", SymInt.of(0)) : s;
        }
    }

    static final class InOperation extends S5Loop {
        @Override
        public Operation operation(State s) {
            new Random().nextInt();
            return super.operation(s);
        }
    }

    static final class InLambda extends S5Loop {
        @Override
        protected int number() {
            IntSupplier f = () -> new Random().nextInt();
            return f.getAsInt();
        }
    }

    static final class InAnonymous extends S5Loop {
        @Override
        protected int number() {
            return new Object() {
                int get() {
                    return (int) System.nanoTime();
                }
            }.get();
        }
    }

    static final class InNested extends S5Loop {
        static final class Inside {
            static int get() {
                return new Random().nextInt();
            }
        }

        @Override
        protected int number() {
            return Inside.get();
        }
    }

    static final class Helper {
        static int get() {
            return (int) System.nanoTime();
        }
    }

    static final class InHelper extends S5Loop {
        @Override
        protected int number() {
            return Helper.get();
        }
    }

    static final class HelperOfHelper {
        static int get() {
            return Helper.get();
        }
    }

    static final class InHelperOfHelper extends S5Loop {
        @Override
        protected int number() {
            return HelperOfHelper.get();
        }
    }

    static class Above extends S5Loop {
        @Override
        protected int number() {
            return new Random().nextInt();
        }
    }

    static final class InSuperclass extends Above {}

    interface Defaults {
        default int read() {
            return (int) System.nanoTime();
        }
    }

    static final class InDefaultMethod extends S5Loop implements Defaults {
        @Override
        protected int number() {
            return read();
        }
    }

    static final class InStaticInitialiser extends S5Loop {
        static final int NUMBER = (int) System.nanoTime();

        @Override
        protected int number() {
            return NUMBER;
        }
    }

    static final class InDeadCode extends S5Loop {
        long neverCalled() {
            return System.nanoTime();
        }
    }

    static final class ByReferenceToClock extends S5Loop {
        @Override
        protected int number() {
            LongSupplier f = System::nanoTime;
            return (int) f.getAsLong();
        }
    }

    static final class ByReferenceToConstructor extends S5Loop {
        @Override
        protected int number() {
            java.util.function.Supplier<Random> f = Random::new;
            return f.get().nextInt();
        }
    }

    record Pair(int a) {
        int read() {
            return a + (int) System.nanoTime();
        }
    }

    static final class InRecord extends S5Loop {
        @Override
        protected int number() {
            return new Pair(1).read();
        }
    }

    enum Body {
        ONE {
            @Override
            int get() {
                return new Random().nextInt();
            }
        };

        abstract int get();
    }

    static final class InEnumBody extends S5Loop {
        @Override
        protected int number() {
            return Body.ONE.get();
        }
    }

    static final class HoldsFunction extends S5Loop {
        private final IntSupplier f;

        HoldsFunction(IntSupplier f) {
            this.f = f;
        }

        @Override
        protected int number() {
            return f.getAsInt();
        }
    }

    static final class Functions {
        static IntSupplier nano() {
            return () -> (int) System.nanoTime();
        }
    }

    static final class References {
        static LongSupplier nano() {
            return System::nanoTime;
        }
    }

    static final class HoldsReference extends S5Loop {
        private final LongSupplier f;

        HoldsReference(LongSupplier f) {
            this.f = f;
        }

        @Override
        protected int number() {
            return (int) f.getAsLong();
        }
    }

    interface Numbers {
        int get();
    }

    static final class NanoNumbers implements Numbers {
        @Override
        public int get() {
            return (int) System.nanoTime();
        }
    }

    static final class HoldsObject extends S5Loop {
        private final Numbers numbers;

        HoldsObject(Numbers numbers) {
            this.numbers = numbers;
        }

        @Override
        protected int number() {
            return numbers.get();
        }
    }

    static final class HoldsList extends S5Loop {
        private final List<Numbers> numbers;

        HoldsList(List<Numbers> numbers) {
            this.numbers = numbers;
        }

        @Override
        protected int number() {
            return numbers.get(0).get();
        }
    }

    static final class HoldsArray extends S5Loop {
        private final Numbers[] numbers;

        HoldsArray(Numbers... numbers) {
            this.numbers = numbers;
        }

        @Override
        protected int number() {
            return numbers[0].get();
        }
    }

    static final class Captures {
        static IntSupplier of(Numbers n) {
            return () -> n.get();
        }
    }

    /** A random value in a call with a condition, which is not made twice. */
    static final class BesideACondition extends S5Loop {
        @Override
        public State next(State s, Value answer) {
            boolean b = S5Support.eval(s.get(0).gt(0));
            return new Random().nextBoolean() && b ? State.of("bad", s.get(0)) : s;
        }
    }

    /** Machines from two lambdas; the machine's class is the one below. */
    static final class OfLambdas extends S5Loop {
        private final java.util.function.BinaryOperator<Object> next;

        OfLambdas(java.util.function.BinaryOperator<Object> next) {
            this.next = next;
        }

        @Override
        public State next(State s, Value answer) {
            return (State) next.apply(s, answer);
        }
    }

    static final class LambdasBesideAClock {
        static StateMachine machine() {
            return new OfLambdas((s, a) -> s);
        }

        static long timeOfTheTest() {
            return System.nanoTime();
        }
    }

    static final class OwnStart extends S5Loop {
        static State start() {
            return State.of("p", SymInt.of(System.nanoTime() & 1));
        }
    }

    static final class Starts {
        static State start() {
            return State.of("p", SymInt.of(System.nanoTime() & 1));
        }
    }

    // SC3: calls that a scan does not see. The numbers decide a wrong candidate.

    static final class ByReflection extends S5Loop {
        ByReflection() {
            super("wrong");
        }

        @Override
        protected int number() {
            try {
                return (int) ((long) Class.forName("java.lang.System").getMethod("nano" + "Time").invoke(null) >>> 4);
            } catch (ReflectiveOperationException e) {
                return 0;
            }
        }
    }

    static final class ByMethodHandle extends S5Loop {
        ByMethodHandle() {
            super("wrong");
        }

        @Override
        protected int number() {
            try {
                return (int) ((long) MethodHandles.lookup().findStatic(System.class, "nano" + "Time",
                        MethodType.methodType(long.class)).invoke() >>> 4);
            } catch (Throwable e) {
                return 0;
            }
        }
    }

    static final class ByShuffle extends S5Loop {
        ByShuffle() {
            super("wrong");
        }

        @Override
        protected int number() {
            List<Integer> l = new ArrayList<>(List.of(0, 1));
            Collections.shuffle(l);
            return l.get(0);
        }
    }

    static final class ByHashOrder extends S5Loop {
        ByHashOrder() {
            super("wrong");
        }

        @Override
        protected int number() {
            Object a = new Object();
            return new HashSet<>(List.of(a, new Object())).iterator().next() == a ? 0 : 1;
        }
    }

    static final class ByObjectHash extends S5Loop {
        ByObjectHash() {
            super("wrong");
        }

        @Override
        protected int number() {
            return new Object().hashCode() >>> 4;
        }
    }

    /** The number comes from a thread that lived before the run; its code is in another class. */
    static final class ByOlderThread extends S5Loop {
        private final AtomicInteger written;

        ByOlderThread(AtomicInteger written) {
            super("wrong");
            this.written = written;
        }

        @Override
        protected int number() {
            return written.get() >>> 4;
        }
    }

    static final class ByOwnArray extends S5Loop {
        private final int[] calls = new int[1];

        ByOwnArray() {
            super("wrong");
        }

        @Override
        protected int number() {
            return ++calls[0] >= 5 ? 1 : 0;
        }
    }

    static final class ByStaticCounter extends S5Loop {
        private static final AtomicInteger COUNTER = new AtomicInteger();

        ByStaticCounter() {
            super("wrong");
        }

        @Override
        protected int number() {
            // Equal in the two calls of a pair, bad in every eighth pair.
            return COUNTER.getAndIncrement() / 2 % 8 == 7 ? 1 : 0;
        }
    }

    // SC8: visible calls that a scan can miss. All are wrong candidates.

    static final class InheritedStatic extends S5Loop {
        InheritedStatic() {
            super("wrong");
        }

        @Override
        protected int number() {
            return (int) java.util.GregorianCalendar.getInstance().getTimeInMillis();
        }
    }

    static class OwnCalendar extends java.util.GregorianCalendar {
        private static final long serialVersionUID = 1L;

        OwnCalendar() {
            super(2026, 1, 1);
        }
    }

    static final class InheritedByOwnClass extends S5Loop {
        InheritedByOwnClass() {
            super("wrong");
        }

        @Override
        protected int number() {
            return (int) OwnCalendar.getInstance().getTimeInMillis();
        }
    }

    /** Reads the clock with a bit that changes often. */
    static final class FastNumbers implements Numbers {
        @Override
        public int get() {
            return (int) (System.nanoTime() >>> 4);
        }
    }

    static final class HoldsReferenceTo extends S5Loop {
        private final java.util.concurrent.atomic.AtomicReference<Numbers> held;

        HoldsReferenceTo(Numbers n) {
            super("wrong");
            held = new java.util.concurrent.atomic.AtomicReference<>(n);
        }

        @Override
        protected int number() {
            return held.get().get();
        }
    }

    static final class HoldsReferenceArray extends S5Loop {
        private final java.util.concurrent.atomic.AtomicReferenceArray<Numbers> held;

        HoldsReferenceArray(Numbers n) {
            super("wrong");
            held = new java.util.concurrent.atomic.AtomicReferenceArray<>(new Numbers[] {n});
        }

        @Override
        protected int number() {
            return held.get(0).get();
        }
    }

    static final class HoldsStamped extends S5Loop {
        private final java.util.concurrent.atomic.AtomicStampedReference<Numbers> held;

        HoldsStamped(Numbers n) {
            super("wrong");
            held = new java.util.concurrent.atomic.AtomicStampedReference<>(n, 0);
        }

        @Override
        protected int number() {
            return held.getReference().get();
        }
    }

    static final class HoldsMarkable extends S5Loop {
        private final java.util.concurrent.atomic.AtomicMarkableReference<Numbers> held;

        HoldsMarkable(Numbers n) {
            super("wrong");
            held = new java.util.concurrent.atomic.AtomicMarkableReference<>(n, false);
        }

        @Override
        protected int number() {
            return held.getReference().get();
        }
    }

    static final class HoldsAccumulator extends S5Loop {
        private final java.util.concurrent.atomic.LongAccumulator held;

        HoldsAccumulator(java.util.concurrent.atomic.LongAccumulator held) {
            super("wrong");
            this.held = held;
        }

        @Override
        protected int number() {
            held.accumulate(1);
            return held.intValue();
        }
    }

    static final class HoldsQueue extends S5Loop {
        private final java.util.concurrent.PriorityBlockingQueue<Integer> held;

        HoldsQueue(java.util.concurrent.PriorityBlockingQueue<Integer> held) {
            super("wrong");
            this.held = held;
        }

        @Override
        protected int number() {
            held.clear();
            held.add(0);
            held.add(1);
            return held.peek();
        }
    }

    /** Makes what the machines above hold; no machine names this class. */
    static final class Makers {
        static java.util.concurrent.atomic.LongAccumulator accumulator() {
            return new java.util.concurrent.atomic.LongAccumulator((a, b) -> System.nanoTime() >>> 4, 0);
        }

        static java.util.concurrent.PriorityBlockingQueue<Integer> queue() {
            return new java.util.concurrent.PriorityBlockingQueue<>(4,
                    (a, b) -> (System.nanoTime() & 16) == 0 ? 1 : -1);
        }
    }

    /** Public, with a public constructor: SC8 gives its loader the class file of Clean. */
    public static final class Disguised extends S5Loop {
        /** Makes the machine. */
        public Disguised() {
            super("wrong");
        }

        @Override
        protected int number() {
            return (int) (System.nanoTime() >>> 4);
        }
    }

    // SC4: nothing hidden.

    /** Public, with a public constructor: also made by other loaders in SC5. */
    public static final class Clean extends S5Loop {}

    static final class Seeded extends S5Loop {
        Seeded() {
            super("matched");
        }

        @Override
        protected int number() {
            return new Random(42).nextInt();
        }
    }

    static final class NameInText extends S5Loop {
        @Override
        protected int number() {
            return "java.util.Random System.nanoTime() java/lang/System".length();
        }
    }

    static final class OwnNames extends S5Loop {
        static long nanoTime() {
            return 3;
        }

        static double random() {
            return 0.5;
        }

        @Override
        protected int number() {
            return (int) (nanoTime() + random());
        }
    }
}
