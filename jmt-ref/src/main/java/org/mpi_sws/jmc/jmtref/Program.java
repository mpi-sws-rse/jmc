package org.mpi_sws.jmc.jmtref;

import java.util.List;

/**
 * A closed, loop-free concurrent program: one statement list per thread, a list of shared
 * locations with their initial values, each either volatile or plain, and an optional condition over
 * the final register values.
 *
 * @param name the program's name
 * @param threads the statements of each thread; thread identifiers are the list positions
 * @param locs the location names
 * @param isVolatile for each location, whether it is volatile
 * @param initial for each location, its initial value
 * @param condition a condition over final registers, or null
 * @param universal whether the condition is quantified universally ({@code forall})
 */
public record Program(
    String name,
    List<List<Stmt>> threads,
    List<String> locs,
    boolean[] isVolatile,
    int[] initial,
    Expr condition,
    boolean universal) {}
