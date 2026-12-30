package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/** The code of an enum uses fields, and the strategy gives the values that the other code reads. */
@Timeout(100)
class EnumCodeReadValuesTest {

    static class Cell {
        int x;
    }

    enum Op {
        ONE;

        int read(Cell c) {
            return c.x;
        }

        void write(Cell c) {
            c.x = 5;
        }
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(100)
                                .seed(1L)
                                .reportPath("build/test-results/enum-code")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "enum",
                                strategy.equals("must") ? () -> MpProcess.runMain(program) : program::run));
    }

    /** The strategies claim to explore every execution, so the result is incomplete. */
    @ParameterizedTest
    @ValueSource(strings = {"jmt", "trust", "must", "random"})
    void theResultNamesTheEnum(String strategy) throws Exception {
        String limit =
                "the code of the enum "
                        + Op.class.getName()
                        + " reads or writes fields of other classes, which JMC does not see";
        JmcModelCheckerReport report = check(strategy, () -> assertEquals(0, Op.ONE.read(new Cell())));
        assertEquals(List.of(limit), List.copyOf(report.getLimits()));
        assertEquals(strategy.equals("random") ? null : limit, report.getIncomplete());
    }

    private static void readsAfterAWriteOfTheEnum() {
        Cell c = new Cell();
        c.x = 1;
        if (c.x != 1) {
            throw new AssertionError("the first value");
        }
        Op.ONE.write(c);
        if (c.x != 5) {
            throw new AssertionError("the write of the enum is lost, read " + c.x);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    void aWriteOfTheEnumIsRead(String strategy) throws Exception {
        assertTrue(check(strategy, EnumCodeReadValuesTest::readsAfterAWriteOfTheEnum).getTotalIterations() > 0);
    }

    /** Pins a limit: these strategies give the value of a read, and the write of the enum is no event for them. */
    @ParameterizedTest
    @ValueSource(strings = {"jmt", "must"})
    void aWriteOfTheEnumIsLost(String strategy) {
        Throwable failure =
                assertThrows(Throwable.class, () -> check(strategy, EnumCodeReadValuesTest::readsAfterAWriteOfTheEnum));
        assertTrue(String.valueOf(failure.getMessage()).contains("is lost, read 1"), String.valueOf(failure));
    }
}
