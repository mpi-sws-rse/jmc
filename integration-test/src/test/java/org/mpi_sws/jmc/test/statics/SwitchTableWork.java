package org.mpi_sws.jmc.test.statics;

import org.mpi_sws.jmc.test.statics.SwitchTableThreads.Cell;

/** Makes many steps, for a caller outside the instrumented packages. It has no static state. */
public final class SwitchTableWork {

    private SwitchTableWork() {}

    /** Reads and writes a field of a new object many times. */
    public static void run() {
        Cell cell = new Cell();
        for (int i = 0; i < 20; i++) {
            cell.value = cell.value + 1;
        }
    }
}
