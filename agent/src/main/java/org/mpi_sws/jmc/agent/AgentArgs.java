package org.mpi_sws.jmc.agent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Parses and holds the configuration passed to the JMC agent on the {@code -javaagent} flag.
 *
 * <p>The agent argument string is the text after the jar path, e.g. {@code
 * -javaagent:agent.jar=debug=true,instrumentingPackages=com.example}. It is a comma-separated list
 * of tokens; each token is either a {@code key=value} pair or the bare flag {@code debug}. List-valued
 * options ({@code instrumentingPackages}, {@code excludedPackages}) use a semicolon-separated value.
 * Unrecognized keys are ignored. The option {@code scalaLibrary} takes only {@code true} or {@code
 * false}, and the option {@code jmcManagedStatics} {@code on} or {@code off}; any other value, an
 * empty value and the bare key are errors.
 *
 * <p>An {@code AgentArgs} instance is built once in {@link InstrumentationAgent#premain} and consumed
 * by {@link PremainInstrumentor} (via {@link JmcMatcher}) to decide which classes to instrument and
 * how to log them.
 */
public class AgentArgs {
    /** Argument key for the debug flag; enables dumping instrumented classes. */
    private static final String DEBUG_FLAG = "debug";
    /** Argument key for the directory where instrumented classes are saved in debug mode. */
    private static final String DEBUG_PATH_FLAG = "debugSavePath";
    /** Argument key for the semicolon-separated list of package prefixes to instrument. */
    private static final String INSTRUMENTING_PKG_FLAG = "instrumentingPackages";
    /** Argument key for the semicolon-separated list of package prefixes to exclude. */
    private static final String EXCLUDED_PKG_FLAG = "excludedPackages";
    /** Argument key for the path to the JMC runtime jar. */
    private static final String JMC_RUNTIME_JAR_PATH_FLAG = "jmcRuntimeJarPath";
    /** Argument key for the instrumentation level controlling which visitors are applied. */
    private static final String INSTRUMENTATION_LEVEL_FLAG = "instrumentationLevel";
    /** Argument key for letting the scheduling strategy supply the values of field reads. */
    private static final String READ_VALUES_FLAG = "readValues";
    /** Argument key for instrumenting the Scala library. */
    private static final String SCALA_LIBRARY_FLAG = "scalaLibrary";
    /** Argument key for switching the events of array elements off. */
    private static final String ARRAY_ELEMENTS_FLAG = "arrayElements";

    /**
     * Argument key selecting who manages static initialization: {@code on} (JMC) or {@code off}.
     */
    private static final String MANAGED_STATICS_FLAG = "jmcManagedStatics";

    /**
     * Whether JMC manages static initialization. Off unless {@code jmcManagedStatics=on} is given;
     * with it off the agent instruments static initializers the legacy way.
     */
    private boolean managedStatics = false;
    /** Whether debug mode is enabled; when {@code true}, instrumented classes are written to disk. */
    private boolean debug = false;
    /** Directory in which instrumented {@code .class} files are saved when {@link #debug} is on. */
    private String debugSavePath = "build/generated/instrumented";
    /**
     * Package prefixes to instrument; the agent does not start without one, and those of the program
     * have to be named.
     */
    private List<String> instrumentingPackages = new ArrayList<>();
    /** Package prefixes to exclude from instrumentation; a class matching any prefix is skipped. */
    private List<String> excludedPackages = new ArrayList<>();
    /** Path to the JMC runtime jar loaded before instrumentation begins. */
    private String jmcRuntimeJarPath = "build/deps/jmc-0.3.0.jar";
    /** Instrumentation level; defaults to instrumenting both fields and synchronization points. */
    private InstrumentationLevel instrumentationLevel = InstrumentationLevel.FULL;
    /**
     * Whether an instrumented field read takes its value from the scheduling strategy when the
     * strategy supplies one; defaults to {@code false}, where a read always takes the value in
     * memory.
     */
    private boolean readValues = false;
    /**
     * Whether the classes of the Scala library are instrumented, except a few that JMC leaves out
     * so that the global pool works outside a check and a symbol stays the same object; defaults to
     * {@code false}. With {@code jmcManagedStatics=on} the pool works there only if {@code
     * scala.concurrent.} is excluded or an execution has initialised {@code ExecutionContext$}.
     *
     * <p>By default JMC runs static initialisers again at the start of an execution, and the library
     * has many: then with {@code true} a correct program can be refused, because initialisers need
     * each other, and the strategy {@code trust} can hang. A check is also refused if its program
     * and code outside a check, such as a set-up, use the same static field of the library with an
     * object that can change; both do if both call {@code println}.
     *
     * <p>With {@code false}, a class in the package {@code scala} is instrumented only if {@link
     * #instrumentingPackages} has a prefix of its name that is longer than {@code scala.}, such as
     * {@code scala.concurrent.mytest} for a program with that package. The prefixes {@code scala} and
     * {@code scala.} do not turn the library on, and are an error if the option is absent. So is
     * {@code scala.*}, since prefixes have no wildcards and it covers nothing. With {@code false}
     * given, {@code scala} still covers other packages, such as {@code scalax} and {@code
     * scalatest}.
     */
    private boolean scalaLibrary = false;

    /**
     * Whether accesses to array elements are events for a strategy that needs them; defaults to
     * {@code true}. If it is off, a check with such a strategy says that it is incomplete.
     */
    private boolean arrayElements = true;

    /**
     * Parses the raw agent argument string, populating the option fields.
     *
     * <p>When {@code agentArgs} is non-{@code null} it is split on commas into tokens; each token is
     * then split on the first {@code =}; spaces around a token, a name and a value do not count. A two-part token sets the matching option ({@code debug},
     * {@code debugSavePath}, {@code instrumentingPackages}, {@code excludedPackages},
     * {@code jmcRuntimeJarPath}, {@code instrumentationLevel}, {@code readValues}, {@code scalaLibrary},
     * {@code arrayElements}), with the list options further split on {@code ;}. A single-part token
     * equal to {@code debug} enables debug mode. Any option not present keeps its default.
     *
     * @param agentArgs the raw agent argument string (may be {@code null}, in which case all defaults
     *     are kept)
     * @throws IllegalArgumentException if {@code scalaLibrary} is neither {@code true} nor {@code
     *     false}, or if it is absent and {@code instrumentingPackages} has the prefix {@code
     *     scala}, {@code scala.} or {@code scala.*}; or if {@code jmcManagedStatics} is given with a
     *     value other than {@code on} or {@code off}, with an empty value or without a value; a
     *     misspelt value must not silently select the other mode
     */
    public AgentArgs(String agentArgs) {
        if (agentArgs != null) {
            boolean scalaLibraryGiven = false;
            String[] args = agentArgs.split(",");
            for (String untrimmed : args) {
                String arg = untrimmed.trim().replaceFirst("\\s*=\\s*", "=");
                if (arg.equals(SCALA_LIBRARY_FLAG) || arg.startsWith(SCALA_LIBRARY_FLAG + "=")) {
                    scalaLibrary = parseScalaLibrary(arg);
                    scalaLibraryGiven = true;
                    continue;
                }
                // Handled before the generic split: an empty, missing or malformed value of this
                // option must stop the agent, not fall through as an unknown token.
                if (arg.equals(MANAGED_STATICS_FLAG)
                        || arg.startsWith(MANAGED_STATICS_FLAG + "=")) {
                    String value =
                            arg.equals(MANAGED_STATICS_FLAG)
                                    ? ""
                                    : arg.substring(MANAGED_STATICS_FLAG.length() + 1);
                    if (value.equals("on")) {
                        managedStatics = true;
                    } else if (value.equals("off")) {
                        managedStatics = false;
                    } else {
                        throw new IllegalArgumentException(
                                MANAGED_STATICS_FLAG + " must be on or off, got: '" + value + "'");
                    }
                    continue;
                }
                // A path can contain the sign too.
                String[] parts = arg.split("=", 2);
                if (parts.length == 2 && !parts[1].isEmpty()) {
                    if (parts[0].equals(DEBUG_FLAG)) {
                        debug = Boolean.parseBoolean(parts[1]);
                    } else if (parts[0].equals(DEBUG_PATH_FLAG)) {
                        debugSavePath = parts[1];
                    } else if (parts[0].equals(INSTRUMENTING_PKG_FLAG)) {
                        instrumentingPackages = names(parts[1]);
                    } else if (parts[0].equals(EXCLUDED_PKG_FLAG)) {
                        excludedPackages = names(parts[1]);
                    } else if (parts[0].equals(JMC_RUNTIME_JAR_PATH_FLAG)) {
                        jmcRuntimeJarPath = parts[1];
                    } else if (parts[0].equals(INSTRUMENTATION_LEVEL_FLAG)) {
                        instrumentationLevel = InstrumentationLevel.fromString(parts[1]);
                    } else if (parts[0].equals(READ_VALUES_FLAG)) {
                        readValues = Boolean.parseBoolean(parts[1]);
                    } else if (parts[0].equals(ARRAY_ELEMENTS_FLAG)) {
                        arrayElements = Boolean.parseBoolean(parts[1]);
                    }
                } else {
                    if (arg.equals(DEBUG_FLAG)) {
                        debug = true;
                    }
                }
            }
            if (!scalaLibraryGiven) {
                refuseScalaPrefix(instrumentingPackages);
            }
        }
    }

    /** A program whose own package is in {@code scala} must not be left out without a word. */
    private static void refuseScalaPrefix(List<String> prefixes) {
        for (String prefix : prefixes) {
            if (prefix.equals("scala") || prefix.equals("scala.") || prefix.equals("scala.*")) {
                throw new IllegalArgumentException(
                        "The prefix "
                                + prefix
                                + " in the agent option "
                                + INSTRUMENTING_PKG_FLAG
                                + " does not instrument the package scala, since the Scala library"
                                + " is off by default. Use a longer prefix for a package of the"
                                + " program, such as scala.concurrent.mytest, or instrument the"
                                + " library with the option "
                                + SCALA_LIBRARY_FLAG
                                + "=true");
            }
        }
    }

    /** The value of the option; a mistyped one must not silently change what is instrumented. */
    private static boolean parseScalaLibrary(String arg) {
        return switch (arg) {
            case SCALA_LIBRARY_FLAG + "=true" -> true;
            case SCALA_LIBRARY_FLAG + "=false" -> false;
            default ->
                    throw new IllegalArgumentException(
                            "The agent option "
                                    + SCALA_LIBRARY_FLAG
                                    + " must be true or false, found: "
                                    + arg);
        };
    }

    /** The names of a list, without the spaces around them: no name of a class begins with one. */
    private static List<String> names(String list) {
        return Arrays.stream(list.split(";")).map(String::trim).toList();
    }

    /**
     * Checks if debug mode is enabled.
     *
     * @return true if debug mode is enabled, false otherwise
     */
    public boolean isDebug() {
        return debug;
    }

    /**
     * Gets the path where debug information will be saved.
     *
     * @return the debug save path
     */
    public String getDebugSavePath() {
        return debugSavePath;
    }

    /**
     * Gets the list of packages to instrument.
     *
     * @return the list of instrumenting packages
     */
    public List<String> getInstrumentingPackages() {
        return instrumentingPackages;
    }

    /**
     * Gets the list of packages to exclude from instrumentation.
     *
     * @return the list of excluded packages
     */
    public List<String> getExcludedPackages() {
        return excludedPackages;
    }

    /**
     * Tells whether JMC manages static initialization in this JVM.
     *
     * @return {@code true} if {@code jmcManagedStatics=on} was given, {@code false} otherwise
     */
    public boolean isManagedStatics() {
        return managedStatics;
    }

    /**
     * Gets the path to the JMC runtime jar.
     *
     * @return the path to the JMC runtime jar
     */
    public String getJmcRuntimeJarPath() {
        return jmcRuntimeJarPath;
    }

    /**
     * Gets the instrumentation level controlling how much bytecode instrumentation is applied.
     *
     * @return the instrumentation level
     */
    public InstrumentationLevel getInstrumentationLevel() {
        return instrumentationLevel;
    }

    /**
     * Checks whether instrumented field reads take their values from the scheduling strategy.
     *
     * @return true if the {@code readValues} option is enabled, false otherwise
     */
    public boolean isReadValues() {
        return readValues;
    }

    /**
     * Checks whether the classes of the Scala library are instrumented, except a few that JMC
     * leaves out so that the global pool works outside a check (not always with {@code
     * jmcManagedStatics=on}) and a symbol stays the same object.
     * By default they are not. Then a prefix in {@code instrumentingPackages} that is longer than
     * {@code scala.} still has the classes instrumented whose names begin with it, for a program
     * whose own package is in {@code scala}. The prefixes {@code scala}, {@code scala.} and {@code
     * scala.*} do not turn the library on; they are accepted only if the option is given, and
     * {@code scala} then still covers other packages, such as {@code scalax} and {@code scalatest}.
     *
     * @return true if the {@code scalaLibrary} option is true, false otherwise
     */
    public boolean isScalaLibrary() {
        return scalaLibrary;
    }

    /**
     * Checks whether accesses to array elements are events for a strategy that needs them.
     *
     * @return false if the {@code arrayElements} option is switched off, true otherwise
     */
    public boolean isArrayElements() {
        return arrayElements;
    }

    /**
     * Returns a human-readable representation of all parsed options, used for debug logging of the
     * agent configuration.
     *
     * @return a string listing every option and its current value
     */
    public String toString() {
        return "AgentArgs{"
                + "debug="
                + debug
                + ", debugSavePath='"
                + debugSavePath
                + '\''
                + ", instrumentingPackages="
                + instrumentingPackages
                + ", excludedPackages="
                + excludedPackages
                + ", jmcRuntimeJarPath='"
                + jmcRuntimeJarPath
                + '\''
                + ", instrumentationLevel="
                + instrumentationLevel
                + ", readValues="
                + readValues
                + ", scalaLibrary="
                + scalaLibrary
                + ", arrayElements="
                + arrayElements
                + ", managedStatics="
                + managedStatics
                + '}';
    }
}
