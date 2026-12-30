package org.mpi_sws.jmc.mp.checkpoint;

import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.util.function.Predicate;

/**
 * A {@link CheckpointRecorder} that knows when it evaluates program code, as DESIGN-A.md 2.1 prescribes: a depth per
 * thread, raised around every call of a guard. The guard is a parameter of the receive request, so it is wrapped
 * there. Like its superclass it records no refusal (transport only).
 */
class EvaluationRecorder extends CheckpointRecorder {

    private final ThreadLocal<Integer> depth = ThreadLocal.withInitial(() -> 0);

    EvaluationRecorder(boolean uses, long seed, String reportPath) {
        super(uses, seed, reportPath);
    }

    @Override
    protected boolean evaluating() {
        return depth.get() > 0;
    }

    /** Calls {@code code} on {@code m} as an evaluation of program code. */
    final boolean evaluate(Predicate<MpMessage> code, MpMessage m) {
        depth.set(depth.get() + 1);
        try {
            return code.test(m);
        } finally {
            depth.set(depth.get() - 1);
        }
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event) {
        if (event.getType() == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT) {
            Predicate<MpMessage> guard = event.getParam("guard");
            if (guard != null) {
                event.setParam("guard", (Predicate<MpMessage>) m -> evaluate(guard, m));
            }
        }
        super.updateEvent(event);
    }
}
