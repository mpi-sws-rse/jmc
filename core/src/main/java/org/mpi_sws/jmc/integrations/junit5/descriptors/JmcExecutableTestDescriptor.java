package org.mpi_sws.jmc.integrations.junit5.descriptors;

/**
 * Marker/execution contract for a runnable JMC test descriptor.
 *
 * <p>A descriptor that implements this interface is a <em>runnable leaf</em>: the engine's tree walk
 * ({@code JmcTestEngine.executeDescriptor}) uses an {@code instanceof} check against this interface to
 * decide whether a descriptor should be run (versus recursed into as a container), then calls {@link
 * #execute()}. The implementations are {@link JmcMethodTestDescriptor}, which runs a test method, {@link
 * JmcNoTestsDescriptor}, which fails for a class without test methods, and {@link
 * JmcSameIdDescriptor}, which fails for a method that has the unique id of another test.
 */
public interface JmcExecutableTestDescriptor {
    /**
     * Runs this test. For a test method this drives the JMC model checker.
     *
     * @throws Exception if execution fails; the engine reports it as a failed test result
     */
    void execute() throws Exception;
}
