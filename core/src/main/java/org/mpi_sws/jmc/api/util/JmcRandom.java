package org.mpi_sws.jmc.api.util;

import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;

/**
 * A JMC-specific implementation of java.util.Random that allows for model checking. This class
 * overrides the next method to yield control to the JMC runtime, allowing for reactive event
 * handling and model checking.
 */
public class JmcRandom extends java.util.Random {

    /** Default constructor for JmcRandom. Ignores the seed */
    public JmcRandom() {}

    /**
     * To ensure compatibility with the java.util.Random API, this constructor is provided. Ignores
     * the seed.
     */
    public JmcRandom(long seed) {
        // Ignore the seed
        super();
    }

    /**
     * This method is overridden to yield control to the JMC runtime. It allows the JMC model
     * checker to handle reactive events and return a random value. Outside a check the value comes from
     * Java. If the strategy gives no value, the
     * check ends as not supported: a value from elsewhere would be one of many, and neither recorded nor explored.
     *
     * @param bits the number of bits to generate
     * @return a random integer value based on the specified number of bits
     */
    @Override
    public int next(int bits) {
        PrimitiveValue val =
                JmcRuntime.<PrimitiveValue>updateEventAndYield(
                        new JmcRuntimeEvent.Builder()
                                .type(JmcRuntimeEvent.Type.REACTIVE_EVENT_RANDOM_VALUE)
                                .taskId(JmcRuntime.currentTask())
                                .param("bits", bits)
                                .build());
        if (val == null) {
            if (JmcRuntime.hasExecutionEnded() || JmcRuntime.isOutside()) {
                // Outside a check the code runs as plain Java. In the clean-up of an execution no other task
                // sees the value, and an exception would replace what stops this one. A task that was halted
                // alone is refused: the others can see what it does with the value.
                return super.next(bits);
            }
            throw JmcRefusal.recordedUnlessEnded(
                    new JmcUnsupportedEventException(
                            JmcRuntimeEvent.Type.REACTIVE_EVENT_RANDOM_VALUE, "the strategy (it gave no value)"));
        }
        return val.asInteger();
    }
}
