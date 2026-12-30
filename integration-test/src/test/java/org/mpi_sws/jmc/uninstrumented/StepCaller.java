package org.mpi_sws.jmc.uninstrumented;

import org.mpi_sws.jmc.test.statics.EnumConstantStateTest.CalledFromOutside;

/** Calls methods of an enum constant from outside the packages that the agent instruments. */
public final class StepCaller {
    private StepCaller() {}

    public static int next(CalledFromOutside constant) {
        return constant.next();
    }

    public static int nextInCell(CalledFromOutside constant) {
        return constant.nextInCell();
    }
}
