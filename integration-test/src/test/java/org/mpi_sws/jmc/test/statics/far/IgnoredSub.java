package org.mpi_sws.jmc.test.statics.far;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.test.statics.hidden.Open;

/** As {@link Sub}, but not to be instrumented. */
@JmcIgnoreInstrumentation
public class IgnoredSub extends Open {}
