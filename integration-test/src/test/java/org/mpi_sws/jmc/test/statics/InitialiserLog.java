package org.mpi_sws.jmc.test.statics;

import java.util.ArrayList;
import java.util.List;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * What a program under check notes: the start of a static initialiser, or a step of its own.
 *
 * <p>The class is not instrumented, so the notes are neither events nor part of the static state
 * that JMC sets back: a note of an execution stays until {@link #take} removes it.
 */
@JmcIgnoreInstrumentation
final class InitialiserLog {

    private static final List<String> NOTES = new ArrayList<>();

    private InitialiserLog() {}

    /** Adds a note. */
    static synchronized void note(String text) {
        NOTES.add(text);
    }

    /** Returns the notes in their order and removes them. */
    static synchronized List<String> take() {
        List<String> taken = List.copyOf(NOTES);
        NOTES.clear();
        return taken;
    }
}
