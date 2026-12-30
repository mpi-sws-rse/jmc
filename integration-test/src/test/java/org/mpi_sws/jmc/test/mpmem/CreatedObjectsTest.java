package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.agent.CreatedNames;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** With the agent option {@code readValues} the strategy is told which task creates which object. */
@Timeout(120)
public class CreatedObjectsTest {

    @TempDir Path reports;

    static class Base {
        int n;
        final int[] own;

        Base(int[] own) {
            this.own = own;
        }
    }

    static class Derived extends Base implements Cloneable {
        Derived(boolean one) {
            super(one ? new int[] {1} : new int[2]);
        }

        Derived() {
            this(true);
        }

        Object copy() {
            try {
                return super.clone();
            } catch (CloneNotSupportedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private CreatedNames run(Runnable program) throws Exception {
        CreatedNames names = new CreatedNames(reports.toString());
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("random")
                                .strategyConstructor(c -> names)
                                .numIterations(1)
                                .reportPath(reports.toString())
                                .build())
                .check(new JmcFunctionalTestTarget("created", program::run));
        return names;
    }

    @Test
    void eachWayToCreateAnObject() throws Exception {
        assertEquals(
                List.of(
                        "1 int[]", "1 Derived", "1 Derived", "1 int[][]", "1 int[]", "1 int[]", "1 String[]",
                        "1 String[]", "1 ArrayList", "1 Object"),
                run(() -> {
                            Derived d = new Derived();
                            d.copy();
                            int[][] deep = new int[2][3];
                            String[] s = new String[1];
                            s.clone();
                            new ArrayList<String>(deep.length > 1 ? 4 : 5);
                            new Object();
                        })
                        .names);
    }

    /** The object is known before its first field is written, and only once. */
    @Test
    void theTaskThatCreates() throws Exception {
        List<String> names =
                run(() -> {
                            Thread t = new Thread(() -> new Base(null).n = 1);
                            t.start();
                            try {
                                t.join();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                            new Base(null).n = 2;
                        })
                        .names;
        assertEquals(1, names.stream().filter("2 Base"::equals).count(), names.toString());
        assertEquals(1, names.stream().filter("1 Base"::equals).count(), names.toString());
    }

    @Test
    void theObjectOfAMonitor() throws Exception {
        Object[] lock = new Object[1];
        CreatedNames names =
                run(() -> {
                            lock[0] = new Object();
                            synchronized (lock[0]) {
                                lock.hashCode();
                            }
                        });
        assertEquals(1, names.monitors.size());
        assertSame(Object.class, names.monitors.get(0).getClass());
    }
}
