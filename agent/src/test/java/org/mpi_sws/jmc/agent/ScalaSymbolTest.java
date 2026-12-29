package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * A symbol literal and the symbol made by its name are one object in every execution. The JVM keeps
 * the object of a literal from the first execution on, where JMC does not reset it. If an execution
 * started with a new cache, the cache would make a second object, and a right program would fail.
 * Under trust with the default for static initializers it would probably end with "no result" instead:
 * the initializer of {@code Symbol$} would run at its first use in the first execution, and at the
 * start in later ones.
 *
 * <p>As in {@link ScalaFirstUseTest} there is no Scala library on the class path. The classes are those
 * of {@code src/test/resources/scala-symbols}, with the names of the library and the same calls of the
 * JDK, and each case is a check in a JVM of its own.
 */
class ScalaSymbolTest {

    private static final String LITERAL = "com/example/Literal";

    @TempDir static Path classes;

    @BeforeAll
    static void compile() throws Exception {
        ScalaFirstUseTest.compile("src/test/resources/scala-symbols", classes);
        Files.write(classes.resolve(LITERAL + ".class"), literal());
    }

    /** The class with the instruction to which Scala 2.13 translates {@code Symbol("name")}. */
    private static byte[] literal() {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(
                Opcodes.V1_8,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                LITERAL,
                null,
                "java/lang/Object",
                null);
        MethodVisitor mv =
                w.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                        "symbol",
                        "()Lscala/Symbol;",
                        null,
                        null);
        mv.visitCode();
        mv.visitInvokeDynamicInsn(
                "apply",
                "()Lscala/Symbol;",
                new Handle(
                        Opcodes.H_INVOKESTATIC,
                        "scala/runtime/SymbolLiteral",
                        "bootstrap",
                        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
                                + "Ljava/lang/invoke/MethodType;Ljava/lang/String;)"
                                + "Ljava/lang/invoke/CallSite;",
                        false),
                "name");
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    /**
     * In {@code TwoThreads} trust would have one execution, which shows nothing. {@code
     * BeforeTwoThreads} needs {@code SymbolLiteral} to be left as it is: its bootstrap method stores
     * into an array. If that were an event for trust, only the first execution would have it, and
     * the check would end with "no result" at the second one.
     */
    static Stream<Arguments> programs() {
        return Stream.of(
                        "TwoThreads random",
                        "TwoThreads pct",
                        "AfterTwoThreads random",
                        "AfterTwoThreads pct",
                        "AfterTwoThreads trust",
                        "BeforeTwoThreads random",
                        "BeforeTwoThreads pct",
                        "BeforeTwoThreads trust")
                .map(row -> row.split(" "))
                .flatMap(
                        row ->
                                Stream.of(
                                                ",scalaLibrary=true",
                                                ",scalaLibrary=true,jmcManagedStatics=on",
                                                ";scala.Symbol;scala.UniquenessCache")
                                        .map(more -> Arguments.of(row[0], row[1], more)));
    }

    @ParameterizedTest
    @MethodSource("programs")
    void oneObjectInEveryExecution(String program, String strategy, String more)
            throws Exception {
        ChildJvm.Result result =
                ScalaFirstUseTest.run(
                        classes, "instrumentingPackages=com.example" + more, program, strategy);
        assertEquals("pass", result.get("OUTCOME"), result.describe());
        // Else the test would not see a new cache.
        assertTrue(Integer.parseInt(result.get("EXECUTIONS")) >= 2, result.describe());
        List<String> literals =
                result.output.lines().filter(line -> line.startsWith("LITERAL=")).toList();
        assertTrue(literals.size() >= 2, result.describe());
        assertEquals(1, literals.stream().distinct().count(), "the JVM keeps one object");
    }
}
