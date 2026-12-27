package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;

/** Which final fields can be read before they are written; by hand for each class. */
class EarlyFinalFieldsTest {

    static Object somewhere;

    static void take(Object object) {}

    static Set<String> early(Class<?> type) throws IOException {
        ClassReader reader = new ClassReader(type.getName());
        ClassHierarchy hierarchy =
                new ClassHierarchy(
                        reader, type.getClassLoader(), name -> true, name -> null);
        return new EarlyFinalFields(hierarchy).of(reader);
    }

    static class Plain {
        final int a;
        final long b;
        static final Object C = new Object();

        Plain(int a) {
            this.a = a;
            this.b = this.a + 1;
        }
    }

    record Pair(int a, List<String> b) {
        Pair {
            b = List.copyOf(b);
        }
    }

    static class StoredBetween {
        final int before;
        final int after;

        StoredBetween() {
            before = 1;
            somewhere = this;
            after = 2;
        }
    }

    static class InOneBranch {
        final int a;

        InOneBranch(boolean out) {
            if (out) {
                take(this);
            }
            a = 1;
        }
    }

    static class AfterTheReturn {
        final int a;

        AfterTheReturn(boolean out) {
            if (out) {
                a = 1;
                take(this);
            } else {
                a = 2;
            }
        }
    }

    static class ByALocalVariable {
        final int a;

        ByALocalVariable(boolean first) {
            Object object = first ? this : new Object();
            take(object);
            a = 1;
        }
    }

    static class InAnArray {
        final int a;

        InAnArray() {
            Object[] all = {this};
            a = all.length;
        }
    }

    static class InALambda {
        final Runnable first;
        final int a;

        InALambda() {
            first = () -> take(this);
            a = 1;
        }
    }

    static class InTheHandler {
        final int a;

        InTheHandler() {
            int value;
            try {
                take(this);
                value = 1;
            } catch (RuntimeException e) {
                value = 2;
            }
            a = value;
        }
    }

    static class OnlyLocks {
        final int a;

        OnlyLocks(Object other) {
            synchronized (this) {
                a = other == this ? 1 : 2;
            }
        }
    }

    static class Out {
        Out() {
            take(this);
        }

        Out(int quiet) {}
    }

    static class OfSuper extends Out {
        final int a;

        OfSuper() {
            super();
            a = 1;
        }
    }

    static class OfQuietSuper extends Out {
        final int a;

        OfQuietSuper() {
            super(1);
            a = 1;
        }
    }

    static class ByTwoSteps extends OfSuper {
        final int b;

        ByTwoSteps() {
            b = 1;
        }
    }

    static class Delegates {
        final int a;

        Delegates() {
            this(1);
            take(this);
        }

        Delegates(int a) {
            this.a = a;
        }
    }

    static class Failure extends IllegalStateException {
        final int code;

        Failure(int code) {
            super("code " + code);
            this.code = code;
        }
    }

    static class Worker extends Thread {
        final int id;

        Worker(int id) {
            this.id = id;
        }
    }

    class Inner {
        final int a;

        Inner() {
            take(this);
            a = 1;
        }
    }

    @Test
    void writtenBeforeAnyoneElseHasTheObject() throws IOException {
        for (Class<?> type :
                List.of(
                        Plain.class,
                        Pair.class,
                        AfterTheReturn.class,
                        OnlyLocks.class,
                        OfQuietSuper.class,
                        Delegates.class,
                        Failure.class,
                        Worker.class)) {
            assertEquals(Set.of(), early(type), type.getSimpleName());
        }
    }

    @Test
    void writtenAfterTheObjectWasLetOut() throws IOException {
        assertEquals(Set.of("after"), early(StoredBetween.class));
        for (Class<?> type :
                List.of(
                        InOneBranch.class,
                        ByALocalVariable.class,
                        InAnArray.class,
                        InTheHandler.class,
                        OfSuper.class,
                        Inner.class)) {
            assertEquals(Set.of("a"), early(type), type.getSimpleName());
        }
        assertEquals(Set.of("b"), early(ByTwoSteps.class));
        // The lambda has the object when it is made, before it is stored.
        assertEquals(Set.of("first", "a"), early(InALambda.class));
    }
}
