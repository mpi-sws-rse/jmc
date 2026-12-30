package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** With the agent option {@code readValues} the strategy is told which task creates which object. */
@Timeout(120)
public class CreatedObjectsTest {

    @TempDir Path reports;

    /** Notes each object once, under the class it has. */
    private static final class Names extends RandomSchedulingStrategy {
        final List<String> names = new ArrayList<>();
        final List<Object> monitors = new ArrayList<>();
        private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        Names(String path) {
            super(1L, path);
        }

        @Override
        public void created(Long taskId, Object object) {
            if (seen.add(object)) {
                names.add(taskId + " " + object.getClass().getSimpleName());
            }
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) throws HaltExecutionException {
            if (event.getType() == JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT) {
                monitors.add(JmcRuntimeUtils.objectOfMonitor(event.getParam("instance")));
            }
            super.updateEvent(event);
        }
    }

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

    private Names run(Runnable program) throws Exception {
        Names names = new Names(reports.toString());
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
        Names names =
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
