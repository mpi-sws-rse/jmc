package org.mpi_sws.jmc.mp.obligation;

import java.util.List;
import java.util.SortedMap;

/**
 * The answer for one template and one budget.
 *
 * @param template the name of the template
 * @param budget the number of steps of each process, in the order of the program
 * @param answer the answer
 * @param reason why it is no success; {@code null} for {@link Answer#PROVED_UNDER_THE_ASSUMPTIONS}
 * @param counterexample the execution that fails, only for {@link Answer#FAILED}; otherwise {@code null}
 * @param wasRun whether the bounded program was run
 * @param lengths how many executions of each length were checked. If the answer is no success, the exploration ended
 *     with the first execution that is none, so there can be more
 */
public record Result(String template, List<Integer> budget, Answer answer, String reason,
                     Counterexample counterexample, boolean wasRun, SortedMap<Integer, Integer> lengths) {

    /**
     * The number of executions that were checked, complete and blocked ones.
     *
     * @return the number
     */
    public int executions() {
        return lengths.values().stream().mapToInt(Integer::intValue).sum();
    }

    /**
     * The number of executions of a length.
     *
     * @param length the number of events of the processes, without those of the environment
     * @return the number
     */
    public int executionsOfLength(int length) {
        return lengths.getOrDefault(length, 0);
    }

    /**
     * What the answer assumes and nothing checks.
     *
     * @return {@link Answer#ASSUMPTION} for {@link Answer#PROVED_UNDER_THE_ASSUMPTIONS}, otherwise {@code null}
     */
    public String assumption() {
        return answer == Answer.PROVED_UNDER_THE_ASSUMPTIONS ? Answer.ASSUMPTION : null;
    }

    @Override
    public String toString() {
        return template + " " + budget + ": " + answer + (wasRun ? ", executions by length " + lengths : ", not run")
                + (reason == null ? "" : ": " + reason);
    }
}
