package org.mpi_sws.jmc.mp.obligation;

import static org.mpi_sws.jmc.mp.obligation.S5Support.*;

import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

/**
 * Parameters of templates, and templates that several tests use. In a class of their own, since the code of a process
 * may not use a class whose static initialiser makes a variable.
 */
final class S5Terms {
    static final SymInt X = SymInt.variable("x");
    static final SymInt Y = SymInt.variable("y");
    static final SymInt L = SymInt.variable("l");
    static final SymInt A = SymInt.variable("a");
    static final SymInt B = SymInt.variable("b");
    static final SymInt M = SymInt.variable("m");
    static final SymInt N = SymInt.variable("n");
    static final SymBool TRUE = SymBool.of(true);
    static final Tmpl T0 = tmpl("T0", st("S", X), st("R", L)).where(L.lt(X));
    static final Tmpl T1 = tmpl("T1", st("R", X), st("R", L)).pending(msg("Sv", "req", X)).where(L.lt(X));
    static final Tmpl T2 = tmpl("T2", st("R", X), st("A", X));
    static final Tmpl T3 = tmpl("T3", st("R", X), st("R", X)).pending(msg("Cl", "ack", X));
    static final SymBool EITHER_ORDER = M.eq(X).and(N.eq(X.plus(1))).or(M.eq(X.plus(1)).and(N.eq(X)));
    /** For S5ReportTest. */
    static final SymBool BOUND = X.ge(-1717).and(X.le(Y.plus(2323)));

    private S5Terms() {}
}
