package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Point;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** The agent makes no events in the code of an enum. The result says so if that code uses fields of other classes. */
class EnumCodeTest {

    static class Base {
        int x;
    }

    static class Cell extends Base {
        final int same;

        Cell() {
            same = 1;
        }

        int get() {
            return x;
        }

        void set(int value) {
            x = value;
        }
    }

    static class Shared {
        static int x;
    }

    interface Holder {
        Integer HELD = Integer.valueOf(3000);
    }

    enum ByFields {
        ONE;

        void add(Cell c) {
            int old = c.x;
            c.x = old + 1;
        }
    }

    enum ByLambda {
        ONE;

        void add(Cell c) {
            Runnable r = () -> c.x++;
            r.run();
        }
    }

    enum WithBody {
        ONE {
            @Override
            void add(Cell c) {
                c.x++;
            }
        };

        abstract void add(Cell c);
    }

    enum OfClass {
        ONE;

        void add(Cell c) {
            Shared.x++;
        }
    }

    enum OfALibrary {
        ONE;

        void add(Cell c) {
            new Point().x++;
        }
    }

    enum ByMethods {
        ONE;

        void add(Cell c) {
            int old = c.get();
            c.set(old + 1);
        }
    }

    enum Quiet {
        ONE,
        TWO;

        static final Integer COUNT = Integer.valueOf(2000);
        private final int own;

        Quiet() {
            own = 3;
        }

        void add(Cell c) {
            if (c.same + own + TWO.own + values().length + COUNT + ByFields.ONE.ordinal() + Holder.HELD != 5009) {
                throw new AssertionError("wrong sum");
            }
            System.out.flush();
        }
    }

    private static JmcModelCheckerReport check(String strategy, Consumer<Cell> add, int expected)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(200)
                                .seed(1L)
                                .reportPath("build/test-results/enum-code")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "enum",
                                () -> {
                                    Cell cell = new Cell();
                                    Thread other = new Thread(() -> add.accept(cell));
                                    other.start();
                                    add.accept(cell);
                                    try {
                                        other.join();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                    if (cell.get() != expected) {
                                        throw new AssertionError("a lost update");
                                    }
                                }));
    }

    private static void isNamed(String strategy, Class<?> type, Consumer<Cell> add, int expected)
            throws JmcCheckerException {
        String limit =
                "the code of the enum " + type.getName() + " reads or writes fields of other classes, which JMC does not see";
        JmcModelCheckerReport report = check(strategy, add, expected);
        assertEquals(List.of(limit), List.copyOf(report.getLimits()));
        assertEquals(strategy.equals("trust") ? limit : null, report.getIncomplete());
    }

    /** The two updates race, and no execution shows it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void anEnumThatUsesFieldsIsALimit(String strategy) throws JmcCheckerException {
        isNamed(strategy, ByFields.class, c -> ByFields.ONE.add(c), 2);
        isNamed(strategy, ByLambda.class, c -> ByLambda.ONE.add(c), 2);
        isNamed(strategy, WithBody.ONE.getClass(), c -> WithBody.ONE.add(c), 2);
        isNamed(strategy, OfClass.class, c -> OfClass.ONE.add(c), 0);
        isNamed(strategy, OfALibrary.class, c -> OfALibrary.ONE.add(c), 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void anEnumThatCallsMethodsIsNone(String strategy) throws JmcCheckerException {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, c -> ByMethods.ONE.add(c), 2));
        assertTrue(e.getMessage().contains("a lost update"), e.getMessage());
        JmcModelCheckerReport report = check(strategy, c -> Quiet.ONE.add(c), 0);
        assertTrue(report.getLimits().isEmpty(), report.getLimits().toString());
    }
}
