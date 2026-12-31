package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

import java.util.Collections;

/**
 * What the scan of classes outside the agent's packages records for the checks of the JVM. The
 * record and the state of the scan last for the life of the JVM, so each case runs {@link
 * JmcOutsideUseRecordScenarios} in a JVM of its own.
 *
 * <p>In most cases {@code outside.Reader} reads {@code outside.Sub.value}, where {@code Sub}
 * inherits the field from {@code inside.Owner} and its loader does not give its class file. The
 * scan learns what {@code Sub} is only when the agent is shown that class.
 */
class JmcOutsideUseRecordTest {

    /** Time after which a child is killed, in seconds. */
    private static final long BOUND = 60;

    /** The refusal for the use in most cases. */
    private static final String USE = use("outside.Reader", "inside.Owner.value");

    /** The refusal if {@code Sub} inherits the field from the interface {@code inside.Face}. */
    private static final String USE_OF_FACE =
            "not supported: class outside.Reader, which is outside the instrumented packages, uses"
                    + " the static field inside.Face.value of an interface, which is not a constant"
                    + " and is not set again in every execution; declare the field in a class";

    /**
     * The refusal for a class outside that uses a static field.
     *
     * @param reader the name of the class
     * @param field the field, as the name of its class, a dot and its name
     * @return the message
     */
    static String use(String reader, String field) {
        return "not supported: class "
                + reader
                + ", which is outside the instrumented packages, uses the static field "
                + field
                + ", which is initialized at its first use in instrumented code only; have"
                + " class "
                + reader
                + " instrumented too (instrumentingPackages, and not in excludedPackages)";
    }

    /**
     * The refusal for a class outside whose class file cannot be read.
     *
     * @param name the name of the class
     * @return the message
     */
    static String unreadable(String name) {
        return "not supported: class "
                + name
                + ", which is outside the instrumented packages, has a class file that could not"
                + " be read; it may use a static field that is initialized at its first use in"
                + " instrumented code only";
    }

    /**
     * The refusal for a class outside that the JVM loaded without showing it to the agent.
     *
     * @param name the name of the class
     * @return the message
     */
    static String loadedUnseen(String name) {
        return "not supported: class "
                + name
                + ", which is outside the instrumented packages, was loaded without being shown to"
                + " the agent; it may use a static field that is initialized at its first use in"
                + " instrumented code only. Have the class loaded before the check starts, for"
                + " example with Class.forName";
    }

    /**
     * The refusal for a class inside that the JVM loaded without showing it to the agent.
     *
     * @param name the name of the class
     * @return the message
     */
    static String insideUnseen(String name) {
        return "not supported: class "
                + name
                + " was loaded without being shown to the agent and is not instrumented";
    }

    /** The refusal for a class that could not be instrumented. */
    private static String broken(String name) {
        return "not supported: class " + name + " could not be instrumented";
    }

    /**
     * Runs a scenario and compares its facts.
     *
     * @param scenario the name
     * @param facts keys, each followed by the expected refusal or {@code null}
     */
    private static void run(String scenario, String... facts) throws Exception {
        ChildJvm.Result result =
                ChildJvm.run(
                        Collections.emptyList(),
                        Collections.emptyList(),
                        JmcOutsideUseRecordScenarios.class.getName(),
                        Collections.singletonList(scenario),
                        BOUND);
        assertFalse(result.timedOut, result.describe());
        assertEquals("1", result.get("DONE"), result.describe());
        for (int i = 0; i < facts.length; i += 2) {
            assertEquals(
                    String.valueOf(facts[i + 1]),
                    result.get(facts[i]),
                    facts[i] + ": " + result.describe());
        }
    }

    @Test
    void aUseThroughAMissingClassIsRecordedWhenThatClassIsShown() throws Exception {
        run("late", "READER", null, "SUB", USE);
    }

    /** {@code Sub} extends {@code Mid}, which has no class file either. */
    @Test
    void aUseThroughTwoMissingClassesIsRecordedWhenBothAreShown() throws Exception {
        run("late-chain", "READER", null, "SUB", null, "MID", USE);
    }

    /**
     * The last class declares the field itself, so the reader is not reported. The class is, as a
     * subclass outside of a class with static state.
     */
    @Test
    void aMissingClassThatLeadsToNoManagedFieldReportsNoReader() throws Exception {
        run(
                "late-no-use",
                "READER", null,
                "PLAIN", null,
                "CONSTANT", null,
                "HIDING", OutsideHeirAgentTest.refusal("outside.Hiding", "inside.Owner"));
    }

    /** Without a reader, and before one is shown, the subclass itself is recorded. */
    @Test
    void aSubclassOfAClassWithStaticStateIsRecorded() throws Exception {
        String refusal = OutsideHeirAgentTest.refusal("outside.Sub", "inside.Owner");
        run("subclass", "SUB", refusal);
    }

    /**
     * The loader throws an error when it is asked for the class file of the superclass. The file
     * counts as missing, so the superclass inside is taken to have static state.
     */
    @Test
    void anErrorOfTheLoaderAtTheSuperclassCountsAsAMissingClassFile() throws Exception {
        String refusal = OutsideHeirAgentTest.refusal("outside.Sub", "inside.Owner");
        run("loader-error-superclass", "SUB", refusal);
    }

    /** The loader that defines a class need not be the one that was asked for it. */
    @Test
    void aMissingClassThatTheParentLoaderDefinesIsRecorded() throws Exception {
        run("late-parent", "READER", null, "SUB", USE);
    }

    /** A class of the same name in an unrelated loader is another class. */
    @Test
    void aClassOfAnotherLoaderDoesNotEndTheLookup() throws Exception {
        run("late-two-loaders", "READER", null, "UNRELATED", null, "SUB", USE);
    }

    /**
     * The JVM loads a class once, so the agent is not shown {@code Sub} again. Here and in the next
     * case the field is one of an interface: a subclass of {@code Owner} is recorded itself.
     */
    @Test
    void aUseThroughAClassThatWasShownBeforeIsRecorded() throws Exception {
        run("shown-before", "SUB", null, "READER", USE_OF_FACE);
    }

    /** {@code Mid} is loaded for another class before {@code Sub} is. */
    @Test
    void aUseThroughASuperclassThatWasShownBeforeIsRecorded() throws Exception {
        run("superclass-shown-before", "READER", null, "SUB", USE_OF_FACE);
    }

    /**
     * The scan asks the loader for a class file, and the loader defines another class meanwhile,
     * at which the same lookup has stopped just before. That class is not shown again.
     *
     * <p>{@code Sub} implements {@code Face} and extends {@code Mid}; neither has a class file.
     * {@code Face} is defined when {@code Mid} is asked for. It extends {@code inside.Gone},
     * which has no class file, so it is not known that the field does not count.
     */
    @Test
    void aUseThroughAClassThatIsShownDuringTheLookupIsRecorded() throws Exception {
        run("shown-during", "DURING", null, "READER", use("outside.Reader", "inside.Gone.value"));
    }

    /**
     * The class file ends before its fields. Its constants can be read, and they hold every field
     * that the class names, so it is judged by them.
     */
    @Test
    void aClassWithoutReadableMembersIsJudgedByItsConstants() throws Exception {
        run("members-no-use", "MEMBERS", "unreadable", "READER", null);
        run("members-use", "MEMBERS", "unreadable", "READER", USE);
    }

    /**
     * A lookup stops at such a class, whose loader does not give its class file: what the class
     * inherits is not known, whether it is shown after its reader or before it.
     */
    @Test
    void aLookupThatStopsAtAClassWithoutReadableMembersIsRecorded() throws Exception {
        String sub = unreadable("outside.Sub");
        run("members-after", "MEMBERS", "unreadable", "READER", null, "SUB", sub);
        run("members-before", "MEMBERS", "unreadable", "SUB", null, "READER", sub);
    }

    @Test
    void aClassFileThatIsGarbageIsRecorded() throws Exception {
        run("garbage", "READER", unreadable("outside.Reader"));
    }

    @Test
    void aClassFileOfAnUnknownVersionIsRecorded() throws Exception {
        run("version", "READER", unreadable("outside.Reader"));
    }

    /**
     * A class is loaded while another one is transformed, and with it a class inside the packages.
     * The JVM does not show that one to the agent, so it has no instrumentation.
     */
    @Test
    void aClassInsideThatWasNeverShownIsReported() throws Exception {
        run("hook-never-shown", "HOOK", insideUnseen("inside.Owner"));
        run("hook-never-shown-interface", "HOOK", insideUnseen("inside.Face"));
    }

    /**
     * The class above was shown when it was loaded. It is not reported, neither for a class below
     * it nor among the classes loaded when the agent starts: another thread can load a class
     * after the agent asks to be shown classes and before it lists the loaded ones. The class of
     * the same name in another loader was not shown.
     */
    @Test
    void aClassInsideThatWasShownIsNotReported() throws Exception {
        run(
                "hook-shown",
                "HOOK", null,
                "BEFORE_SUB", null,
                "BEFORE_OWNER", null,
                "BEFORE_OTHER", insideUnseen("inside.Owner"));
    }

    /** The class of the same name that was shown belongs to an unrelated loader. */
    @Test
    void aClassInsideThatWasShownForAnotherLoaderIsReported() throws Exception {
        run("hook-shown-elsewhere", "HOOK", insideUnseen("inside.Owner"));
    }

    /** The JVM loads the classes above a class with it. */
    @Test
    void aUseInASuperclassOrAnInterfaceOfALoadedClassIsRecorded() throws Exception {
        run("hook-superclass", "HOOK", USE);
        run("hook-interface", "HOOK", USE);
    }

    /** Without named packages the agent's own libraries are inside, and loaded before it. */
    @Test
    void withoutNamedPackagesAClassInsideIsNotReported() throws Exception {
        run("no-packages", "INSIDE", null, "READER", USE);
    }

    @Test
    void aLoadedClassIsNotScannedBeforeTheStart() throws Exception {
        run("not-started", "LOADED", null);
    }

    /**
     * The loaded classes are listed at the first call, and then only if a load was noted or the
     * JVM has loaded a class since the last time. A load that is noted while they are listed
     * counts for the next time.
     */
    @Test
    void theLoadedClassesAreListedOnlyAfterALoad() throws Exception {
        run(
                "compare-asks",
                "FIRST", "true",
                "NO_LOAD", "false",
                "NOTED", "true",
                "LOADED", "true",
                "DURING", "true");
    }

    /** The class of the same name in another loader was not loaded before the agent. */
    @Test
    void aClassLoadedBeforeTheAgentIsNotCompared() throws Exception {
        run("compare-seen-before", "BEFORE", null, "AFTER", insideUnseen("inside.Owner"));
    }

    /** A class of the JDK and an array class are not shown either, and are not reported. */
    @Test
    void aLoadedClassIsReportedOnlyIfItWasNeverShown() throws Exception {
        run("compare-shown", "SHOWN", null, "NOT_SHOWN", insideUnseen("inside.Owner"));
    }

    /** A class outside is reported all the same. */
    @Test
    void withoutNamedPackagesALoadedClassInsideIsNotReported() throws Exception {
        run("compare-no-packages", "INSIDE", null, "OUTSIDE", loadedUnseen("outside.Sub"));
    }

    /**
     * The comparison runs at the end of an execution and calls no loader of the program, so it
     * does not scan a class outside that was never shown: a use in it cannot be excluded.
     */
    @Test
    void aLoadedClassOutsideThatWasNeverShownIsReportedWithoutAScan() throws Exception {
        run("compare-outside", "COMPARED", loadedUnseen("outside.Reader"), "ASKED", "0");
    }

    /** The agent has scanned a class that it loaded itself, if the loader gave the class file. */
    @Test
    void aLoadedClassOutsideThatWasScannedIsNotReported() throws Exception {
        run("compare-scanned", "SUB", null, "MID", loadedUnseen("outside.Mid"));
    }

    /** The agent loads classes of its own libraries while it transforms a class. */
    @Test
    void aLoadedClassOfALibraryOfTheAgentIsNotReported() throws Exception {
        run(
                "compare-library",
                "LIBRARY", null,
                "SIMILAR", loadedUnseen("org.apache.logging.log4jx.Unseen"));
    }

    /** A check asks for the record at the end of each execution, and the agent looks then. */
    @Test
    void theAgentLooksBeforeTheRecordIsRead() throws Exception {
        run("look", "LOOK", broken("c.Broken"));
    }

    /**
     * The look throws each time. Both ways to read the records give what they hold all the same:
     * nothing, a refused call, a use, and a class that could not be instrumented.
     */
    @Test
    void whatTheLookThrowsChangesNoRecord() throws Exception {
        String use = use("a.Outside", "b.Inside.field");
        for (String thrown : new String[] {"exception", "linkage-error", "other-error"}) {
            run(
                    "look-throws-" + thrown,
                    "NONE", null,
                    "NONE_THROWN", null,
                    "CALL", "not supported: the call",
                    "CALL_THROWN", "not supported: the call",
                    "USE", use,
                    "USE_THROWN", use,
                    "BROKEN", broken("c.Broken"),
                    "BROKEN_THROWN", broken("c.Broken"),
                    "LOOKS", "8");
        }
    }

    /** A refused call is recorded; the look still runs, and what it records comes first. */
    @Test
    void theAgentLooksAlsoAfterARefusedCall() throws Exception {
        String unseen = loadedUnseen("a.Outside");
        run(
                "look-after-call",
                "CALL", "not supported: the call",
                "LOOK", unseen,
                "LOOK_THROWN", unseen);
    }

    /** The loaded classes cannot be listed three times; the class is found at the fourth. */
    @Test
    void aComparisonWithoutAListIsMadeAgain() throws Exception {
        run(
                "compare-fails",
                "EXCEPTION", null,
                "LINKAGE_ERROR", null,
                "OTHER_ERROR", null,
                "AGAIN", loadedUnseen("outside.Reader"));
    }

    /**
     * The comparison fails at the class itself, which is then neither reported nor found to be
     * in order. The next comparison has to look at this class again.
     */
    @Test
    void aClassAtWhichTheComparisonFailedIsComparedAgain() throws Exception {
        run("compare-fails-at-class", "FAILED", null, "AGAIN", loadedUnseen("outside.Reader"));
    }

    /**
     * A class of the class path is scanned in the comparison, but not if a lookup for a class of
     * another loader has stopped at it: the scan would finish that lookup and ask that loader,
     * which is code of the program, for the class file of the superclass.
     */
    @Test
    void aClassThatAReaderOfAnotherLoaderWaitsForIsReportedWithoutAScan() throws Exception {
        run(
                "compare-waited-for",
                "NOT_WAITED_FOR", null,
                "READER", null,
                "ASKED_FIRST", "true",
                "HEIR", loadedUnseen("org.mpi_sws.jmcoutside.NameHeir"),
                "ASKED", "0");
    }

    /**
     * A second thread reads the records while the first one lists the loaded classes. The second
     * reading has to know the class as well.
     */
    @Test
    void aReadingDuringTheComparisonOfAnotherThreadKnowsTheClass() throws Exception {
        String unseen = loadedUnseen("outside.Reader");
        run("compare-concurrent", "SECOND", unseen, "LATER", unseen);
    }

    /** The scan remembers which classes it has compared, but does not keep them loaded. */
    @Test
    void aComparedClassCanBeUnloaded() throws Exception {
        run("compare-unloaded", "COMPARED", null, "UNLOADED", "true");
    }

    /** The loader throws an error for every class file; no exception leaves the scan. */
    @Test
    void anErrorOfTheLoaderCountsAsAMissingClassFile() throws Exception {
        run("loader-error", "OUTSIDE", null, "INSIDE", USE);
    }

    /** Code that is not instrumented can be the cause of anything else, so it is named first. */
    @Test
    void aClassThatCouldNotBeInstrumentedComesBeforeAUse() throws Exception {
        String use = use("a.Outside", "b.Inside.field");
        String broken = broken("c.Broken");
        run(
                "precedence",
                "CALL", "not supported: the call",
                "USE", use,
                "BOTH", broken,
                "THROWN", broken,
                "ENDED", null,
                "NEXT", broken);
        run("precedence-reversed", "BOTH", broken);
    }

    /**
     * The library is instrumented. The few classes of it that JMC leaves as they are read an object
     * of it and nothing is recorded; a class of the program that is outside the packages reads the
     * same object.
     */
    @Test
    void aClassOfScalaThatIsLeftAsItIsRecordsNothing() throws Exception {
        String object = "scala.math.package$.MODULE$";
        run("scala-on", "LEFT", null, "PROGRAM", use("com.other.Reader", object));
    }

    /** Leaving out these classes does not leave out others of the library. */
    @Test
    void anotherClassOfScalaThatIsExcludedIsRecorded() throws Exception {
        String context = "scala.concurrent.BlockContext";
        run(
                "scala-in-part",
                "LEFT", null,
                "EXCLUDED", use(context, "scala.math.package$.MODULE$"));
    }

    @Test
    void withoutTheScalaLibraryNothingIsRecorded() throws Exception {
        run("scala-off", "LEFT", null, "PROGRAM", null, "EXCLUDED", null);
    }
}
