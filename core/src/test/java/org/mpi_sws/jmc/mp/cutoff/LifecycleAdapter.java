package org.mpi_sws.jmc.mp.cutoff;

import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

/** From the words of the test cases to the tool, and back. */
final class LifecycleAdapter {

    private LifecycleAdapter() {}

    static LifecycleBridge.Setting setting(LifecycleCase c) {
        return new LifecycleBridge.Setting(c.limits.setup(), c.limits.iteration(), c.limits.drain(), c.iterations,
                c.failures, c.fault);
    }

    /** Runs a case; throws the exception by which the tool refuses a run. */
    static LifecycleCase.Result run(LifecycleCase c) {
        LifecycleBridge.Outcome o = LifecycleBridge.run(c.init, setting(c));
        if (LifecycleBridge.problem() != null) {
            LifecycleObs.obs(LifecycleObs.BAD + LifecycleBridge.problem());
        }
        return new LifecycleCase.Result(LifecycleCase.V.valueOf(o.verdict()), o.reason(), o.failureClass(),
                o.detail(), o.complete(), o.blocked(), o.missing());
    }
}
