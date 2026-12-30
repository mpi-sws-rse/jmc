package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcArrays;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;

import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Spliterator;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * The content of a {@link JmcVector} or a {@link JmcStack}, and the calls on it.
 *
 * <p>A call that is synchronized in the JDK holds the monitor of the vector here: the lock that JMC
 * keeps for a block {@code synchronized (vector)} and for {@code wait} and {@code notify}. So the
 * strategy orders all such calls, also two that only read. The JDK accesses three fields without the
 * monitor as well: {@code hasNext} and {@code hasMoreElements} read the number of elements, {@code
 * addAll} counts its modification, and a spliterator reads the elements and the number of
 * modifications. For these calls every write of the number of elements, of the number of
 * modifications and of an element is an event, in the order of the JDK, and so is every read of the
 * number of modifications. The other reads within the monitor are no events: all writes of the number
 * and of the elements hold the monitor.
 *
 * <p>Threads can share an iterator, an enumeration or a spliterator, and the JDK reads and writes its
 * position partly without the monitor. So every access to the fields of such an object is an event.
 *
 * <p>The events name this object, or the array of an element, and not the vector, whose hash code
 * depends on its content.
 *
 * <p>Outside a check there are no events. The calls hold the same lock there, which then keeps the
 * threads of the JVM apart.
 *
 * @param <E> the type of the elements
 */
final class JmcVectorContent<E> {

    private static final String OWNER =
            "org/mpi_sws/jmc/api/util/concurrent/JmcVectorContent";
    private static final String COUNT = "elementCount";
    private static final String MODIFICATIONS = "modCount";
    private static final String PARALLEL = "stream().parallel(), or trySplit of a spliterator";

    /** What a check does not cover in which the function that sorts a vector fails. */
    static final String SORT_LIMIT =
            "Vector.sort: the comparator, or compareTo of an element, has thrown an exception. The JDK"
                    + " can leave the elements partly sorted; here they stay in their order, and what"
                    + " the program does with a partly sorted vector is not covered.";

    /** What a check does not cover in which {@code sort} writes more than one element. */
    static final String SORT_ORDER_LIMIT =
            "While Vector.sort runs, a stream of the same vector can see other intermediate states than"
                    + " in Java.";

    /** The vector, whose monitor the calls hold and whose methods a subclass can override. */
    private final Vector<E> vector;

    private final int capacityIncrement;

    /** The elements, and {@code null} after them. A larger array takes its place when it is full. */
    private Object[] elementData;

    private int elementCount;

    private int modCount;

    /**
     * Creates the content of an empty vector.
     *
     * @param vector the vector
     * @param initialCapacity the length of the first array
     * @param capacityIncrement by how much a full array grows; 0 or less doubles it
     */
    JmcVectorContent(Vector<E> vector, int initialCapacity, int capacityIncrement) {
        this(vector, newArray(initialCapacity), 0, capacityIncrement);
    }

    /**
     * Creates the content of a vector with the elements of a collection.
     *
     * @param vector the vector
     * @param c the collection
     */
    JmcVectorContent(Vector<E> vector, Collection<? extends E> c) {
        this(vector, copy(c.toArray()));
    }

    private JmcVectorContent(Vector<E> vector, Object[] elements) {
        this(vector, elements, elements.length, 0);
    }

    private JmcVectorContent(Vector<E> vector, Object[] array, int count, int capacityIncrement) {
        this.vector = vector;
        this.capacityIncrement = capacityIncrement;
        this.elementData = array;
        JmcRuntimeUtils.created(vector);
        JmcRuntimeUtils.created(this);
        JmcRuntimeUtils.created(array);
        // The first events of the fields, so that no read comes before a write.
        writeCount(count);
        writeModifications(0);
    }

    private static Object[] newArray(int capacity) {
        if (capacity < 0) {
            throw new IllegalArgumentException("Illegal Capacity: " + capacity);
        }
        return new Object[capacity];
    }

    private static Object[] copy(Object[] a) {
        return Arrays.copyOf(a, a.length, Object[].class);
    }

    /** The content of a clone. The caller holds the monitor. */
    JmcVectorContent<E> copyFor(Vector<E> clone) {
        return new JmcVectorContent<>(
                clone, Arrays.copyOf(elementData, elementCount), elementCount, capacityIncrement);
    }

    // Events and the monitor

    /** Whether the calls raise events. Ends a thread that is left over from an earlier execution. */
    private static boolean isChecked() {
        Generation.exitIfLeftover();
        return JmcRefusal.inACheck();
    }

    private static boolean isJmt() {
        return JmcRuntime.strategy() instanceof JmtStrategy;
    }

    /** Runs a call with the monitor of the vector, which the calling thread may hold already. */
    <R> R locked(Supplier<R> call) {
        JmcRuntimeUtils.syncMethodLock(vector);
        try {
            return call.get();
        } finally {
            JmcRuntimeUtils.syncMethodUnLock(vector);
        }
    }

    private void runLocked(Runnable call) {
        locked(
                () -> {
                    call.run();
                    return null;
                });
    }

    private void readEvent(String field, String descriptor) {
        JmcRuntimeUtils.readEventWithoutYield(this, OWNER, field, descriptor);
    }

    private void writeEvent(Object value, String field, String descriptor) {
        JmcRuntimeUtils.writeEventWithoutYield(this, value, OWNER, field, descriptor);
    }

    /** Reads the number of elements without the monitor. */
    private int readCount() {
        if (!isChecked()) {
            return elementCount;
        }
        readEvent(COUNT, "I");
        Object actual = elementCount;
        return (Integer) JmcRuntimeUtils.yieldRead(actual);
    }

    private void writeCount(int value) {
        if (!isChecked()) {
            elementCount = value;
            return;
        }
        writeEvent(value, COUNT, "I");
        elementCount = value;
        JmcRuntime.yield();
    }

    private int readModifications() {
        if (!isChecked()) {
            return modCount;
        }
        readEvent(MODIFICATIONS, "I");
        Object actual = modCount;
        return (Integer) JmcRuntimeUtils.yieldRead(actual);
    }

    private void writeModifications(int value) {
        if (!isChecked()) {
            modCount = value;
            return;
        }
        writeEvent(value, MODIFICATIONS, "I");
        modCount = value;
        JmcRuntime.yield();
    }

    /** Counts a modification: a read and a write, as in the JDK. */
    private void modified() {
        writeModifications(readModifications() + 1);
    }

    private void checkModifications(int expected) {
        if (readModifications() != expected) {
            throw new ConcurrentModificationException();
        }
    }

    /** The name of the location of an element; the object of the location is the array. */
    private static String location(int index) {
        return "elementData[" + index + "]";
    }

    /** Reads an element without the monitor. */
    private E readElement(Object[] array, int index) {
        if (!isChecked()) {
            return element(array, index);
        }
        JmcRuntimeUtils.readEventWithoutYield(
                array, OWNER, location(index), "Ljava/lang/Object;");
        E element = element(array, index);
        JmcRuntime.yield();
        return element;
    }

    /**
     * Writes an element in place, since a spliterator can still use the array. Under the strategy
     * {@code jmt}, where no spliterator reads the elements, this is no event.
     */
    private void store(Object[] array, int index, Object element) {
        if (index < 0 || index >= array.length) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + index + " out of bounds for length " + array.length);
        }
        if (!isChecked() || isJmt()) {
            array[index] = element;
            return;
        }
        JmcRuntimeUtils.writeEventWithoutYield(
                array, element, OWNER, location(index), "Ljava/lang/Object;");
        array[index] = element;
        JmcRuntime.yield();
    }

    /** Moves elements within the array, one after the other, so that none is lost. */
    private void move(int from, int to, int length) {
        Object[] array = elementData;
        // fails as in the JDK if the indices are wrong, before anything is written
        System.arraycopy(array, from, array.clone(), to, length);
        for (int k = 0; k < length; k++) {
            int i = from < to ? length - 1 - k : k;
            store(array, to + i, array[from + i]);
        }
    }

    /** Clears the elements from {@code from} to before {@code to}. */
    private void setNull(Object[] array, int from, int to) {
        for (int i = from; i < to; i++) {
            store(array, i, null);
        }
    }

    /**
     * A number in an iterator, an enumeration or a spliterator. Every access is an event. The field is
     * an {@code int}, so a thread that gets the object in a data race, and does not see the write of the
     * constructor, reads 0 as in Java.
     */
    private static final class IntField {
        private static final String OWNER = JmcVectorContent.OWNER + "$IntField";
        private static final String NAME = "value";
        private static final String DESCRIPTOR = "I";

        private int value;

        IntField(int first) {
            JmcRuntimeUtils.created(this);
            set(first);
        }

        int get() {
            if (!isChecked()) {
                return value;
            }
            JmcRuntimeUtils.readEventWithoutYield(this, OWNER, NAME, DESCRIPTOR);
            Object actual = value;
            return (Integer) JmcRuntimeUtils.yieldRead(actual);
        }

        void set(int next) {
            if (!isChecked()) {
                value = next;
                return;
            }
            JmcRuntimeUtils.writeEventWithoutYield(this, next, OWNER, NAME, DESCRIPTOR);
            value = next;
            JmcRuntime.yield();
        }
    }

    /**
     * As {@link IntField}, for a reference.
     *
     * @param <T> the type of the value
     */
    private static final class Field<T> {
        private static final String OWNER = JmcVectorContent.OWNER + "$Field";
        private static final String NAME = "value";
        private static final String DESCRIPTOR = "Ljava/lang/Object;";

        private T value;

        Field(T first) {
            JmcRuntimeUtils.created(this);
            set(first);
        }

        @SuppressWarnings("unchecked")
        T get() {
            if (!isChecked()) {
                return value;
            }
            JmcRuntimeUtils.readEventWithoutYield(this, OWNER, NAME, DESCRIPTOR);
            Object actual = value;
            return (T) JmcRuntimeUtils.yieldRead(actual);
        }

        void set(T next) {
            if (!isChecked()) {
                value = next;
                return;
            }
            JmcRuntimeUtils.writeEventWithoutYield(this, next, OWNER, NAME, DESCRIPTOR);
            value = next;
            JmcRuntime.yield();
        }
    }

    @SuppressWarnings("unchecked")
    private E element(Object[] array, int index) {
        return (E) array[index];
    }

    /**
     * Takes a larger array. This is no event: only calls that hold the monitor use the reference, and
     * the elements stay as they are.
     */
    private void grow(int minCapacity) {
        int old = elementData.length;
        int length =
                old + Math.max(minCapacity - old, capacityIncrement > 0 ? capacityIncrement : old);
        // negative after an overflow
        elementData = Arrays.copyOf(elementData, length < 0 ? minCapacity : length);
        JmcRuntimeUtils.created(elementData);
    }

    static RuntimeException unsupported(String method) {
        String name = "java.util.Vector." + method;
        JmcRefusal.refuse(name);
        return new UnsupportedOperationException(name);
    }

    // The calls of the vector

    int size() {
        return locked(() -> elementCount);
    }

    int capacity() {
        return locked(() -> elementData.length);
    }

    void copyInto(Object[] target) {
        runLocked(() -> copyTo(target));
    }

    /**
     * Writes the elements to an array of the program, which are events if its elements are. As in the
     * JDK, those before an element that the array cannot hold are written.
     */
    private void copyTo(Object[] target) {
        ArrayStoreException failure = null;
        try {
            // fails as in the JDK, but writes to a copy
            System.arraycopy(
                    elementData, 0, target == null ? null : target.clone(), 0, elementCount);
        } catch (ArrayStoreException e) {
            failure = e;
        }
        for (int i = 0; i < elementCount; i++) {
            Object element = elementData[i];
            if (failure != null
                    && element != null
                    && !target.getClass().getComponentType().isInstance(element)) {
                throw failure;
            }
            JmcArrays.storeRef(target, i, element);
        }
    }

    Object[] toArray() {
        return locked(() -> Arrays.copyOf(elementData, elementCount));
    }

    @SuppressWarnings("unchecked")
    <T> T[] toArray(T[] a) {
        return locked(
                () -> {
                    if (a.length < elementCount) {
                        return (T[]) Arrays.copyOf(elementData, elementCount, a.getClass());
                    }
                    copyTo(a);
                    if (a.length > elementCount) {
                        JmcArrays.storeRef(a, elementCount, null);
                    }
                    return a;
                });
    }

    void trimToSize() {
        runLocked(
                () -> {
                    modified();
                    if (elementCount < elementData.length) {
                        elementData = Arrays.copyOf(elementData, elementCount);
                        JmcRuntimeUtils.created(elementData);
                    }
                });
    }

    void ensureCapacity(int minCapacity) {
        if (minCapacity <= 0) {
            // Only the monitor is taken.
            runLocked(() -> {});
            return;
        }
        runLocked(
                () -> {
                    modified();
                    if (minCapacity > elementData.length) {
                        grow(minCapacity);
                    }
                });
    }

    void setSize(int newSize) {
        runLocked(
                () -> {
                    modified();
                    if (newSize > elementData.length) {
                        grow(newSize);
                    }
                    setNull(elementData, newSize, elementCount);
                    writeCount(newSize);
                });
    }

    /** Not synchronized, as in the JDK. */
    Enumeration<E> elements() {
        return new Enumeration<>() {
            private final IntField next = new IntField(0);

            {
                JmcRuntimeUtils.created(this);
            }

            @Override
            public boolean hasMoreElements() {
                int i = next.get();
                return i < readCount();
            }

            @Override
            public E nextElement() {
                return locked(
                        () -> {
                            int i = next.get();
                            if (i >= elementCount) {
                                throw new NoSuchElementException("Vector Enumeration");
                            }
                            next.set(i + 1);
                            return element(elementData, i);
                        });
            }
        };
    }

    private static boolean isEqual(Object o, Object element) {
        return o == null ? element == null : o.equals(element);
    }

    int indexOf(Object o, int index) {
        return locked(
                () -> {
                    for (int i = index; i < elementCount; i++) {
                        if (isEqual(o, elementData[i])) {
                            return i;
                        }
                    }
                    return -1;
                });
    }

    int lastIndexOf(Object o) {
        return locked(() -> vector.lastIndexOf(o, elementCount - 1));
    }

    int lastIndexOf(Object o, int index) {
        return locked(
                () -> {
                    if (index >= elementCount) {
                        throw new IndexOutOfBoundsException(index + " >= " + elementCount);
                    }
                    for (int i = index; i >= 0; i--) {
                        if (isEqual(o, elementData[i])) {
                            return i;
                        }
                    }
                    return -1;
                });
    }

    /** Fails if there is no element at an index that is not negative; the array finds the others. */
    private void checkIndex(int index) {
        if (index >= elementCount) {
            throw new ArrayIndexOutOfBoundsException(index + " >= " + elementCount);
        }
    }

    E elementAt(int index) {
        return locked(
                () -> {
                    checkIndex(index);
                    return element(elementData, index);
                });
    }

    E get(int index) {
        return locked(
                () -> {
                    if (index >= elementCount) {
                        throw new ArrayIndexOutOfBoundsException(index);
                    }
                    return element(elementData, index);
                });
    }

    E firstElement() {
        return locked(
                () -> {
                    checkNotEmpty();
                    return element(elementData, 0);
                });
    }

    E lastElement() {
        return locked(
                () -> {
                    checkNotEmpty();
                    return element(elementData, elementCount - 1);
                });
    }

    private void checkNotEmpty() {
        if (elementCount == 0) {
            throw new NoSuchElementException();
        }
    }

    void setElementAt(E element, int index) {
        runLocked(
                () -> {
                    checkIndex(index);
                    store(elementData, index, element);
                });
    }

    E set(int index, E element) {
        return locked(
                () -> {
                    if (index >= elementCount) {
                        throw new ArrayIndexOutOfBoundsException(index);
                    }
                    E old = element(elementData, index);
                    store(elementData, index, element);
                    return old;
                });
    }

    /** Moves the elements after an index to the index; no event if there are none. */
    private void closeGap(int index) {
        int moved = elementCount - index - 1;
        if (moved > 0) {
            move(index + 1, index, moved);
        }
    }

    /** Takes the last element away. */
    private void dropLast() {
        int last = elementCount - 1;
        writeCount(last);
        setNull(elementData, last, last + 1);
    }

    void removeElementAt(int index) {
        runLocked(
                () -> {
                    checkIndex(index);
                    if (index < 0) {
                        throw new ArrayIndexOutOfBoundsException(index);
                    }
                    closeGap(index);
                    modified();
                    dropLast();
                });
    }

    /** As in the JDK, the modification is counted first, also if there is no such element. */
    E remove(int index) {
        return locked(
                () -> {
                    modified();
                    if (index >= elementCount) {
                        throw new ArrayIndexOutOfBoundsException(index);
                    }
                    E old = element(elementData, index);
                    closeGap(index);
                    dropLast();
                    return old;
                });
    }

    boolean removeElement(Object o) {
        return locked(
                () -> {
                    modified();
                    int index = vector.indexOf(o);
                    if (index < 0) {
                        return false;
                    }
                    vector.removeElementAt(index);
                    return true;
                });
    }

    void removeAllElements() {
        runLocked(
                () -> {
                    int before = elementCount;
                    writeCount(0);
                    setNull(elementData, 0, before);
                    modified();
                });
    }

    void insertElementAt(E element, int index) {
        runLocked(
                () -> {
                    if (index > elementCount) {
                        throw new ArrayIndexOutOfBoundsException(index + " > " + elementCount);
                    }
                    modified();
                    insert(index, new Object[] {element});
                });
    }

    void add(E element) {
        runLocked(
                () -> {
                    modified();
                    insert(elementCount, new Object[] {element});
                });
    }

    /** Inserts elements; the copy fails if the index is negative. */
    private void insert(int index, Object[] elements) {
        int before = elementCount;
        int count = before + elements.length;
        if (count > elementData.length) {
            grow(count);
        }
        if (index != before) {
            move(index, index + elements.length, before - index);
        }
        for (int i = 0; i < elements.length; i++) {
            store(elementData, index + i, elements[i]);
        }
        writeCount(count);
    }

    /** As in the JDK, the modification is counted before the monitor is taken. */
    boolean addAll(Collection<? extends E> c) {
        Object[] added = c.toArray();
        modified();
        if (added.length == 0) {
            return false;
        }
        runLocked(() -> insert(elementCount, added));
        return true;
    }

    boolean addAll(int index, Collection<? extends E> c) {
        return locked(
                () -> {
                    if (index < 0 || index > elementCount) {
                        throw new ArrayIndexOutOfBoundsException(index);
                    }
                    Object[] added = c.toArray();
                    modified();
                    if (added.length == 0) {
                        return false;
                    }
                    insert(index, added);
                    return true;
                });
    }

    boolean containsAll(Collection<?> c) {
        return locked(
                () -> {
                    for (Object o : c) {
                        if (!vector.contains(o)) {
                            return false;
                        }
                    }
                    return true;
                });
    }

    boolean removeAll(Collection<?> c) {
        Objects.requireNonNull(c);
        return removeIf(e -> c.contains(e));
    }

    boolean retainAll(Collection<?> c) {
        Objects.requireNonNull(c);
        return removeIf(e -> !c.contains(e));
    }

    boolean removeIf(Predicate<? super E> filter) {
        Objects.requireNonNull(filter);
        return locked(
                () -> {
                    int expected = readModifications();
                    Object[] array = elementData;
                    int end = elementCount;
                    boolean[] removed = new boolean[end];
                    int kept = 0;
                    int first = end;
                    for (int i = 0; i < end; i++) {
                        removed[i] = filter.test(element(array, i));
                        if (!removed[i]) {
                            kept++;
                        } else if (first == end) {
                            first = i;
                        }
                    }
                    checkModifications(expected);
                    if (kept == end) {
                        return false;
                    }
                    modified();
                    int to = first;
                    for (int i = first; i < end; i++) {
                        if (!removed[i]) {
                            store(array, to++, array[i]);
                        }
                    }
                    writeCount(kept);
                    setNull(array, kept, end);
                    return true;
                });
    }

    void removeRange(int from, int to) {
        runLocked(
                () -> {
                    modified();
                    int before = elementCount;
                    move(to, from, before - to);
                    int count = before - (to - from);
                    writeCount(count);
                    setNull(elementData, count, before);
                });
    }

    void forEach(Consumer<? super E> action) {
        runLocked(
                () -> {
                    Objects.requireNonNull(action);
                    int expected = readModifications();
                    Object[] array = elementData;
                    int size = elementCount;
                    for (int i = 0; readModifications() == expected && i < size; i++) {
                        action.accept(element(array, i));
                    }
                    checkModifications(expected);
                });
    }

    void replaceAll(UnaryOperator<E> operator) {
        runLocked(
                () -> {
                    Objects.requireNonNull(operator);
                    int expected = readModifications();
                    Object[] array = elementData;
                    int size = elementCount;
                    for (int i = 0; readModifications() == expected && i < size; i++) {
                        store(array, i, operator.apply(element(array, i)));
                    }
                    checkModifications(expected);
                    modified();
                });
    }

    /**
     * Sorts a copy in a check, and then writes the elements that have changed, from the first to the
     * last. The JDK writes in another order, and an element can have other values in between, so a
     * stream can see other states there; the report says so if more than one element is written, except
     * under the strategy {@code jmt}, which refuses these streams.
     */
    @SuppressWarnings("unchecked")
    void sort(Comparator<? super E> c) {
        runLocked(
                () -> {
                    int expected = readModifications();
                    Object[] array = elementData;
                    int size = elementCount;
                    if (!isChecked()) {
                        Arrays.sort((E[]) array, 0, size, c);
                    } else {
                        Object[] after = array.clone();
                        try {
                            Arrays.sort((E[]) after, 0, size, c);
                        } catch (RuntimeException | Error e) {
                            if (!isEndOfTask(e)) {
                                CheckLimits.note(SORT_LIMIT);
                            }
                            throw e;
                        }
                        int[] changed =
                                IntStream.range(0, size)
                                        .filter(i -> after[i] != array[i])
                                        .toArray();
                        if (changed.length > 1 && !isJmt()) {
                            CheckLimits.note(SORT_ORDER_LIMIT);
                        }
                        for (int i : changed) {
                            store(array, i, after[i]);
                        }
                    }
                    checkModifications(expected);
                    modified();
                });
    }

    /** Whether JMC ends the thread, and not the program. */
    private static boolean isEndOfTask(Throwable e) {
        return e instanceof ThreadExit
                || e instanceof HaltTaskException
                || e instanceof HaltExecutionException
                || e instanceof HaltCheckerException;
    }

    boolean isEqualTo(Object o) {
        return locked(
                () -> {
                    if (o == vector) {
                        return true;
                    }
                    if (!(o instanceof List)) {
                        return false;
                    }
                    Iterator<E> own = vector.listIterator();
                    Iterator<?> others = ((List<?>) o).listIterator();
                    while (own.hasNext() && others.hasNext()) {
                        if (!isEqual(own.next(), others.next())) {
                            return false;
                        }
                    }
                    return !(own.hasNext() || others.hasNext());
                });
    }

    int hashOfElements() {
        return locked(
                () -> {
                    int hash = 1;
                    for (E e : vector) {
                        hash = 31 * hash + (e == null ? 0 : e.hashCode());
                    }
                    return hash;
                });
    }

    String text() {
        return locked(
                () -> {
                    StringBuilder text = new StringBuilder("[");
                    String separator = "";
                    for (E e : vector) {
                        text.append(separator).append(e == vector ? "(this Collection)" : e);
                        separator = ", ";
                    }
                    return text.append(']').toString();
                });
    }

    Iterator<E> iterator() {
        return locked(() -> new Elements(0));
    }

    ListIterator<E> listIterator(int index) {
        return locked(
                () -> {
                    if (index < 0 || index > elementCount) {
                        throw new IndexOutOfBoundsException("Index: " + index);
                    }
                    return new Elements(index);
                });
    }

    /**
     * Fails if the vector was modified meanwhile. {@code hasNext} and some accesses of the other calls
     * do not hold the monitor, as in the JDK.
     */
    private final class Elements implements ListIterator<E> {
        private final IntField cursor;
        private final IntField last = new IntField(-1);
        private final IntField expected = new IntField(readModifications());

        /** The caller holds the monitor. */
        Elements(int index) {
            cursor = new IntField(index);
            JmcRuntimeUtils.created(this);
        }

        private boolean isUnmodified() {
            int now = readModifications();
            return now == expected.get();
        }

        private void checkUnmodified() {
            if (!isUnmodified()) {
                throw new ConcurrentModificationException();
            }
        }

        @Override
        public boolean hasNext() {
            int i = cursor.get();
            return i != readCount();
        }

        @Override
        public E next() {
            return locked(
                    () -> {
                        checkUnmodified();
                        int i = cursor.get();
                        if (i >= elementCount) {
                            throw new NoSuchElementException();
                        }
                        cursor.set(i + 1);
                        last.set(i);
                        return element(elementData, i);
                    });
        }

        @Override
        public boolean hasPrevious() {
            return cursor.get() != 0;
        }

        @Override
        public E previous() {
            return locked(
                    () -> {
                        checkUnmodified();
                        int i = cursor.get() - 1;
                        if (i < 0) {
                            throw new NoSuchElementException();
                        }
                        cursor.set(i);
                        last.set(i);
                        return element(elementData, i);
                    });
        }

        @Override
        public int nextIndex() {
            return cursor.get();
        }

        @Override
        public int previousIndex() {
            return cursor.get() - 1;
        }

        private void checkLast() {
            if (last.get() == -1) {
                throw new IllegalStateException();
            }
        }

        @Override
        public void remove() {
            checkLast();
            runLocked(
                    () -> {
                        checkUnmodified();
                        int i = last.get();
                        vector.remove(i);
                        expected.set(readModifications());
                    });
            cursor.set(last.get());
            last.set(-1);
        }

        @Override
        public void set(E e) {
            checkLast();
            runLocked(
                    () -> {
                        checkUnmodified();
                        int i = last.get();
                        vector.set(i, e);
                    });
        }

        @Override
        public void add(E e) {
            int i = cursor.get();
            runLocked(
                    () -> {
                        checkUnmodified();
                        vector.add(i, e);
                        expected.set(readModifications());
                    });
            cursor.set(i + 1);
            last.set(-1);
        }

        @Override
        public void forEachRemaining(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            runLocked(
                    () -> {
                        int size = elementCount;
                        int i = cursor.get();
                        if (i >= size) {
                            return;
                        }
                        Object[] array = elementData;
                        while (i < size && isUnmodified()) {
                            action.accept(element(array, i));
                            i++;
                        }
                        cursor.set(i);
                        last.set(i - 1);
                        checkUnmodified();
                    });
        }
    }

    Spliterator<E> spliterator() {
        return new Remaining();
    }

    /**
     * Takes the array at its first use and reads it without the monitor afterwards. Not supported under
     * the strategy {@code jmt}, for which the copy in a larger array would need events as well.
     */
    private final class Remaining implements Spliterator<E> {
        private final Field<Object[]> array = new Field<>(null);
        private final IntField index = new IntField(0);
        private final IntField fence = new IntField(-1);
        private final IntField expected = new IntField(0);

        private Remaining() {
            JmcRuntimeUtils.created(this);
        }

        private int fence() {
            int end = fence.get();
            if (end >= 0) {
                return end;
            }
            if (isChecked() && isJmt()) {
                throw unsupported("spliterator under jmt");
            }
            return locked(
                    () -> {
                        array.set(elementData);
                        expected.set(readModifications());
                        int count = elementCount;
                        fence.set(count);
                        return count;
                    });
        }

        private void checkUnmodified() {
            int now = readModifications();
            if (now != expected.get()) {
                throw new ConcurrentModificationException();
            }
        }

        @Override
        public boolean tryAdvance(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            int end = fence();
            int i = index.get();
            if (i >= end) {
                return false;
            }
            index.set(i + 1);
            action.accept(readElement(array.get(), i));
            checkUnmodified();
            return true;
        }

        @Override
        public void forEachRemaining(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            int end = fence();
            Object[] elements = array.get();
            int i = index.get();
            index.set(end);
            for (; i < end; i++) {
                action.accept(readElement(elements, i));
            }
            checkUnmodified();
        }

        /** Called by a parallel stream, whose threads JMC does not control. */
        @Override
        public Spliterator<E> trySplit() {
            throw unsupported(PARALLEL);
        }

        @Override
        public long estimateSize() {
            int end = fence();
            return end - index.get();
        }

        @Override
        public int characteristics() {
            return Spliterator.ORDERED | Spliterator.SIZED | Spliterator.SUBSIZED;
        }
    }

    /**
     * A sequential stream. Whether the program has made it parallel is asked when it runs: one element
     * is not split, but later stages can have more.
     */
    Stream<E> stream() {
        Spliterator<E> elements = vector.spliterator();
        AtomicReference<Stream<E>> stream = new AtomicReference<>();
        stream.set(
                StreamSupport.stream(
                        () -> {
                            if (stream.get().isParallel()) {
                                throw unsupported(PARALLEL);
                            }
                            return elements;
                        },
                        elements.characteristics(),
                        false));
        return stream.get();
    }
}
