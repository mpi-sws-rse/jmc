package org.mpi_sws.jmc.mp.obligation;

/** Ends the exploration of one obligation without success. */
final class Stopped extends Exception {
    private static final long serialVersionUID = 1L;

    private final transient Answer answer;
    private final transient Counterexample counterexample;

    Stopped(Answer answer, String reason) {
        this(answer, reason, null);
    }

    Stopped(Answer answer, String reason, Counterexample counterexample) {
        super(reason);
        this.answer = answer;
        this.counterexample = counterexample;
    }

    Answer answer() {
        return answer;
    }

    Counterexample counterexample() {
        return counterexample;
    }
}
