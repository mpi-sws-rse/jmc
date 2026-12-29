package com.example;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.SerializedLambda;
import java.util.Arrays;
import java.util.Formatter;
import java.util.Locale;
import org.other.Reader;
import scala.Function1;
import scala.collection.OtherOps$;
import scala.collection.StringOps$;
import scala.collection.immutable.ArraySeq$;
import scala.collection.immutable.Seq;
import scala.reflect.ClassTag;
import scala.runtime.LambdaDeserialize;

/** The programs of the test, each a class of its own. All but {@code FormatRacy} are right. */
public final class Programs {

    private static void check(Object expected, Object found) {
        if (!expected.equals(found)) {
            throw new AssertionError("expected " + expected + ", found " + found);
        }
    }

    /** The sequence has the array itself. */
    private static Seq wrapped(Object[] array) {
        return ArraySeq$.MODULE$.unsafeWrapArray(array);
    }

    private static void format() {
        check(
                "a-1",
                StringOps$.MODULE$.format$extension("%s-%d", wrapped(new Object[] {"a", 1})));
    }

    /** The array is a parameter, so this method does not show who else has it. */
    private static String formatted(String format, Object[] arguments) {
        return String.format(format, arguments);
    }

    private static int size(Object[] elements) {
        return Arrays.asList(elements).size();
    }

    public static final class Format implements Runnable {
        @Override
        public void run() {
            format();
        }
    }

    public static final class FormatLocal implements Runnable {
        @Override
        public void run() {
            check(
                    "a-1",
                    StringOps$.MODULE$.formatLocal$extension(
                            "%s-%d", Locale.ROOT, wrapped(new Object[] {"a", 1})));
        }
    }

    public static final class FormatThenAnotherCall implements Runnable {
        @Override
        public void run() {
            format();
            check(2, size(new Object[] {"a", 1}));
        }
    }

    public static final class AnotherCallThenFormat implements Runnable {
        @Override
        public void run() {
            check(2, size(new Object[] {"a", 1}));
            format();
        }
    }

    public static final class FormatInTheProgram implements Runnable {
        @Override
        public void run() {
            check("a-1", formatted("%s-%d", new Object[] {"a", 1}));
        }
    }

    public static final class FormatInBoth implements Runnable {
        @Override
        public void run() {
            format();
            check("a-1", formatted("%s-%d", new Object[] {"a", 1}));
        }
    }

    /** The method has the name of the one in the library, but its class is one of the program. */
    public static final class SameNameInTheProgram implements Runnable {
        @Override
        public void run() {
            check("a-1", format$extension("%s-%d", new Object[] {"a", 1}));
        }

        private static String format$extension(String format, Object[] arguments) {
            return String.format(format, arguments);
        }
    }

    /** Another method of String, in a method of the library with the name format$extension. */
    public static final class JoinInTheMethod implements Runnable {
        @Override
        public void run() {
            check(
                    "a-b",
                    StringOps$.MODULE$.format$extension("-", new CharSequence[] {"a", "b"}));
        }
    }

    /** A method format of another class, in a method of the library with the name format$extension. */
    public static final class FormatterInTheMethod implements Runnable {
        @Override
        public void run() {
            check(
                    "a-1",
                    StringOps$.MODULE$.format$extension(
                            new Formatter(), "%s-%d", new Object[] {"a", 1}));
        }
    }

    /** String.format in another method of the same class. */
    public static final class FormatInAnotherMethod implements Runnable {
        @Override
        public void run() {
            check(
                    "a-1",
                    StringOps$.MODULE$.other$extension("%s-%d", new Object[] {"a", 1}));
        }
    }

    /** String.format in a method with the same name of another class of the library. */
    public static final class FormatInAnotherClass implements Runnable {
        @Override
        public void run() {
            check(
                    "a-1",
                    OtherOps$.MODULE$.format$extension("%s-%d", new Object[] {"a", 1}));
        }
    }

    static final class Shared {
        String text;
    }

    /**
     * One thread formats the elements of the array; the other one writes the second element, which is
     * 1 before and 2 after. Returns the number in the text.
     */
    private static int formatWhileWritten(Object[] array, Seq arguments) {
        // The library is used first by one thread alone.
        format();
        Shared shared = new Shared();
        Thread formatting =
                new Thread(
                        () ->
                                shared.text =
                                        StringOps$.MODULE$.format$extension("%s-%d", arguments));
        Thread writing = new Thread(() -> array[1] = 2);
        formatting.start();
        writing.start();
        try {
            formatting.join();
            writing.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return Integer.parseInt(shared.text.substring(2));
    }

    /** Right, since it does not say which number it expects; prints each one that it finds. */
    public static final class FormatWhileWritten implements Runnable {
        @Override
        public void run() {
            Object[] array = {"a", 1};
            System.out.println("SEEN_" + formatWhileWritten(array, wrapped(array)) + "=true");
        }
    }

    /** Wrong: the number can be 2. */
    public static final class FormatRacy implements Runnable {
        @Override
        public void run() {
            Object[] array = {"a", 1};
            check(1, formatWhileWritten(array, wrapped(array)));
        }
    }

    /** A sequence of the program that gives its own array to everybody. */
    private static final class Sharing implements Seq {
        private final Object[] array;

        Sharing(Object[] array) {
            this.array = array;
        }

        @Override
        public Object map(Function1<Object, Object> function) {
            return this;
        }

        @Override
        public Object toArray(ClassTag tag) {
            return array;
        }

        @Override
        public int knownSize() {
            return array.length;
        }

        @Override
        public int copyToArray(Object to, int start, int length) {
            throw new UnsupportedOperationException();
        }
    }

    /** Has the same race as FormatWhileWritten, on the array of a sequence of its own. */
    public static final class FormatOfASharingSeq implements Runnable {
        @Override
        public void run() {
            Object[] array = {"a", 1};
            formatWhileWritten(array, new Sharing(array));
        }
    }

    public static final class ReaderOutside implements Runnable {
        @Override
        public void run() {
            check(true, Reader.sees());
        }
    }

    /** A function without a captured value is written and read. */
    public static final class Deserialize implements Runnable {
        @Override
        public void run() {
            check(8, copy(Deserialize.class, "(Ljava/lang/Object;)Ljava/lang/Object;").apply(7));
        }

        private static Object body(Object argument) {
            return (Integer) argument + 1;
        }

        /** The JDK calls it by reflection when it reads the function. */
        private static Object $deserializeLambda$(SerializedLambda serialized) throws Throwable {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            MethodHandle body =
                    lookup.findStatic(
                            Deserialize.class,
                            "body",
                            MethodType.methodType(Object.class, Object.class));
            return new LambdaDeserialize(lookup, new MethodHandle[] {body})
                    .deserializeLambda(serialized);
        }
    }

    /** A function with a captured value is written and read. */
    public static final class DeserializeWithAValue implements Runnable {
        @Override
        public void run() {
            Function1<Object, Object> copy =
                    copy(
                            DeserializeWithAValue.class,
                            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                            3);
            check(10, copy.apply(7));
        }

        private static Object body(Object captured, Object argument) {
            return (Integer) captured + (Integer) argument;
        }

        /** The JDK calls it by reflection when it reads the function. */
        private static Object $deserializeLambda$(SerializedLambda serialized) throws Throwable {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            MethodHandle body =
                    lookup.findStatic(
                            DeserializeWithAValue.class,
                            "body",
                            MethodType.methodType(Object.class, Object.class, Object.class));
            return new LambdaDeserialize(lookup, new MethodHandle[] {body})
                    .deserializeLambda(serialized);
        }
    }

    /**
     * Writes what the JDK writes for a function whose body is the method {@code body} of the class, and
     * reads it. An exception on the way is not a failed assertion.
     */
    @SuppressWarnings("unchecked")
    private static Function1<Object, Object> copy(
            Class<?> type, String descriptor, Object... captured) {
        String one = "(Ljava/lang/Object;)Ljava/lang/Object;";
        SerializedLambda written =
                new SerializedLambda(
                        type,
                        "scala/Function1",
                        "apply",
                        one,
                        MethodHandleInfo.REF_invokeStatic,
                        type.getName().replace('.', '/'),
                        "body",
                        descriptor,
                        one,
                        captured);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(written);
            }
            try (ObjectInputStream in =
                    new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                return (Function1<Object, Object>) in.readObject();
            }
        } catch (Exception e) {
            throw new IllegalStateException("not read", e);
        }
    }
}
