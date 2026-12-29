package org.mpi_sws.jmcoutside;

/** An agent that loads one class. Named before the JMC agent, it loads the class before it. */
public class EarlyLoader {

    private EarlyLoader() {}

    /**
     * Loads a class and does not initialize it.
     *
     * @param className the name of the class
     * @throws ClassNotFoundException if there is no such class
     */
    public static void premain(String className) throws ClassNotFoundException {
        Class.forName(className, false, EarlyLoader.class.getClassLoader());
    }
}
