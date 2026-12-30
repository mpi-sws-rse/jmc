package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
