package org.mpi_sws.jmc.mp.checkpoint;

import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.runtime.HaltExecutionException;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A strategy that obeys the whole contract of {@code CheckpointAware} (DESIGN-A.md 2.1, D7, D14): a refusal is recorded
 * before {@code refuseCallInEvaluation()} answers true, the first one is kept, and an iteration after which one is
 * recorded ends the run with an error, whatever the program did with the exception.
 *
 * <p>It also makes a key of each declared state and compares it with the key before, as evaluations of program code.
 * If that fails, the state has no key: this is recorded as a refusal too, no further key is taken, and nothing of it
 * is thrown to the program.
 */
class LatchingRecorder extends EvaluationRecorder {

    /** The recorded reason of a call during an evaluation; differs from the text of the program's exception. */
    static final String CALL = "latched: call during an evaluation";
    /** The recorded reason of a state without a key. */
    static final String NO_KEY = "latched: state without a key";

    private final AtomicReference<String> refusal = new AtomicReference<>();
    private ValueKey last;

    LatchingRecorder(boolean uses, long seed, String reportPath) {
        super(uses, seed, reportPath);
    }

    /** The first refusal, or {@code null}. */
    final String refusal() {
        return refusal.get();
    }

    @Override
    public boolean refuseCallInEvaluation() {
        boolean refused = super.refuseCallInEvaluation();
        if (refused) {
            refusal.compareAndSet(null, CALL);
        }
        return refused;
    }

    @Override
    protected void onCheckpoint() {
        if (refusal() != null) {
            return;
        }
        List<Entry> events = checkpoints();
        Object state = events.get(events.size() - 1).state();
        try {
            evaluate(m -> {
                ValueKey key = ValueKey.of(state);
                boolean same = key.equals(last);
                last = key;
                return same;
            }, null);
        } catch (Throwable t) {
            refusal.compareAndSet(null, NO_KEY);
        }
    }

    /** Called on the check thread at the start of the reset of an iteration. */
    protected void atReset() {
    }

    @Override
    public void resetIteration(int iteration) {
        atReset();
        super.resetIteration(iteration);
        if (refusal() != null) {
            throw HaltExecutionException.error(refusal());
        }
    }
}
