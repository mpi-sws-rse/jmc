package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Arrays;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;

/** Which classes the agent instruments, with the packages of a program and the Scala library. */
class ScalaLibraryScopeTest {

    /** The output for a class that has nothing to refuse. */
    private static byte[] transformed(String options, String name, byte[] file) throws Exception {
        return new PremainInstrumentor(new AgentArgs(options))
                .transform(
                        ScalaLibraryScopeTest.class.getClassLoader(), name, null, null, file);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "instrumentingPackages=com.example | scala/Option",
                "instrumentingPackages=com.example | scala/collection/mutable/HashMap",
                "instrumentingPackages=com.example | scala/runtime/LazyInt",
                "instrumentingPackages=com.example | com/example/Main",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=false | com/example/Main",
                "instrumentingPackages=com.example,scalaLibrary=false | com/example/scala/Main",
                "instrumentingPackages=org.scalatest,scalaLibrary=false | org/scalatest/Suite",
                "instrumentingPackages=com.example,excludedPackages=scala | com/example/Main",
                "instrumentingPackages=com.example,excludedPackages=scala.collection | scala/Option",
                "scalaLibrary=true | scala/Option",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest.,scalaLibrary=false | scala/concurrent/mytest/Main",
                "instrumentingPackages=com.example;scala.concurrent.mytest,scalaLibrary=false | com/example/Main",
                "instrumentingPackages=scala.concurrent.mytest | scala/Option",
                "instrumentingPackages=scala | scala/Option",
                "instrumentingPackages=scala.,scalaLibrary=true | scala/Option",
            })
    void instrumented(String options, String name) throws Exception {
        byte[] file = ScalaClassFiles.plainClass(name);
        assertFalse(Arrays.equals(file, transformed(options, name, file)));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "instrumentingPackages=com.example,scalaLibrary=false | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=false | scala/collection/mutable/HashMap",
                "scalaLibrary=false | scala/Option",
                "instrumentingPackages=com.example,excludedPackages=scala | scala/Option",
                "instrumentingPackages=com.example,excludedPackages=scala. | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala | scala/Option",
                "instrumentingPackages=com.example,excludedPackages=scala.collection | scala/collection/Seq",
                "instrumentingPackages=com.example | scalatest/Suite",
                "instrumentingPackages=com.example | org/scalatest/Suite",
                "instrumentingPackages=com.example | com/x/scala/Main",
                "instrumentingPackages=com.example | scalax/Main",
                "instrumentingPackages=com.example,scalaLibrary=true | scalax/Main",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false | scala/Option",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false | scala/concurrent/Map",
                "instrumentingPackages=scala,scalaLibrary=false | scala/Option",
                "instrumentingPackages=scala.,scalaLibrary=false | scala/Option",
                "instrumentingPackages=scala,scalaLibrary=false | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest,excludedPackages=scala | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false,"
                        + "excludedPackages=scala.concurrent.mytest | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false,"
                        + "excludedPackages=scala.concurrent.mytest.gen | scala/concurrent/mytest/gen/Main",
            })
    void leftAsItIs(String options, String name) throws Exception {
        byte[] file = ScalaClassFiles.plainClass(name);
        assertArrayEquals(file, transformed(options, name, file));
    }
}
