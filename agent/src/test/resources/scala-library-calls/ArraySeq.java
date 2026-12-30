package scala.collection.immutable;

import java.lang.reflect.Array;
import scala.Array$;
import scala.Function1;

/** A sequence that holds the array it is made from. The method map reads the elements. */
public abstract class ArraySeq implements Seq {
    public abstract Object unsafeArray();

    public abstract Object apply(int index);

    public abstract int length();

    @Override
    public int knownSize() {
        return length();
    }

    @Override
    public ArraySeq map(Function1<Object, Object> function) {
        Object[] made = new Object[length()];
        for (int i = 0; i < made.length; i++) {
            made[i] = function.apply(apply(i));
        }
        return ArraySeq$.MODULE$.unsafeWrapArray(made);
    }

    @Override
    public int copyToArray(Object array, int start, int length) {
        int copied =
                Math.max(Math.min(Math.min(length, length()), Array.getLength(array) - start), 0);
        if (copied > 0) {
            Array$.MODULE$.copy(unsafeArray(), 0, array, start, copied);
        }
        return copied;
    }
}
