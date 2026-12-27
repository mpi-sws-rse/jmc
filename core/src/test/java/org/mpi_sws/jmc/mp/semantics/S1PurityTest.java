package org.mpi_sws.jmc.mp.semantics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.solver.SymbolicSolver;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The package of symbolic terms is under the purity rule (DESIGN-P1, section 6). {@link MpSemanticsPurityTest} scans a
 * list of packages; this test checks that the terms are in what it scans, and the part of the rule it has no list for:
 * no solver.
 */
class S1PurityTest {

    private static Object call(String name, Object... args) throws ReflectiveOperationException {
        for (Method m : MpSemanticsPurityTest.class.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                return m.invoke(null, args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static List<?> constant(String name) throws ReflectiveOperationException {
        Field f = MpSemanticsPurityTest.class.getDeclaredField(name);
        f.setAccessible(true);
        return (List<?>) f.get(null);
    }

    /** E1. */
    @Test
    void symbolic_isScanned() throws Exception {
        assertTrue(constant("CORE_PACKAGES").contains("symbolic"), constant("CORE_PACKAGES").toString());
        assertTrue(constant("CORE_PACKAGES").containsAll(List.of("events", "graph", "consistency", "semantics")));
        List<?> classes = (List<?>) call("coreClasses");
        assertTrue(classes.containsAll(List.of(SymInt.class, SymBool.class, SymInt.Kind.class)), classes.toString());
        List<String> files = new ArrayList<>();
        for (Object p : (List<?>) call("coreSources")) {
            files.add(((Path) p).getFileName().toString());
        }
        assertTrue(files.containsAll(List.of("SymInt.java", "SymBool.java")), files.toString());
    }

    /** E2: the checks, given something that breaks the rule. */
    @Test
    void checks_reportAForbiddenReference() throws Exception {
        assertEquals(1, ((List<?>) call("forbiddenImportsIn", "Bad.java",
                "import org.mpi_sws.jmc.api.mp.Channel;")).size());
        String pool = (String) call("constantPoolText", Channel.class);
        assertTrue(constant("FORBIDDEN_INTERNAL").stream().anyMatch(f -> pool.contains((String) f)));
        for (Class<?> c : List.of(SymInt.class, SymBool.class)) {
            String own = (String) call("constantPoolText", c);
            assertFalse(constant("FORBIDDEN_INTERNAL").stream().anyMatch(f -> own.contains((String) f)), c.getName());
        }
    }

    private static List<String> solverNamesIn(String text) {
        return List.of("org/sosy_lab", "org.sosy_lab", "org/mpi_sws/jmc/solver", "org.mpi_sws.jmc.solver",
                "com/microsoft/z3", "com.microsoft.z3").stream().filter(text::contains).toList();
    }

    /** E3. */
    @Test
    void terms_nameNoSolver() throws Exception {
        assertFalse(solverNamesIn((String) call("constantPoolText", SymbolicSolver.class)).isEmpty(), "the control");
        int classes = 0;
        for (Object c : (List<?>) call("coreClasses")) {
            assertEquals(List.of(), solverNamesIn((String) call("constantPoolText", c)), c.toString());
            classes++;
        }
        int sources = 0;
        for (Object o : (List<?>) call("coreSources")) {
            Path p = (Path) o;
            if (p.getParent().getFileName().toString().equals("symbolic")) {
                assertEquals(List.of(), solverNamesIn(read(p)), p.toString());
                sources++;
            }
        }
        assertTrue(classes > 12 && sources >= 2, classes + " classes, " + sources + " sources");
    }

    private static String read(Path p) throws IOException {
        return Files.readString(p);
    }
}
