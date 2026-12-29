package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.test.outside.OutsidePrograms;

/** Instrumented code outside a check, with the agent option readValues. */
@JmcIgnoreInstrumentation
class OutsideACheckReadValuesTest {

    @Test
    void oneThread() {
        assertEquals("7 2 true true false true false", OutsidePrograms.oneThread());
    }

    @Test
    void atomicsAreAtomic() throws Exception {
        OutsidePrograms.Counter counter = new OutsidePrograms.Counter();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Thread thread = new Thread(() -> counter.add(20_000));
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(80_000, counter.added());
    }
}
