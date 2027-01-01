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
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Subclasses outside the agent's packages of classes inside them, checked under {@code
 * -javaagent}. With the option {@code jmcManagedStatics=on} the JVM's initialization of such a
 * subclass does not initialize the class inside. The agent refuses every check of the JVM that
 * loads such a subclass if the class inside has static state, whatever the subclass has. A class
 * inside that the JVM initializes itself does not count, but one above it does.
 *
 * <p>Each case runs {@link OutsideHeirScenarios} in a JVM of its own, because the refusal lasts
 * for the life of the JVM. A program uses the subclass for the first time and gives a number of
 * this use, times ten, plus the value that the initializer of the class inside has written. It
 * has one task, so Java gives one result, which {@link #aPlainJvmGivesTheValue} confirms.
 *
 * <p>The tests whose names begin with {@code knownLimit} assert a wrong value: what JMC gives
 * today, without a refusal, where Java gives another value. They do not say that the value is
 * wanted. When such a limit is repaired they fail, and have to be changed to Java's value or to
 * the refusal.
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
     * reads: 11. A subclass without static state gives six: 61. The class {@code Bare} has no
     * static state either: 60.
     */
    private static final String[][] REFUSED = {
        {"library-field", "11", OUTSIDE + "Heir", BASE},
        {"library-call", "11", OUTSIDE + "Heir", BASE},
        {"library-creation", "11", OUTSIDE + "Heir", BASE},
        {"library-reference", "11", OUTSIDE + "Heir", BASE},
        {"instrumented-creation", "11", OUTSIDE + "Heir", BASE},
        {"below-middle", "11", OUTSIDE + "LowHeir", BASE},
        {"below-middle-with-state", "11", OUTSIDE + "LowPlain", BASE},
        {"plain-creation", "61", OUTSIDE + "PlainHeir", BASE},
        {"plain-call", "61", OUTSIDE + "PlainHeir", BASE},
        {"eager-creation", "11", OUTSIDE + "EagerHeir", BASE},
        {"constants", "61", OUTSIDE + "ConstantHeir", BASE},
        {"middle-without-file", "61", OutsideHeirScenarios.HAND_MIDDLE, BASE},
        {"finalizer-below-base", "61", OUTSIDE + "LowFinalizerHeir", BASE},
        {"ignored-below-base", "61", OUTSIDE + "LowIgnoredHeir", BASE},
        {"bare-without-file", "60", OutsideHeirScenarios.HAND_HEIR, OutsideHeirScenarios.BARE},
    };

    /**
     * Programs that are not refused, with Java's value. The superclass has written one before
     * the subclass is used, except where it has no static state ({@code stateless-base},
     * {@code bare-with-file}).
     * In {@code finalizer-base} and {@code ignored-base} the superclass sets only its own field.
     */
    private static final String[][] SUPPORTED = {
        {"interface", "61"},
        {"enum", "61"},
        {"inside", "11"},
        {"stateless-base", "30"},
        {"bare-with-file", "60"},
        {"finalizer-base", "60"},
        {"ignored-base", "60"},
    };

    /**
     * Programs in which an outside class that extends nothing inside makes the first use of a
     * class inside by reflection or a handle, which ends in a method or constructor of the class.
     * The initializer sets the field to four and writes one: 41.
     */
    private static final String[][] BY_REFLECTION = {
        {"reflected-method", "41"},
        {"reflected-constructor", "41"},
        {"method-handle", "41"},
    };

    /**
     * Programs in which outside code makes the first use of a class inside where the agent has no
     * call, with Java's value and the wrong one that every execution gives.
     */
    private static final String[][] UNSEEN_USES = {
        {"reflected-read", "41", "0"},
        {"reflected-write", "51", "41"},
        {"getter-handle", "41", "0"},
        {"variable-handle", "41", "0"},
        {"class-by-name", "41", "40"},
        {"argument", "11", "1"},
        {"field-of-finalizer-class", "61", "60"},
        {"field-of-ignored-class", "61", "60"},
    };

    /** An outside subclass counts in a static field of its own, which starts at three. */
    private static final String[] COUNTING = {"stateless-base-changed", "40"};

    /** The initializer of an outside subclass writes one into a class inside. */
    private static final String[] WRITING = {"stateless-base-writing", "31"};

    static Stream<Arguments> refused() {
        return withStrategies(List.of(REFUSED));
    }

    static Stream<Arguments> supported() {
        return withStrategies(List.of(SUPPORTED));
    }

    static Stream<Arguments> byReflection() {
        return withStrategies(List.of(BY_REFLECTION));
    }

    static Stream<Arguments> unseenUses() {
        return withStrategies(List.of(UNSEEN_USES));
    }

    /** All but those of {@link #knownLimitACounterOutsideIsKeptWithoutTheOption}. */
    static Stream<Arguments> rightWithoutTheOption() {
        return withStrategies(programs())
                .filter(
                        row ->
                                !row.get()[1].equals(COUNTING[0])
                                        || executions((String) row.get()[0]) == 1)
                .map(row -> Arguments.of(row.get()[0], row.get()[1], row.get()[2]));
    }

    static Stream<Arguments> values() {
        return programs().stream().map(p -> Arguments.of(p[0], p[1]));
    }

    private static List<String[]> programs() {
        List<String[]> programs = new ArrayList<>(List.of(REFUSED));
        programs.addAll(List.of(SUPPORTED));
        programs.addAll(List.of(BY_REFLECTION));
        programs.addAll(List.of(UNSEEN_USES));
        programs.add(COUNTING);
        programs.add(WRITING);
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

    /** The whole message of the refusal for a class inside whose static state is known. */
    static String refusal(String heir, String base) {
        return refusal(heir, base, ", which has a static initializer or static fields");
    }

    /** The whole message of the refusal for a superclass whose class file is not read. */
    static String unread(String heir, String above) {
        return refusal(
                heir,
                above,
                ", whose class file could not be read and which may have a static initializer or"
                        + " static fields");
    }

    private static String refusal(String heir, String base, String what) {
        return "not supported: class "
                + heir
                + ", which is outside the instrumented packages, extends class "
                + base
                + what
                + "; a use of class "
                + heir
                + " by code that is not instrumented may run before class "
                + base
                + " is initialized, or without initializing it; this check and every later one in"
                + " this JVM end without a result, also if they do not use class "
                + heir
                + "; have class "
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

    /** The executions of a check that passes: trust needs one, the others use the budget. */
    private static int executions(String strategy) {
        return strategy.equals("trust") ? 1 : OutsideHeirScenarios.BUDGET;
    }

    /** The check passed after all its executions, which gave exactly these values. */
    private static void givesWrongly(
            ChildJvm.Result result, String id, String strategy, TreeSet<Integer> values) {
        fact(result, id, "pass");
        fact(result, id + "_STARTED", executions(strategy));
        fact(result, id + "_VALUES", values);
    }

    /**
     * The values of a program that adds one to the kept counter in each execution, times ten.
     *
     * @param before the executions of the JVM before the check
     * @param executions the executions of the check
     */
    private static TreeSet<Integer> counted(int before, int executions) {
        TreeSet<Integer> values = new TreeSet<>();
        for (int i = 1; i <= executions; i++) {
            values.add((3 + before + i) * 10);
        }
        return values;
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
     * <p>Every program here is correct Java. Four of them are refused although their values would
     * be right in every execution, because the rule looks at the classes and not at the uses:
     *
     * <ul>
     *   <li>{@code plain-creation} and {@code constants}: the constructor of the class inside is
     *       instrumented and initializes its class, and nothing is read before it;
     *   <li>{@code bare-without-file}: the class inside has nothing to initialize, but its class
     *       file cannot be read;
     *   <li>{@code instrumented-creation}: instrumented code makes the first use. The subclass
     *       reads its own static field, which has the same value in every execution.
     * </ul>
     *
     * <p>In the others the class inside would not be initialized, or too late. In {@code
     * middle-without-file} the message names the class in the middle: when the agent is shown the
     * subclass, it knows nothing of the one above, which the JVM loads next; the agent is then
     * shown that one, and the class above it is inside. In {@code finalizer-below-base} and {@code
     * ignored-below-base} the JVM initializes the class inside that is next above the subclass,
     * but the initializer of the class above that one is moved, and the message names this one.
     */
    @ParameterizedTest
    @MethodSource("refused")
    void aSubclassOfAClassWithStaticStateIsRefused(
            String strategy, String program, String java, String heir, String base)
            throws Exception {
        String message =
                program.equals("bare-without-file") ? unread(heir, base) : refusal(heir, base);
        ChildJvm.Result result = run(program, strategy, ON);
        fact(result, "FIRST", message);
        fact(result, "FIRST_STARTED", 1);
        fact(result, "SECOND", message);
        fact(result, "SECOND_STARTED", 1);
    }

    /**
     * Not refused, so every execution of both checks has to give Java's value.
     *
     * <p>In {@code finalizer-base} and {@code ignored-base} the JVM initializes the class inside
     * at the use of the subclass, as in Java. It does so once, and nothing changes the field.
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
     * Another value than Java's must not pass without a refusal. An instrumented method or
     * constructor initializes its class however it is called, so these programs give Java's
     * value. The other uses by reflection and handles are in {@link
     * #knownLimitAnUnseenUseByOutsideCodeGivesAWrongValue}.
     */
    @ParameterizedTest
    @MethodSource("byReflection")
    void aUseByReflectionOrAHandleGivesNoWrongValue(String strategy, String program, String java)
            throws Exception {
        ChildJvm.Result result = run(program, strategy, ON);
        if (!String.valueOf(result.get("FIRST")).startsWith("not supported: ")) {
            gives(result, "FIRST", java);
        }
    }

    /**
     * Known limit: a first use of a class inside by outside code that no call precedes. Nothing
     * refuses it, and every execution of both checks gives the wrong value.
     *
     * <ul>
     *   <li>{@code reflected-read}, {@code getter-handle} and {@code variable-handle}: 0 where
     *       Java gives 41. The access runs in the JDK, and the class file of the outside class
     *       does not name the field. The initializer has not run, so the read finds zero, and
     *       the one that the initializer writes is missing.
     *   <li>{@code reflected-write}: 41 where Java gives 51. The program sets five and then calls a
     *       static method, whose entry runs the initializer. It undoes the write.
     *   <li>{@code class-by-name}: 40 where Java gives 41. The number four is one of the program;
     *       the request to initialize the class runs in the JDK, and the one is missing.
     *   <li>{@code argument}: 1 where Java gives 11. The code is {@code new
     *       Argued(Written.get())}. Java initializes the class at the {@code new} instruction,
     *       before it evaluates the argument. Here the first call that runs the initializer is at
     *       the entry of the constructor, after the argument, which is therefore zero.
     *   <li>{@code field-of-finalizer-class} and {@code field-of-ignored-class}: 60 where Java
     *       gives 61. The JVM initializes the class that declares the field, so the six is right.
     *       But it extends one whose initializer the agent has moved. Java runs that one first;
     *       here the JVM runs the emptied one and no call follows, so the one is missing.
     * </ul>
     */
    @ParameterizedTest(name = "{0}, {1}: known limit, {3} where Java gives {2}")
    @MethodSource("unseenUses")
    void knownLimitAnUnseenUseByOutsideCodeGivesAWrongValue(
            String strategy, String program, String java, int today) throws Exception {
        ChildJvm.Result result = run(program, strategy, ON);
        TreeSet<Integer> values = new TreeSet<>(List.of(today));
        givesWrongly(result, "FIRST", strategy, values);
        givesWrongly(result, "SECOND", strategy, values);
    }

    /**
     * Known limit: static state outside the packages is not set again. The JVM initializes the
     * outside subclass once, so its counter goes on from execution to execution and from check to
     * check. Java gives 40. Here the first execution gives 40, each later one ten more: with
     * five executions in a check 40 to 80 and then 90 to 130, under trust 40 and then 50.
     */
    @ParameterizedTest(name = "{0}: known limit, 40, 50, 60, ... where Java gives 40")
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void knownLimitACounterOutsideIsKept(String strategy) throws Exception {
        ChildJvm.Result result = run(COUNTING[0], strategy, ON);
        int executions = executions(strategy);
        givesWrongly(result, "FIRST", strategy, counted(0, executions));
        givesWrongly(result, "SECOND", strategy, counted(executions, executions));
    }

    /**
     * The same limit without the option: the counter is outside the packages in both cases. The
     * first check of trust has one execution, which gives Java's value; it is a row of {@link
     * #nothingIsRefusedWithoutTheOption}.
     */
    @ParameterizedTest(name = "{0}: known limit, 40, 50, 60, ... where Java gives 40")
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void knownLimitACounterOutsideIsKeptWithoutTheOption(String strategy) throws Exception {
        ChildJvm.Result result = run(COUNTING[0], strategy, "");
        givesWrongly(result, "FIRST", strategy, counted(0, executions(strategy)));
    }

    /**
     * Known limit: the JVM runs the initializer of an outside class once, but the class inside
     * that it writes to is set again in every execution. Java gives 31. Here only the first
     * execution of the JVM gives 31, and each later one gives 30: the write is missing.
     */
    @ParameterizedTest(name = "{0}: known limit, 30 after the first execution, Java gives 31")
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void knownLimitAnOutsideInitializerWritesOnlyOnce(String strategy) throws Exception {
        ChildJvm.Result result = run(WRITING[0], strategy, ON);
        TreeSet<Integer> first = new TreeSet<>(List.of(31));
        if (executions(strategy) > 1) {
            first.add(30);
        }
        givesWrongly(result, "FIRST", strategy, first);
        givesWrongly(result, "SECOND", strategy, new TreeSet<>(List.of(30)));
    }

    /** Without the option the JVM initializes every class itself and nothing is refused. */
    @ParameterizedTest
    @MethodSource("rightWithoutTheOption")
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
        gives(result, "FIRST", "11");
        fact(result, "SECOND", refusal(OUTSIDE + "Heir", BASE));
        fact(result, "THIRD", refusal(OUTSIDE + "Heir", BASE));
        fact(result, "THIRD_STARTED", 1);
    }

    /** The decision on class files alone; no class is loaded, and none is changed. */
    @ParameterizedTest
    @CsvSource({
        "NO_MEMBER, true",
        "INSTANCE_FIELD, true",
        "CONSTANT_INT, true",
        "PLAIN_FIELD, true",
        "CLINIT_ONLY, true",
        "INTERFACE, false",
        "ENUM, false",
        "BASE_NO_MEMBER, false",
        "BASE_INSTANCE_FIELD, false",
        "BASE_CONSTANT_INT, false",
        "BASE_CONSTANT_STRING, false",
        "BASE_FINAL_INT, true",
        "BASE_FINAL_OBJECT, true",
        "BASE_PLAIN_FIELD, true",
        "BASE_CONSTANT_NOT_FINAL, true",
        "BASE_CONSTANT_THEN_PLAIN, true",
        "BASE_FINALIZER, false",
        "BASE_IGNORED, false",
        "BASE_PUBLIC_FINALIZER, true",
        "FINALIZER_BETWEEN, true",
        "IGNORED_BETWEEN, true",
        "CHAIN_AT_LIMIT, false",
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

    /** What is not read could have static state: a class file, and the end of a long chain. */
    @Test
    void aSuperclassThatIsNotReadIsRefused() throws Exception {
        String heir = OutsideHeirScenarios.HAND_HEIR;
        ChildJvm.Result result = decisions();
        fact(result, "BASE_WITHOUT_FILE", unread(heir, OutsideHeirScenarios.BARE));
        fact(result, "BASE_WITHOUT_FILE_SAME", true);
        String last = OutsideHeirScenarios.CHAIN + (OutsideHeirScenarios.LIMIT + 1);
        fact(result, "CHAIN_ABOVE_LIMIT", unread(heir, last));
        fact(result, "CHAIN_ABOVE_LIMIT_SAME", true);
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
