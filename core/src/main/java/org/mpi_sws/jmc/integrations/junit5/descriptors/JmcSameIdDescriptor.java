package org.mpi_sws.jmc.integrations.junit5.descriptors;

import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.lang.reflect.Method;

/**
 * Stands for a test method of a class that would have the same unique id as another one, such as two
 * methods of Scala that differ only in the result type and in type arguments. It is a test that always
 * fails, so that the method is reported and not lost.
 */
class JmcSameIdDescriptor extends AbstractTestDescriptor implements JmcExecutableTestDescriptor {

    /** The test that has the id. */
    private final Method known;
    /** The test that is not run. */
    private final Method notRun;

    /**
     * @param known the test method that has the id
     * @param notRun the other test method, which is not run
     * @param parent the descriptor of the class
     */
    JmcSameIdDescriptor(Method known, Method notRun, JmcClassTestDescriptor parent) {
        super(
                parent.getUniqueId().append("same-id", notRun.toString()),
                notRun.getName() + " (not run: another test has the same name and parameters)",
                MethodSource.from(parent.getTestClass(), notRun));
        this.known = known;
        this.notRun = notRun;
    }

    /**
     * @return {@link Type#TEST} — this is a runnable leaf, not a container
     */
    @Override
    public Type getType() {
        return Type.TEST;
    }

    /**
     * Fails with a message that names both methods.
     *
     * @throws JmcCheckerException always
     */
    @Override
    public void execute() throws JmcCheckerException {
        throw new JmcCheckerException(
                "Test method "
                        + notRun
                        + " is not run: it has the same name and parameter types as the test method "
                        + known
                        + ". Rename one of them.");
    }
}
