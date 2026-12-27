package org.mpi_sws.jmc.agent;

import java.util.List;

/**
 * Decides which classes the JMC agent should instrument.
 *
 * <p>{@link PremainInstrumentor#transform} consults a {@code JmcMatcher} before running the visitor
 * pipeline: only classes for which {@link #matches} returns {@code true} are transformed. The matcher
 * unconditionally filters out JVM/framework classes and the JMC agent's own classes, then applies the
 * user-supplied {@code excludedPackages} / {@code scalaLibrary} / {@code instrumentingPackages} scope
 * from {@link AgentArgs}.
 */
public class JmcMatcher {

    /** Logger for diagnostic messages about matching decisions. */
    private static final org.apache.logging.log4j.Logger LOGGER =
            org.apache.logging.log4j.LogManager.getLogger(JmcMatcher.class);

    /** The prefix of the classes of the Scala library. */
    private static final String SCALA = "scala.";

    /**
     * The start of the names of the classes of the Scala library that are never instrumented. The
     * factory of the global pool uses the pool's own threads as {@code Thread}, which an instrumented
     * class cannot do; in a check the pool is refused, and outside of one it has to work. {@code
     * BlockContext$} has to see the real current thread, so that the pool makes up for a thread that
     * waits; its only state is one value per thread.
     */
    private static final List<String> SCALA_AS_IT_IS =
            List.of(
                    "scala.concurrent.impl.ExecutionContextImpl$DefaultThreadFactory",
                    "scala.concurrent.BlockContext$");

    /** Package prefixes to instrument; when empty, every non-filtered class matches. */
    private final List<String> matchingPackages;
    /** Package prefixes to exclude; a class whose name starts with any of these never matches. */
    private final List<String> excludedPackages;
    /** Whether all classes in the package {@code scala} match. */
    private final boolean scalaLibrary;

    /**
     * Constructs a new JmcMatcher with the specified matching and excluded packages.
     *
     * @param matchingPackages the list of packages to match
     * @param excludedPackages the list of packages to exclude
     * @param scalaLibrary whether all classes in the package {@code scala} match; if not, only
     *     those match for which {@code matchingPackages} has a prefix longer than {@code scala.}
     */
    public JmcMatcher(
            List<String> matchingPackages, List<String> excludedPackages, boolean scalaLibrary) {
        this.matchingPackages = matchingPackages;
        this.excludedPackages = excludedPackages;
        this.scalaLibrary = scalaLibrary;
    }

    /**
     * Whether a class belongs to the Scala library or to a module of it.
     *
     * @param typeName the name of the class, with dots
     * @return {@code true} for a class in the package {@code scala}
     */
    static boolean isOfScalaLibrary(String typeName) {
        return typeName.startsWith(SCALA);
    }

    /**
     * Determines whether the given class should be instrumented.
     *
     * <p>The internal class name (slash-separated) is first converted to a dotted type name, then
     * tested against four filters in order:
     *
     * <ol>
     *   <li><b>Infrastructure exclusion:</b> classes in JVM/framework packages ({@code java.},
     *       {@code javax.}, {@code sun.}, {@code com.sun.}, {@code jdk.}, {@code kotlin.},
     *       {@code kotlinx.}, {@code org.gradle.}, {@code org.slf4j.}, {@code worker.org.gradle.},
     *       {@code org.junit.}) and the JMC agent's own package ({@code org.mpi_sws.jmc.agent.}) never
     *       match.
     *   <li><b>User exclusion:</b> a class whose dotted name starts with any prefix in {@link
     *       #excludedPackages} never matches.
     *   <li><b>Scala library:</b> a class in the package {@code scala} matches if {@link
     *       #scalaLibrary} is set, whatever the next filter says. Else it matches only if {@link
     *       #matchingPackages} has a prefix of its name that is longer than {@code scala.}, for a
     *       program whose own package is in {@code scala}. A few classes never match (see {@link
     *       #SCALA_AS_IT_IS}).
     *   <li><b>User scope:</b> if {@link #matchingPackages} is non-empty, the class matches only when
     *       its dotted name starts with one of those prefixes; if it is empty, any class surviving the
     *       previous filters matches.
     * </ol>
     *
     * @param className the internal (slash-separated) name of the class being loaded, e.g. {@code
     *     "com/example/Foo"}
     * @param classLoader the defining class loader of the class (currently unused by the matching
     *     logic)
     * @return {@code true} if the class should be instrumented, {@code false} otherwise
     */
    public boolean matches(String className, ClassLoader classLoader) {
        String typeName = className.replace("/", ".");
        if (typeName.startsWith("java.")
                || typeName.startsWith("javax.")
                || typeName.startsWith("sun.")
                || typeName.startsWith("com.sun.")
                || typeName.startsWith("jdk.")
                || typeName.startsWith("kotlin.")
                || typeName.startsWith("kotlinx.")
                || typeName.startsWith("org.gradle.")
                || typeName.startsWith("org.slf4j.")
                || typeName.startsWith("worker.org.gradle.")
                || typeName.startsWith("org.junit.")) {
            return false;
        }
        // Exclude instrumentation classes.
        if (typeName.startsWith("org.mpi_sws.jmc.agent.")) {
            return false;
        }
        // Exclude instrumentation classes.
        if (!excludedPackages.isEmpty()) {
            for (String exclude : excludedPackages) {
                if (!exclude.isEmpty() && typeName.startsWith(exclude)) {
                    //LOGGER.debug(
                      //      "Excluding class: {} due to excluded package: {}", typeName, exclude);
                    return false;
                }
            }
        }
        if (isOfScalaLibrary(typeName)) {
            if (SCALA_AS_IT_IS.stream().anyMatch(typeName::startsWith)) {
                return false;
            }
            return scalaLibrary
                    || matchingPackages.stream()
                            .anyMatch(
                                    prefix ->
                                            prefix.length() > SCALA.length()
                                                    && typeName.startsWith(prefix));
        }
        if (!matchingPackages.isEmpty()) {
            return matchingPackages.stream().anyMatch(typeName::startsWith);
        } else {
            return true;
        }
    }
}
