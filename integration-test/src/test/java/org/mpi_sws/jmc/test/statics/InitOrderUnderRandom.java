package org.mpi_sws.jmc.test.statics;

import java.util.ArrayList;
import java.util.List;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** The programs with the classes for the strategy {@code random}. */
final class InitOrderUnderRandom extends InitOrderPrograms {

    @Override
    String outerCreatesNested() {
        return change(
                OuterCreatesNested.outer
                        + " "
                        + OuterCreatesNested.Nested.nested,
                () -> OuterCreatesNested.outer = OuterCreatesNested.outer + 10);
    }

    /** Assigns its field, then creates an object of its nested class. */
    static final class OuterCreatesNested {
        static int outer;
        static Nested created;

        static {
            outer = 10;
            created = new Nested();
        }

        /** Its initialiser reads the outer class, whose initialiser is still running. */
        static final class Nested {
            static int nested;

            static {
                nested = outer + 1;
            }
        }
    }

    @Override
    String parentCreatesChild() {
        return change(
                CreatingParent.base
                        + " "
                        + CreatedChild.derived,
                () -> CreatingParent.base = CreatingParent.base + 10);
    }

    /** Assigns its field, then creates an object of its subclass. */
    static class CreatingParent {
        static int base;
        static CreatingParent created;

        static {
            base = 10;
            created = new CreatedChild();
        }
    }

    /** Its initialiser reads its superclass, whose initialiser is still running. */
    static final class CreatedChild extends CreatingParent {
        static int derived;

        static {
            derived = CreatingParent.base + 1;
        }
    }

    @Override
    String lockOwner() {
        return LockOwner.run();
    }

    /** Creates a lock, then an object of the class that copies the reference to it. */
    static final class LockOwner {
        static final Object LOCK = new Object();
        static final LockSharer SHARER = new LockSharer();
        static int writes = 0;

        /** Reads the lock in its own class. */
        static String run() {
            Object lock = LOCK;
            return change(
                    lock == LockSharer.SHARED ? "one object" : "two objects",
                    () -> writes = writes + 1);
        }
    }

    /** Its static field is the lock of {@code LockOwner}. */
    static final class LockSharer {
        static final Object SHARED = LockOwner.LOCK;
    }

    @Override
    String cyclicPair() {
        return change(
                CyclicOuter.x
                        + " "
                        + CyclicNested.y,
                () -> CyclicOuter.x = CyclicOuter.x + 10);
    }

    /** Assigns its field, then creates a {@code CyclicNested}. */
    static final class CyclicOuter {
        static int x;
        static CyclicNested created;

        static {
            x = 10;
            created = new CyclicNested();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class CyclicNested {
        static int y;

        static {
            y = CyclicOuter.x + 1;
        }
    }

    @Override
    String acyclicPair() {
        return change(
                Derived.y
                        + " "
                        + Source.x,
                () -> Source.x = Source.x + 10);
    }

    /** Its initialiser makes the JVM initialise {@code Source}, which finishes first. */
    static final class Derived {
        static int y;

        static {
            y = Source.x + 1;
        }
    }

    /** Its initialiser uses no other class. */
    static final class Source {
        static int x;

        static {
            x = 10;
        }
    }

    @Override
    String cycleThenReader() {
        return change(
                ReadOuter.x
                        + " "
                        + ReadNested.y
                        + " "
                        + Reader.z,
                () -> ReadOuter.x = ReadOuter.x + 10);
    }

    @Override
    String readerOnly() {
        return change(
                "" + Reader.z,
                () -> Reader.z = Reader.z + 10);
    }

    /** Assigns its field, then creates a {@code ReadNested}. */
    static final class ReadOuter {
        static int x;
        static ReadNested created;

        static {
            x = 10;
            created = new ReadNested();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class ReadNested {
        static int y;

        static {
            y = ReadOuter.x + 1;
        }
    }

    /** Reads a class of the cycle after both initialisers of the cycle have finished. */
    static final class Reader {
        static int z;

        static {
            z = ReadNested.y + 1;
        }
    }

    @Override
    String inheritedField() {
        return change(
                "" + InheritingSub.x,
                () -> InheritingSub.x = InheritingSub.x + 10);
    }

    /** Assigns its field, then creates a {@code NestedInDeclaring}. */
    static class DeclaringOuter {
        static int x;
        static NestedInDeclaring created;

        static {
            x = 10;
            created = new NestedInDeclaring();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class NestedInDeclaring {
        static int y;

        static {
            y = DeclaringOuter.x + 1;
        }
    }

    /** Inherits the field; the use of the field by this name does not initialise this class. */
    static final class InheritingSub extends DeclaringOuter {}

    @Override
    String nestedCallsGetter() {
        return change(
                GetterOuter.X[0]
                        + " "
                        + GetterNested.y,
                () -> {
                    GetterOuter.writes = GetterOuter.writes + 1;
                    GetterOuter.X[0] = 20;
                });
    }

    /** Creates its array, then a {@code GetterNested}, which gets the array from a method. */
    static final class GetterOuter {
        static final int[] X = {10};
        static final GetterNested CREATED = new GetterNested();
        static int writes = 0;

        static int[] get() {
            return X;
        }
    }

    /** Its initialiser reads the outer class through a method of the outer class. */
    static final class GetterNested {
        static int y;

        static {
            y = GetterOuter.get()[0] + 1;
        }
    }

    @Override
    String nestedUsesNoField() {
        return change(
                PlainOuter.x
                        + " "
                        + PlainNested.y,
                () -> PlainOuter.x = PlainOuter.x + 10);
    }

    /** Assigns its field, then creates a {@code PlainNested}. */
    static final class PlainOuter {
        static int x;
        static PlainNested created;

        static {
            x = 10;
            created = new PlainNested();
        }

        static int twice(int value) {
            return 2 * value;
        }
    }

    /** Its initialiser calls a method of the outer class and creates an object of it. */
    static final class PlainNested {
        static int y;
        static PlainOuter made;

        static {
            y = PlainOuter.twice(5) + 1;
            made = new PlainOuter();
        }
    }

    @Override
    String threeDeep() {
        return change(
                DeepOuter.x
                        + " "
                        + DeepMiddle.y
                        + " "
                        + DeepInner.y,
                () -> DeepOuter.x = DeepOuter.x + 10);
    }

    @Override
    String middleOnly() {
        return change(
                "" + DeepMiddle.y,
                () -> DeepMiddle.y = DeepMiddle.y + 10);
    }

    /** Assigns its field, then creates a {@code DeepMiddle}. */
    static final class DeepOuter {
        static int x;
        static DeepMiddle created;

        static {
            x = 10;
            created = new DeepMiddle();
        }
    }

    /** Reads no other class, but its initialiser creates a {@code DeepInner}. */
    static final class DeepMiddle {
        static int y;
        static DeepInner created;

        static {
            y = 5;
            created = new DeepInner();
        }
    }

    /** Its initialiser reads the outermost class, whose initialiser is still running. */
    static final class DeepInner {
        static int y;

        static {
            y = DeepOuter.x + 1;
        }
    }

    @Override
    String pairOfOneExecution() {
        return change(
                OnceOuter.x
                        + " "
                        + OnceNested.y,
                () -> OnceOuter.x = OnceOuter.x + 10);
    }

    /** Assigns its field, then creates a {@code OnceNested}. */
    static final class OnceOuter {
        static int x;
        static OnceNested created;

        static {
            x = 10;
            created = new OnceNested();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class OnceNested {
        static int y;

        static {
            y = OnceOuter.x + 1;
        }
    }

    @Override
    String throwingPair() {
        try {
            return "usable " + ThrowingOuter.x;
        } catch (ExceptionInInitializerError e) {
            return "unusable";
        }
    }

    /** Assigns its field, then creates a {@code ThrowingNested}, which fails. */
    static final class ThrowingOuter {
        static int x;
        static ThrowingNested created;

        static {
            x = 10;
            created = new ThrowingNested();
        }
    }

    /** Its initialiser reads the outer class and then throws. */
    static final class ThrowingNested {
        static int y;

        static {
            y = failWith(ThrowingOuter.x);
        }

        private static int failWith(int value) {
            throw new IllegalStateException("planned failure after reading " + value);
        }
    }

    @Override
    String pairAfterThrowing() {
        return change(
                LaterDerived.y
                        + " "
                        + LaterSource.x,
                () -> LaterSource.x = LaterSource.x + 10);
    }

    /** Its initialiser makes the JVM initialise {@code LaterSource}, which finishes first. */
    static final class LaterDerived {
        static int y;

        static {
            y = LaterSource.x + 1;
        }
    }

    /** Its initialiser uses no other class. */
    static final class LaterSource {
        static int x;

        static {
            x = 10;
        }
    }

    @Override
    String nestedAssignsOuter() {
        return change(
                AssignedOuter.x
                        + " "
                        + AssigningNested.y,
                () -> AssignedOuter.x = AssignedOuter.x + 10);
    }

    /** Assigns its field, then creates an {@code AssigningNested}, which assigns it again. */
    static final class AssignedOuter {
        static int x;
        static AssigningNested created;

        static {
            x = 10;
            created = new AssigningNested();
        }
    }

    /** Its initialiser assigns the field of the outer class. */
    static final class AssigningNested {
        static int y;

        static {
            y = 1;
            AssignedOuter.x = 20;
        }
    }

    @Override
    String outerSetsThird() {
        return change(
                SetOuter.x
                        + " "
                        + SetThird.v
                        + " "
                        + SetNested.y,
                () -> SetOuter.x = SetOuter.x + 10);
    }

    /** Assigns the field of {@code SetThird}, then creates a {@code SetNested}. */
    static final class SetOuter {
        static int x;
        static SetNested created;

        static {
            x = 10;
            SetThird.v = 5;
            created = new SetNested();
        }
    }

    /** Its own initialiser gives 1 and finishes before the one of {@code SetNested} starts. */
    static final class SetThird {
        static int v = 1;
    }

    /** Its initialiser reads {@code SetThird}, and nothing of the outer class. */
    static final class SetNested {
        static int y;

        static {
            y = SetThird.v + 1;
        }
    }

    @Override
    String outerSetsThirdWithoutInitialiser() {
        return change(
                BareOuter.x
                        + " "
                        + BareThird.v
                        + " "
                        + BareNested.y,
                () -> BareThird.v = BareThird.v + 10);
    }

    /** Assigns the field of {@code BareThird}, then creates a {@code BareNested}. */
    static final class BareOuter {
        static int x;
        static BareNested created;

        static {
            x = 10;
            BareThird.v = 5;
            created = new BareNested();
        }
    }

    /** Has no initialiser: its field is set by {@code BareOuter} and by the program. */
    static final class BareThird {
        static int v;
    }

    /** Its initialiser reads {@code BareThird}, and nothing of the outer class. */
    static final class BareNested {
        static int y;

        static {
            y = BareThird.v + 1;
        }
    }

    @Override
    String outerAndNestedAddToList() {
        return change(
                AddingOuter.x
                        + " "
                        + ListHolder.LIST,
                () -> AddingOuter.x = AddingOuter.x + 10);
    }

    /** Adds to the list, then creates an {@code AddingNested}, which adds to it as well. */
    static final class AddingOuter {
        static int x;
        static AddingNested created;

        static {
            x = 10;
            ListHolder.LIST.add("outer");
            created = new AddingNested();
        }
    }

    /** Holds the list; its initialiser finishes before the first element is added. */
    static final class ListHolder {
        static final List<String> LIST = new ArrayList<>();
    }

    /** Its initialiser changes the list, but assigns no field of another class. */
    static final class AddingNested {
        static {
            ListHolder.LIST.add("nested");
        }
    }

    @Override
    String nestedReadsByReflection() {
        return change(
                ReflectedOuter.x
                        + " "
                        + ReflectingNested.y,
                () -> ReflectedOuter.x = ReflectedOuter.x + 10);
    }

    /** Assigns its field, then creates a {@code ReflectingNested}. */
    static final class ReflectedOuter {
        static int x;
        static ReflectingNested created;

        static {
            x = 10;
            created = new ReflectingNested();
        }
    }

    /** Its initialiser reads the field of the outer class by reflection. */
    static final class ReflectingNested {
        static int y;

        static {
            y = readOuter() + 1;
        }

        private static int readOuter() {
            try {
                return (Integer) ReflectedOuter.class.getDeclaredField("x").get(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Override
    String nestedEnumReads() {
        return change(
                EnumReadOuter.x
                        + " "
                        + ReadingEnum.y,
                () -> EnumReadOuter.x = EnumReadOuter.x + 10);
    }

    /** Assigns its field, then uses {@code ReadingEnum}. */
    static final class EnumReadOuter {
        static int x;
        static ReadingEnum created;

        static {
            x = 10;
            created = ReadingEnum.ONLY;
        }
    }

    /** An enum, which the agent leaves out. Its initialiser reads the outer class. */
    enum ReadingEnum {
        ONLY;

        static final int y = EnumReadOuter.x + 1;
    }

    @Override
    String nestedEnumAssigns() {
        return change(
                "" + EnumAssignedOuter.x,
                () -> EnumAssignedOuter.x = EnumAssignedOuter.x + 10);
    }

    /** Assigns its field, then uses {@code AssigningEnum}, which assigns it again. */
    static final class EnumAssignedOuter {
        static int x;
        static AssigningEnum created;

        static {
            x = 10;
            created = AssigningEnum.ONLY;
        }
    }

    /** An enum, which the agent leaves out. Its initialiser assigns the outer class. */
    enum AssigningEnum {
        ONLY;

        static {
            EnumAssignedOuter.x = 20;
        }
    }

    @Override
    String leftOutOuter() {
        return change(
                LeftOutOuter.x
                        + " "
                        + NestedInLeftOut.y,
                () -> NestedInLeftOut.y = NestedInLeftOut.y + 100);
    }

    /** The agent leaves it out. Its field is 10 while the nested initialiser runs, then 30. */
    @JmcIgnoreInstrumentation
    static final class LeftOutOuter {
        static int x;
        static NestedInLeftOut created;

        static {
            x = 10;
            created = new NestedInLeftOut();
            x = 30;
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class NestedInLeftOut {
        static int y;

        static {
            y = LeftOutOuter.x + 1;
        }
    }

    @Override
    String bothSetThird() {
        return change(
                TwiceOuter.x + " " + TwiceThird.v, () -> TwiceThird.v = TwiceThird.v + 10);
    }

    @Override
    String onlyThirdSetByBoth() {
        return change("" + TwiceThird.v, () -> TwiceThird.v = TwiceThird.v + 10);
    }

    /** Assigns 5 to the field of {@code TwiceThird}, then creates a {@code TwiceNested}. */
    static final class TwiceOuter {
        static int x;
        static TwiceNested created;

        static {
            x = 10;
            TwiceThird.v = 5;
            created = new TwiceNested();
        }
    }

    /** Its own initialiser gives 1 and finishes before the first assignment by another one. */
    static final class TwiceThird {
        static int v = 1;
    }

    /** Its initialiser assigns the same field after the outer one, and has no field itself. */
    static final class TwiceNested {
        static {
            TwiceThird.v = 6;
        }
    }

    @Override
    String bothAddToShared() {
        return change(
                SharedOuter.x + " " + SharedList.LIST, () -> SharedOuter.x = SharedOuter.x + 10);
    }

    @Override
    String onlySharedList() {
        return change("" + SharedList.LIST, () -> SharedList.LIST.add("program"));
    }

    /** Adds to the list, then creates a {@code SharedNested}, which adds to it as well. */
    static final class SharedOuter {
        static int x;
        static SharedNested created;

        static {
            x = 10;
            SharedList.LIST.add("outer");
            created = new SharedNested();
        }
    }

    /** Holds the list; its initialiser finishes before the first element is added. */
    static final class SharedList {
        static final List<String> LIST = new ArrayList<>();
    }

    /** Its initialiser adds to the list after the outer one. */
    static final class SharedNested {
        static {
            SharedList.LIST.add("nested");
        }
    }

    @Override
    String nestedPassesValueOn() {
        return change(
                PassedOuter.x + " " + PassedNested.y + " " + PassedThird.v,
                () -> PassedOuter.x = PassedOuter.x + 10);
    }

    @Override
    String onlyPassedValue() {
        return change("" + PassedThird.v, () -> PassedThird.v = PassedThird.v + 10);
    }

    /** Assigns its field, then creates a {@code PassedNested}. */
    static final class PassedOuter {
        static int x;
        static PassedNested created;

        static {
            x = 10;
            created = new PassedNested();
        }
    }

    /** Reads the outer class, and assigns what it computes to a third class as well. */
    static final class PassedNested {
        static int y;

        static {
            y = PassedOuter.x + 1;
            PassedThird.v = y;
        }
    }

    /** Its field is 1 until {@code PassedNested} assigns it. */
    static final class PassedThird {
        static int v = 1;
    }

    @Override
    String outerSetsByReflection() {
        return change(
                MirrorOuter.x + " " + MirrorThird.v + " " + MirrorNested.y,
                () -> MirrorOuter.x = MirrorOuter.x + 10);
    }

    /** Assigns the field of {@code MirrorThird} by reflection, then creates the nested one. */
    static final class MirrorOuter {
        static int x;
        static MirrorNested created;

        static {
            x = 10;
            MirrorThird.initialise();
            setThird(5);
            created = new MirrorNested();
        }

        private static void setThird(int value) {
            try {
                MirrorThird.class.getDeclaredField("v").set(null, value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Its own initialiser gives 1, and has finished when the field is set by reflection. */
    static final class MirrorThird {
        static int v = 1;

        /** Makes the JVM initialise this class, and uses no field. */
        static void initialise() {}
    }

    /** Its initialiser reads {@code MirrorThird}, and nothing of the outer class. */
    static final class MirrorNested {
        static int y;

        static {
            y = MirrorThird.v + 1;
        }
    }

    @Override
    String bothReadValues() {
        return change(
                ValuesOuter.x + " " + ValuesNested.y, () -> ValuesOuter.x = ValuesOuter.x + 10);
    }

    /** Reads both fields of {@code Values}, then creates a {@code ValuesNested}. */
    static final class ValuesOuter {
        static int x;
        static ValuesNested created;

        static {
            x = Values.number + Values.text.length();
            created = new ValuesNested();
        }
    }

    /** Only its own initialiser assigns these fields, which are no compile-time constants. */
    static final class Values {
        static int number = 4;
        static String text = "t";
    }

    /** Reads the same fields as the outer class. */
    static final class ValuesNested {
        static int y;

        static {
            y = Values.number + Values.text.length() + 1;
        }
    }

    @Override
    String bothReadEnumConstant() {
        return change(
                LevelOuter.x + " " + LevelNested.y, () -> LevelOuter.x = LevelOuter.x + 10);
    }

    /** Reads a constant of {@code Level}, then creates a {@code LevelNested}. */
    static final class LevelOuter {
        static int x;
        static LevelNested created;

        static {
            x = Level.HIGH.ordinal() + 9;
            created = new LevelNested();
        }
    }

    /** An enum without a state that can change. */
    enum Level {
        LOW,
        HIGH
    }

    /** Reads the same constant as the outer class. */
    static final class LevelNested {
        static int y;

        static {
            y = Level.HIGH.ordinal() + 10;
        }
    }

    @Override
    String nestedInterface() {
        return change("" + RegistryOuter.x, () -> RegistryOuter.x = RegistryOuter.x + 10);
    }

    /** Assigns its field, then uses {@code Registry}, whose initialiser assigns it again. */
    static final class RegistryOuter {
        static int x;
        static Object created;

        static {
            x = 10;
            created = Registry.ENTRY;
        }
    }

    /** An interface whose initialiser calls a method that assigns the outer class. */
    interface Registry {
        Object ENTRY = RegistryHelper.make();
    }

    /** Has no initialiser. */
    static final class RegistryHelper {
        static Object make() {
            RegistryOuter.x = 20;
            return new Object();
        }
    }

    @Override
    String outerInterface() {
        return change(
                (Constants.FIRST != null) + " " + ConstantsReader.seen,
                () -> ConstantsReader.writes = ConstantsReader.writes + 1);
    }

    /** An interface whose initialiser creates a reader before it assigns the second field. */
    interface Constants {
        Object FIRST = new ConstantsReader();
        Object SECOND = new Object();
    }

    /** Its initialiser looks whether the second field is assigned. */
    static final class ConstantsReader {
        static boolean seen = Constants.SECOND != null;
        static int writes = 0;
    }

    @Override
    String oneListUnderTwoNames() {
        return change(
                AliasOuter.x + " " + AliasList.FIRST, () -> AliasOuter.x = AliasOuter.x + 10);
    }

    /** Adds to the list by its first name, then creates an {@code AliasNested}. */
    static final class AliasOuter {
        static int x;
        static AliasNested created;

        static {
            x = 10;
            AliasList.FIRST.add("outer");
            created = new AliasNested();
        }
    }

    /** Two static fields that refer to one list. */
    static final class AliasList {
        static final List<String> FIRST = new ArrayList<>();
        static final List<String> SECOND = FIRST;
    }

    /** Adds to the list by its second name. */
    static final class AliasNested {
        static {
            AliasList.SECOND.add("nested");
        }
    }

    @Override
    String mutualPair() {
        return change(
                MutualStart.x + " " + MutualOther.y, () -> MutualStart.x = MutualStart.x + 100);
    }

    /** Reads {@code MutualOther}, whose initialiser reads this class. Is used first. */
    static final class MutualStart {
        static int x;

        static {
            x = MutualOther.y + 10;
        }
    }

    /** Its initialiser reads the field of the other class before that one is assigned: 0. */
    static final class MutualOther {
        static int y;

        static {
            y = MutualStart.x + 1;
        }
    }

    @Override
    String writeThatDependsOnCycle() {
        String cycle = ChoiceOuter.x + " " + ChoiceNested.y;
        ChoiceWriter.initialise();
        return change(cycle + " " + ChoiceThird.v, () -> ChoiceOuter.x = 20);
    }

    @Override
    String onlyFieldOfThatWrite() {
        return change("" + ChoiceThird.v, () -> ChoiceThird.v = ChoiceThird.v + 10);
    }

    /** Assigns its field, then creates a {@code ChoiceNested}. */
    static final class ChoiceOuter {
        static int x;
        static ChoiceNested created;

        static {
            x = 10;
            created = new ChoiceNested();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class ChoiceNested {
        static int y;

        static {
            y = ChoiceOuter.x + 1;
        }
    }

    /** Its field is 1 until {@code ChoiceWriter} assigns it. */
    static final class ChoiceThird {
        static int v = 1;
    }

    /** Runs after the cycle, and assigns the third class only if the cycle gave 11. */
    static final class ChoiceWriter {
        static {
            if (ChoiceNested.y == 11) {
                ChoiceThird.v = 6;
            }
        }

        /** Makes the JVM initialise this class. */
        static void initialise() {}
    }
}
