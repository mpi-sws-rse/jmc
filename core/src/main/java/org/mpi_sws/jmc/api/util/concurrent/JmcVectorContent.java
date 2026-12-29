package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcArrays;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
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
 * modifications. For these calls every write of the three fields is an event, in the order of the
 * JDK, and so is every read of the number of modifications. The other reads within the monitor are no
 * events: all writes of the number and of the elements hold the monitor.
 *
 * <p>The events name this object and not the vector, whose hash code depends on its content.
 *
 * <p>Outside a check there are no events, and the calls hold the monitor of the JVM.
 *
 * @param <E> the type of the elements
 */
final class JmcVectorContent<E> {

    private static final String OWNER =
            "org/mpi_sws/jmc/api/util/concurrent/JmcVectorContent";
    private static final String ELEMENTS = "elementData";
    private static final String COUNT = "elementCount";
    private static final String MODIFICATIONS = "modCount";
    private static final String PARALLEL = "stream().parallel(), or trySplit of a spliterator";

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
        // The first events of the fields, so that no read comes before a write.
        put(array, count);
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

    /** Runs a call with the monitor of the vector, which the calling thread may hold already. */
    <R> R locked(Supplier<R> call) {
        if (!isChecked()) {
            synchronized (vector) {
                return call.get();
            }
        }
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

    /** Reads an element without the monitor. */
    private E readElement(Object[] array, int index) {
        if (!isChecked()) {
            return element(array, index);
        }
        readEvent(ELEMENTS, "[Ljava/lang/Object;");
        E element = element(array, index);
        JmcRuntime.yield();
        return element;
    }

    /**
     * Changes elements in place, since a spliterator can still use the array: one write event.
     *
     * @param array the array
     * @param content what it holds afterwards; it can be the array itself
     */
    private void store(Object[] array, Object[] content) {
        if (!isChecked()) {
            System.arraycopy(content, 0, array, 0, content.length);
            return;
        }
        writeEvent(array, ELEMENTS, "[Ljava/lang/Object;");
        System.arraycopy(content, 0, array, 0, content.length);
        JmcRuntime.yield();
    }

    /** The first event of the elements. */
    private void put(Object[] array, int count) {
        store(array, Arrays.copyOf(array, count));
    }

    private void set(Object[] array, int index, Object element) {
        Object[] after = array.clone();
        after[index] = element;
        store(array, after);
    }

    /** Clears the elements from {@code from} to before {@code to}. */
    private void setNull(Object[] array, int from, int to) {
        if (from < to) {
            Object[] after = array.clone();
            Arrays.fill(after, from, to, null);
            store(array, after);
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
        runLocked(
                () -> {
                    if (target.length < elementCount) {
                        throw new ArrayIndexOutOfBoundsException(
                                "last destination index "
                                        + elementCount
                                        + " out of bounds for length "
                                        + target.length);
                    }
                    copyTo(target);
                });
    }

    /** Writes the elements to an array of the program, which are events if its elements are. */
    private void copyTo(Object[] target) {
        for (int i = 0; i < elementCount; i++) {
            JmcArrays.storeRef(target, i, elementData[i]);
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
                    if (newSize < 0) {
                        throw new ArrayIndexOutOfBoundsException(newSize);
                    }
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
            private int next;

            @Override
            public boolean hasMoreElements() {
                return next < readCount();
            }

            @Override
            public E nextElement() {
                return locked(
                        () -> {
                            if (next >= elementCount) {
                                throw new NoSuchElementException("Vector Enumeration");
                            }
                            return element(elementData, next++);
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
                    set(elementData, index, element);
                });
    }

    E set(int index, E element) {
        return locked(
                () -> {
                    if (index >= elementCount) {
                        throw new ArrayIndexOutOfBoundsException(index);
                    }
                    E old = element(elementData, index);
                    set(elementData, index, element);
                    return old;
                });
    }

    /** Moves the elements after an index to the index; no event if there are none. */
    private void closeGap(int index) {
        int moved = elementCount - index - 1;
        if (moved > 0) {
            Object[] after = elementData.clone();
            System.arraycopy(after, index + 1, after, index, moved);
            store(elementData, after);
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
        Object[] after = elementData.clone();
        System.arraycopy(after, index, after, index + elements.length, before - index);
        System.arraycopy(elements, 0, after, index, elements.length);
        store(elementData, after);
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
                    Object[] after = array.clone();
                    int to = first;
                    for (int i = first; i < end; i++) {
                        if (!removed[i]) {
                            after[to++] = array[i];
                        }
                    }
                    if (to > first) {
                        store(array, after);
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
                    Object[] after = elementData.clone();
                    System.arraycopy(after, to, after, from, before - to);
                    store(elementData, after);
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
                        set(array, i, operator.apply(element(array, i)));
                    }
                    checkModifications(expected);
                    modified();
                });
    }

    @SuppressWarnings("unchecked")
    void sort(Comparator<? super E> c) {
        runLocked(
                () -> {
                    int expected = readModifications();
                    Object[] array = elementData;
                    Object[] after = array.clone();
                    Arrays.sort((E[]) after, 0, elementCount, c);
                    if (elementCount > 1) {
                        store(array, after);
                    }
                    checkModifications(expected);
                    modified();
                });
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

    /** Fails if the vector was modified meanwhile; {@code hasNext} does not hold the monitor. */
    private final class Elements implements ListIterator<E> {
        private int cursor;
        private int last = -1;
        private int expected = readModifications();

        /** The caller holds the monitor. */
        Elements(int index) {
            cursor = index;
        }

        @Override
        public boolean hasNext() {
            return cursor != readCount();
        }

        @Override
        public E next() {
            return locked(
                    () -> {
                        checkModifications(expected);
                        int i = cursor;
                        if (i >= elementCount) {
                            throw new NoSuchElementException();
                        }
                        cursor = i + 1;
                        last = i;
                        return element(elementData, i);
                    });
        }

        @Override
        public boolean hasPrevious() {
            return cursor != 0;
        }

        @Override
        public E previous() {
            return locked(
                    () -> {
                        checkModifications(expected);
                        int i = cursor - 1;
                        if (i < 0) {
                            throw new NoSuchElementException();
                        }
                        cursor = i;
                        last = i;
                        return element(elementData, i);
                    });
        }

        @Override
        public int nextIndex() {
            return cursor;
        }

        @Override
        public int previousIndex() {
            return cursor - 1;
        }

        private void checkLast() {
            if (last == -1) {
                throw new IllegalStateException();
            }
        }

        @Override
        public void remove() {
            checkLast();
            runLocked(
                    () -> {
                        checkModifications(expected);
                        vector.remove(last);
                        expected = readModifications();
                    });
            cursor = last;
            last = -1;
        }

        @Override
        public void set(E e) {
            checkLast();
            runLocked(
                    () -> {
                        checkModifications(expected);
                        vector.set(last, e);
                    });
        }

        @Override
        public void add(E e) {
            int i = cursor;
            runLocked(
                    () -> {
                        checkModifications(expected);
                        vector.add(i, e);
                        expected = readModifications();
                    });
            cursor = i + 1;
            last = -1;
        }

        @Override
        public void forEachRemaining(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            runLocked(
                    () -> {
                        int size = elementCount;
                        int i = cursor;
                        if (i >= size) {
                            return;
                        }
                        Object[] array = elementData;
                        while (i < size && readModifications() == expected) {
                            action.accept(element(array, i));
                            i++;
                        }
                        cursor = i;
                        last = i - 1;
                        checkModifications(expected);
                    });
        }
    }

    Spliterator<E> spliterator() {
        return new Remaining();
    }

    /**
     * Takes the array at its first use and reads it without the monitor afterwards. Under the strategy
     * {@code jmt}, for which the array is one location, this is not supported.
     */
    private final class Remaining implements Spliterator<E> {
        private Object[] array;
        private int index;
        private int fence = -1;
        private int expected;

        private int fence() {
            if (fence < 0) {
                if (isChecked() && JmcRuntime.strategy() instanceof JmtStrategy) {
                    throw unsupported("spliterator under jmt");
                }
                runLocked(
                        () -> {
                            array = elementData;
                            expected = readModifications();
                            fence = elementCount;
                        });
            }
            return fence;
        }

        @Override
        public boolean tryAdvance(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            if (index >= fence()) {
                return false;
            }
            int i = index;
            index = i + 1;
            action.accept(readElement(array, i));
            checkModifications(expected);
            return true;
        }

        @Override
        public void forEachRemaining(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            int end = fence();
            int i = index;
            index = end;
            for (; i < end; i++) {
                action.accept(readElement(array, i));
            }
            checkModifications(expected);
        }

        /** Called by a parallel stream, whose threads JMC does not control. */
        @Override
        public Spliterator<E> trySplit() {
            throw unsupported(PARALLEL);
        }

        @Override
        public long estimateSize() {
            return fence() - index;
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
