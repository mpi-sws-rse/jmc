package org.mpi_sws.jmc.strategies.jmt;

import java.util.ArrayList;
import java.util.List;

/**
 * The choices of a depth-first exploration that re-executes the program for every path.
 *
 * <p>During an execution the strategy asks {@link #choose(int)} at every point with more than one
 * option. The trail replays the choices of the current path and extends it with first options.
 * Between executions {@link #advance()} moves to the next path: it drops the trailing choices
 * that have no option left and takes the next option of the last remaining one.
 */
final class ChoiceTrail {

    /** The option taken at each choice point of the current path. */
    private final List<Integer> taken = new ArrayList<>();

    /** The number of options at each choice point of the current path. */
    private final List<Integer> options = new ArrayList<>();

    /** The number of choice points passed in the current execution. */
    private int position;

    /**
     * Returns the option to take at the next choice point.
     *
     * @param count the number of options, at least 1
     * @return an index below {@code count}
     * @throws IllegalStateException if the program reaches a replayed choice point with a
     *     different number of options than before, that is, if it is not deterministic
     */
    int choose(int count) {
        if (count <= 1) {
            return 0;
        }
        if (position == taken.size()) {
            taken.add(0);
            options.add(count);
        } else if (options.get(position) != count) {
            throw new IllegalStateException(
                    "choice point "
                            + position
                            + " had "
                            + options.get(position)
                            + " options and now has "
                            + count);
        }
        return taken.get(position++);
    }

    /**
     * Moves to the next path.
     *
     * @return {@code false} if every path has been explored
     */
    /** Whether {@link #advance} would find another sequence of choices; changes nothing. */
    boolean hasNext() {
        for (int i = 0; i < taken.size(); i++) {
            if (taken.get(i) + 1 < options.get(i)) {
                return true;
            }
        }
        return false;
    }

    boolean advance() {
        position = 0;
        int last = taken.size() - 1;
        while (last >= 0 && taken.get(last) + 1 == options.get(last)) {
            taken.remove(last);
            options.remove(last);
            last--;
        }
        if (last < 0) {
            return false;
        }
        taken.set(last, taken.get(last) + 1);
        return true;
    }
}
