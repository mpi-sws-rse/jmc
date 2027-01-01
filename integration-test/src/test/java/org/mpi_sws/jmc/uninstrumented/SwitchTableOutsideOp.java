package org.mpi_sws.jmc.uninstrumented;

import org.mpi_sws.jmc.test.statics.SwitchTableWork;

/** An enum of a library, whose constructor calls instrumented code. */
public enum SwitchTableOutsideOp {
    ONE,
    TWO;

    SwitchTableOutsideOp() {
        SwitchTableWork.run();
    }
}
