package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;

/** The agent logs the setting for the Scala library once, when it sees the first class of it. */
class ScalaSettingLogTest {

    private static final Pattern RACES = Pattern.compile("\\braces?\\b");
    private static final Pattern COLLECTIONS = Pattern.compile("\\bcollections\\b");

    private static final Pattern HANG = Pattern.compile("\\bhangs?\\b");
    private static final Pattern LOST = Pattern.compile("\\b(loses?|lost)\\b");

    /** The prefix with its dot, and nothing right after it that would be copied with it. */
    private static final Pattern MUTABLE =
            Pattern.compile("(?<![\\w.])scala\\.collection\\.mutable\\.(?=[\\s'\"`,;:)]|$)");

    /** Keeps the messages of a logger. */
    private static final class Messages extends AbstractAppender {
        private final List<String> all = new ArrayList<>();

        Messages() {
            super("ScalaSettingLogTest", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            all.add(event.getMessage().getFormattedMessage());
        }
    }

    /** The lines about the setting that one agent logs for the classes. */
    private static List<String> lines(String options, String... names) throws Exception {
        Logger logger = (Logger) LogManager.getLogger(PremainInstrumentor.class);
        Messages messages = new Messages();
        messages.start();
        logger.addAppender(messages);
        try {
            PremainInstrumentor agent = new PremainInstrumentor(new AgentArgs(options));
            for (String name : names) {
                agent.transform(
                        ScalaSettingLogTest.class.getClassLoader(),
                        name,
                        null,
                        null,
                        ScalaClassFiles.plainClass(name));
            }
        } finally {
            logger.removeAppender(messages);
            messages.stop();
        }
        return messages.all.stream().filter(line -> line.contains("scalaLibrary")).toList();
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "instrumentingPackages=com.example | false",
                "debug=false | false",
                "scalaLibrary=true | true",
                "instrumentingPackages=com.example,scalaLibrary=true | true",
                "instrumentingPackages=com.example,scalaLibrary=false | false",
                "scalaLibrary=false | false",
            })
    void onceWithTheSetting(String options, boolean setting) throws Exception {
        List<String> lines =
                lines(
                        options,
                        "com/example/Main",
                        "scala/Option",
                        "scala/Some",
                        "com/example/Other",
                        "scala/collection/Seq");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("scalaLibrary=" + setting), lines.get(0));
        // A line that also says how to change the setting names the one in force first.
        String line = lines.get(0);
        assertTrue(
                line.startsWith("scalaLibrary=" + setting, line.indexOf("scalaLibrary=")), line);
    }

    /** The line says how to turn the option on, and why it is off. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example,scalaLibrary=false"
            })
    void howToTurnItOnAndWhyItIsOff(String options) throws Exception {
        List<String> lines = lines(options, "scala/Option");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("scalaLibrary=true"), lines.get(0));
        assertTrue(lines.get(0).contains("static initialiser"), lines.get(0));
    }

    /** The line without the values of the two options, so that only its text is left. */
    private static String text(String line) {
        return line.replaceAll("(excluded|instrumenting)Packages=\\[[^\\]]*\\]", "");
    }

    /** The line names the option for a package of the program in {@code scala}, and the exclusion. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "debug=false",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=scala.concurrent.mytest"
            })
    void whatElseMattersIfTheOptionIsOff(String options) throws Exception {
        List<String> lines = lines(options, "scala/Option");
        assertEquals(1, lines.size(), lines.toString());
        String text = text(lines.get(0));
        assertTrue(text.contains("off by default"), text);
        assertTrue(text.contains("instrumentingPackages"), text);
        assertTrue(text.contains("excludedPackages"), text);
        assertFalse(text.contains("\n"), text);
    }

    /** A check can pass although the program has a race inside the collections of the library. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "debug=false",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false"
            })
    void racesThatAreNotSeenIfTheOptionIsOff(String options) throws Exception {
        List<String> lines = lines(options, "scala/Option", "scala/collection/Seq");
        assertEquals(1, lines.size(), lines.toString());
        String text = text(lines.get(0));
        assertTrue(RACES.matcher(text).find(), text);
        assertTrue(COLLECTIONS.matcher(text).find(), text);
        // Nothing after it, so that a user can copy the option.
        assertTrue(text.endsWith(" scalaLibrary=true"), text);
    }

    /** The mutable collections can be instrumented alone, best with a strategy that samples. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "debug=false",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false",
                "instrumentingPackages=com.example,jmcManagedStatics=on"
            })
    void howToInstrumentOnlyTheMutableCollections(String options) throws Exception {
        List<String> lines = lines(options, "scala/Option", "scala/collection/mutable/HashMap");
        assertEquals(1, lines.size(), lines.toString());
        String text = text(lines.get(0));
        assertTrue(MUTABLE.matcher(text).find(), text);
        assertTrue(text.contains("random"), text);
        assertTrue(text.contains("pct"), text);
        // A correct program can hang under trust, and executions can be lost.
        assertTrue(text.contains("trust"), text);
        assertTrue(HANG.matcher(text).find(), text);
        assertTrue(LOST.matcher(text).find(), text);
        assertFalse(text.contains("\n"), text);
        assertTrue(text.endsWith(" scalaLibrary=true"), text);
    }

    /** None of this is said if the option is on. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala"
            })
    void onlyTheValuesIfTheOptionIsOn(String options) throws Exception {
        List<String> lines = lines(options, "scala/Option");
        assertEquals(1, lines.size(), lines.toString());
        String text = text(lines.get(0));
        assertFalse(text.contains("off by default"), text);
        assertFalse(text.contains("static initialiser"), text);
        assertFalse(text.contains("instrumentingPackages"), text);
        assertFalse(text.contains("excludedPackages"), text);
        assertFalse(RACES.matcher(text).find(), text);
        assertFalse(COLLECTIONS.matcher(text).find(), text);
        assertFalse(text.contains("scala.collection.mutable"), text);
    }

    /** The switch is on, but the library is not instrumented, and the line says why. */
    @Test
    void anExcludedLibrary() throws Exception {
        List<String> lines =
                lines(
                        "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala",
                        "scala/Option");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("scalaLibrary=true"), lines.get(0));
        assertTrue(lines.get(0).contains("excludedPackages=[scala]"), lines.get(0));
    }

    /** Both are named if the option is absent. */
    @Test
    void anExcludedLibraryWithoutTheOption() throws Exception {
        List<String> lines =
                lines("instrumentingPackages=com.example,excludedPackages=scala", "scala/Option");
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("scalaLibrary=false"), lines.get(0));
        assertTrue(lines.get(0).contains("excludedPackages=[scala]"), lines.get(0));
    }

    @ParameterizedTest
    @CsvSource({
        "instrumentingPackages=com.example",
        "scalaLibrary=true",
        "scalaLibrary=false",
    })
    void noLineWithoutScala(String options) throws Exception {
        assertEquals(
                List.of(),
                lines(options, "com/example/Main", "com/x/scala/Main", "org/scalatest/Suite"));
    }
}
