package org.mpi_sws.jmctests.libraries;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Small programs whose results in Java are derived by hand. The trust strategy has to end the search and see each of
 * these results, and no other. The random strategy may see only these.
 */
public class SmallProgramsTest {
    /** The program, its results in Java, and the executions of trust. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "LostUpdate | 1,2 | 4",
        "ReentrantMonitor | 4 | 2",
        "HoldCount | 4 | 2",
        "NestedReenter | 4 | 2",
        "SyncThrows | 2 | 2",
        "LockInterface | 2 | 2",
        "WaitNotify | done | 2",
        "ConditionAwait | done | 2",
        "ReadWriteLocks | 2 | 2",
        "NamedThread | 1,2 | 4",
        "GetAndUpdate | 2 | 4",
        "ArrayRace | 1,2 | 4",
        "PoolSubmit | 1,2 | 4",
        "MapCallback | 1/1 | 2",
        "ListRace | 0,1 | 2",
        "ListRaceWithSteps | 0,1 | 4",
        "LostInvalidation | 0,1 | 5",
        "LostInvalidationTouched | 0,1 | 9",
        "StaticSync | 2 | 2",
        "StaticSyncBlock | 2 | 2",
        "SyncOnList | 2 | 2",
        "EqualMonitors | 1,2 | 4",
        "InheritedHash | 0,1 | 2",
        "OwnHash | 0,1 | 2",
        "SubclassMonitor | 2 | 2",
    })
    void resultsOfJava(String program, String results, int executions) throws Exception {
        Set<String> expected = Set.of(results.split(","));
        Check.trust(type(program), executions, 0, expected);
        Check.random(type(program), expected);
    }

    /** Two locks in opposite orders: one execution for each order, and one in which both threads wait for ever. */
    @ParameterizedTest
    @CsvSource({"OppositeLocks", "OppositeMonitors"})
    void deadlock(String program) throws Exception {
        Check.trust(type(program), 3, 1, Set.of("12", "21"));
    }

    /** The assertion of a thread, or of a task that nobody waits for, fails the check. */
    @ParameterizedTest
    @CsvSource({
        "WorkerAssert, trust, worker",
        "WorkerAssert, random, worker",
        "ExecuteFails, trust, task",
        "ExecuteFails, random, task"
    })
    void failure(String program, String strategy, String message) {
        Throwable t = assertThrows(Throwable.class, () -> Check.run(type(program), strategy, 300));
        while (!(t instanceof AssertionError && message.equals(t.getMessage()))) {
            t = t.getCause();
            assertTrue(t != null, "another failure");
        }
    }

    private static Class<? extends Program> type(String program) throws ClassNotFoundException {
        return Class.forName("org.mpi_sws.jmctests.small.SmallPrograms$" + program).asSubclass(Program.class);
    }
}
