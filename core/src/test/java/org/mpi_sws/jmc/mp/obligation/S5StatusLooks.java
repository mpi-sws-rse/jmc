package org.mpi_sws.jmc.mp.obligation;

/**
 * An interface with an assertion, for {@link S5StatusTest}. Not nested there: the compiler keeps the status of all
 * interfaces nested in a class in one place.
 */
interface S5StatusLooks {

    default void look(String use) {
        assert use == null : "s5";
    }
}
