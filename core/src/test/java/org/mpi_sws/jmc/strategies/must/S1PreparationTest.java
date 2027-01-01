package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The preparation of a cutoff run loads every class file of the symbolic values, and a run in which one of them cannot
 * be loaded is refused (DESIGN-A 4.2, 4.5). In S1LinkageTest a load fails for one thread; here it fails for all, as if
 * the file were missing. Each run has a JVM of its own.
 */
class S1PreparationTest {

    /** The class whose file is missing, or "none". */
    private static final String MISSING = "s1.preparation.missing";
    /** Set when the initialiser of the program begins. */
    private static final String STARTED = "s1.preparation.started";

    // ------------------------------------------------------------------ the child

    /** Loads everything but the JDK itself; prints the classes of JMC that it loads. */
    private static final class Loader extends URLClassLoader {
        Loader(URL[] urls) {
            super(urls, ClassLoader.getPlatformClassLoader());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.equals(System.getProperty(MISSING))) {
                System.out.println("S1-ABSENT " + name);
                throw new ClassNotFoundException(name);
            }
            Class<?> c = super.findClass(name);
            if (name.startsWith("org.mpi_sws.jmc.")) {
                System.out.println((System.getProperty(STARTED) == null ? "S1-EARLY " : "S1-LATE ") + name);
            }
            return c;
        }
    }

    /** The child JVM. */
    static final class Main {
        private Main() {}

        /**
         * Runs {@link Program} by the class loader above.
         *
         * @param args the missing class, and what the program does with an error
         * @throws Exception if the child cannot be set up
         */
        public static void main(String[] args) throws Exception {
            System.setProperty(MISSING, args[0]);
            List<URL> urls = new ArrayList<>();
            for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
                urls.add(Path.of(entry).toUri().toURL());
            }
            Loader loader = new Loader(urls.toArray(new URL[0]));
            Thread.currentThread().setContextClassLoader(loader);
            var run = loader.loadClass(Program.class.getName()).getDeclaredMethod("run", String.class);
            run.setAccessible(true);
            run.invoke(null, args[1]);
        }
    }

    /** The checked program. It names no symbolic class, so that nothing but the run loads one. */
    static final class Program {
        private Program() {}

        static void run(String ending) {
            Runnable program = () -> {
                System.setProperty(STARTED, "");
                MpProcess.create("p").start(() -> {
                    try {
                        Use.all();
                    } catch (Throwable t) {
                        if (ending.equals("then-assert")) {
                            throw new AssertionError("the use failed");
                        }
                        if (ending.equals("propagates")) {
                            throw t;
                        }
                    }
                });
            };
            String out;
            try {
                CutoffRun.Result r = CutoffRun.run(program, CutoffRun.Options.defaults()
                        .withFailures(List.of(Throwable.class)).withReportPath("build/test-results/s1-preparation"));
                out = r.verdict().kind() + " " + r.verdict().reason() + " " + r.verdict().detail();
            } catch (Throwable t) {
                out = "REFUSED " + t;
            }
            System.out.println("S1-RESULT " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    /** The symbolic operations that need no answer of the strategy. */
    static final class Use {
        private Use() {}

        static void all() {
            SymInt x = SymInt.variable("x");
            x.plus(1).equals(SymInt.variable("x").plus(1));
            x.lt(1).and(x.eq(2)).equals(x.lt(1).and(x.eq(2)));
            x.lt(1).toString();
            Symbolic.check(SymInt.of(1).lt(2));
            new MpLabel.Constraint(x.lt(1), true).equals(new MpLabel.Constraint(x.lt(1), true));
        }
    }

    // ------------------------------------------------------------------ the parent

    private record Child(String result, List<String> early, List<String> late, List<String> absent) {}

    private static Child child(String missing, String ending) throws Exception {
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), Main.class.getName(), missing, ending)
                .redirectErrorStream(true).start();
        String out = S1RefusalTest.output(p);
        List<String> results = lines(out, "S1-RESULT ");
        assertEquals(1, results.size(), missing + " " + ending + "\n" + out);
        System.out.println("S1 preparation, missing " + missing + ", " + ending + ": " + results.get(0));
        return new Child(results.get(0), lines(out, "S1-EARLY "), lines(out, "S1-LATE "), lines(out, "S1-ABSENT "));
    }

    private static List<String> lines(String out, String prefix) {
        return out.lines().filter(l -> l.startsWith(prefix)).map(l -> l.substring(prefix.length())).toList();
    }

    /** The class files beside {@code c} whose simple file name starts with {@code prefix}, as class names. */
    private static TreeSet<String> files(Class<?> c, String prefix) throws Exception {
        URI root = c.getProtectionDomain().getCodeSource().getLocation().toURI();
        String folder = c.getPackageName().replace('.', '/');
        if (Files.isDirectory(Path.of(root))) {
            return files(Path.of(root).resolve(folder), c.getPackageName(), prefix);
        }
        try (FileSystem jar = FileSystems.newFileSystem(URI.create("jar:" + root), Map.of())) {
            return files(jar.getPath(folder), c.getPackageName(), prefix);
        }
    }

    private static TreeSet<String> files(Path folder, String name, String prefix) throws IOException {
        try (Stream<Path> s = Files.list(folder)) {
            TreeSet<String> out = new TreeSet<>();
            s.map(p -> p.getFileName().toString())
                    .filter(f -> f.endsWith(".class") && f.startsWith(prefix) && !f.startsWith("package-info"))
                    .forEach(f -> out.add(name + "." + f.substring(0, f.length() - ".class".length())));
            return out;
        }
    }

    /** Every class file of the symbolic values: the whole package, the API class, and the label. */
    private static TreeSet<String> symbolicFiles() throws Exception {
        TreeSet<String> all = files(SymInt.class, "");
        all.addAll(files(Symbolic.class, "Symbolic"));
        all.addAll(files(MpLabel.class, "MpLabel$Constraint"));
        assertTrue(all.containsAll(List.of(SymInt.class.getName(), SymBool.class.getName(), Symbolic.class.getName(),
                MpLabel.Constraint.class.getName(), SymInt.Kind.class.getName())), all.toString());
        return all;
    }

    /**
     * Every class file is loaded before the initialiser runs, also one that no use in this test reaches, such as a new
     * class that only a new method needs. If this fails, name the class in {@code CutoffRun.initialiseClasses}.
     */
    @Test
    void everyClassFile_isLoadedBeforeTheInitialiser() throws Exception {
        Child c = child("none", "swallowed");
        assertTrue(c.result().startsWith("SAFE "), c.result());
        TreeSet<String> notEarly = symbolicFiles();
        System.out.println("S1 class files: " + notEarly);
        notEarly.removeAll(c.early());
        assertEquals(new TreeSet<>(), notEarly, "class files that the preparation of the run does not load");
        assertTrue(c.late().stream().noneMatch(n -> n.contains(".symbolic.")), c.late().toString());
    }

    /** Without one of the files the run is refused, whatever the program would do with the error. */
    @Test
    void aMissingClassFile_refusesTheRun() throws Exception {
        List<String> wrong = new ArrayList<>();
        TreeSet<String> needed = symbolicFiles();
        // Used at every event.
        needed.add("org.mpi_sws.jmc.runtime.SharedArrays");
        for (String missing : needed) {
            for (String ending : List.of("swallowed", "then-assert", "propagates")) {
                Child c = child(missing, ending);
                if (!c.result().startsWith("REFUSED java.lang.IllegalStateException: a class of JMC cannot be")
                        || c.absent().isEmpty()) {
                    wrong.add(missing + ", " + ending + ": " + c.result());
                }
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " not refused:\n" + String.join("\n", wrong));
    }
}
