package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.mpi_sws.jmc.agent.visitors.JmcScalaRefusalVisitor;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.objectweb.asm.Opcodes;

/** Which classes the agent instruments, with the packages of a program and the Scala library. */
class ScalaLibraryScopeTest {

    /**
     * The classes that are never instrumented: those with which the global pool works outside a check,
     * the default context, which one of them reads, and a symbol with its cache
     * and the class that links a literal.
     */
    private static final List<String> AS_THEY_ARE =
            List.of(
                    ScalaClassFiles.FACTORY,
                    ScalaClassFiles.FACTORY + "$$anon$1",
                    ScalaClassFiles.POOL_THREAD,
                    ScalaClassFiles.POOLS_OBJECT,
                    "scala/concurrent/BlockContext$",
                    "scala/concurrent/BlockContext$DefaultBlockContext$",
                    "scala/Symbol",
                    "scala/Symbol$",
                    ScalaClassFiles.UNIQUENESS_CACHE,
                    "scala/runtime/SymbolLiteral");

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
                "instrumentingPackages=com.example,scalaLibrary=true | scala/collection/mutable/HashMap",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/runtime/LazyInt",
                "instrumentingPackages=com.example | com/example/Main",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=false | com/example/Main",
                "instrumentingPackages=com.example,scalaLibrary=false | com/example/scala/Main",
                "instrumentingPackages=org.scalatest,scalaLibrary=false | org/scalatest/Suite",
                "instrumentingPackages=com.example | com/example/scala/Main",
                "instrumentingPackages=org.scalatest | org/scalatest/Suite",
                "instrumentingPackages=scalax | scalax/Main",
                "instrumentingPackages=com.example;scalax | scalax/Main",
                "debug=false | scalax/Main",
                "instrumentingPackages=scalatest | scalatest/Suite",
                "instrumentingPackages=org.scala | org/scala/Main",
                "instrumentingPackages=com.example,excludedPackages=scala | com/example/Main",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala | com/example/Main",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.collection | scala/Option",
                "scalaLibrary=true | scala/Option",
                "instrumentingPackages=com.example;scala.collection.mutable. | scala/collection/mutable/HashMap",
                "instrumentingPackages=com.example;scala.collection.mutable. | com/example/Main",
                "instrumentingPackages=com.example;scala.collection.mutable.,scalaLibrary=false | scala/collection/mutable/HashMap",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/concurrent/BlockContext",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/concurrent/impl/ExecutionContextImpl",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/concurrent/impl/ExecutionContextImpl$$anon$3",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/concurrent/impl/ExecutionContextImpl$$anon$4",
                "instrumentingPackages=scala.concurrent.mytest | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest. | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest.,scalaLibrary=false | scala/concurrent/mytest/Main",
                "instrumentingPackages=com.example;scala.concurrent.mytest,scalaLibrary=false | com/example/Main",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=true | scala/Option",
                "instrumentingPackages=scala,scalaLibrary=true | scala/Option",
                "instrumentingPackages=scala.,scalaLibrary=true | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/SymbolX",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/Symbol$X",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/UniquenessCacheX",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/UniquenessCache$X",
                "instrumentingPackages=com.example,scalaLibrary=true | scala/runtime/SymbolLiteralX",
                "instrumentingPackages=scala.Symbol | scala/SymbolX",
                "instrumentingPackages=com.example | com/example/scala/Symbol",
            })
    void instrumented(String options, String name) throws Exception {
        byte[] file = ScalaClassFiles.plainClass(name);
        assertFalse(Arrays.equals(file, transformed(options, name, file)));
    }

    /**
     * The global pool has to work outside a check, and a symbol has to stay the same object in all
     * executions. Only the refusals are added to these classes.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "debug=false",
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala",
                "instrumentingPackages=scala.concurrent.",
                "instrumentingPackages=scala.concurrent.,scalaLibrary=true",
                "instrumentingPackages=scala.concurrent.,scalaLibrary=false",
                "instrumentingPackages=com.example;scala.concurrent.",
                "instrumentingPackages=com.example,jmcManagedStatics=off",
                "instrumentingPackages=com.example;scala.concurrent.,jmcManagedStatics=off",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=off",
                "instrumentingPackages=com.example,jmcManagedStatics=on",
                "instrumentingPackages=com.example;scala.concurrent.,jmcManagedStatics=on",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.,jmcManagedStatics=on",
                "instrumentingPackages=scala.Symbol",
                "instrumentingPackages=scala.runtime.",
                "instrumentingPackages=com.example;scala.Symbol;scala.UniquenessCache,scalaLibrary=true",
                "instrumentingPackages=com.example;scala.Symbol;scala.UniquenessCache,jmcManagedStatics=on"
            })
    void neverInstrumented(String options) throws Exception {
        for (String name : AS_THEY_ARE) {
            byte[] file = ScalaClassFiles.plainClass(name);
            byte[] expected = JmcScalaRefusalVisitor.transform(file, type -> false);
            assertEquals(
                    name.equals(ScalaClassFiles.FACTORY), !Arrays.equals(file, expected), name);
            assertArrayEquals(expected, transformed(options, name, file), name);
        }
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "instrumentingPackages=com.example | scala/Option",
                "instrumentingPackages=com.example | scala/collection/mutable/HashMap",
                "instrumentingPackages=com.example | scala/runtime/LazyInt",
                "debug=false | scala/Option",
                "instrumentingPackages=com.example;scala.collection.mutable. | scala/Option",
                "instrumentingPackages=com.example;scala.collection.mutable. | scala/collection/immutable/HashMap",
                "instrumentingPackages=com.example | scala/collection/concurrent/Map",
                "instrumentingPackages=com.example | scala/collection/mutable/TreeMap",
                "instrumentingPackages=com.example | com/x/scala/collection/concurrent/TrieMap",
                "instrumentingPackages=com.example,excludedPackages=scala.collection | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=false | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=false | scala/collection/mutable/HashMap",
                "scalaLibrary=false | scala/Option",
                "instrumentingPackages=com.example,excludedPackages=scala | scala/Option",
                "instrumentingPackages=com.example,excludedPackages=scala. | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala | scala/Option",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala. | scala/Option",
                "instrumentingPackages=com.example,excludedPackages=scala.collection | scala/collection/Seq",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.collection | scala/collection/Seq",
                "instrumentingPackages=com.example | scalatest/Suite",
                "instrumentingPackages=com.example | org/scalatest/Suite",
                "instrumentingPackages=com.example | com/x/scala/Main",
                "instrumentingPackages=com.example | scalax/Main",
                "instrumentingPackages=com.example,scalaLibrary=true | scalax/Main",
                "instrumentingPackages=com.example,scalaLibrary=true | scalatest/Suite",
                "instrumentingPackages=com.example,scalaLibrary=true | org/scalatest/Suite",
                "instrumentingPackages=com.example,scalaLibrary=true | com/x/scala/Main",
                "instrumentingPackages=scala.concurrent.mytest | scala/Option",
                "instrumentingPackages=scala.concurrent.mytest | scala/concurrent/Map",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false | scala/Option",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false | scala/concurrent/Map",
                "instrumentingPackages=scala,scalaLibrary=false | scala/Option",
                "instrumentingPackages=scala.,scalaLibrary=false | scala/Option",
                "instrumentingPackages=scala,scalaLibrary=false | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest,excludedPackages=scala | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=true,excludedPackages=scala | scala/concurrent/mytest/Main",
                "instrumentingPackages=com.example,jmcManagedStatics=on | scala/Option",
                "instrumentingPackages=com.example;scala.concurrent.,jmcManagedStatics=on | scala/Option",
                "instrumentingPackages=com.example;scala.concurrent.,jmcManagedStatics=on | org/other/Main",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on | org/other/Main",
                "instrumentingPackages=com.example,jmcManagedStatics=on | scala/concurrent/BlockContext$DefaultBlockContext$",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on | com/x/scala/concurrent/BlockContext$",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false,"
                        + "excludedPackages=scala.concurrent.mytest | scala/concurrent/mytest/Main",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false,"
                        + "excludedPackages=scala.concurrent.mytest.gen | scala/concurrent/mytest/gen/Main",
            })
    void leftAsItIs(String options, String name) throws Exception {
        byte[] file = ScalaClassFiles.plainClass(name);
        assertArrayEquals(file, transformed(options, name, file));
    }

    /** The refusals add methods to the class, and the record keeps the members it had as received. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on",
                "instrumentingPackages=com.example;scala.concurrent.,jmcManagedStatics=on"
            })
    void recordOfAClassThatGainsMethods(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Class<?> pool = library.type(ScalaClassFiles.POOL);
        assertTrue(
                Arrays.stream(pool.getDeclaredMethods())
                        .anyMatch(method -> method.getName().equals("execute")),
                "no method was added");
        JmcClassMetadata found = JmcClassMetadata.lookup(library, pool.getName());
        assertNotNull(found);
        // The class file has one constructor and nothing else.
        assertEquals(
                List.of(new JmcClassMetadata.Member(true, Opcodes.ACC_PUBLIC, "<init>", "()V")),
                found.getOriginalMembers());
        assertFalse(found.hasChangedMembers());
    }

    /** With the option absent every class gets the output, and so the refusals, of the value false. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "debug=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.impl.",
                "instrumentingPackages=com.example;scalax",
                "instrumentingPackages=scala.concurrent.mytest",
                "instrumentingPackages=com.example;scala.collection.mutable.",
                "instrumentingPackages=com.example,jmcManagedStatics=on",
                "instrumentingPackages=com.example;scala.collection.mutable.,jmcManagedStatics=on"
            })
    void absentIsTheSameAsFalse(String options) throws Exception {
        Map<String, byte[]> files = new TreeMap<>(ScalaClassFiles.classFiles());
        for (String name :
                new String[] {
                    "scala/Some",
                    "scala/collection/Seq",
                    "scala/concurrent/BlockContext",
                    "scala/concurrent/BlockContext$",
                    "scala/concurrent/impl/ExecutionContextImpl",
                    "scala/concurrent/mytest/Main"
                }) {
            files.put(name, ScalaClassFiles.plainClass(name));
        }
        int refusals = 0;
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            String name = entry.getKey();
            byte[] file = entry.getValue();
            byte[] absent = transformed(options, name, file);
            assertArrayEquals(
                    transformed(options + ",scalaLibrary=false", name, file), absent, name);
            if (name.startsWith("scala/") && !Arrays.equals(file, absent)) {
                refusals++;
            }
        }
        assertTrue(refusals > 20, "too few classes have a refusal: " + refusals);
    }
}
