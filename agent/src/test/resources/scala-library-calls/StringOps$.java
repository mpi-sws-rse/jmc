package scala.collection;

import java.util.Formatter;
import java.util.Locale;
import scala.collection.immutable.Seq;
import scala.math.ScalaNumber;
import scala.reflect.ClassTag$;

/**
 * The methods {@code format$extension} and {@code formatLocal$extension} with a sequence have the
 * calls of Scala 2.13.16. The other methods with an array are not in the library: the test needs them
 * to see that nothing but {@code String.format} in these two methods is without a mark.
 */
public final class StringOps$ {
    public static final StringOps$ MODULE$ = new StringOps$();

    public Object unwrapArg$extension(String format, Object argument) {
        return argument instanceof ScalaNumber ? ((ScalaNumber) argument).unwrapped() : argument;
    }

    public String format$extension(String format, Seq arguments) {
        return String.format(
                format,
                (Object[])
                        ((IterableOnceOps)
                                        arguments.map(
                                                argument -> unwrapArg$extension(format, argument)))
                                .toArray(ClassTag$.MODULE$.AnyRef()));
    }

    public String formatLocal$extension(String format, Locale locale, Seq arguments) {
        return String.format(
                locale,
                format,
                (Object[])
                        ((IterableOnceOps)
                                        arguments.map(
                                                argument -> unwrapArg$extension(format, argument)))
                                .toArray(ClassTag$.MODULE$.AnyRef()));
    }

    /** Not in the library: another method of {@code String}. */
    public String format$extension(String separator, CharSequence[] parts) {
        return String.join(separator, parts);
    }

    /** Not in the library: a method {@code format} of another class. */
    public String format$extension(Formatter formatter, String format, Object[] arguments) {
        return formatter.format(format, arguments).toString();
    }

    /** Not in the library: {@code String.format} in another method. */
    public String other$extension(String format, Object[] arguments) {
        return String.format(format, arguments);
    }
}
