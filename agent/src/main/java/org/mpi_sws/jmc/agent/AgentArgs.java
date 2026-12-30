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
 * Unrecognized keys are ignored. The option {@code jmcManagedStatics} takes {@code on} or {@code
 * off}; any other value, an empty value and the bare key are errors.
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
    /** Package prefixes defining the instrumentation scope; the agent does not start without one. */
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
     * Whether accesses to array elements are events for a strategy that needs them; defaults to
     * {@code true}. If it is off, a check with such a strategy says that it is incomplete.
     */
    private boolean arrayElements = true;

    /**
     * Parses the raw agent argument string, populating the option fields.
     *
     * <p>When {@code agentArgs} is non-{@code null} it is split on commas into tokens; each token is
     * then split on {@code =}. A two-part token sets the matching option ({@code debug},
     * {@code debugSavePath}, {@code instrumentingPackages}, {@code excludedPackages},
     * {@code jmcRuntimeJarPath}, {@code instrumentationLevel}, {@code readValues}, {@code arrayElements}), with the list options further split on {@code ;}. A single-part
     * token equal to {@code debug} enables debug mode. Any option not present keeps its default.
     *
     * @param agentArgs the raw agent argument string (may be {@code null}, in which case all defaults
     *     are kept)
     * @throws IllegalArgumentException if {@code jmcManagedStatics} is given with a value other
     *     than {@code on} or {@code off}, with an empty value or without a value; a misspelt value
     *     must not silently select the other mode
     */
    public AgentArgs(String agentArgs) {
        if (agentArgs != null) {
            String[] args = agentArgs.split(",");
            for (String untrimmed : args) {
                String arg = untrimmed.trim();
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
                String[] parts = arg.split("=");
                if (parts.length == 2) {
                    if (parts[0].equals(DEBUG_FLAG)) {
                        debug = Boolean.parseBoolean(parts[1]);
                    } else if (parts[0].equals(DEBUG_PATH_FLAG)) {
                        debugSavePath = parts[1];
                    } else if (parts[0].equals(INSTRUMENTING_PKG_FLAG)) {
                        instrumentingPackages = names(parts[1]);
                    } else if (parts[0].equals(EXCLUDED_PKG_FLAG)) {
                        // An empty name is the start of every name: it would exclude all classes.
                        excludedPackages = names(parts[1]).stream().filter(n -> !n.isEmpty()).toList();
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
        }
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
                + ", arrayElements="
                + arrayElements
                + ", managedStatics="
                + managedStatics
                + '}';
    }
}
