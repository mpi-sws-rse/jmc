package org.mpi_sws.jmc.test.staticinit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * The mode of static initialization in the JVM of a Gradle test task, as the agent was started
 * there: the published property, the members of a transformed class with static state, and its
 * metadata record. The expected mode is read from this JVM's own {@code -javaagent} argument, so
 * the same test checks both tasks ({@code test}: off, {@code testManagedStatics}: on).
 *
 * <p>The test class itself has no static state, so it needs no initialization in either mode.
 */
public class ManagedModeTest {

    /**
     * The value of {@code jmcManagedStatics} in this JVM's {@code -javaagent} argument.
     *
     * @return {@code on}, {@code off}, or {@code null} if absent
     */
    private static String agentOption() {
        String agent = null;
        for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (a.startsWith("-javaagent:")) {
                agent = a;
            }
        }
        assertNotNull(agent, "no -javaagent in this JVM");
        int eq = agent.indexOf('=');
        if (eq < 0) {
            return null;
        }
        String value = null;
        for (String tok : agent.substring(eq + 1).split(",")) {
            if (tok.startsWith("jmcManagedStatics=")) {
                value = tok.substring("jmcManagedStatics=".length());
            }
        }
        return value;
    }

    /** Property, members and record agree with the agent argument of this JVM. */
    @Test
    public void modeMatchesTheAgentArgument() throws Exception {
        String option = agentOption();
        boolean on = "on".equals(option);
        System.out.println("AGENT_OPTION=" + option + " PROPERTY=" + System.getProperty("jmc.managedStatics"));
        assertEquals(on ? "on" : "off", System.getProperty("jmc.managedStatics"), "published property");
        ClassLoader loader = ManagedModeTest.class.getClassLoader();
        String name = "org.mpi_sws.jmc.test.staticinit.ManagedModeFixture";
        Class<?> c = Class.forName(name, false, loader);
        TreeSet<String> names = new TreeSet<>();
        for (Method m : c.getDeclaredMethods()) {
            names.add(m.getName());
        }
        List<String> managed = new ArrayList<>();
        List<String> legacy = new ArrayList<>();
        for (String n : names) {
            if (n.startsWith("$jmc$static")) {
                managed.add(n);
            }
            if (n.startsWith("$staticInit")) {
                legacy.add(n);
            }
        }
        if (on) {
            assertEquals(List.of("$jmc$staticInitBody", "$jmc$staticReset"), managed, "managed members; all " + names);
            assertEquals(List.of(), legacy, "no legacy member with the option on; all " + names);
        } else {
            assertEquals(List.of(), managed, "no managed member with the option off; all " + names);
            assertEquals(false, legacy.isEmpty(), "legacy members with the option off; all " + names);
        }
        assertEquals(on, JmcClassMetadata.lookup(c.getClassLoader(), name) != null, "metadata record");
    }
}
