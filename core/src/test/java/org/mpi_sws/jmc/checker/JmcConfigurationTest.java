package org.mpi_sws.jmc.checker;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcInvalidConfigurationException;

import java.lang.reflect.Proxy;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

public class JmcConfigurationTest {

    @Test
    public void testValidConfiguration1() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).build();
    }

    @Test
    public void testValidConfiguration2() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().timeout(Duration.ofSeconds(1)).build();
    }

    @Test
    public void testInvalidConfiguration() {
        try {
            JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder().build();
        } catch (JmcInvalidConfigurationException expected) {
            // Expected exception
        }
    }

    /** Made by hand: a class with the annotation is a test class for the JUnit engine of JMC. */
    private static JmcCheckConfiguration annotation(long seed) {
        return (JmcCheckConfiguration)
                Proxy.newProxyInstance(
                        JmcConfigurationTest.class.getClassLoader(),
                        new Class<?>[] {JmcCheckConfiguration.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "seed" -> seed;
                                    case "numIterations" -> 1;
                                    default -> method.getDefaultValue();
                                });
    }

    private static long seedOf(long seed) throws JmcCheckerException {
        return JmcCheckerConfiguration.fromAnnotation(annotation(seed)).getSeed();
    }

    /** The seed 0 of the annotation stands for a new one. */
    @Test
    public void testSeedOfTheAnnotation() throws JmcCheckerException {
        assertEquals(7L, seedOf(7L));
        assertNotEquals(0L, seedOf(0L));
        assertNotEquals(seedOf(0L), seedOf(0L));
    }
}
