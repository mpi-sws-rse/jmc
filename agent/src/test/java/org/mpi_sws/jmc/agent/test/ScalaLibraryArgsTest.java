package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.JmcMatcher;

/** The agent option {@code scalaLibrary}, and what the matcher makes of it. */
class ScalaLibraryArgsTest {

    @Test
    void falseIsTheDefault() {
        assertFalse(new AgentArgs(null).isScalaLibrary());
        assertFalse(new AgentArgs("").isScalaLibrary());
        assertFalse(new AgentArgs("debug,instrumentingPackages=com.example").isScalaLibrary());
        assertFalse(new AgentArgs("instrumentingPackages=scala").isScalaLibrary());
    }

    @Test
    void theTwoValues() {
        assertTrue(new AgentArgs("scalaLibrary=true").isScalaLibrary());
        assertFalse(new AgentArgs("scalaLibrary=false").isScalaLibrary());
    }

    /** The other options are read as before, on both sides of this one. */
    @Test
    void amongOtherOptions() {
        AgentArgs args =
                new AgentArgs(
                        "instrumentingPackages=com.example;com.other,scalaLibrary=false,"
                                + "excludedPackages=com.example.gen,readValues=true");
        assertFalse(args.isScalaLibrary());
        assertEquals(List.of("com.example", "com.other"), args.getInstrumentingPackages());
        assertEquals(List.of("com.example.gen"), args.getExcludedPackages());
        assertTrue(args.isReadValues());

        AgentArgs on =
                new AgentArgs(
                        "instrumentingPackages=com.example;com.other,scalaLibrary=true,"
                                + "excludedPackages=com.example.gen,readValues=true");
        assertTrue(on.isScalaLibrary());
        assertEquals(List.of("com.example", "com.other"), on.getInstrumentingPackages());
        assertEquals(List.of("com.example.gen"), on.getExcludedPackages());
        assertTrue(on.isReadValues());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "scalaLibrary",
                "scalaLibrary=",
                "scalaLibrary=no",
                "scalaLibrary=off",
                "scalaLibrary=0",
                "scalaLibrary=FALSE",
                "scalaLibrary=false ",
                "scalaLibrary=false=true"
            })
    void anotherValueIsAnErrorThatNamesTheOption(String option) {
        for (String options : new String[] {option, "debug," + option + ",readValues=true"}) {
            IllegalArgumentException e =
                    assertThrows(IllegalArgumentException.class, () -> new AgentArgs(options));
            assertTrue(e.getMessage().contains("scalaLibrary"), e.getMessage());
        }
    }

    /** An unknown option is ignored, also if its name begins with that of this one. */
    @Test
    void anOptionWithALongerName() {
        assertFalse(new AgentArgs("scalaLibraryPath=true").isScalaLibrary());
        assertTrue(new AgentArgs("scalaLibrary=true,scalaLibraryPath=false").isScalaLibrary());
    }

    @Test
    void theMatcher() {
        List<String> program = List.of("com.example");
        JmcMatcher on = new JmcMatcher(program, List.of(), true);
        JmcMatcher off = new JmcMatcher(program, List.of(), false);
        assertTrue(on.matches("scala.Option", null));
        assertTrue(on.matches("scala/collection/mutable/HashMap", null));
        assertFalse(off.matches("scala.Option", null));
        assertFalse(off.matches("scala/collection/mutable/HashMap", null));
        for (JmcMatcher matcher : List.of(on, off)) {
            assertTrue(matcher.matches("com.example.scala.Main", null));
            assertFalse(matcher.matches("com.x.scala.Main", null));
            assertFalse(matcher.matches("scalatest.Suite", null));
            assertFalse(matcher.matches("java.lang.String", null));
        }
        assertFalse(
                new JmcMatcher(program, List.of("scala."), true).matches("scala.Option", null));
    }
}
