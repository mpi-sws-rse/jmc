package org.mpi_sws.jmc.agent;

import java.util.List;
import java.util.Set;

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

    private static final String SCALA_THREAD_FACTORY =
            "scala.concurrent.impl.ExecutionContextImpl$DefaultThreadFactory";

    /**
     * The classes of the Scala library that are never instrumented, for three reasons.
     *
     * <p>The global pool has to work outside a check; in a check it is refused. The factory of the
     * pool, its threads and the handler of their exceptions, which {@code ExecutionContextImpl$}
     * makes, use the pool's own threads as {@code Thread}, which an instrumented class cannot do.
     * {@code BlockContext$} has to see the real current thread, so that the pool makes up for a
     * thread that waits. It returns the object {@code BlockContext$DefaultBlockContext$}. If that
     * class were instrumented and initialized at its first use, {@code BlockContext$} could find
     * {@code null}, since it has no call that initializes the classes it uses. None of these has
     * state that the threads of a check share. The classes nested in the factory belong to it.
     * {@code ExecutionContextImpl$} reads objects of {@code scala.math} and {@code scala.runtime}
     * and does not use what it finds, and that of {@code ExecutionContext$} only for default
     * arguments. Nothing in the library asks it for these, but a class of the program could, and
     * would find {@code null} if that object is not initialized yet. With {@code
     * jmcManagedStatics=on} this is not enough: {@code ExecutionContext$}, through which the program
     * gets the pool, is instrumented. Its use outside a check is refused if no execution has
     * initialized it.
     *
     * <p>Two symbols with one name have to be one object. The JVM keeps the symbol of a literal at
     * its call site (see {@code scala.runtime.SymbolLiteral}). If {@code Symbol$} were
     * instrumented, each execution would start with a new cache and make another object for that
     * name. The cache is {@code UniquenessCache}, the superclass of {@code Symbol$}. The three
     * classes and {@code SymbolLiteral} use no static field of a class other than these. {@code
     * Symbol$} runs no instrumented code while it holds the lock of the cache. A subclass of {@code
     * UniquenessCache} in the program would: its {@code valueFromKey} runs under that lock, which
     * is one of the JDK that JMC does not control, so a check with such a class can hang. A check
     * does not see the order of the accesses to the cache.
     *
     * <p>{@code SymbolLiteral} makes the call site of a literal. The JVM runs its code when that
     * place in the program is first reached, so not again in later executions; another place with
     * the same literal has its own call site. If it were instrumented, its store into an array
     * would be an event for the strategy {@code trust} that only one execution has. A strategy
     * could also stop the task at this event, and the JVM would keep that error for the call site.
     *
     * <p>Read in Scala 2.13.16.
     */
    private static final Set<String> SCALA_AS_IT_IS =
            Set.of(
                    "scala.concurrent.impl.ExecutionContextImpl$",
                    SCALA_THREAD_FACTORY,
                    "scala.concurrent.BlockContext$",
                    "scala.concurrent.BlockContext$DefaultBlockContext$",
                    "scala.Symbol",
                    "scala.Symbol$",
                    "scala.UniquenessCache",
                    "scala.runtime.SymbolLiteral");

    /** Package prefixes to instrument; when empty, every non-filtered class matches. */
    private final List<String> matchingPackages;
    /** Package prefixes to exclude; a class whose name starts with any of these never matches. */
    private final List<String> excludedPackages;
    /** Whether all classes in the package {@code scala} match, except {@link #SCALA_AS_IT_IS}. */
    private final boolean scalaLibrary;

    /**
     * Constructs a new JmcMatcher with the specified matching and excluded packages.
     *
     * @param matchingPackages the list of packages to match
     * @param excludedPackages the list of packages to exclude
     * @param scalaLibrary whether all classes in the package {@code scala} match, except the few
     *     that JMC always leaves out (see {@link #SCALA_AS_IT_IS}); if not, only those match for
     *     which {@code matchingPackages} has a prefix longer than {@code scala.}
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
     * Whether JMC leaves a class of the Scala library as it is with every setting. As the library
     * uses these classes, none needs a static field of an instrumented class to be initialized; a
     * class of the program that calls {@code ExecutionContextImpl$} itself could (see {@link
     * #SCALA_AS_IT_IS}). Read in Scala 2.13.16.
     *
     * @param typeName the name of the class, with dots
     * @return {@code true} for one of these few classes
     */
    public static boolean isLeftAsItIs(String typeName) {
        return SCALA_AS_IT_IS.contains(typeName)
                || typeName.startsWith(SCALA_THREAD_FACTORY + "$");
    }

    /**
     * Whether a class is one of the Java platform, of the tools that run a test, or of the
     * instrumentation itself: such a class is out of scope whatever the options say.
     *
     * @param typeName the dotted name of the class
     * @return whether the class is never changed
     */
    public static boolean isNeverChanged(String typeName) {
        return typeName.startsWith("java.")
                || typeName.startsWith("javax.")
                || typeName.startsWith("sun.")
                || typeName.startsWith("com.sun.")
                || typeName.startsWith("jdk.")
                || typeName.startsWith("kotlin.")
                || typeName.startsWith("kotlinx.")
                || typeName.startsWith("org.gradle.")
                || typeName.startsWith("org.slf4j.")
                || typeName.startsWith("worker.org.gradle.")
                || typeName.startsWith("org.junit.")
                || typeName.startsWith("org.mpi_sws.jmc.agent.");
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
        if (isNeverChanged(typeName)) {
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
            if (isLeftAsItIs(typeName)) {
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
