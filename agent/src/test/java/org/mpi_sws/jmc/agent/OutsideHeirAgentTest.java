package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * Subclasses outside the agent's packages of classes inside them, checked under {@code
 * -javaagent}. With the option {@code jmcManagedStatics=on} the JVM's initialization of such a
 * subclass does not initialize the class inside. The agent refuses every check of the JVM if the
 * subclass has static state of its own and a class inside above it has static state as well.
 *
 * <p>Each case runs {@link OutsideHeirScenarios} in a JVM of its own, because the refusal lasts
 * for the life of the JVM. A program uses the subclass for the first time and gives a number of
 * this use, times ten, plus the value that the initializer of the class inside has written. It
 * has one task, so Java gives one result, which {@link #aPlainJvmGivesTheValue} confirms.
 */
class OutsideHeirAgentTest {

    /** Time after which a child is killed, in seconds. */
    private static final long BOUND = 120;

    private static final String OUTSIDE = "org.mpi_sws.jmcoutside.heirs.";
    private static final String BASE = "org.mpi_sws.jmcagentfixtures.heirs.Base";
    private static final String ON = ",jmcManagedStatics=on";
    private static final String[] STRATEGIES = {"random", "pct", "fair-pct", "trust"};

    /**
     * Programs that are refused: name, Java's value, the subclass and the class inside. The
     * superclass is initialized first and writes one, which the initializer of the subclass
     * reads: 11. The class without a file has no static state, and the method gives six: 60.
     */
    private static final String[][] REFUSED = {
        {"library-field", "11", OUTSIDE + "Heir", BASE},
        {"library-call", "11", OUTSIDE + "Heir", BASE},
        {"library-creation", "11", OUTSIDE + "Heir", BASE},
        {"library-reference", "11", OUTSIDE + "Heir", BASE},
        {"instrumented-creation", "11", OUTSIDE + "Heir", BASE},
        {"below-middle", "11", OUTSIDE + "LowHeir", BASE},
        {"below-middle-with-state", "11", OUTSIDE + "MiddleHeir", BASE},
        {
            "bare-without-file",
            "60",
            OutsideHeirScenarios.HAND_HEIR,
            OutsideHeirScenarios.BARE
        },
    };

    /**
     * Programs that are not refused, with Java's value. The superclass has written one before
     * the subclass is used, except where it has no static state ({@code stateless-base} and the
     * two after it, {@code bare-with-file}); in one of these the subclass writes the one itself.
     */
    private static final String[][] SUPPORTED = {
        {"plain-creation", "61"},
        {"plain-call", "61"},
        {"eager-creation", "11"},
        {"constants", "61"},
        {"interface", "61"},
        {"enum", "61"},
        {"inside", "11"},
        {"stateless-base", "30"},
        {"stateless-base-changed", "40"},
        {"stateless-base-writing", "31"},
        {"bare-with-file", "60"},
    };

    /** The agent cannot see that a class inside is above the subclass. */
    private static final String[] HIDDEN = {"middle-without-file", "61"};

    static Stream<Arguments> refused() {
        return withStrategies(List.of(REFUSED));
    }

    static Stream<Arguments> supported() {
        return withStrategies(List.of(SUPPORTED));
    }

    static Stream<Arguments> all() {
        return withStrategies(programs());
    }

    static Stream<Arguments> values() {
        return programs().stream().map(p -> Arguments.of(p[0], p[1]));
    }

    private static List<String[]> programs() {
        List<String[]> programs = new ArrayList<>(List.of(REFUSED));
        programs.addAll(List.of(SUPPORTED));
        programs.add(HIDDEN);
        return programs;
    }

    /** Every program with every strategy; the strategy comes first. */
    private static Stream<Arguments> withStrategies(List<String[]> programs) {
        return programs.stream()
                .flatMap(
                        program ->
                                Stream.of(STRATEGIES)
                                        .map(
                                                strategy -> {
                                                    List<Object> row = new ArrayList<>();
                                                    row.add(strategy);
                                                    Collections.addAll(row, (Object[]) program);
                                                    return Arguments.of(row.toArray());
                                                }));
    }

    /** The whole message of the refusal. */
    private static String refusal(String heir, String base) {
        return "not supported: class "
                + heir
                + ", which is outside the instrumented packages, extends class "
                + base
                + " and has a static initializer or static fields of its own; a use of it by code"
                + " that is not instrumented would not initialize class "
                + base
                + ", and its own static fields are initialized once, not in every execution; no"
                + " check in this JVM gives a result; have class "
                + heir
                + " instrumented too (instrumentingPackages, and not in excludedPackages)";
    }

    private static ChildJvm.Result child(List<String> options, String... args) throws Exception {
        ChildJvm.Result result =
                ChildJvm.run(
                        options,
                        Collections.emptyList(),
                        OutsideHeirScenarios.class.getName(),
                        List.of(args),
                        BOUND);
        assertFalse(result.timedOut, result.describe());
        assertEquals("1", result.get("DONE"), result.describe());
        assertEquals(0, result.exitCode, result.describe());
        return result;
    }

    private static ChildJvm.Result run(String scenario, String strategy, String option)
            throws Exception {
        File jar = new File("build/libs/agent.jar").getCanonicalFile();
        assertTrue(jar.isFile(), "agent jar missing: " + jar);
        String agent =
                "-javaagent:"
                        + jar
                        + "="
                        + ManagedStaticsSupport.SCOPE
                        + ",jmcRuntimeJarPath="
                        + jar
                        + option;
        ChildJvm.Result result = child(List.of(agent), scenario, strategy);
        fact(result, "MODE", option.equals(ON) ? "on" : "off");
        return result;
    }

    private static void fact(ChildJvm.Result result, String key, Object want) {
        assertEquals(String.valueOf(want), result.get(key), key + ": " + result.describe());
    }

    /** The check passed and every execution gave Java's value. */
    private static void gives(ChildJvm.Result result, String id, String java) {
        fact(result, id, "pass");
        fact(result, id + "_VALUES", "[" + java + "]");
    }

    @ParameterizedTest
    @MethodSource("values")
    void aPlainJvmGivesTheValue(String program, String java) throws Exception {
        ChildJvm.Result result =
                child(Collections.emptyList(), program, OutsideHeirScenarios.JAVA);
        fact(result, "JAVA", java);
    }

    /**
     * Refused after the execution that loads the subclass, and in the next check of the JVM.
     *
     * <p>Every program here is correct Java. In {@code instrumented-creation} instrumented code
     * makes the first use, which initializes the class inside as Java does, and in {@code
     * bare-without-file} that class has nothing to initialize: these two are refused although
     * nothing would go wrong in the first execution. The rule looks at the classes and not at the
     * uses. In {@code below-middle-with-state} the class in the middle is the one with state.
     */
    @ParameterizedTest
    @MethodSource("refused")
    void aSubclassWithStaticStateIsRefused(
            String strategy, String program, String java, String heir, String base)
            throws Exception {
        ChildJvm.Result result = run(program, strategy, ON);
        fact(result, "FIRST", refusal(heir, base));
        fact(result, "FIRST_STARTED", 1);
        fact(result, "SECOND", refusal(heir, base));
        fact(result, "SECOND_STARTED", 1);
    }

    /**
     * Not refused, so every execution of both checks has to give Java's value.
     *
     * <p>In {@code plain-call} and {@code eager-creation} the subclass has no static state, but
     * its use initializes the class inside in Java: a static method of the subclass, or a
     * constructor that reads before it calls the one above. In {@code stateless-base-changed} and
     * {@code stateless-base-writing} the class inside has nothing to initialize, but the
     * initializer of the subclass has work to do in every execution: to set its own counter, or a
     * field of another class inside.
     */
    @ParameterizedTest
    @MethodSource("supported")
    void aProgramThatIsNotRefusedGivesTheValueOfJava(String strategy, String program, String java)
            throws Exception {
        ChildJvm.Result result = run(program, strategy, ON);
        gives(result, "FIRST", java);
        gives(result, "SECOND", java);
    }

    /**
     * The loader gives no class file of the outside class in the middle, so the agent does not
     * learn what is above it. Another value than Java's must not pass without a refusal.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aHiddenClassInTheMiddleGivesNoWrongValue(String strategy) throws Exception {
        ChildJvm.Result result = run(HIDDEN[0], strategy, ON);
        if (!result.get("FIRST").startsWith("not supported: ")) {
            gives(result, "FIRST", HIDDEN[1]);
        }
    }

    /** Without the option the JVM initializes every class itself and nothing is refused. */
    @ParameterizedTest
    @MethodSource("all")
    void nothingIsRefusedWithoutTheOption(String strategy, String program, String java)
            throws Exception {
        gives(run(program, strategy, ""), "FIRST", java);
    }

    /** The JVM loads the subclass before the check; the program does not use it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aSubclassThatIsOnlyLoadedRefusesTheCheck(String strategy) throws Exception {
        ChildJvm.Result result = run("loaded-first", strategy, ON);
        fact(result, "FIRST", refusal(OUTSIDE + "Heir", BASE));
        fact(result, "FIRST_STARTED", 1);
    }

    /**
     * The first and the third check have the same program, which does not use the subclass. The
     * first one has its result before the second one loads the subclass; the third is refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLaterCheckIsRefusedAndAnEarlierOneIsNot(String strategy) throws Exception {
        ChildJvm.Result result = run("checks-before-and-after", strategy, ON);
        gives(result, "FIRST", "61");
        fact(result, "SECOND", refusal(OUTSIDE + "Heir", BASE));
        fact(result, "THIRD", refusal(OUTSIDE + "Heir", BASE));
        fact(result, "THIRD_STARTED", 1);
    }

    /** The decision on class files alone; no class is loaded, and none is changed. */
    @ParameterizedTest
    @CsvSource({
        "CLINIT_ONLY, true",
        "PLAIN_FIELD, true",
        "FINAL_OBJECT, true",
        "FINAL_INT, true",
        "CONSTANT_NOT_FINAL, true",
        "CONSTANT_THEN_PLAIN, true",
        "CONSTANT_INT, false",
        "CONSTANT_STRING, false",
        "INSTANCE_FIELD, false",
        "NO_MEMBER, false",
        "INTERFACE, false",
        "ENUM, false",
        "BASE_NO_MEMBER, false",
        "BASE_CONSTANT, false",
        "BASE_FINAL_OBJECT, true",
        "BASE_PLAIN_FIELD, true",
        "BASE_WITHOUT_FILE, true",
        "INSIDE_BETWEEN, true",
        "OUTSIDE_BETWEEN, true",
        "OFF, false",
        "TEST_TOOL, false",
    })
    void theClassFilesDecide(String key, boolean refused) throws Exception {
        ChildJvm.Result result = decisions();
        String want = refusal(OutsideHeirScenarios.HAND_HEIR, OutsideHeirScenarios.BARE);
        fact(result, key, refused ? want : null);
        fact(result, key + "_SAME", true);
    }

    /** A class inside the packages that the options exclude is outside. */
    @Test
    void anExcludedSubclassIsRefused() throws Exception {
        String excluded = "org.mpi_sws.jmcagentfixtures.hand.Excluded";
        fact(decisions(), "EXCLUDED", refusal(excluded, OutsideHeirScenarios.BARE));
        fact(decisions(), "EXCLUDED_SAME", true);
    }

    private static ChildJvm.Result decided;

    /** One JVM without an agent decides all of them. */
    private static synchronized ChildJvm.Result decisions() throws Exception {
        if (decided == null) {
            decided = child(Collections.emptyList(), "decide");
        }
        return decided;
    }
}
