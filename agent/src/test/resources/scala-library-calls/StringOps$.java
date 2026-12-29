package scala.collection;

import java.util.Locale;
import scala.collection.immutable.Seq;
import scala.reflect.ClassTag$;

/** The two methods get an array that is made for the call, by a method of the sequence. */
public final class StringOps$ {
    public static final StringOps$ MODULE$ = new StringOps$();

    public String format$extension(String format, Seq arguments) {
        return String.format(format, (Object[]) arguments.toArray(ClassTag$.MODULE$.AnyRef()));
    }

    public String formatLocal$extension(String format, Locale locale, Seq arguments) {
        return String.format(
                locale, format, (Object[]) arguments.toArray(ClassTag$.MODULE$.AnyRef()));
    }
}
