package org.mpi_sws.jmc.test.statics.far;

import org.mpi_sws.jmc.test.statics.hidden.OpenWithInitialiser;

/** Has a static field without an initial value, and inherits static state. */
public class SubWithStatic extends OpenWithInitialiser {
    public static int own;
}
