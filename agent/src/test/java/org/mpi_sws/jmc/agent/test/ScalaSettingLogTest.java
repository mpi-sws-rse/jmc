package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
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
