package org.mpi_sws.jmc.test.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Accesses to fields in the arguments of {@code super(...)} and {@code this(...)}. They run before the
 * object of the constructor is initialised, but touch other objects or static fields.
 */
public class ConstructorArgumentsTest {

    static class Counter {
        int count;
        static int total;
    }

    static class Base {
        final int number;

        Base(int number) {
            this.number = number;
        }
    }

    static class OfObject extends Base {
        OfObject(Counter counter) {
            super(counter.count++);
        }
    }

    static class OfStatic extends Base {
        OfStatic() {
            super(Counter.total++);
        }
    }

    static class OfThisCall extends Base {
        OfThisCall(Counter counter) {
            this(counter.count++, 0);
        }

        private OfThisCall(int number, int other) {
            super(number + other);
        }
    }

    /** The field belongs to the class of the constructor, but to another object of it. */
    static class OfSameClass extends Base {
        int next;

        OfSameClass(OfSameClass other) {
            super(other == null ? 0 : other.next++);
        }
    }

    /** The compiler writes the captured variables before the call of super. */
    static Base captured(Counter counter, int by) {
        class Local extends Base {
            Local() {
                super(counter.count++);
            }

            @Override
            public String toString() {
                return "by " + by;
            }
        }
        return new Local();
    }

    /** The arguments make another object before the access. */
    static class AfterNewObject extends Base {
        AfterNewObject(Counter counter) {
            super(new Base(1).number + new Base(2).number + counter.count++);
        }
    }

    static class Wide {
        long count;
        static double total;
    }

    /** Values that take two places on the stack. */
    static class OfWide extends Base {
        OfWide(Wide wide) {
            super((int) (wide.count++ + Wide.total++));
        }
    }

    /** An inner class with a captured variable whose arguments touch the outer object. */
    class Inner {
        int touched;

        Base make(int by) {
            class Local extends Base {
                Local() {
                    super(Inner.this.touched++);
                }

                @Override
                public String toString() {
                    return "by " + by + touched;
                }
            }
            return new Local();
        }
    }

    private static Runnable step(String kind, Counter counter, OfSameClass same) {
        return switch (kind) {
            case "object" -> () -> new OfObject(counter);
            case "static" -> OfStatic::new;
            case "this" -> () -> new OfThisCall(counter);
            case "same class" -> () -> new OfSameClass(same);
            case "after new" -> () -> new AfterNewObject(counter);
            case "captured" -> () -> captured(counter, 1).toString();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Two threads count without a lock: one count can be lost. */
    private static void program(String kind) {
        Counter counter = new Counter();
        OfSameClass same = new OfSameClass(null);
        Counter.total = 0;
        Thread thread = new Thread(step(kind, counter, same));
        thread.start();
        step(kind, counter, same).run();
        join(thread);
        if (counter.count + same.next + Counter.total != 2) {
            throw new AssertionError("lost count");
        }
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(200)
                                .seed(1L)
                                .build());
        return assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () -> checker.check(new JmcFunctionalTestTarget("arguments", program::run)));
    }

    @ParameterizedTest
    @CsvSource({
        "trust, object", "trust, static", "trust, this", "trust, same class", "trust, captured",
        "trust, after new", "random, after new",
        "random, object", "random, static", "random, this", "random, same class", "random, captured",
        "pct, object", "pct, static"
    })
    public void theLostCountIsFound(String strategy, String kind) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, () -> program(kind)));
        assertTrue(thrown.getMessage().contains("lost count"), thrown.getMessage());
    }

    /** The values are right in one thread. */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    public void theValuesAreKept(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    Wide wide = new Wide();
                    wide.count = 5;
                    Wide.total = 2;
                    assertEquals(7, new OfWide(wide).number);
                    assertEquals(9, new OfWide(wide).number);
                    assertEquals(7, wide.count);
                    assertEquals(4.0, Wide.total);
                    Inner inner = new ConstructorArgumentsTest().new Inner();
                    assertEquals("by 31", inner.make(3).toString());
                    assertEquals(1, inner.make(3).number);
                    assertEquals(2, inner.touched);
                });
    }

    /** One thread reads what the other one writes: before or after the write. */
    @ParameterizedTest
    @ValueSource(strings = {"object", "static", "this", "same class", "captured", "after new"})
    public void trustSeesTheAccesses(String kind) throws Exception {
        JmcModelCheckerReport report =
                check(
                        "trust",
                        () -> {
                            Counter counter = new Counter();
                            OfSameClass same = new OfSameClass(null);
                            Counter.total = 0;
                            Thread thread = new Thread(step(kind, counter, same));
                            thread.start();
                            int read =
                                    switch (kind) {
                                        case "static" -> Counter.total;
                                        case "same class" -> same.next;
                                        default -> counter.count;
                                    };
                            assertTrue(read == 0 || read == 1);
                            join(thread);
                        });
        assertEquals(2, report.getTotalIterations(), "executions");
    }
}
