package org.mpi_sws.jmc.mp.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The purity contract of {@code org.mpi_sws.jmc.mp.state}: no file names the runtime, the API or
 * the strategies (as an import or a qualified name, in code or documentation), none uses I/O, and
 * no class holds static mutable state.
 *
 * <p>The scan is checked to have found the package's files, and the matcher is checked to match a
 * planted line for each forbidden prefix, so neither a scan of nothing nor a matcher that matches
 * nothing passes.
 */
class StatePurityTest {

    private static final List<String> FORBIDDEN = List.of(
            "org.mpi_sws.jmc.runtime", "org.mpi_sws.jmc.api", "org.mpi_sws.jmc.strategies", "java.io.", "java.nio.");

    private static final List<String> EXPECTED_FILES = List.of(
            "ValueKey.java", "Identity.java", "TraceEvent.java", "TaskTrace.java", "LocalKey.java",
            "StateKey.java", "Decision.java", "StateStore.java", "Search.java", "package-info.java");

    private static String violation(String text) {
        for (String f : FORBIDDEN) {
            if (text.contains(f)) {
                return f;
            }
        }
        return null;
    }

    @Test
    void noForbiddenReferences() {
        List<Path> sources = sources();
        List<String> names = new ArrayList<>();
        sources.forEach(p -> names.add(p.getFileName().toString()));
        assertTrue(names.containsAll(EXPECTED_FILES), "scanned " + names);

        List<String> bad = new ArrayList<>();
        for (Path p : sources) {
            String text = read(p);
            String v = violation(text);
            if (v != null) {
                bad.add(p.getFileName() + " names " + v);
            }
            if (!p.getFileName().toString().equals("package-info.java")) {
                assertTrue(text.contains("package org.mpi_sws.jmc.mp.state;"), p.toString());
            }
        }
        assertEquals(List.of(), bad);

        for (String f : FORBIDDEN) {
            assertEquals(f, violation("import " + f + "X;"), "the matcher misses " + f);
        }
        assertEquals(null, violation("import org.mpi_sws.jmc.mp.events.Tid;"));
    }

    /** Every static field of every class of the package (nested ones too) is final and not a container. */
    @Test
    void noStaticMutableState() throws ClassNotFoundException {
        int classes = 0;
        List<String> bad = new ArrayList<>();
        for (Path p : sources()) {
            String file = p.getFileName().toString();
            if (file.equals("package-info.java")) {
                continue;
            }
            Class<?> top = Class.forName("org.mpi_sws.jmc.mp.state." + file.replace(".java", ""));
            List<Class<?>> todo = new ArrayList<>(List.of(top));
            while (!todo.isEmpty()) {
                Class<?> c = todo.remove(todo.size() - 1);
                classes++;
                todo.addAll(List.of(c.getDeclaredClasses()));
                for (Field f : c.getDeclaredFields()) {
                    int mod = f.getModifiers();
                    if (!Modifier.isStatic(mod) || f.isSynthetic() || f.isEnumConstant()) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    if (!Modifier.isFinal(mod)
                            || t.isArray()
                            || Collection.class.isAssignableFrom(t)
                            || Map.class.isAssignableFrom(t)) {
                        bad.add(c.getName() + "." + f.getName());
                    }
                }
            }
        }
        assertTrue(classes >= 9, "classes inspected: " + classes);
        assertEquals(List.of(), bad);
    }

    private static List<Path> sources() {
        Path dir = sourceRoot().resolve("org/mpi_sws/jmc/mp/state");
        assertTrue(Files.isDirectory(dir), "no such package directory: " + dir);
        List<Path> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().forEach(out::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    private static String read(Path path) {
        try {
            return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Locates {@code core/src/main/java} by walking up from the working directory. */
    private static Path sourceRoot() {
        Path here = Paths.get("").toAbsolutePath();
        for (Path dir = here; dir != null; dir = dir.getParent()) {
            for (String prefix : List.of("src/main/java", "core/src/main/java")) {
                Path candidate = dir.resolve(prefix).resolve("org/mpi_sws/jmc/mp/state");
                if (Files.isDirectory(candidate)) {
                    return dir.resolve(prefix);
                }
            }
        }
        throw new AssertionError("could not locate org/mpi_sws/jmc/mp/state sources from " + here);
    }
}
