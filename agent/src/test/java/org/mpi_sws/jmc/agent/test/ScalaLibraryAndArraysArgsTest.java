package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.agent.AgentArgs;

/**
 * The agent options {@code scalaLibrary}, off by default, and {@code arrayElements}, on by default,
 * do not depend on each other or on their order.
 */
class ScalaLibraryAndArraysArgsTest {

    @ParameterizedTest
    @CsvSource({
        "absent, absent, false, true",
        "absent, true, false, true",
        "absent, false, false, false",
        "true, absent, true, true",
        "true, true, true, true",
        "true, false, true, false",
        "false, absent, false, true",
        "false, true, false, true",
        "false, false, false, false"
    })
    void eachWithEach(String library, String arrays, boolean scalaLibrary, boolean arrayElements) {
        List<String> given = new ArrayList<>();
        if (!library.equals("absent")) {
            given.add("scalaLibrary=" + library);
        }
        if (!arrays.equals("absent")) {
            given.add("arrayElements=" + arrays);
        }
        List<String> reversed = new ArrayList<>(given);
        Collections.reverse(reversed);
        for (List<String> order : List.of(given, reversed)) {
            String both = String.join(",", order);
            String between = String.join(",instrumentingPackages=com.example,", order);
            for (String options : new String[] {both, "readValues=true," + between + ",debug"}) {
                AgentArgs args = new AgentArgs(options);
                assertEquals(scalaLibrary, args.isScalaLibrary(), options);
                assertEquals(arrayElements, args.isArrayElements(), options);
                String text = args.toString();
                assertTrue(text.contains("scalaLibrary=" + scalaLibrary), text);
                assertTrue(text.contains("arrayElements=" + arrayElements), text);
            }
        }
    }
}
