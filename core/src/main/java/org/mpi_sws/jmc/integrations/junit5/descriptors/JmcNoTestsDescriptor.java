package org.mpi_sws.jmc.integrations.junit5.descriptors;

import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The only child of a {@link JmcClassTestDescriptor} whose class is annotated as a JMC test but has no
 * test method. It is a test that always fails, so that the class is reported.
 */
class JmcNoTestsDescriptor extends AbstractTestDescriptor implements JmcExecutableTestDescriptor {

    /** The class without test methods. */
    private final Class<?> testClass;

    /**
     * @param testClass the class without test methods
     * @param parent the descriptor of the class
     */
    JmcNoTestsDescriptor(Class<?> testClass, JmcClassTestDescriptor parent) {
        super(
                parent.getUniqueId().append("no-tests", testClass.getName()),
                "no test methods",
                ClassSource.from(testClass));
        this.testClass = testClass;
    }

    /**
     * @return {@link Type#TEST} — this is a runnable leaf, not a container
     */
    @Override
    public Type getType() {
        return Type.TEST;
    }

    /**
     * Fails with a message that says which methods are tests.
     *
     * @throws JmcCheckerException always
     */
    @Override
    public void execute() throws JmcCheckerException {
        throw new JmcCheckerException(
                "No method of "
                        + testClass.getName()
                        + " is a JMC test. A test method has the annotation @JmcCheck or"
                        + " @JmcCheckConfiguration or, if @JmcCheckConfiguration is on the class,"
                        + " another JMC annotation for tests, such as @JmcTimeout, or is not private,"
                        + " not static, has no parameters and returns void.");
    }
}
