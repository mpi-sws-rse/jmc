package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Spaces in the options of the agent: they may not leave classes of the program out without a word. */
class PackageNamesTest {

    @Test
    void spacesAroundANameDoNotCount() {
        AgentArgs args = new AgentArgs("debug, readValues = true,instrumentingPackages = com.a; com.b ,excludedPackages=com.a.x; com.b.x");
        assertEquals(List.of("com.a", "com.b"), args.getInstrumentingPackages());
        assertEquals(List.of("com.a.x", "com.b.x"), args.getExcludedPackages());
        assertTrue(args.isDebug());
        assertTrue(args.isReadValues());
    }

    @Test
    void spacesDoNotHideTheScalaOption() {
        assertTrue(new AgentArgs("instrumentingPackages=scala, scalaLibrary = true").isScalaLibrary());
        assertThrows(IllegalArgumentException.class, () -> new AgentArgs("instrumentingPackages=com.a; scala"));
    }

    @Test
    void aPathKeepsItsSigns() {
        assertEquals("/a=b/c d", new AgentArgs("debugSavePath=/a=b/c d").getDebugSavePath());
        assertEquals(List.of(), new AgentArgs("excludedPackages=").getExcludedPackages());
    }

    @Test
    void anEmptyNameExcludesNothing() {
        AgentArgs args = new AgentArgs("instrumentingPackages=com.a,excludedPackages=;com.a.x");
        JmcMatcher matcher =
                new JmcMatcher(args.getInstrumentingPackages(), args.getExcludedPackages(), args.isScalaLibrary());
        assertTrue(matcher.matches("com.a.B", null));
        assertFalse(matcher.matches("com.a.x.B", null));
    }
}
