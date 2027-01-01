package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.symbolic.SymBool;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/** Tests 48 to 50: what the surface and the class files must not contain. */
@ExtendWith(S2Support.Clean.class)
class S2BoundaryTest {

    private static void visible(List<String> bad, Object member, int modifiers, Class<?>... types) {
        for (Class<?> t : types) {
            if (!Modifier.isPrivate(modifiers) && (t.getName().contains("sosy_lab") || t.getName().contains("z3"))) {
                bad.add(member + ": " + t);
            }
        }
    }

    private static void scan(Class<?> c, List<String> bad) {
        visible(bad, c, 0, c.getInterfaces());
        for (var f : c.getDeclaredFields()) {
            visible(bad, f, f.getModifiers(), f.getType());
        }
        for (Method m : c.getDeclaredMethods()) {
            if (!m.isSynthetic()) {
                visible(bad, m, m.getModifiers(), m.getReturnType());
                visible(bad, m, m.getModifiers(), m.getParameterTypes());
                visible(bad, m, m.getModifiers(), m.getExceptionTypes());
            }
        }
        for (Constructor<?> k : c.getDeclaredConstructors()) {
            visible(bad, k, k.getModifiers(), k.getParameterTypes());
        }
        for (Class<?> inner : c.getDeclaredClasses()) {
            scan(inner, bad);
        }
    }

    @Test
    void t48_noSolverTypeInTheSurface() {
        List<String> bad = new ArrayList<>();
        scan(PathSolver.class, bad);
        assertEquals(List.of(), bad);
        // no answer about satisfiability is a plain boolean
        for (Method m : PathSolver.class.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers())) {
                assertFalse(m.getReturnType() == boolean.class, m.toString());
            }
        }
        assertFalse(Modifier.isPublic(SolverService.class.getModifiers()));
    }

    private static List<String> refersTo(String prefix, String... forbidden) throws Exception {
        Path root = Path.of(PathSolver.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .resolve("org/mpi_sws/jmc");
        List<String> found = new ArrayList<>();
        int files = 0;
        try (Stream<Path> all = Files.walk(root)) {
            for (Path p : (Iterable<Path>) all.filter(f -> root.relativize(f).toString().startsWith(prefix)
                    && f.toString().endsWith(".class"))::iterator) {
                files++;
                String text = Files.readString(p, StandardCharsets.ISO_8859_1);
                Arrays.stream(forbidden).filter(text::contains).forEach(f -> found.add(p.getFileName() + ": " + f));
            }
        }
        assertTrue(files > 0, prefix);
        return found;
    }

    @Test
    void t49_referencesOfTheClassFiles() throws Exception {
        assertEquals(List.of(), refersTo("mp/symbolic/", "sosy_lab", "java_smt", "z3", "jmc/api", "jmc/runtime",
                "jmc/strategies", "jmc/solver"));
        assertEquals(List.of(), refersTo("strategies/must/PathSolver", "jmc/runtime", "jmc/api", "jmc/solver",
                "jmc/checker"));
        assertEquals(List.of(), refersTo("strategies/must/SolverService", "jmc/runtime", "jmc/api", "jmc/solver",
                "jmc/checker"));
        // the scan finds what is there
        assertFalse(refersTo("strategies/must/SolverService", "java_smt").isEmpty());
    }

    /** Uses every operation. */
    static final class Use {
        private Use() {}

        /**
         * Runs without a runtime of JMC.
         *
         * @param args none
         */
        public static void main(String[] args) {
            SymBool f = v("x").gt(0);
            try (PathSolver p = new PathSolver()) {
                p.reset(f, S2Support.list(f));
                p.push();
                p.assertBranch(f, true);
                p.pop();
                PathSolver.Answer first = p.sat(v("x").eq(1));
                p.model(v("x").eq(2));
                System.out.println("USED " + first + p.sat(v("x").eq(1)) + p.entails(f) + p.branches(f).whenFalse());
                p.newContext(f, List.of()).close();
            }
        }
    }

    @Test
    void t50_worksWithoutTheRuntime() throws Exception {
        S2Support.Child c = S2Support.child(60, List.of("-Xlog:class+load"), Use.class);
        c.ok("USED SATSATVALIDUNSAT");
        List<String> jmc = c.out().lines().filter(l -> l.contains(" org.mpi_sws.jmc.")).toList();
        assertTrue(jmc.stream().anyMatch(l -> l.contains("must.PathSolver")), "the log of loaded classes is empty");
        assertEquals(List.of(), jmc.stream().filter(l -> l.contains("jmc.runtime") || l.contains("jmc.api")
                || l.contains("jmc.solver") || l.contains("jmc.checker")).toList());
    }
}
