package org.mpi_sws.jmc.test.unmodelled;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Stands for a library that runs functions of the program on a thread of its own. */
@JmcIgnoreInstrumentation
final class LibraryThread {

    private LibraryThread() {}

    /** Returns when the function has ended. */
    static void run(Runnable function) {
        Thread thread = new Thread(function);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
