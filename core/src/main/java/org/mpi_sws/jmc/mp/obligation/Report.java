package org.mpi_sws.jmc.mp.obligation;

import java.util.List;

/**
 * What {@link ObligationRunner} found.
 *
 * @param answer the total. {@link Answer#PROVED_UNDER_THE_ASSUMPTIONS}: no execution of the program has a failed
 *     assertion. Then the start is
 *     in a template, and for each template and budget the obligation is proved or the template is empty. {@link
 *     Answer#EMPTY_TEMPLATE} is never the total
 * @param initial whether the start is in a template
 * @param results the answer for each template and budget
 * @param emptyTemplates the templates whose constraint has no solution; nothing was run for them
 * @param candidate what the answer is about, one line each: the state of each process at the start, the number of
 *     steps, and each template with its states, messages and constraint
 */
public record Report(Answer answer, Initial initial, List<Result> results, List<String> emptyTemplates,
                     List<String> candidate) {

    /**
     * The obligation of the start.
     *
     * @param answer the answer
     * @param template the first template that contains the start, or {@code null}
     * @param reason why there is none; {@code null} if there is one
     */
    public record Initial(Answer answer, String template, String reason) {}

    /**
     * One result.
     *
     * @param template the name of the template
     * @param budget the steps of each process, in the order of the program
     * @return the result
     */
    public Result result(String template, Integer... budget) {
        return results.stream().filter(r -> r.template().equals(template) && r.budget().equals(List.of(budget)))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("no obligation " + template + " "
                        + List.of(budget)));
    }

    /**
     * The number of bounded programs that were run.
     *
     * @return the number
     */
    public int programs() {
        return (int) results.stream().filter(Result::wasRun).count();
    }

    /**
     * The number of executions that were checked.
     *
     * @return the number
     */
    public int executions() {
        return results.stream().mapToInt(Result::executions).sum();
    }

    /**
     * The number of executions of a length.
     *
     * @param length the number of events of the processes
     * @return the number
     */
    public int executionsOfLength(int length) {
        return results.stream().mapToInt(r -> r.executionsOfLength(length)).sum();
    }

    /**
     * What the total assumes and nothing checks.
     *
     * @return {@link Answer#ASSUMPTION} for {@link Answer#PROVED_UNDER_THE_ASSUMPTIONS}, otherwise {@code null}
     */
    public String assumption() {
        return answer == Answer.PROVED_UNDER_THE_ASSUMPTIONS ? Answer.ASSUMPTION : null;
    }

    @Override
    public String toString() {
        StringBuilder out = new StringBuilder("obligations: ").append(answer).append("; ").append(programs())
                .append(" programs, ").append(executions()).append(" executions");
        for (String t : emptyTemplates) {
            out.append("\n  EMPTY TEMPLATE ").append(t)
                    .append(": its constraint has no solution, nothing was checked for it; probably a mistake");
        }
        candidate.forEach(line -> out.append("\n  ").append(line));
        out.append("\n  start: ").append(initial.template() == null
                ? initial.answer() + ": " + initial.reason() : "in " + initial.template());
        results.forEach(r -> out.append("\n  ").append(r));
        return out.toString();
    }
}
