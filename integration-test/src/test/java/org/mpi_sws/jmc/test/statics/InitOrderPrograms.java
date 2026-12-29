package org.mpi_sws.jmc.test.statics;

/**
 * Programs whose static initialisers run inside each other, for {@link
 * InitOrderBetweenChecksTest}.
 *
 * <p>The JVM initialises a class once, and what a test sees depends on the execution in which it
 * does. So each strategy has classes of its own: there is one subclass for each strategy, and the
 * three subclasses differ in their name only.
 *
 * <p>Each program returns its static fields as the execution finds them, and then changes some of
 * them in main and in a thread, so that it has more than one execution. The comment of a program
 * gives what Java returns if the program is the first to use its classes.
 */
abstract class InitOrderPrograms {

    /** Returns the programs of a strategy. */
    static InitOrderPrograms of(String strategy) {
        return switch (strategy) {
            case "random" -> new InitOrderUnderRandom();
            case "pct" -> new InitOrderUnderPct();
            case "trust" -> new InitOrderUnderTrust();
            default -> throw new IllegalArgumentException(strategy);
        };
    }

    /** Runs the body in main and in a thread, and returns what was found before. */
    static String change(String found, Runnable body) {
        InitOrderStatePrograms.runInThreadAndMain(body);
        return found;
    }

    /** The outer and the nested field of {@code OuterCreatesNested}: 10 11. */
    abstract String outerCreatesNested();

    /** The fields of {@code CreatingParent} and {@code CreatedChild}: 10 11. */
    abstract String parentCreatesChild();

    /** Whether {@code LockOwner} and {@code LockSharer} have one lock: one object. */
    abstract String lockOwner();

    /** The fields of {@code CyclicOuter} and {@code CyclicNested}: 10 11. */
    abstract String cyclicPair();

    /** The fields of {@code Derived}, used first, and {@code Source}: 11 10. */
    abstract String acyclicPair();

    /** The fields of {@code ReadOuter}, {@code ReadNested}, {@code Reader}: 10 11 12. */
    abstract String cycleThenReader();

    /** The field of {@code Reader} alone: 12. */
    abstract String readerOnly();

    /** The field of {@code DeclaringOuter}, named by its subclass only: 10. */
    abstract String inheritedField();

    /** The fields of {@code GetterOuter} and {@code GetterNested}: 10 11. */
    abstract String nestedCallsGetter();

    /** The fields of {@code PlainOuter} and {@code PlainNested}: 10 11. */
    abstract String nestedUsesNoField();

    /** The fields of {@code DeepOuter}, {@code DeepMiddle}, {@code DeepInner}: 10 5 11. */
    abstract String threeDeep();

    /** The field of {@code DeepMiddle} alone: 5. */
    abstract String middleOnly();

    /** The fields of {@code OnceOuter} and {@code OnceNested}: 10 11. */
    abstract String pairOfOneExecution();

    /** Whether {@code ThrowingOuter} can be used: unusable. Starts no thread. */
    abstract String throwingPair();

    /** The fields of {@code LaterDerived}, used first, and {@code LaterSource}: 11 10. */
    abstract String pairAfterThrowing();

    /** The fields of {@code AssignedOuter} and {@code AssigningNested}: 20 1. */
    abstract String nestedAssignsOuter();

    /** The fields of {@code SetOuter}, {@code SetThird}, {@code SetNested}: 10 5 6. */
    abstract String outerSetsThird();

    /** The fields of {@code BareOuter}, {@code BareThird}, {@code BareNested}: 10 5 6. */
    abstract String outerSetsThirdWithoutInitialiser();

    /** The field of {@code AddingOuter} and the list: 10 [outer, nested]. */
    abstract String outerAndNestedAddToList();

    /** The fields of {@code ReflectedOuter} and {@code ReflectingNested}: 10 11. */
    abstract String nestedReadsByReflection();

    /** The fields of {@code EnumReadOuter} and {@code ReadingEnum}: 10 11. */
    abstract String nestedEnumReads();

    /** The field of {@code EnumAssignedOuter}: 20. */
    abstract String nestedEnumAssigns();

    /** The fields of {@code LeftOutOuter} and {@code NestedInLeftOut}: 30 11. */
    abstract String leftOutOuter();

    /** The fields of {@code TwiceOuter} and {@code TwiceThird}: 10 6. */
    abstract String bothSetThird();

    /** The field of {@code TwiceThird} alone: 6. */
    abstract String onlyThirdSetByBoth();

    /** The field of {@code SharedOuter} and the list: 10 [outer, nested]. */
    abstract String bothAddToShared();

    /** The list of {@code SharedList} alone: [outer, nested]. */
    abstract String onlySharedList();

    /** {@code PassedOuter}, {@code PassedNested}, {@code PassedThird}: 10 11 11. */
    abstract String nestedPassesValueOn();

    /** The field of {@code PassedThird} alone: 11. */
    abstract String onlyPassedValue();

    /** {@code MirrorOuter}, {@code MirrorThird}, {@code MirrorNested}: 10 5 6. */
    abstract String outerSetsByReflection();

    /** The fields of {@code ValuesOuter} and {@code ValuesNested}: 5 6. */
    abstract String bothReadValues();

    /** The fields of {@code LevelOuter} and {@code LevelNested}: 10 11. */
    abstract String bothReadEnumConstant();

    /** The field of {@code RegistryOuter}: 20. */
    abstract String nestedInterface();

    /** Whether {@code Constants} has its first field, and {@code seen}: true false. */
    abstract String outerInterface();

    /** The field of {@code AliasOuter} and the list: 10 [outer, nested]. */
    abstract String oneListUnderTwoNames();

    /** The fields of {@code MutualStart} and {@code MutualOther}: 11 1. */
    abstract String mutualPair();

    /**
     * The fields of {@code ChoiceOuter}, {@code ChoiceNested} and {@code ChoiceThird}: 10 11 6.
     * Leaves 20 in the first.
     */
    abstract String writeThatDependsOnCycle();

    /** The field of {@code ChoiceThird} alone: 6. */
    abstract String onlyFieldOfThatWrite();
}
