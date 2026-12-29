package org.mpi_sws.jmcoutside;

import org.mpi_sws.jmcagentfixtures.outside.Counter;

/** Uses a class inside the agent's packages without naming a field of it. */
public class CounterCaller {

    private CounterCaller() {}

    /**
     * Calls the static method, then the constructor.
     *
     * @return the number from the method times 100, plus the number of the new object
     */
    public static int callBoth() {
        int first = Counter.next();
        return first * 100 + new Counter().number();
    }
}
