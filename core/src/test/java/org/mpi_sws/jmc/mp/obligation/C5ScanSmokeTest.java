package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.PROVED;
import static org.mpi_sws.jmc.mp.obligation.C5SmokeTest.after;
import static org.mpi_sws.jmc.mp.obligation.C5SmokeTest.answered;
import static org.mpi_sws.jmc.mp.obligation.C5SmokeTest.at;
import static org.mpi_sws.jmc.mp.obligation.C5SmokeTest.neverPlain;
import static org.mpi_sws.jmc.mp.obligation.C5SmokeTest.one;
import static org.mpi_sws.jmc.mp.obligation.C5SmokeTest.runner;
import static org.mpi_sws.jmc.mp.obligation.C5SmokeTest.unscanned;
import static org.mpi_sws.jmc.mp.obligation.Operation.choose;
import static org.mpi_sws.jmc.mp.obligation.Operation.send;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.L;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.X;
import static org.mpi_sws.jmc.mp.obligation.Operation.stop;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.machine;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.n;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.requestReply;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.requestReplyTemplates;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t0;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t1;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t2;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t3;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Code that is no function of its arguments: what the scan refuses before a run, and, with the scan switched off, what
 * the runs find. A class of its own, because the scan takes all lambdas of a class for one interface together.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C5ScanSmokeTest {

    private static ObligationRunner unscannedAll(StateMachineProgram p, int k, List<Template> templates) {
        return unscanned(p, k, templates.toArray(new Template[0]));
    }

    /** The code of a process in a class of its own; only what a subclass adds can be refused. */
    abstract static class Clean implements StateMachine {
        @Override
        public Operation operation(State s) {
            return Operation.choose(Value.of("a"), Value.of("b"));
        }

        @Override
        public State next(State s, Value v) {
            use();
            return s;
        }

        abstract void use();
    }

    static final class Helper {
        static final long BEGAN = System.nanoTime();

        static long time() {
            return System.currentTimeMillis();
        }

        static int seven() {
            return 7;
        }
    }

    enum Color { RED }

    record Pair(int a, String b) { }

    record Hiding(Object o) { }

    static class Plainest { }

    static final class Key {
        @Override
        public boolean equals(Object o) {
            return o instanceof Key;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    interface Shows {
        @Override
        int hashCode();
    }

    static final class Shown implements Shows { }

    static final class Calendar extends java.util.GregorianCalendar {
        private static final long serialVersionUID = 1L;
    }

    static final class Resource implements AutoCloseable {
        static Resource make() {
            return new Resource();
        }

        int five() {
            return 5;
        }

        @Override
        public void close() { }
    }

    static final class Slow implements AutoCloseable {
        static Map<Integer, Integer> sorted() {
            return new java.util.TreeMap<>((a, b) -> (int) System.nanoTime());
        }

        @Override
        public void close() {
            System.nanoTime();
        }
    }

    /** As with the agent, which puts the refusal before a call that JMC does not model. */
    static final class RefusedInitialiser {
        static final int VALUE = make();

        static int make() {
            JmcRefusal.refuse("a call in a static initialiser");
            return 1;
        }

        static void use() { }
    }

    static final class Quiet {
        static int five() {
            return 5;
        }

        static long unused() {
            return System.nanoTime();
        }
    }

    interface WithDefault {
        default double value() {
            return Math.random();
        }
    }

    static final class Implementation implements WithDefault { }

    static final class OwnRandom extends Random {
        private static final long serialVersionUID = 1L;

        OwnRandom() {
            super(3);
        }
    }

    static class Parent {
        Object id() {
            return java.util.UUID.randomUUID();
        }
    }

    static final class Child extends Parent { }

    static final class Holder {
        static Random kept = new Random(1);
        private final Object held;

        Holder(Object held) {
            this.held = held;
        }
    }

    static final class Native {
        static native int unknown();
    }

    private static Clean holding(Object o) {
        return new Clean() {
            private final Object held = o;

            @Override
            void use() {
                held.getClass();
            }
        };
    }

    private static Clean supplied(IntSupplier s) {
        return new Clean() {
            @Override
            void use() {
                s.getAsInt();
            }
        };
    }

    private static ObligationRunner of(StateMachine m) {
        State s = State.of("s", n(0));
        return runner(StateMachineProgram.builder().process("P", s, m).build(), 1, at("B", State.of("s", X)));
    }

    private static void refused(String text, StateMachine m) {
        Report r = answered(Answer.UNSUPPORTED, of(m).run(), text);
        assertEquals(0, r.programs());
        assertEquals(1, r.results().size());
        neverPlain(r);
    }

    /** Seeded with a constant, not reachable, or data: no reason to refuse. */
    @Test
    void scan_acceptsTheRest() {
        for (StateMachine m : List.of(holding("text"),
                holding(List.of(1, new java.util.LinkedHashMap<>(Map.of("a", n(1))))), holding(new int[1]),
                new Clean() {
                    @Override
                    void use() {
                        Quiet.five();
                        List<Integer> l = new ArrayList<>();
                        l.add(1);
                        l.replaceAll(i -> i + 1);
                        l.sort(java.util.Comparator.reverseOrder());
                        String text = "a" + l.get(0).toString() + Color.RED.toString()
                                + new Pair(1, "b").toString();
                    }
                })) {
            Report r = answered(PROVED, of(m).run(), Answer.ASSUMPTION);
            assertEquals(1, r.programs());
        }
    }

    /** The compiler's code for assert and try with resources, copies of lists, and maps with an order. */
    @Test
    void scan_acceptsAssertCloseCopyAndOrderedMaps() {
        for (StateMachine m : List.of(new Clean() {
            @Override
            void use() {
                assert State.ERR != null : "no " + State.ERR.control();
            }
        }, new Clean() {
            @Override
            void use() {
                try (Resource a = new Resource(); Resource b = Resource.make()) {
                    a.five();
                }
            }
        }, new Clean() {
            @Override
            void use() {
                List<Integer> l = new ArrayList<>(List.of(2, 1));
                l.addAll(List.copyOf(l));
                for (int i : new java.util.ArrayDeque<>(l)) {
                    l.set(0, i);
                }
            }
        }, new Clean() {
            @Override
            void use() {
                Map<String, Integer> linked = new java.util.LinkedHashMap<>();
                linked.put("b", 1);
                Map<String, Integer> sorted = new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
                sorted.putAll(linked);
                int sum = 0;
                for (Map.Entry<String, Integer> e : linked.entrySet()) {
                    sum += e.getValue() + sorted.get(e.getKey());
                }
                for (String k : sorted.keySet()) {
                    sum += k.length();
                }
                for (int v : sorted.values()) {
                    sum += v;
                }
            }
        }, holding(new java.util.TreeMap<>(Map.of("a", 1))))) {
            answered(PROVED, of(m).run(), Answer.ASSUMPTION);
        }
    }

    @Test
    void failedAssert_isTheErrorState() {
        Clean m = new Clean() {
            @Override
            void use() {
                assert State.ERR == null : "no";
            }
        };
        Report r = answered(Answer.FAILED, of(m).run(), "no");
        assertEquals(Counterexample.Kind.ERROR_STATE, r.results().get(0).counterexample().kind());
        ClassLoader loader = C5ScanSmokeTest.class.getClassLoader();
        loader.setClassAssertionStatus(C5ScanSmokeTest.class.getName(), false);
        try {
            refused("assertions are disabled for org.mpi_sws.jmc.mp.obligation.C5ScanSmokeTest", m);
        } finally {
            loader.setClassAssertionStatus(C5ScanSmokeTest.class.getName(), true);
        }
    }

    static final class OffFirst {
        static int one() {
            assert State.ERR == null : "wrong";
            return 1;
        }
    }

    static final class OffInTheRun {
        static int one() {
            assert State.ERR == null : "wrong";
            return 1;
        }
    }

    /** What counts is the flag of the class, not the status that a class would get now. */
    @Test
    void classInitialisedWithoutAssertions_isUnsupported() {
        ClassLoader loader = C5ScanSmokeTest.class.getClassLoader();
        String name = C5ScanSmokeTest.class.getName();
        loader.setClassAssertionStatus(name, false);
        try {
            OffFirst.one();
        } finally {
            loader.setClassAssertionStatus(name, true);
        }
        refused("assertions were disabled when", new Clean() {
            @Override
            void use() {
                OffFirst.one();
            }
        });
        // Switched off between the scan and the first use.
        ObligationRunner r = of(new Clean() {
            @Override
            void use() {
                OffInTheRun.one();
            }
        });
        r.onStrategy = s -> loader.setClassAssertionStatus(name, false);
        try {
            Report report = answered(Answer.UNSUPPORTED, r.run(), "assertions were disabled when");
            assertEquals(1, report.programs());
        } finally {
            loader.setClassAssertionStatus(name, true);
        }
    }

    static final class RefusedAndHidden {
        static final int VALUE = make();

        private static int make() {
            org.mpi_sws.jmc.runtime.JmcRefusal.refuse("a call in a hidden initialiser");
            return 1;
        }

        static void use() { }
    }

    /** Also without the refusals of the scan: a program that hides the error of an unusable class is never proved. */
    @Test
    void hiddenUnusableClass_isUnsupported() {
        for (int i = 0; i < 2; i++) {
            State s = State.of("s", n(0));
            Report r = unscanned(StateMachineProgram.builder().process("P", s, new Clean() {
                @Override
                void use() {
                    try {
                        RefusedAndHidden.use();
                    } catch (LinkageError e) {
                        return;
                    }
                }
            }).build(), 1, at("B", State.of("s", X)), at("C", State.of("s", X))).run();
            assertEquals(List.of(Answer.UNSUPPORTED, Answer.UNSUPPORTED),
                    r.results().stream().map(Result::answer).toList(), r.toString());
            assertTrue(r.results().get(1).reason().contains("$RefusedAndHidden may have failed"), r.toString());
        }
    }

    @Test
    void scan_refusesWhatLooksAlike() {
        refused("java.lang.Class.desiredAssertionStatus", new Clean() {
            @Override
            void use() {
                C5ScanSmokeTest.class.desiredAssertionStatus();
            }
        });
        refused("a catch of java.lang.Throwable", new Clean() {
            @Override
            void use() {
                Resource r = new Resource();
                try {
                    r.five();
                } catch (Throwable t) {
                    r.close();
                }
            }
        });
        refused("addSuppressed", new Clean() {
            @Override
            void use() {
                new RuntimeException().addSuppressed(new RuntimeException());
            }
        });
        refused("nanoTime", new Clean() {
            @Override
            void use() {
                try (Slow s = new Slow()) {
                    s.getClass();
                }
            }
        });
        refused("java.util.HashMap.<init>()", new Clean() {
            @Override
            void use() {
                new java.util.HashMap<String, Integer>().get("a");
            }
        });
        refused("java.util.Map.of(", new Clean() {
            @Override
            void use() {
                Map.of("a", 1).equals(null);
            }
        });
        refused("not known to be a value", holding(Map.of("a", 1, "b", 2)));
        // The collection calls the method of the key; with a list the order is that of the list.
        refused("$Key.equals of its own", new Clean() {
            @Override
            void use() {
                new java.util.LinkedHashMap<Key, Integer>().get(new Key());
            }
        });
        answered(PROVED, of(new Clean() {
            @Override
            void use() {
                new ArrayList<>(List.of(new Key())).contains(new Key());
            }
        }).run(), Answer.ASSUMPTION);
        answered(PROVED, of(new Clean() {
            @Override
            void use() {
                new java.util.LinkedHashMap<Pair, Color>().put(new Pair(1, "a"), Color.RED);
            }
        }).run(), Answer.ASSUMPTION);
        refused("nanoTime", new Clean() {
            @Override
            void use() {
                new java.util.TreeMap<Integer, Integer>((a, b) -> (int) System.nanoTime()).put(1, 1);
            }
        });
        refused("nanoTime", holding(Slow.sorted()));
    }

    /** JMC refuses nothing outside a check, and a class with a refused initialiser is unusable from then on. */
    @Test
    void randomMadeBefore_andUnusableClass_areUnsupported() {
        refused("an object of java.util.Random", new Clean() {
            private final Random made = new Random();

            @Override
            void use() {
                made.nextInt();
            }
        });
        refused("java.util.Random.nextInt()", new Clean() {
            @Override
            void use() {
                Holder.kept.nextInt();
            }
        });
        refused("a catch of java.lang.NoClassDefFoundError", new Clean() {
            @Override
            void use() {
                try {
                    Helper.seven();
                } catch (NoClassDefFoundError e) {
                    throw new AssertionError("wrong");
                }
            }
        });
        // Each pair, and a second runner: the first use refuses, all later ones find an unusable class.
        Clean m = new Clean() {
            @Override
            void use() {
                RefusedInitialiser.use();
            }
        };
        State s = State.of("s", n(0));
        for (int i = 0; i < 2; i++) {
            Report r = unscanned(StateMachineProgram.builder().process("P", s, m).build(), 1, at("B", State.of("s", X)),
                    at("C", State.of("s", X))).run();
            assertEquals(List.of(Answer.UNSUPPORTED, Answer.UNSUPPORTED),
                    r.results().stream().map(Result::answer).toList(), r.toString());
            assertTrue(r.results().get(1).reason().contains("$RefusedInitialiser may have failed"), r.toString());
        }
    }

    /** One check at a time: a runner inside a check does not replace the record of that check. */
    @Test
    void runnerInACheck_isRefused() {
        JmcRefusal.begin();
        try {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> of(holding("a")).run());
            assertTrue(JmcRefusal.inACheck());
        } finally {
            JmcRefusal.end();
        }
        answered(PROVED, of(holding("a")).run(), Answer.ASSUMPTION);
    }

    @Test
    void scan_refusesBeforeARun() throws Exception {
        refused("java.util.Random.<init>", new Clean() {
            @Override
            void use() {
                new Random();
            }
        });
        refused("java.util.Random.<init>", new Clean() {
            @Override
            void use() {
                if (getClass() == null) {
                    new Random().nextInt();
                }
            }
        });
        refused("java.lang.Math.random", new Clean() {
            @Override
            void use() {
                Math.random();
            }
        });
        refused("java.lang.StrictMath.random", new Clean() {
            @Override
            void use() {
                StrictMath.random();
            }
        });
        refused("ThreadLocalRandom.current", new Clean() {
            @Override
            void use() {
                java.util.concurrent.ThreadLocalRandom.current();
            }
        });
        refused("java.util.SplittableRandom.<init>", new Clean() {
            @Override
            void use() {
                new java.util.SplittableRandom();
            }
        });
        refused("java.security.SecureRandom.<init>", new Clean() {
            @Override
            void use() {
                new java.security.SecureRandom();
            }
        });
        refused("java.util.UUID.randomUUID", new Clean() {
            @Override
            void use() {
                java.util.UUID.randomUUID();
            }
        });
        refused("java.lang.System.nanoTime", new Clean() {
            @Override
            void use() {
                System.nanoTime();
            }
        });
        refused("java.lang.System.currentTimeMillis", new Clean() {
            @Override
            void use() {
                System.currentTimeMillis();
            }
        });
        refused("java.lang.System.identityHashCode", new Clean() {
            @Override
            void use() {
                System.identityHashCode(this);
            }
        });
        refused("java.time.Instant.now", new Clean() {
            @Override
            void use() {
                java.time.Instant.now();
            }
        });
        refused("java.time.LocalDate.now", new Clean() {
            @Override
            void use() {
                java.time.LocalDate.now();
            }
        });
        refused("java.time.Clock.systemUTC", new Clean() {
            @Override
            void use() {
                java.time.Clock.systemUTC();
            }
        });
        refused("java.util.Date.<init>", new Clean() {
            @Override
            void use() {
                new java.util.Date();
            }
        });
        refused("java.util.Collections.shuffle", new Clean() {
            @Override
            void use() {
                java.util.Collections.shuffle(new ArrayList<>());
            }
        });
        refused("java.lang.Thread.<init>", new Clean() {
            @Override
            void use() {
                new Thread(() -> { });
            }
        });
        refused("java.util.concurrent.Executors.newCachedThreadPool", new Clean() {
            @Override
            void use() {
                java.util.concurrent.Executors.newCachedThreadPool();
            }
        });
        refused("java.lang.Class.forName", new Clean() {
            @Override
            void use() {
                try {
                    Class.forName("x");
                } catch (ClassNotFoundException e) {
                    // Not used.
                }
            }
        });
        refused("currentTimeMillis() in org.mpi_sws.jmc.mp.obligation.C5ScanSmokeTest$Helper.time", new Clean() {
            @Override
            void use() {
                Helper.time();
            }
        });
        refused("nanoTime() in org.mpi_sws.jmc.mp.obligation.C5ScanSmokeTest$Helper.<clinit>", new Clean() {
            @Override
            void use() {
                Helper.seven();
            }
        });
        refused("C5ScanSmokeTest$WithDefault.value", new Clean() {
            @Override
            void use() {
                WithDefault d = new Implementation();
                d.value();
            }
        });
        refused("C5ScanSmokeTest$Parent.id", new Clean() {
            @Override
            void use() {
                new Child().id();
            }
        });
        refused("C5ScanSmokeTest$OwnRandom, which is not known", new Clean() {
            @Override
            void use() {
                new OwnRandom();
            }
        });
        refused("nanoTime", new Clean() {
            @Override
            void use() {
                IntSupplier i = () -> (int) System.nanoTime();
            }
        });
        refused("nanoTime", new Clean() {
            @Override
            void use() {
                java.util.function.LongSupplier i = System::nanoTime;
            }
        });
        refused("Native.unknown", new Clean() {
            @Override
            void use() {
                Native.unknown();
            }
        });
        refused("a catch of java.lang.StackOverflowError", new Clean() {
            @Override
            void use() {
                try {
                    use();
                } catch (StackOverflowError e) {
                    return;
                }
            }
        });
        for (StateMachine m : List.of(new Clean() {
            @Override
            void use() {
                String text = new String(new byte[1]);
            }
        }, new Clean() {
            @Override
            void use() {
                new Random(5).nextInt();
            }
        }, new Clean() {
            @Override
            void use() {
                Calendar.getInstance();
            }
        }, new Clean() {
            @Override
            void use() {
                new Object().hashCode();
            }
        }, new Clean() {
            @Override
            void use() {
                String text = "a" + new Plainest();
            }
        }, new Clean() {
            @Override
            void use() {
                new Hiding(this).toString();
            }
        }, new Clean() {
            @Override
            void use() {
                String.valueOf((Object) this);
            }
        }, new Clean() {
            @Override
            void use() {
                String text = String.join("", java.util.Set.of("a", "b"));
            }
        }, new Clean() {
            @Override
            void use() {
                Shows shows = new Shown();
                shows.hashCode();
            }
        }, holding(new AtomicInteger()), holding(new java.util.concurrent.atomic.AtomicReferenceArray<>(1)),
                holding(new java.util.concurrent.PriorityBlockingQueue<>()), holding(new java.util.TreeSet<>()))) {
            refused("not known to be a", m);
        }
        refused("java.util.Set.of(", new Clean() {
            @Override
            void use() {
                for (Object o : java.util.Set.of("a", "b")) {
                    o.getClass();
                }
            }
        });
        // Held, directly or through other objects.
        refused("an object of java.util.Random", holding(new Random(1)));
        refused("an object of java.util.Random", holding(new Holder(new Random(1))));
        refused("an object of java.util.Random",
                holding(new java.util.TreeMap<>(Map.of("a", List.of(new Object[] {new Random(1)})))));
        refused("nanoTime", supplied(() -> (int) System.nanoTime()));
        Function<Integer, Integer> hidden = Function.<Integer>identity().andThen(i -> i);
        refused("not known to be a value", holding(hidden));
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            refused("not known to be a value", holding(pool));
        } finally {
            pool.shutdown();
        }
        refused("java.util.Random", new Clean() {
            @Override
            void use() {
                Holder.kept.nextInt();
            }
        });
    }

    /** What changes between two immediate calls is found, if the call raises no event. */
    @Test
    void codeThatIsNoFunction_isUnsupported() {
        State s0 = State.of("s", n(0));
        Operation a = choose(Value.of("a"), Value.of("b"));
        AtomicInteger field = new AtomicInteger();
        List<StateMachineProgram> programs = List.of(
                one(s0, s -> a, (s, v) -> State.of("s", n(new java.util.Random().nextLong()))),
                one(s0, s -> send("P", Value.of("m", n(new java.util.Random().nextLong()))), (s, v) -> s),
                one(s0, s -> a, (s, v) -> State.of("s", n(field.incrementAndGet()))),
                one(s0, s -> a, (s, v) -> {
                    if (field.incrementAndGet() % 2 == 1) {
                        throw new AssertionError("every second time");
                    }
                    return s;
                }));
        for (int i = 0; i < programs.size(); i++) {
            field.set(i == 3 ? 1 : 0);
            neverPlain(answered(Answer.UNSUPPORTED, unscanned(programs.get(i), 1, at("B", State.of("s", X))).run(),
                    "is not a function"));
        }
    }

    /** Prints how often code that is no function is proved with the assumption; it must never be proved without. */
    @Test
    void ratesOfUnseenNondeterminism() {
        AtomicInteger runs = new AtomicInteger();
        Map<String, Function<State, Boolean>> wrong = new java.util.LinkedHashMap<>();
        wrong.put("random 1 of 64", s -> new java.util.Random().nextInt(64) == 0);
        wrong.put("random 1 of 2", s -> new java.util.Random().nextInt(2) == 0);
        wrong.put("clock, odd millisecond", s -> System.currentTimeMillis() % 2 == 1);
        wrong.put("static counter, 1 call in 5", s -> runs.incrementAndGet() % 5 == 0);
        wrong.put("identityHashCode, odd", s -> System.identityHashCode(s) % 2 == 1);
        for (Map.Entry<String, Function<State, Boolean>> w : wrong.entrySet()) {
            for (boolean condition : new boolean[] {false, true}) {
                for (int k : new int[] {1, 4}) {
                    StateMachineProgram p = one(State.of("s", n(0)), s -> choose(Value.of("a"), Value.of("b")),
                            (s, v) -> {
                                if (condition) {
                                    Symbolic.eval(s.get(0).gt(0));
                                }
                                return w.getValue().apply(s) ? State.ERR : s;
                            });
                    Map<String, Integer> n = new java.util.TreeMap<>();
                    for (int i = 0; i < 40; i++) {
                        Report r = unscanned(p, k, at("B", State.of("s", X))).run();
                        neverPlain(r);
                        n.merge(r.answer().name(), 1, Integer::sum);
                    }
                    System.out.println("C5 RATE " + w.getKey() + (condition ? ", with" : ", without")
                            + " a condition, K=" + k + ": " + n);
                }
            }
        }
    }

    /** What cannot be seen: the same value in both calls, or a call with a condition. The answer has the assumption. */
    @Test
    void unseenRandomValue_isNeverPlainlyProved() {
        State s0 = State.of("s", n(0));
        Operation a = choose(Value.of("a"), Value.of("b"));
        AtomicInteger field = new AtomicInteger();
        StateMachineProgram stable = one(s0, s -> a, (s, v) -> field.get() == 0 ? s : State.ERR);
        StateMachineProgram condition = one(s0, s -> a, (s, v) -> {
            Symbolic.eval(s.get(0).gt(0));
            // Another value in no call of a run.
            return State.of("s", n(field.get()));
        });
        for (StateMachineProgram p : List.of(stable, condition)) {
            Report r = answered(PROVED, unscanned(p, 1, at("B", State.of("s", X))).run(), Answer.ASSUMPTION);
            assertTrue(r.results().get(0).toString().contains(Answer.ASSUMPTION), r.toString());
            neverPlain(r);
        }
        neverPlain(unscanned(requestReply(), 1, t0(L.lt(X)), t1(SymBool.of(true)), t2(), t3()).run());
    }

    /**
     * A thread that lives at the end of an execution is refused, whatever it does and whatever else happened. JMC waits
     * for it at the end of the check, for at most 1 s: a call that it refuses then is the reason, or else that the
     * thread still runs. A thread that waits without a limit is at rest for JMC; only the look of the obligation itself
     * finds it.
     */
    @Test
    void plainThread_isUnsupported() throws Exception {
        plainThread(() -> {
            Thread.sleep(60);
            JmcRefusal.refuse("late");
        }, "JMC refused a call of the program: not supported: late");
        plainThread(() -> Thread.sleep(60_000), "still runs at the end of the check (java.lang.Thread \"mine\"");
        plainThread(() -> new CountDownLatch(1).await(), "the thread \"mine\" began during the run and is no process");
        answered(PROVED, unscannedAll(requestReply(), 1, requestReplyTemplates()).run());
    }

    private static void plainThread(Executable body, String text) throws Exception {
        Operation a = choose(Value.of("a"), Value.of("b"));
        List<Thread> started = java.util.Collections.synchronizedList(new ArrayList<>());
        Runnable start = () -> {
            Thread t = new Thread(() -> {
                try {
                    body.execute();
                } catch (Throwable e) {
                    // The end.
                }
            }, "mine");
            started.add(t);
            t.start();
        };
        for (State end : List.of(State.of("s", X), State.ERR)) {
            Report r = answered(Answer.UNSUPPORTED, unscanned(one(State.of("s", n(0)), s -> a,
                    (s, v) -> after(start, end.isError() ? end : s)), 1, at("B", State.of("s", X))).run(), text);
            neverPlain(r);
            for (Thread t : List.copyOf(started)) {
                t.interrupt();
                t.join();
            }
        }
    }

    /** Different results for the same arguments, in different executions or budgets, also in calls with a condition. */
    @Test
    void resultsThatDifferBetweenCalls_areUnsupported() {
        State s0 = State.of("s", n(0));
        Operation a = choose(Value.of("a"), Value.of("b"));
        AtomicInteger calls = new AtomicInteger();
        Template b = at("B", State.of("s", X));
        List<StateMachineProgram> programs = List.of(
                // Another state, another next condition, err; each only in one call, after the same outcomes.
                one(s0, s -> a, (s, v) -> {
                    Symbolic.eval(s.get(0).gt(0));
                    return State.of("s", s.get(0).plus(calls.incrementAndGet()));
                }),
                one(s0, s -> a, (s, v) -> {
                    Symbolic.eval(s.get(0).gt(0));
                    Symbolic.eval(s.get(0).gt(calls.incrementAndGet()));
                    return s;
                }),
                one(s0, s -> a, (s, v) -> {
                    Symbolic.eval(s.get(0).gt(0));
                    return calls.incrementAndGet() == 2 ? State.ERR : s;
                }),
                one(s0, s -> {
                    Symbolic.eval(s.get(0).gt(calls.incrementAndGet()));
                    return a;
                }, (s, v) -> s));
        for (int i = 0; i < programs.size(); i++) {
            calls.set(0);
            Report r = answered(Answer.UNSUPPORTED, unscanned(programs.get(i), 2, b).run(), "is not a function",
                    "process P", "in one call and", i == 3 ? "operation in the state s(" : "next in the state s(");
            neverPlain(r);
        }
        // Between two budgets: each has one execution, and the second call of each gives the same.
        AtomicInteger runs = new AtomicInteger();
        StateMachine m = machine(s -> send("P", Value.of("m")), (s, v) -> State.of("s", n(runs.get())));
        StateMachineProgram two = StateMachineProgram.builder().process("P", s0, m).process("Q", s0,
                machine(s -> stop(), (s, v) -> s)).build();
        Template of2 = Template.named("B").state("P", State.of("s", X)).state("Q", State.of("s", L)).build();
        ObligationRunner r = unscanned(two, 2, of2);
        r.onStrategy = s -> runs.incrementAndGet();
        Report report = r.run();
        assertEquals(Answer.UNSUPPORTED, report.result("B", 1, 1).answer(), report.toString());
    }

    enum Plain { A, B }

    enum Mutable {
        A;
        int count;
    }

    enum Bodies {
        A {
            int count;
        }
    }

    static final class Fields {
        static final int NUMBER = Integer.parseInt("3");
        static final State STATE = State.of("s", n(0));
        static final int[] ARRAY = {1};
        static final AtomicInteger ATOMIC = new AtomicInteger();
        static final Map<String, String> MAP = new java.util.HashMap<>();
        static final Object OBJECT = "";
        static int variable;
        final int own = 1;
        int changing;
    }

    /** The reads that the agent reports in rewritten code. Those of constants are no events for the layer. */
    @Test
    void readOfAConstant_isAccepted() {
        State s0 = State.of("s", n(0));
        Operation a = choose(Value.of("a"), Value.of("b"));
        String fields = Fields.class.getName().replace('.', '/');
        Object[][] reads = {{true, "org/mpi_sws/jmc/mp/obligation/State", "ERR", State.class, null},
            {true, "org/mpi_sws/jmc/mp/obligation/Value", "BOTTOM", Value.class, null},
            {true, fields, "NUMBER", int.class, null}, {true, fields, "STATE", State.class, null},
            {true, fields, "own", int.class, new Fields()},
            {true, Plain.class.getName().replace('.', '/'), "A", Plain.class, null},
            {false, Mutable.class.getName().replace('.', '/'), "A", Mutable.class, null},
            {false, Bodies.class.getName().replace('.', '/'), "A", Bodies.class, null},
            {false, fields, "ARRAY", int[].class, null}, {false, fields, "ATOMIC", AtomicInteger.class, null},
            {false, fields, "MAP", Map.class, null}, {false, fields, "OBJECT", Object.class, null},
            {false, fields, "variable", int.class, null}, {false, fields, "changing", int.class, new Fields()},
            {false, fields, "missing", int.class, null}, {false, "no/such/Class", "A", int.class, null}};
        for (Object[] r : reads) {
            Runnable read = () -> JmcRuntimeUtils.readEventWithoutYield(r[4], (String) r[1], (String) r[2],
                    ((Class<?>) r[3]).descriptorString());
            for (State end : List.of(s0, State.ERR)) {
                Answer expected = !(boolean) r[0] ? Answer.UNSUPPORTED : end.isError() ? Answer.FAILED : PROVED;
                String text = expected == Answer.UNSUPPORTED
                        ? "at the field " + ((String) r[1]).replace('/', '.') + "." + r[2] + ";" : "";
                answered(expected, unscanned(one(s0, s -> after(read, a),
                        (s, v) -> after(read, end.isError() ? end : s)), 1, at("B", State.of("s", X))).run(), text);
            }
        }
        // The read of a constant does not stand in the way of the second call.
        AtomicInteger calls = new AtomicInteger();
        neverPlain(answered(Answer.UNSUPPORTED, unscanned(one(s0, s -> a, (s, v) -> after(
                () -> JmcRuntimeUtils.readEventWithoutYield(null, fields, "NUMBER", "I"),
                State.of("s", n(calls.incrementAndGet())))), 1, at("B", State.of("s", X))).run(), "called again"));
    }

    // ---------------------------------------------------------------- repair after review s5

    /** F1: the program of the review. */
    static final class ComparesStates implements StateMachine {
        private final State idle = State.of("idle");

        @Override
        public Operation operation(State s) {
            return choose(Value.of("a"), Value.of("b"));
        }

        @Override
        public State next(State s, Value v) {
            if (s == idle) {
                throw new AssertionError();
            }
            return idle;
        }
    }

    enum Light {
        RED, GREEN;

        Light other() {
            return this == RED ? GREEN : RED;
        }
    }

    private static final String BY_IDENTITY = "compares two objects by identity";

    @Test
    void comparisonByIdentity_isUnsupported() {
        StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("idle"), new ComparesStates())
                .build();
        Report r = answered(Answer.UNSUPPORTED, runner(p, 1, at("I", State.of("idle"))).run(), BY_IDENTITY);
        assertEquals(0, r.programs());
        neverPlain(r);
        refused(BY_IDENTITY, new Clean() {
            @Override
            void use() {
                Integer a = 200;
                Integer b = 200;
                check(a != b);
            }
        });
        refused(BY_IDENTITY, new Clean() {
            @Override
            void use() {
                String a = "a";
                check(a.concat("b") == "ab");
            }
        });
        refused(BY_IDENTITY, new Clean() {
            @Override
            void use() {
                check(new int[1] == new int[1]);
            }
        });
        refused(BY_IDENTITY, new Clean() {
            @Override
            void use() {
                check((Object) getClass() == Clean.class);
            }
        });
        // The instruction before the comparison gives an enum, but the comparison is also reached from elsewhere.
        refused(BY_IDENTITY, new Clean() {
            @Override
            void use() {
                Object x = "x";
                Object y = "y";
                check(x == (x.equals(y) ? y : Light.RED));
            }
        });
    }

    private static void check(boolean anything) { }

    @Test
    void comparisonOfEnumsAndWithNull_isAccepted() {
        answered(PROVED, of(new Clean() {
            @Override
            void use() {
                Light a = Light.RED.other();
                Object o = a;
                check(a == Light.GREEN);
                check(Light.GREEN != a);
                check(o == Light.RED);
                check(Light.RED == a.other());
                check(o != null);
                check(null != o);
                if (a != Light.GREEN || a.other() != Light.RED) {
                    throw new AssertionError();
                }
            }
        }).run(), Answer.ASSUMPTION);
    }

    static final class First {
        static final int X = Second.y() + 1;
    }

    static final class Second {
        static final int Y = Between.x() + 1;

        static int y() {
            return Y;
        }
    }

    /** Has no initialiser itself. */
    static final class Between {
        static int x() {
            return First.X;
        }
    }

    static final class Third {
        static final int Z = Fourth.make();
    }

    static final class Fourth {
        static final int W = make();

        static int make() {
            return Quiet.five();
        }
    }

    /** F2. */
    @Test
    void initialisersThatNeedEachOther_areUnsupported() {
        refused("depend on each other; the values depend on the order of first use", new Clean() {
            @Override
            void use() {
                check(First.X == 1);
            }
        });
        answered(PROVED, of(new Clean() {
            @Override
            void use() {
                check(Third.Z == Fourth.W);
            }
        }).run(), Answer.ASSUMPTION);
    }

    @Test
    void bitsOfANaN_areUnsupported() {
        refused("java.lang.Double.doubleToRawLongBits", new Clean() {
            @Override
            void use() {
                Double.doubleToRawLongBits(1);
            }
        });
        refused("java.lang.Float.floatToRawIntBits", new Clean() {
            @Override
            void use() {
                Float.floatToRawIntBits(1);
            }
        });
    }

    /** F5: the look at the event throws, and the program hides that. */
    @Test
    void eventThatCannotBeExamined_isUnsupported() {
        Object bad = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("no text");
            }
        };
        StateMachineProgram p = one(State.of("s", n(0)), s -> choose(Value.of("a"), Value.of("b")), (s, v) -> {
            try {
                org.mpi_sws.jmc.runtime.JmcRuntime.updateEvent(new org.mpi_sws.jmc.runtime.JmcRuntimeEvent
                        .Builder().type(org.mpi_sws.jmc.runtime.JmcRuntimeEvent.Type.READ_EVENT)
                        .taskId(org.mpi_sws.jmc.runtime.JmcRuntime.currentTask())
                        .params(new java.util.HashMap<>(Map.of("owner", bad, "name", bad, "descriptor", bad)))
                        .build());
            } catch (RuntimeException e) {
                return s;
            }
            return s;
        });
        neverPlain(answered(Answer.UNSUPPORTED, unscanned(p, 1, at("B", State.of("s", X))).run(),
                "an event was raised that could not be examined"));
    }

    /** F6. */
    @Test
    void finallyThatHidesAnError_isUnsupported() {
        refused("a finally in", new Clean() {
            @SuppressWarnings("finally")
            @Override
            void use() {
                try {
                    Quiet.five();
                } finally {
                    return;
                }
            }
        });
        refused("a finally in", new Clean() {
            @SuppressWarnings("finally")
            @Override
            void use() {
                for (int i = 0; i < 2; i++) {
                    try {
                        Quiet.five();
                    } finally {
                        if (i == 0) {
                            continue;
                        }
                    }
                }
            }
        });
        answered(PROVED, of(new Clean() {
            private int all(int n) {
                synchronized (this) {
                    try {
                        try {
                            return Quiet.five();
                        } finally {
                            for (int i = 0; i < n; i++) {
                                try {
                                    Quiet.five();
                                } catch (IllegalStateException e) {
                                    n--;
                                } finally {
                                    Quiet.five();
                                }
                            }
                        }
                    } catch (IllegalArgumentException e) {
                        return 0;
                    }
                }
            }

            @Override
            void use() {
                all(2);
            }
        }).run(), Answer.ASSUMPTION);
    }

    /** F8: a variable that the program names like the parameter of the template is not taken for it. */
    @Test
    void variableOfTheProgram_isUnsupported() {
        for (String name : List.of("B.x", "x")) {
            SymInt made = SymInt.variable(name);
            StateMachine makes = new Clean() {
                @Override
                void use() { }

                @Override
                public State next(State s, Value v) {
                    return State.of("s", SymInt.variable(name));
                }
            };
            refused("SymInt.variable in", makes);
            StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("s", n(0)), makes).build();
            Report r = answered(Answer.UNSUPPORTED, unscanned(p, 1, at("B", State.of("s", X))).run(),
                    "do not come from the template");
            assertTrue(r.toString().contains("[" + name + "]"), r.toString());
            for (StateMachine m : List.of(holding(made), holding(State.of("s", made)), holding(List.of(made.eq(1))),
                    holding(send("P", Value.of("m", made))))) {
                if (name.equals("B.x")) {
                    refused("do not come from the template", m);
                } else {
                    // Such a term can be a pattern in which the code puts its data.
                    answered(PROVED, of(m).run(), Answer.ASSUMPTION);
                }
            }
        }
        answered(PROVED, of(holding(State.of("s", n(1)))).run(), Answer.ASSUMPTION);
    }

    abstract static class Reads extends Clean {
        abstract boolean bad(State s);

        @Override
        void use() { }

        @Override
        public State next(State s, Value v) {
            return bad(s) ? State.ERR : s;
        }
    }

    /** F7: maps of JMC, and whatever else of it is not listed. */
    @Test
    void restOfJmc_isUnsupported() {
        refused("ProverState", new Clean() {
            @Override
            void use() {
                new org.mpi_sws.jmc.solver.ProverState(null).symIntVariableMap.size();
            }
        });
        refused("Operation$Receive", new Clean() {
            @Override
            void use() {
                ((Operation.Receive) Operation.receive("a", "b")).kinds();
            }
        });
        refused("JmcRandom", new Clean() {
            @Override
            void use() {
                new org.mpi_sws.jmc.api.util.JmcRandom();
            }
        });
        refused("an object of org.mpi_sws.jmc.", holding(new org.mpi_sws.jmc.solver.ProverState(null)));
        // What shows the structure of a term, and events that are not those of the operation.
        refused("State.equals in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.equals(State.of("s", SymInt.of(0)));
            }
        });
        refused("State.hashCode in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.hashCode() == 0;
            }
        });
        refused("State.toString in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.toString().isEmpty();
            }
        });
        refused("SymInt.equals in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.get(0).equals(SymInt.of(0));
            }
        });
        refused("SymInt.isConstant in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.get(0).isConstant();
            }
        });
        refused("SymInt.kind in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.get(0).kind() == SymInt.Kind.CONSTANT;
            }
        });
        refused("SymInt.text in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.get(0).text().isEmpty();
            }
        });
        refused("SymInt.name in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.get(0).name() == null;
            }
        });
        refused("SymBool.equals in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.get(0).eq(0).equals(SymBool.of(true));
            }
        });
        refused("SymBool.isConstant in", new Reads() {
            @Override
            boolean bad(State s) {
                return s.get(0).eq(0).isConstant();
            }
        });
        refused("Nondet.chooseBoolean in", new Reads() {
            @Override
            boolean bad(State s) {
                return org.mpi_sws.jmc.api.mp.Nondet.chooseBoolean();
            }
        });
        refused("JmcRefusal.inACheck in", new Reads() {
            @Override
            boolean bad(State s) {
                return JmcRefusal.inACheck();
            }
        });
        refused("Symbolic.assume in", new Clean() {
            @Override
            void use() {
                Symbolic.assume(SymBool.of(true));
            }
        });
        // The comparison that is meant instead.
        Report r = answered(Answer.FAILED, of(new Reads() {
            @Override
            boolean bad(State s) {
                return s.control().equals("s") && Symbolic.eval(s.get(0).eq(0));
            }
        }).run());
        assertEquals("{x=0}", r.results().get(0).counterexample().values().toString());
    }

    enum Late {
        ONE;

        static {
            Holder.class.getName();
            System.nanoTime();
        }
    }

    static final class Begins {
        static final Class<?> OTHER = Ends.class;
    }

    static final class Ends {
        static final int N = Begins.OTHER == null ? 0 : 1;
    }

    /** F9: a class constant is a use of the class, also as an argument of a dynamic call and in a held object. */
    @Test
    void classConstant_isAUse() {
        refused("Class.getName", new Clean() {
            @Override
            void use() {
                Object late = Late.class;
            }
        });
        refused("Class.getName", holding(Late.class));
        refused("Class.getName", new Clean() {
            @Override
            void use() {
                java.util.function.Function<Late, Integer> f = x -> 1;
            }
        });
        refused("java.lang.Enum.valueOf", new Clean() {
            @Override
            void use() {
                Enum<?> e = Enum.valueOf(Color.class, "RED");
            }
        });
        refused("depend on each other", new Clean() {
            @Override
            void use() {
                int n = Ends.N;
            }
        });
        refused("obligation.Template", new Clean() {
            @Override
            void use() {
                Object c = Template.class;
            }
        });
        answered(PROVED, of(new Clean() {
            @Override
            void use() {
                Object c = Color.class;
                Object d = Color[].class;
                Object e = String.class;
                Color red = Color.valueOf("RED");
                for (Color x : Color.values()) {
                    switch (x) {
                        case RED -> x.name();
                        default -> x.ordinal();
                    }
                }
            }
        }).run(), Answer.ASSUMPTION);
    }

    /** N1: the product of two terms throws an exception if none is a constant, which shows their structure. */
    @Test
    void productOfTerms_isUnsupported() {
        StateMachine m = new StateMachine() {
            @Override
            public Operation operation(State s) {
                return Operation.choose(Value.of("a"), Value.of("b"));
            }

            @Override
            public State next(State s, Value v) {
                try {
                    s.get(0).times(s.get(0));
                } catch (IllegalArgumentException e) {
                    return s;
                }
                throw new AssertionError();
            }
        };
        refused("write x.times(2) instead of", m);
        refused("JmcAssert.check(JmcBooleanFormula) in", new Clean() {
            @Override
            void use() {
                JmcAssert.check((JmcBooleanFormula) null);
            }
        });
        refused("JmcAssert.check(JmcBooleanFormula, String) in", new Clean() {
            @Override
            void use() {
                JmcAssert.check((JmcBooleanFormula) null, "");
            }
        });
        refused("SymInt.times(SymInt) in", new Clean() {
            @Override
            void use() {
                java.util.function.BinaryOperator<SymInt> f = SymInt::times;
            }
        });
        answered(PROVED, of(new Clean() {
            @Override
            void use() {
                SymInt.of(2).times(3).times(java.math.BigInteger.TWO);
            }
        }).run(), Answer.ASSUMPTION);
    }
}
