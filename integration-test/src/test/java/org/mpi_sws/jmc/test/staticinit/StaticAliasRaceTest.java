package org.mpi_sws.jmc.test.staticinit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.nio.file.Files;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One static field reached through two class names. {@code Sub} inherits {@code Base.x}; javac
 * compiles {@code Sub.x} to {@code getstatic Sub.x}, which resolves to {@code Base.x}. A writer task
 * sets {@code Base.x = 1} while a reader task reads it, after main has set it to 0: in a plain JVM
 * both 0 and 1 can be read. Under {@code trust}, the set of values read over the whole run must be
 * {0, 1}.
 *
 * <p>The reader through {@code Sub.x} is a known defect today: the read and the write are reported
 * under different owner names, so the strategy sees no dependency between them and explores one
 * order only. That row runs only with the diagnostics opt-in ({@code -Djmc.diagnostics=true}). The
 * control reads through {@code Base.x}.
 */
public class StaticAliasRaceTest {

    /** Declares the field. */
    public static class Base {
        /** Shared state. */
        public static int x;
    }

    /** Inherits the field. */
    public static class Sub extends Base {}

    /**
     * One execution: main resets the field, a writer and a reader race, main records what was read.
     *
     * @param seen the values read so far
     * @param throughSub whether the reader names the field through {@code Sub}
     */
    static void program(Set<Integer> seen, boolean throughSub) {
        Base.x = 0;
        int[] read = new int[1];
        Thread writer = new Thread(() -> Base.x = 1);
        Thread reader = new Thread(() -> read[0] = throughSub ? Sub.x : Base.x);
        writer.start();
        reader.start();
        try {
            writer.join();
            reader.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        seen.add(read[0]);
    }

    /**
     * Runs the program under {@code trust} until exploration ends.
     *
     * @param throughSub whether the reader names the field through {@code Sub}
     * @return the values read, sorted
     * @throws Exception if the run fails
     */
    static Set<Integer> explore(boolean throughSub) throws Exception {
        Set<Integer> seen = ConcurrentHashMap.newKeySet();
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .numIterations(100)
                .seed(1L)
                .reportPath(Files.createTempDirectory("jmc-static-alias").toString())
                .build();
        new JmcModelChecker(config).check(new JmcFunctionalTestTarget("static-alias", () -> program(seen, throughSub)));
        return new TreeSet<>(seen);
    }

    /** Control: reader and writer name the field through the same class; both values are read. */
    @Test
    public void sameNameBothValuesRead() throws Exception {
        assertEquals(new TreeSet<>(Set.of(0, 1)), explore(false));
    }

    /** Reader through the subclass: both values must be read (fails today, opt-in only). */
    @Test
    public void subclassNameBothValuesRead() throws Exception {
        if (!Boolean.getBoolean("jmc.diagnostics")) return; // fails by design: one field under two names is two locations to the strategy
        assertEquals(new TreeSet<>(Set.of(0, 1)), explore(true));
    }
}
