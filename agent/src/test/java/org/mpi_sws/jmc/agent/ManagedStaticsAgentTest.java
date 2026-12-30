package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/**
 * Reserved member names, class metadata, and the agent option, through the real transformer and
 * through {@code -javaagent}. Each case runs {@link ManagedStaticsScenarios} in a JVM of its own.
 */
class ManagedStaticsAgentTest {

    /** Time after which a child is killed. */
    private static final long BOUND = 120;

    /** Binary-name prefix of the javac fixtures. */
    private static final String FX = "org.mpi_sws.jmcagentfixtures.statics.";

    /** Binary-name prefix of the hand-built fixtures. */
    private static final String HAND = "org.mpi_sws.jmcagentfixtures.hand.";

    /**
     * Runs a scenario that must finish.
     *
     * @param scenario the name
     * @param options JVM options
     * @return the result
     * @throws Exception if the child cannot run
     */
    private static ChildJvm.Result run(String scenario, List<String> options) throws Exception {
        return run(scenario, options, BOUND);
    }

    /**
     * Runs a scenario in a child JVM with a bound of its own and checks that it finished.
     *
     * @param scenario the scenario
     * @param options JVM options
     * @param bound the bound in seconds
     * @return the result
     * @throws Exception if the child cannot run
     */
    private static ChildJvm.Result run(String scenario, List<String> options, long bound) throws Exception {
        ChildJvm.Result r = ChildJvm.run(options, Collections.emptyList(), ManagedStaticsScenarios.class.getName(),
                Collections.singletonList(scenario), bound);
        assertFalse(r.timedOut, r.describe());
        assertEquals(null, r.get("UNCAUGHT"), r.describe());
        assertEquals("1", r.get("DONE"), r.describe());
        assertEquals(0, r.exitCode, r.describe());
        return r;
    }

    /**
     * Asserts a fact.
     *
     * @param r the result
     * @param key the key
     * @param want the value
     */
    private static void fact(ChildJvm.Result r, String key, Object want) {
        assertEquals(String.valueOf(want), r.get(key), key + ": " + r.describe());
    }

    /** Ids of the reserved fixtures, and the name and descriptor the transformer must name. */
    private static final String[][] RESERVED = {
        {"RES0", "$jmc$staticReset()V"}, {"RES1", "$jmc$staticInitBody()V"},
        {"RES9", "$jmc$staticInitBody(I)I"}, {"RES10", "$jmc$staticReset$0()V"},
        {"RES11", "$jmc$staticReset$x(I)V"}, {"RESSYNC", "m$unsynchronized()V"},
        {"RES7", "foo$unsynchronized()V"}, {"RES12", "$jmc$staticResetX()V"},
        {"RESGET", "get$unsynchronized()I"}, {"RESANY", "$jmc$anything()V"},
    };

    /**
     * Ids of the fixtures that declare a method which the instrumentation adds to the same class
     * under the same name and descriptor, and that method. The last two are subclasses of {@code
     * Thread} whose {@code run()} is renamed: a direct one, and one that extends another class of
     * the program which extends {@code Thread}.
     */
    private static final String[][] CLASHING = {
        {"RES2", "jmcHashCode()I"}, {"RES3", "jmcEquals(Ljava/lang/Object;)Z"},
        {"RES4", "jmcToString()Ljava/lang/String;"}, {"RESRUN", "run1()V"},
        {"RESRUN2", "run1()V"},
    };

    /** What the transformer throws for a feature it does not support. */
    private static final String UNSUPPORTED =
            "org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException";

    /** What the transformer throws for any other failure. */
    private static final String FAILED = "java.lang.instrument.IllegalClassFormatException";

    /**
     * What a call of a method of an accepted fixture gives: the class loads and verifies, and as
     * it has an initializer body, the call is refused outside a check.
     *
     * @param id the id
     * @return the fact
     */
    private static String refusedCall(String id) {
        return UNSUPPORTED + ": not supported: class " + bin(id)
                + " has a static initializer and is used outside a check";
    }

    /**
     * Checks that a transformation failed with an exception naming the class and its cause, and
     * that the class recorded as not instrumented is the first one that failed.
     *
     * @param problems the list
     * @param r the result
     * @param id the prefix of the facts
     * @param simple the simple name of the class
     * @param first the simple name of the first class that failed in this JVM
     * @param causes parts of the text that name the cause
     */
    private static void checkFailed(List<String> problems, ChildJvm.Result r, String id,
            String simple, String first, String... causes) {
        check(problems, r, id + "_THREW", FAILED);
        check(problems, r, id + "_RECORDED", HAND + first);
        String message = String.valueOf(r.get(id + "_MESSAGE"));
        if (!message.startsWith("Error instrumenting class: " + HAND + simple + " Error: ")) {
            problems.add(id + "_MESSAGE does not name the class: " + message);
        }
        for (String cause : causes) {
            if (!message.contains(cause)) {
                problems.add(id + "_MESSAGE does not contain " + cause + ": " + message);
            }
        }
    }

    /**
     * Ids of the accepted fixtures. {@code OKRUN} declares {@code run()V} and {@code run1()V} and
     * extends a class of the program that does not extend {@code Thread}. {@code OKJMCRUN}
     * declares both and names {@code JmcThread} itself as its superclass. The last three declare
     * {@code run1()V} outside a subclass of {@code Thread}, {@code jmcFinalize()V} and {@code
     * jmcHashCode(I)V}.
     */
    private static final String[] ACCEPTED = {
        "OK0", "OK1", "OK2", "FIELD0", "OKRUN", "OKJMCRUN", "RES5", "RES6", "RES8"
    };

    /**
     * Binary name of a reserved-name fixture.
     *
     * @param id the id
     * @return its binary name
     */
    private static String bin(String id) {
        return HAND + (id.equals("RESSYNC") ? "NamedSyncCollision" : id.equals("FIELD0") ? "NamedField" : "Named" + id);
    }

    /**
     * With the option on, a class declaring a method whose name starts with {@code $jmc$} or ends
     * with {@code $unsynchronized} — static or not, with any descriptor, with or without a {@code
     * synchronized} method beside it — is not instrumented: the transformer throws an exception
     * naming the method, and the first such class is recorded as not instrumented. Look-alike
     * names, fields with reserved names, and names that the instrumentation adds in every mode are
     * accepted where nothing clashes.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void reservedNamesRejectedWithOptionOn() throws Exception {
        ChildJvm.Result r = run("reserved-on", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        for (String[] reserved : RESERVED) {
            check(problems, r, reserved[0] + "_THREW", UNSUPPORTED);
            check(problems, r, reserved[0] + "_MESSAGE", "Unsupported member: the method name "
                    + reserved[1] + " is reserved for JMC's generated methods");
            check(problems, r, reserved[0] + "_RECORDED", bin(RESERVED[0][0]));
        }
        for (String id : ACCEPTED) {
            check(problems, r, id + "_THREW", "false");
            check(problems, r, id + "_SAME", "false");
            check(problems, r, id + "_HAS_RESET", "true");
            check(problems, r, id + "_CALL", refusedCall(id));
        }
        check(problems, r, "NOT_INSTRUMENTED", bin(RESERVED[0][0]));
        assertEquals(Collections.emptyList(), problems);
    }

    /**
     * With the option on, a class declaring a method that the instrumentation adds to it with the
     * same name and descriptor is refused with a message naming the method. Otherwise the class
     * file has the method twice and the JVM refuses to load it.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void clashWithAnAddedMethodIsRejectedWithOptionOn() throws Exception {
        ChildJvm.Result r = run("reserved-on", Collections.emptyList());
        List<String> problems = new ArrayList<>();
        for (String[] clash : CLASHING) {
            check(problems, r, clash[0] + "_THREW", UNSUPPORTED);
            check(problems, r, clash[0] + "_MESSAGE", "Unsupported member: the method name "
                    + clash[1] + " is reserved for JMC's generated methods");
            if (r.get(clash[0] + "_CALL") != null) {
                problems.add(clash[0] + "_CALL=" + r.get(clash[0] + "_CALL"));
            }
        }
        assertEquals(Collections.emptyList(), problems);
    }

    /**
     * With the option on, a class that declares {@code run()} and {@code run1()} and whose
     * superclass is a class of the program that is no thread keeps both, each of them once.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void run1OfAClassThatIsNoThreadIsKeptWithOptionOn() throws Exception {
        assertKeepsRunAndRun1("OKRUN");
    }

    /**
     * With the option on, a class that names {@code JmcThread} itself as its superclass and
     * declares {@code run()} and {@code run1()} keeps both, each of them once: both override a
     * method of {@code JmcThread}, and the body of {@code run()} is not moved.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void run1OfASubclassOfJmcThreadIsKeptWithOptionOn() throws Exception {
        assertKeepsRunAndRun1("OKJMCRUN");
    }

    /**
     * Asserts that a fixture is instrumented with the option on and has {@code run()} and {@code
     * run1()} once each.
     *
     * @param id the id
     * @throws Exception if the child cannot run
     */
    private static void assertKeepsRunAndRun1(String id) throws Exception {
        ChildJvm.Result r = run("reserved-on", Collections.emptyList());
        fact(r, id + "_THREW", "false");
        String printed = String.valueOf(r.get(id + "_METHODS"));
        List<String> methods =
                Arrays.asList(printed.replace("[", "").replace("]", "").split(", "));
        assertEquals(1, Collections.frequency(methods, "run()V"), printed);
        assertEquals(1, Collections.frequency(methods, "run1()V"), printed);
    }

    /**
     * Records a mismatching fact.
     *
     * @param problems the list
     * @param r the result
     * @param key the key
     * @param want the value
     */
    private static void check(List<String> problems, ChildJvm.Result r, String key, String want) {
        if (!want.equals(r.get(key))) {
            problems.add(key + "=" + r.get(key) + " (want " + want + ")");
        }
    }

    /**
     * With the option off, the same classes are instrumented and keep the method.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void reservedNamesAcceptedWithOptionOff() throws Exception {
        ChildJvm.Result r = run("reserved-off", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        fact(r, "EMPTY", true);
        // Calls are not judged here: the legacy <clinit> calls the runtime, which this JVM never set up.
        List<String[]> named = new ArrayList<>(Arrays.asList(RESERVED));
        named.addAll(Arrays.asList(CLASHING));
        for (String[] x : named) {
            fact(r, x[0] + "_THREW", "false");
            fact(r, x[0] + "_NULL", "false");
            fact(r, x[0] + "_SAME", "false");
            String methods = String.valueOf(r.get(x[0] + "_METHODS"));
            assertTrue(methods.contains(x[1]), x[0] + " keeps " + x[1] + ": " + methods);
            // only the first fixture declares a method of that name itself
            fact(r, x[0] + "_HAS_RESET", String.valueOf(x[0].equals(RESERVED[0][0])));
        }
        for (String id : ACCEPTED) {
            fact(r, id + "_THREW", "false");
            fact(r, id + "_HAS_RESET", "false");
        }
    }

    /**
     * In managed outputs, the relocated write of {@code A}'s static final through {@code B.x}
     * (version 61: in {@code $jmc$staticInitBody}; version 52: in {@code set()}) is legal: the
     * {@code putstatic} executes in a check and assigns {@code A.x}, and nothing is thrown.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void subclassQualifiedWriteExecutesInTheRelocatedBody() throws Exception {
        ChildJvm.Result r = run("f1-exec", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        String[][] want = {{"A61", "0", "5"}, {"CV61", "1", "7"}, {"CV52", "1", "9"}};
        for (String[] w : want) {
            check(problems, r, w[0] + "_FINAL", "false");
            check(problems, r, w[0] + "_BEFORE", w[1]);
            check(problems, r, w[0] + "_X", w[2]);
            check(problems, r, w[0] + "_CAUSE", "none");
        }
        check(problems, r, "EMPTY", "true");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * A class with 30,000 resettable statics is valid and loads in a plain JVM, but its managed
     * output exceeds the constant pool (the reset needs a field reference per field): with the option
     * on the transformer throws an exception naming that cause and records the class, with the
     * option off it does neither.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void constantPoolOverflowIsRejectedWithItsCause() throws Exception {
        ChildJvm.Result r = run("pool-limit", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        check(problems, r, "PLAIN_LOADED", "30000");
        check(problems, r, "OFF_THREW", "false");
        check(problems, r, "OFF_RECORDED", "null");
        checkFailed(problems, r, "ON", "Many30000", "Many30000", "ClassTooLargeException");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * The method-count boundary through the transformer, option on. The instrumentation adds
     * {@code jmcHashCode}, {@code jmcToString}, {@code jmcEquals} and the reset (and, above 8,000
     * resettable statics, one reset part per 8,000). At the last fitting size the output has exactly
     * 65,535 methods, nothing is recorded, and it loads; for one method more the transformer throws
     * an exception naming the cause and records the class. Shape P: one resettable static, first
     * method with access flags 0; shape C: 8,001 resettable statics, reset in two parts.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void methodCountBoundaryIsExactAndOverflowIsRejected() throws Exception {
        ChildJvm.Result r = run("member-limit", Collections.emptyList(), 600);
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        String[][] fitting = {{"FITP", "65531"}, {"FITC", "65529"}};
        for (String[] w : fitting) {
            check(problems, r, w[0] + "_PLAIN", w[1]);
            check(problems, r, w[0] + "_THREW", "false");
            check(problems, r, w[0] + "_NULL", "false");
            check(problems, r, w[0] + "_RECORDED", "null");
            check(problems, r, w[0] + "_METHODS", "65535");
            check(problems, r, w[0] + "_LOAD", "ok 65535");
        }
        check(problems, r, "OVERP_PLAIN", "65532");
        checkFailed(problems, r, "OVERP", "WideP65532", "WideP65532",
                "TooManyMembersException", "would have 65536 methods");
        check(problems, r, "OVERC_PLAIN", "65530");
        checkFailed(problems, r, "OVERC", "WideC65530", "WideP65532",
                "TooManyMembersException", "would have 65536 methods");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * An initializer of 54,001 bytes (9,000 writes of non-final statics) is valid, but its
     * instrumented copy, the relocated body, exceeds the code limit of a method: with the option on
     * the transformer throws an exception naming the cause and the body, and records the class.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void relocatedInitializerOverCodeLimitIsRejected() throws Exception {
        ChildJvm.Result r = run("code-limit", Collections.emptyList(), 600);
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        check(problems, r, "PLAIN_G0", "1000");
        checkFailed(problems, r, "ON", "LongInit", "LongInit",
                "MethodTooLargeException", StaticsAsm.BODY);
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * A method that reads a non-final static at operand-stack depth 65,532 (valid: its
     * {@code max_stack} is 65,533): the read event needs four more operands than a method may have.
     * With the option on the transformer must either throw and record the class, or return a class
     * that loads.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void readEventBeyondOperandStackLimitIsRejectedOrValid() throws Exception {
        ChildJvm.Result r = run("stack-limit", Collections.emptyList(), 600);
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        check(problems, r, "PLAIN_METHODS", "1");
        if ("false".equals(r.get("ON_THREW"))) {
            check(problems, r, "ON_RECORDED", "null");
            if (!String.valueOf(r.get("ON_LOAD")).startsWith("ok ")) {
                problems.add("the instrumented class does not load: " + r.get("ON_LOAD"));
            }
        } else {
            checkFailed(problems, r, "ON", "DeepStack", "DeepStack");
        }
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * An object whose constructor arguments contain a branch, a second such object, a call that
     * throws, or a call of a static method of a managed class; also in a loop and in a {@code
     * try}. An enum, a class with a finalizer, an ignored class and a class instrumented in full
     * find in each of three executions what Java gives, see {@link NewObjectSources#RESULT}: the
     * class of the object is initialized before the argument is evaluated and before the
     * constructor reads its static field. Sources compiled with {@code -g} (facts {@code _0}) and
     * {@code -g:none} ({@code _1}).
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void newWithABranchInTheArgumentsGivesTheJavaResult() throws Exception {
        ChildJvm.Result r = run("new-objects", Collections.emptyList());
        String want = String.valueOf(Collections.nCopies(3, NewObjectSources.RESULT));
        List<String> problems = new ArrayList<>();
        for (String user : Arrays.asList("OFENUM", "OFFINALIZER", "OFIGNORED", "OFINSTRUMENTED")) {
            check(problems, r, user + "_0", want);
            check(problems, r, user + "_1", want);
        }
        check(problems, r, "EMPTY", "true");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * Pins a known, accepted divergence: a static final (version 61) written by {@code <clinit>}
     * and by another method. In a plain JVM the other method's write throws {@code
     * IllegalAccessError}; in the managed output the field is de-finalized (it is written by {@code
     * <clinit>}), so the write executes. A program whose plain execution fails to link is outside the
     * contract.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void finalWrittenByInitializerAndElsewhereDivergesFromPlainJvm() throws Exception {
        ChildJvm.Result r = run("both-writes", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        check(problems, r, "PLAIN_CAUSE", "java.lang.IllegalAccessError");
        check(problems, r, "PLAIN_K", "1");
        check(problems, r, "MANAGED_FINAL", "false");
        check(problems, r, "MANAGED_BEFORE", "0");
        check(problems, r, "MANAGED_K", "2");
        check(problems, r, "MANAGED_CAUSE", "none");
        check(problems, r, "EMPTY", "true");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * At {@code SYNC_POINTS_ONLY}, option off and on, a direct subclass of {@code
     * ThreadPoolExecutor} is instrumented and not recorded; its constructor refuses the call of
     * the superclass's constructor, which JMC does not model.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void threadPoolSubclassRejectedAtSyncPointsOnly() throws Exception {
        ChildJvm.Result r = run("tpe-sync", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            check(problems, r, "T" + i + "_THREW", "false");
            check(problems, r, "T" + i + "_NULL", "false");
            check(problems, r, "T" + i + "_SAME", "false");
            check(problems, r, "T" + i + "_REFUSES", "true");
        }
        check(problems, r, "EMPTY", "true");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * A defining loader that the transformer recorded is collectable once nothing else holds it
     * (bounded: 200 rounds of {@code System.gc()} and 20 ms), and its entry leaves the map when the
     * next record drains the queue; a reachable loader and the bootstrap key keep their records.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void metadataDoesNotRetainLoaders() throws Exception {
        ChildJvm.Result r = run("weak", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        check(problems, r, "VICTIM_RECORDED", "true");
        check(problems, r, "KEYS_BEFORE", "3");
        check(problems, r, "COLLECTED", "true");
        check(problems, r, "CLEARED_BEFORE_DRAIN", "1");
        check(problems, r, "CLEARED_AFTER_DRAIN", "0");
        check(problems, r, "KEYS_AFTER", "3");
        check(problems, r, "LIVE_PRESENT", "true");
        check(problems, r, "BOOT_PRESENT", "true");
        check(problems, r, "TRIGGER_PRESENT", "true");
        check(problems, r, "EMPTY", "true");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * Keys of fields.
     *
     * @param nameDesc alternating names and descriptors
     * @return the keys, sorted
     */
    private static String keys(String... nameDesc) {
        TreeSet<String> s = new TreeSet<>();
        for (int i = 0; i < nameDesc.length; i += 2) {
            s.add(JmcClassMetadata.key(nameDesc[i], nameDesc[i + 1]));
        }
        return s.toString();
    }

    /**
     * Metadata recorded by the transformer, option on: from the received bytes (members in order,
     * original finals), the emitted finals, changed members, helper flags, per loader; a loader
     * whose identity methods throw is never asked; an enum and a class with a finalizer, which get
     * no instrumentation but the calls that initialize classes, out-of-scope classes and the
     * option off record nothing; a redefinition keeps a consistent record.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void metadataRecordedFromReceivedBytes() throws Exception {
        ChildJvm.Result r = run("metadata", Collections.emptyList());
        System.out.println("CHILD_FACTS " + new java.util.TreeMap<>(r.facts));
        List<String> problems = new ArrayList<>();
        check(problems, r, "ALL_PRESENT", "true");
        check(problems, r, "ALL_NAME", FX + "AllCategories");
        check(problems, r, "ALL_EXPECT_MEMBERS", "true");
        check(problems, r, "ALL_ORIG_FINALS", r.get("ALL_EXPECT_FINALS"));
        check(problems, r, "ALL_EMITTED_FINALS", keys("CONST", "I", "SCONST", "Ljava/lang/String;", "$assertionsDisabled", "Z"));
        check(problems, r, "ALL_HAS_CHANGED", "false");
        check(problems, r, "ALL_CLINIT_CHANGED", "false");
        check(problems, r, "ALL_DECLARES_RESET", "true");
        check(problems, r, "ALL_DECLARES_BODY", "true");
        check(problems, r, "ALL_L2_PRESENT", "false");

        check(problems, r, "WORKER_PRESENT", "true");
        check(problems, r, "WORKER_ORIG_FINALS", r.get("WORKER_EXPECT_FINALS"));
        check(problems, r, "WORKER_CHANGED", "[M run()V]");
        check(problems, r, "WORKER_DECLARES_RESET", "true");
        check(problems, r, "WORKER_DECLARES_BODY", "true");

        check(problems, r, "RETYPED_PRESENT", "true");
        check(problems, r, "RETYPED_EMITTED_FINALS", "[]");
        check(problems, r, "RETYPED_ORIG_FINALS", r.get("RETYPED_EXPECT_FINALS"));
        String changed = String.valueOf(r.get("RETYPED_CHANGED"));
        for (String c : Arrays.asList("F LOCKLjava/util/concurrent/locks/ReentrantLock;",
                "F COUNTLjava/util/concurrent/atomic/AtomicInteger;", "F TLjava/lang/Thread;",
                "M lock()Ljava/util/concurrent/locks/ReentrantLock;")) {
            if (!changed.contains(c)) {
                problems.add("RETYPED_CHANGED lacks " + c + ": " + changed);
            }
        }

        check(problems, r, "CONSTANTSONLY_PRESENT", "true");
        check(problems, r, "CONSTANTSONLY_DECLARES_RESET", "false");
        check(problems, r, "CONSTANTSONLY_DECLARES_BODY", "false");
        check(problems, r, "CONSTANTSONLY_EMITTED_FINALS", keys("A", "I", "B", "Ljava/lang/String;", "L", "J", "D", "D"));

        check(problems, r, "O_INNER_PRESENT", "true");
        check(problems, r, "O_INNER_NAME", FX + "Outer$Inner");
        check(problems, r, "O_INNER_EMITTED_FINALS", keys("$assertionsDisabled", "Z"));
        check(problems, r, "O_INNER_DECLARES_RESET", "true");
        check(problems, r, "O_INNER_DECLARES_BODY", "true");

        check(problems, r, "RESETONLY_DECLARES_RESET", "true");
        check(problems, r, "RESETONLY_DECLARES_BODY", "false");

        check(problems, r, "HOSTILE_THREW", "false");
        check(problems, r, "HOSTILE_PRESENT", "true");
        check(problems, r, "HOSTILE_LOOKUP_THREW", "false");
        check(problems, r, "HOSTILE_CALLS_TRANSFORM", "0");
        check(problems, r, "HOSTILE_CALLS", "0");

        check(problems, r, "UNCHANGED_COLOR_PRESENT", "false");
        check(problems, r, "UNCHANGED_WITHFINALIZER_PRESENT", "false");
        check(problems, r, "OUTSIDE_SAME", "true");
        check(problems, r, "OUTSIDE_PRESENT", "false");
        check(problems, r, "OFF_PRESENT", "false");

        check(problems, r, "REDEF_THREW", "false");
        check(problems, r, "REDEF_PRESENT", "true");
        check(problems, r, "REDEF_MEMBERS", r.get("ALL_MEMBERS"));
        check(problems, r, "REDEF_EMITTED_FINALS", r.get("ALL_EMITTED_FINALS"));
        check(problems, r, "REDEF_DECLARES_RESET", "true");

        check(problems, r, "EMPTY", "true");
        assertEquals(Collections.emptyList(), problems);
    }

    /**
     * The agent jar.
     *
     * @return its absolute path
     * @throws Exception if it is missing
     */
    private static String agentJar() throws Exception {
        File f = new File("build/libs/agent.jar").getCanonicalFile();
        assertTrue(f.isFile(), "agent jar missing: " + f);
        return f.getPath();
    }

    /**
     * JVM options attaching the agent.
     *
     * @param before agent options placed before the scope (empty, or options each followed by a comma)
     * @param after agent options placed after the runtime jar (empty, or options each preceded by a comma)
     * @param extra further JVM options
     * @return the options
     * @throws Exception if the jar is missing
     */
    private static List<String> javaagent(String before, String after, String... extra) throws Exception {
        String jar = agentJar();
        List<String> o = new ArrayList<>(Arrays.asList(extra));
        o.add("-javaagent:" + jar + "=" + before + ManagedStaticsSupport.SCOPE + ",jmcRuntimeJarPath=" + jar + after);
        return o;
    }

    /**
     * Asserts the facts of an agent run in one mode.
     *
     * @param r the result
     * @param managed the expected mode
     */
    private static void assertMode(ChildJvm.Result r, boolean managed) {
        List<String> problems = new ArrayList<>();
        check(problems, r, "PROPERTY", managed ? "on" : "off");
        check(problems, r, "ALL_LOADER_IS_SYSTEM", "true");
        check(problems, r, "META_CLASSPATH", String.valueOf(managed));
        check(problems, r, "HAS_RESET", String.valueOf(managed));
        check(problems, r, "HAS_LEGACY", String.valueOf(!managed));
        check(problems, r, "META_NESTED", String.valueOf(managed));
        check(problems, r, "META_ENUM", "false");
        check(problems, r, "CUSTOM_DEFINED_BY_CUSTOM", "true");
        check(problems, r, "META_CUSTOM", String.valueOf(managed));
        check(problems, r, "META_CUSTOM_UNDER_SYSTEM", "false");
        check(problems, r, "CUSTOM_HAS_RESET", String.valueOf(managed));
        check(problems, r, "META_HOSTILE", String.valueOf(managed));
        check(problems, r, "HOSTILE_LOOKUP_THREW", "false");
        check(problems, r, "HOSTILE_CALLS_DEFINE", "0");
        check(problems, r, "HOSTILE_CALLS", "0");
        check(problems, r, "EMPTY", "true");
        assertEquals(Collections.emptyList(), problems, r.describe());
    }

    /**
     * Through {@code -javaagent}, option on (first or last among the options): property {@code
     * on}; records for a class-path class, a nested class, a class defined from bytes by a custom
     * loader and by a loader whose identity methods throw; none for an enum; the managed members
     * and no legacy member.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void javaagentOptionOn() throws Exception {
        assertMode(run("agent", javaagent("", ",jmcManagedStatics=on")), true);
        assertMode(run("agent", javaagent("jmcManagedStatics=on,", "")), true);
    }

    /**
     * Through {@code -javaagent}, option omitted, {@code off}, and omitted with {@code
     * -Djmc.managedStatics=on} on the command line: property {@code off}, no record, legacy
     * members only.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void javaagentOptionOffOrOmitted() throws Exception {
        assertMode(run("agent", javaagent("", "")), false);
        assertMode(run("agent", javaagent("", ",jmcManagedStatics=off")), false);
        assertMode(run("agent", javaagent("jmcManagedStatics=off,", "")), false);
        assertMode(run("agent", javaagent("", "", "-Djmc.managedStatics=on")), false);
    }

    /**
     * An invalid option value stops the JVM before {@code main}.
     *
     * @throws Exception if the child cannot run
     */
    @Test
    void javaagentInvalidOptionValueFailsStartUp() throws Exception {
        List<String> problems = new ArrayList<>();
        for (String v : Arrays.asList("jmcManagedStatics=ON", "jmcManagedStatics=true", "jmcManagedStatics=",
                "jmcManagedStatics", "jmcManagedStatics=o n", "jmcManagedStatics=onn", "jmcManagedStatics=on=1")) {
            ChildJvm.Result r = ChildJvm.run(javaagent("", "," + v), Collections.emptyList(),
                    ManagedStaticsScenarios.class.getName(), Collections.singletonList("agent"), BOUND);
            if (r.timedOut || r.exitCode == 0 || r.get("DONE") != null || r.get("PROPERTY") != null) {
                problems.add(v + ": " + r.describe());
            }
        }
        assertEquals(Collections.emptyList(), problems);
    }

    /**
     * Today's rules for a repeated option and a misspelt key: the last value of a repeated option
     * wins; a key that is not exactly {@code jmcManagedStatics} is an unknown key and is ignored
     * (the mode stays off). An invalid value anywhere still fails, even if a later value is valid.
     */
    @Test
    void repeatedOptionLastValueWinsAndMisspeltKeyIsIgnored() {
        assertFalse(new AgentArgs("jmcManagedStatics=on,jmcManagedStatics=off").isManagedStatics());
        assertTrue(new AgentArgs("jmcManagedStatics=off,jmcManagedStatics=on").isManagedStatics());
        assertTrue(new AgentArgs("jmcManagedStatics=on,debug,jmcManagedStatics=on").isManagedStatics());
        assertFalse(new AgentArgs("jmcManagedStatics=on,instrumentingPackages=a,jmcManagedStatics=off").isManagedStatics());
        assertFalse(new AgentArgs("jmcmanagedstatics=on").isManagedStatics());
        assertFalse(new AgentArgs("JmcManagedStatics=on").isManagedStatics());
        assertFalse(new AgentArgs("jmcManagedStatic=on").isManagedStatics());
        assertThrows(IllegalArgumentException.class, () -> new AgentArgs("jmcManagedStatics=bad,jmcManagedStatics=on"));
        assertThrows(IllegalArgumentException.class, () -> new AgentArgs("jmcManagedStatics=on,jmcManagedStatics=bad"));
    }

    /**
     * {@code AgentArgs} parses the option alone and among other options; anything other than
     * {@code on}/{@code off} is an {@code IllegalArgumentException}.
     */
    @Test
    void agentArgsParsing() {
        assertFalse(new AgentArgs(null).isManagedStatics());
        assertFalse(new AgentArgs("").isManagedStatics());
        assertFalse(new AgentArgs("debug").isManagedStatics());
        assertTrue(new AgentArgs("jmcManagedStatics=on").isManagedStatics());
        assertFalse(new AgentArgs("jmcManagedStatics=off").isManagedStatics());
        for (String spaced : Arrays.asList(" jmcManagedStatics=on", "jmcManagedStatics= on", "jmcManagedStatics =on ")) {
            assertTrue(new AgentArgs(spaced).isManagedStatics(), "'" + spaced + "'");
        }
        AgentArgs mixed = new AgentArgs("debug,instrumentingPackages=a.b;c.d,jmcManagedStatics=on,excludedPackages=x");
        assertTrue(mixed.isManagedStatics());
        assertEquals(Arrays.asList("a.b", "c.d"), mixed.getInstrumentingPackages());
        assertEquals(Collections.singletonList("x"), mixed.getExcludedPackages());
        assertTrue(mixed.isDebug());
        List<String> accepted = new ArrayList<>();
        for (String bad : Arrays.asList("jmcManagedStatics=ON", "jmcManagedStatics=true", "jmcManagedStatics=",
                "jmcManagedStatics", "jmcManagedStatics=o n", "debug,jmcManagedStatics=1",
                "jmcManagedStatics=x", "jmcManagedStatics=on=1", "jmcManagedStatics=off=on", "jmcManagedStatics==on")) {
            try {
                AgentArgs a = new AgentArgs(bad);
                accepted.add("'" + bad + "' -> managed=" + a.isManagedStatics());
            } catch (IllegalArgumentException expected) {
                // the required outcome
            }
        }
        assertEquals(Collections.emptyList(), accepted, "invalid values accepted");
        assertNotEquals(new AgentArgs("jmcManagedStatics=on").toString(), new AgentArgs("jmcManagedStatics=off").toString());
    }
}
