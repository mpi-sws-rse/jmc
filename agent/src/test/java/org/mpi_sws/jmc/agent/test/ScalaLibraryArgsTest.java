package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
        assertFalse(new AgentArgs("instrumentingPackages=scalax").isScalaLibrary());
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
                "scalaLibrary=fal se",
                "scalaLibrary=false=true"
            })
    void anotherValueIsAnErrorThatNamesTheOption(String option) {
        for (String options : new String[] {option, "debug," + option + ",readValues=true"}) {
            IllegalArgumentException e =
                    assertThrows(IllegalArgumentException.class, () -> new AgentArgs(options));
            assertTrue(e.getMessage().contains("scalaLibrary"), e.getMessage());
        }
    }

    /** This option and the one for static initialisers do not depend on each other. */
    @ParameterizedTest
    @CsvSource({"true, on", "true, off", "false, on", "false, off"})
    void withTheOptionForStaticInitialisers(boolean library, String statics) {
        String first = "scalaLibrary=" + library;
        String second = "jmcManagedStatics=" + statics;
        for (String options :
                new String[] {
                    first + "," + second,
                    second + "," + first,
                    second + ",instrumentingPackages=com.example;scala," + first,
                    first + ",instrumentingPackages=com.example;scala," + second
                }) {
            AgentArgs args = new AgentArgs(options);
            assertEquals(library, args.isScalaLibrary(), options);
            assertEquals(statics.equals("on"), args.isManagedStatics(), options);
            assertTrue(args.toString().contains("scalaLibrary=" + library), args.toString());
            assertTrue(
                    args.toString().contains("managedStatics=" + statics.equals("on")),
                    args.toString());
        }
    }

    /** Neither option is on because the other one is. */
    @Test
    void oneOptionWithoutTheOther() {
        AgentArgs library = new AgentArgs("scalaLibrary=true");
        assertTrue(library.isScalaLibrary());
        assertFalse(library.isManagedStatics());
        AgentArgs statics = new AgentArgs("jmcManagedStatics=on");
        assertFalse(statics.isScalaLibrary());
        assertTrue(statics.isManagedStatics());
    }

    /** A bad value is an error that names its option, also next to a good value of the other one. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "scalaLibrary=on,jmcManagedStatics=on | scalaLibrary",
                "jmcManagedStatics=on,scalaLibrary=on | scalaLibrary",
                "scalaLibrary=true,jmcManagedStatics=true | jmcManagedStatics",
                "jmcManagedStatics=true,scalaLibrary=true | jmcManagedStatics",
                "scalaLibrary=true,jmcManagedStatics | jmcManagedStatics",
                "jmcManagedStatics=on,scalaLibrary | scalaLibrary",
                "jmcManagedStatics=on,instrumentingPackages=scala | scalaLibrary",
                "instrumentingPackages=scala,jmcManagedStatics=off | scalaLibrary"
            })
    void aBadValueNextToTheOtherOption(String options, String named) {
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> new AgentArgs(options));
        assertTrue(e.getMessage().contains(named), e.getMessage());
    }

    /** A program whose own package is in {@code scala} would else be left out without a word. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "scala | scala",
                "scala. | scala.",
                "com.example;scala | scala",
                "scala;com.example | scala",
                "com.example;scala.;org.other | scala.",
                "scala.concurrent.mytest;scala | scala",
                "scala;scala.concurrent.mytest | scala",
                "scala.* | scala.*",
                "com.example;scala.*;org.other | scala.*"
            })
    void theWholeLibraryAsAPackageNeedsTheOption(String packages, String prefix) {
        String option = "instrumentingPackages=" + packages;
        for (String options :
                new String[] {
                    option,
                    "debug=false," + option + ",readValues=true",
                    option + ",excludedPackages=com.example.gen"
                }) {
            IllegalArgumentException e =
                    assertThrows(
                            IllegalArgumentException.class, () -> new AgentArgs(options), options);
            String message = e.getMessage();
            assertTrue(message.contains("scalaLibrary=true"), message);
            // The longer prefix, for example scala.concurrent.mytest.
            String longer = "scala\\.[a-z][\\w.]*";
            assertTrue(message.matches("(?s).*" + longer + ".*"), message);
            assertTrue(message.contains("The prefix " + prefix + " "), message);
        }
        for (boolean value : new boolean[] {true, false}) {
            String decision = "scalaLibrary=" + value;
            for (String options :
                    new String[] {
                        option + "," + decision,
                        decision + "," + option,
                        decision + ",debug=false," + option + ",readValues=true"
                    }) {
                AgentArgs args = new AgentArgs(options);
                assertEquals(value, args.isScalaLibrary(), options);
                assertEquals(
                        List.of(packages.split(";")), args.getInstrumentingPackages(), options);
            }
        }
    }

    /** Neither a longer prefix nor the name of another package needs the option. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "scalax",
                "scalatest",
                "scala.concurrent.",
                "scala.concurrent.mytest",
                "org.scala",
                "com.example;scalax;scala.concurrent.mytest"
            })
    void otherPackagesDoNotNeedTheOption(String packages) {
        AgentArgs args = new AgentArgs("instrumentingPackages=" + packages);
        assertFalse(args.isScalaLibrary());
        assertEquals(List.of(packages.split(";")), args.getInstrumentingPackages());
    }

    /** To exclude the library is no request to instrument it. */
    @ParameterizedTest
    @ValueSource(strings = {"scala", "scala."})
    void anExcludedLibraryDoesNotNeedTheOption(String excluded) {
        AgentArgs args =
                new AgentArgs("instrumentingPackages=com.example,excludedPackages=" + excluded);
        assertFalse(args.isScalaLibrary());
        assertEquals(List.of(excluded), args.getExcludedPackages());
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
