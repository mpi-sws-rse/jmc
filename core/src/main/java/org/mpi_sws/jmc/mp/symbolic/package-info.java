/**
 * Symbolic values of message-passing programs: linear integer terms ({@link org.mpi_sws.jmc.mp.symbolic.SymInt}) and
 * conditions over them ({@link org.mpi_sws.jmc.mp.symbolic.SymBool}).
 *
 * <p><b>Purity contract.</b> The labels of the execution graph refer to this package, so it is part of the pure
 * semantic core: it must not import {@code org.mpi_sws.jmc.runtime}, {@code org.mpi_sws.jmc.api} or
 * {@code org.mpi_sws.jmc.strategies}, nor a solver; it holds no static mutable state; it performs no I/O. Every type
 * here is an immutable value with {@code equals}/{@code hashCode} by structure.
 */
package org.mpi_sws.jmc.mp.symbolic;
