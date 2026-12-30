package org.mpi_sws.jmc.agent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Classes that make objects, most of them with a branch between the instruction {@code new} and
 * the call of the constructor. The class file has a frame there, which names the new object by the
 * position of its {@code new}. The same methods are in an enum, a class with a finalizer, a class
 * with the annotation {@code JmcIgnoreInstrumentation}, and a class without any of these.
 */
final class NewObjectSources {

    /** Not instantiable. */
    private NewObjectSources() {}

    /** Binary-name prefix of the classes. */
    static final String PKG = "org.mpi_sws.jmcagentfixtures.newobjects.";

    /** The simple names of the classes that get only the calls. */
    static final List<String> ONLY_CALLS =
            Collections.unmodifiableList(Arrays.asList("OfEnum", "OfFinalizer", "OfIgnored"));

    /** The simple name of the class that is instrumented in full. */
    static final String IN_FULL = "OfInstrumented";

    /**
     * What {@code run()} returns in Java, each method with {@code true} and then {@code false}.
     *
     * <ul>
     *   <li>conditional: 10 + 1 and 10 + 2;
     *   <li>nested: 10 + (100 + 1) and 10 + (100 + 2);
     *   <li>inLoop: the condition holds in the second round only, so 12 + 11 + 12; or in the
     *       other two, so 11 + 12 + 11;
     *   <li>inTry: 10 + 1; or a NumberFormatException in the argument, and its handler gives
     *       10 + 4;
     *   <li>numbered: {@code Numbered} is initialized at {@code new} and takes number 1, then the
     *       argument takes 2, so 100 + 2; the second time the argument takes 3, so 100 - 3;
     *   <li>plain: 10 + 1 and 10 + 2;
     *   <li>inArm: 10 + 2 and 10 + (100 + 1);
     *   <li>beforeBranch: 10 + (100 + 1) + 1 and 10 + (100 + 1) + 2;
     *   <li>amongOthers: the length is 2 + 3 + 1 = 6, so (10 + 6) + (10 + 6) + 1 and
     *       (10 + 1) + (10 + 6) + 1.
     * </ul>
     */
    static final String RESULT =
            "11 12 111 112 35 34 11 14 102 97 11 12 12 111 112 113 33 28";

    /**
     * For each method the classes of the program that it makes objects of, in the order of the
     * class file, and whether a frame names the object: a branch lies between its {@code new} and
     * its constructor. A frame in the argument of an inner object names the outer one too, which
     * is on the stack below it.
     */
    static final Map<String, String> NAMED_BY_A_FRAME =
            Map.of(
                    "conditional", "[X yes]",
                    "nested", "[X yes, Y yes]",
                    "inLoop", "[X yes]",
                    "inTry", "[X yes, X yes]",
                    "numbered", "[Numbered yes]",
                    "plain", "[X no]",
                    "inArm", "[X yes, Y no]",
                    "beforeBranch", "[X yes, Y no]",
                    "amongOthers", "[X yes, X no]");

    /** The classes that the methods below make objects of. */
    private static final String USED =
            """
            package org.mpi_sws.jmcagentfixtures.newobjects;

            class X {
                static int base = 10;
                private final int value;

                X(int n) {
                    value = base + n;
                }

                X(Y y) {
                    value = base + y.get();
                }

                int get() {
                    return value;
                }
            }

            class Y {
                static int base = 100;
                private final int value;

                Y(int n) {
                    value = base + n;
                }

                int get() {
                    return value;
                }
            }

            class Numbers {
                static int last = 0;

                static int next() {
                    last = last + 1;
                    return last;
                }
            }

            class Numbered {
                static int number = Numbers.next();
                private final int value;

                Numbered(int n) {
                    value = 100 * number + n;
                }

                int get() {
                    return value;
                }
            }
            """;

    /** The methods, which stand in each of the four classes. */
    private static final String METHODS =
            """
                static int conditional(boolean c) {
                    return new X(c ? 1 : 2).get();
                }

                static int nested(boolean c) {
                    return new X(new Y(c ? 1 : 2)).get();
                }

                static int inLoop(boolean c) {
                    int sum = 0;
                    for (int i = 0; i < 3; i++) {
                        sum += new X((i == 1) == c ? 1 : 2).get();
                    }
                    return sum;
                }

                static int inTry(boolean c) {
                    try {
                        return new X(c ? 1 : Integer.parseInt("none")).get();
                    } catch (NumberFormatException e) {
                        return new X(c ? 3 : 4).get();
                    }
                }

                static int numbered(boolean c) {
                    return new Numbered(c ? Numbers.next() : -Numbers.next()).get();
                }

                // The new is a target of a jump and the start of the range of the handler.
                static int plain(boolean c) {
                    int n = 2;
                    if (c) {
                        n = 1;
                    }
                    try {
                        return new X(n).get();
                    } catch (NumberFormatException e) {
                        return 0;
                    }
                }

                // The new of Y is a target of a jump, where a frame names the X.
                static int inArm(boolean c) {
                    return new X(c ? 2 : new Y(1).get()).get();
                }

                static int beforeBranch(boolean c) {
                    return new X(new Y(1).get() + (c ? 1 : 2)).get();
                }

                // With objects of the platform and arrays before and between those of X.
                static int amongOthers(boolean c) {
                    int length = new StringBuilder("ab").length()
                            + new String[3].length + new int[1][2].length;
                    int first = new X(c ? length : 1).get();
                    int one = new StringBuilder("a").length();
                    return first + new X(length).get() + one;
                }

                public static String run() {
                    return conditional(true) + " " + conditional(false)
                            + " " + nested(true) + " " + nested(false)
                            + " " + inLoop(true) + " " + inLoop(false)
                            + " " + inTry(true) + " " + inTry(false)
                            + " " + numbered(true) + " " + numbered(false)
                            + " " + plain(true) + " " + plain(false)
                            + " " + inArm(true) + " " + inArm(false)
                            + " " + beforeBranch(true) + " " + beforeBranch(false)
                            + " " + amongOthers(true) + " " + amongOthers(false);
                }
            }
            """;

    /** The directory with the sources, once they are written. */
    private static Path sources;

    /**
     * Compiles the classes with javac.
     *
     * @param debugFlag {@code -g} or {@code -g:none}
     * @return class files by binary name
     * @throws Exception if compilation fails
     */
    static synchronized Map<String, byte[]> classes(String debugFlag) throws Exception {
        if (sources == null) {
            Path dir = Files.createTempDirectory("jmc-new-objects");
            Files.writeString(dir.resolve("X.java"), USED);
            write(dir, "OfEnum", "public enum OfEnum {\n    ONE;\n");
            write(dir, "OfFinalizer",
                    "public class OfFinalizer {\n"
                            + "    @SuppressWarnings({\"deprecation\", \"removal\"})\n"
                            + "    protected void finalize() {}\n");
            write(dir, "OfIgnored",
                    "@org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation\n"
                            + "public class OfIgnored {\n");
            write(dir, IN_FULL, "public class " + IN_FULL + " {\n");
            sources = dir;
        }
        return ManagedStaticsSupport.javac(debugFlag, sources.toString());
    }

    /**
     * Writes the source of one class.
     *
     * @param dir the directory
     * @param simpleName the simple name of the class
     * @param head the declaration up to the first method
     * @throws Exception if it cannot be written
     */
    private static void write(Path dir, String simpleName, String head) throws Exception {
        String text = "package " + PKG.substring(0, PKG.length() - 1) + ";\n\n" + head + METHODS;
        Files.writeString(dir.resolve(simpleName + ".java"), text);
    }
}
