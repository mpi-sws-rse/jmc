package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcArrayMethods;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Spliterator;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Replacement of {@link CopyOnWriteArrayList} whose accesses are visible to the strategy.
 *
 * <p>The content is one field that refers to an array that is never modified. A call that only
 * reads the list raises one read event on that field and works on the array it got; iterators and
 * spliterators do the same, and the accesses to their positions are events too, since threads can
 * share them. A call that may modify the list is a critical section of the list's lock: a read
 * event, and a write event if the JDK's method would store a new array.
 * The write is never raised without the read before it, because the result of a modifying call
 * depends on the calls before it.
 *
 * <p>The class extends the JDK's class, so an instance can be used wherever the JDK's type is
 * expected, and only instance creations have to be rewritten. Every public method is overridden,
 * also those of the interfaces; the list inherited from the superclass stays empty. The methods
 * that JDK 21 adds are declared as well.
 *
 * <p>{@code subList}, {@code reversed}, parallel streams, {@code trySplit} of a spliterator and
 * serialization are not supported and throw an error, also outside a check.
 *
 * <p>As in the JDK, {@code isEmpty}, {@code contains}, {@code toArray(IntFunction)}, {@code stream}
 * and the methods that add or remove the first or the last element call other methods of the list,
 * which a subclass can override.
 *
 * <p>A check can hang if a class of the JDK calls the list while it holds a monitor that another
 * thread needs, such as {@code StringBuffer.append(list)} or {@code System.out.println(list)}. For
 * this reason {@code Collections.synchronizedList(list)} is refused in a check; a wrapper made before
 * the check, or around a view of the list, is not noticed.
 *
 * @param <E> the type of the elements
 */
public class JmcCopyOnWriteArrayList<E> extends CopyOnWriteArrayList<E> {

    private static final String OWNER =
            "org/mpi_sws/jmc/api/util/concurrent/JmcCopyOnWriteArrayList$Cell";
    private static final String FIELD = "array";
    private static final String DESCRIPTOR = "[Ljava/lang/Object;";
    private static final String PARALLEL = "stream().parallel(), or trySplit of a spliterator";

    /**
     * Holds the content. The events name this object and not the list, whose hash code depends on
     * its content.
     */
    private static final class Cell {
        /** The array is never modified after it has been stored here. */
        private volatile Object[] array;

        Cell() {
            JmcRuntimeUtils.created(this);
        }
    }

    private transient Cell cell = new Cell();

    /** Held by every call that may modify the list. */
    private transient JmcReentrantLock lock;

    /** The thread that holds the lock, which may modify the list again from a callback. */
    private transient volatile Thread owner;

    /** Creates an empty list. */
    public JmcCopyOnWriteArrayList() {
        this(new Object[0], true);
    }

    /**
     * Creates a list of the elements of a collection.
     *
     * @param c the collection
     */
    public JmcCopyOnWriteArrayList(Collection<? extends E> c) {
        this(copy(c.toArray()), true);
    }

    /**
     * Creates a list of the elements of an array. Reading them is one event for each, as in a loop of
     * the program, if the accesses to array elements are events.
     *
     * @param toCopyIn the array, which is copied
     */
    public JmcCopyOnWriteArrayList(E[] toCopyIn) {
        this(copy((Object[]) JmcArrayMethods.readAll(toCopyIn)), true);
    }

    private JmcCopyOnWriteArrayList(Object[] content, boolean owned) {
        this.lock = new JmcReentrantLock();
        storeNew(content);
    }

    private static Object[] copy(Object[] a) {
        return Arrays.copyOf(a, a.length, Object[].class);
    }

    /** Reads the content: one read event. */
    private Object[] load() {
        JmcRuntimeUtils.readEventWithoutYield(cell, OWNER, FIELD, DESCRIPTOR);
        Object[] actual = cell.array;
        return (Object[]) JmcRuntimeUtils.yieldRead(actual);
    }

    /** As {@link #store}, for an array that the calling task has just made. */
    private void storeNew(Object[] content) {
        JmcRuntimeUtils.created(content);
        store(content);
    }

    /** Replaces the content: one write event. */
    private void store(Object[] content) {
        JmcRuntimeUtils.writeEventWithoutYield(cell, content, OWNER, FIELD, DESCRIPTOR);
        cell.array = content;
        JmcRuntime.yield();
    }

    /** A view of the content for calls that only read. */
    @SuppressWarnings("unchecked")
    private List<E> snapshot() {
        return Collections.unmodifiableList((List<E>) Arrays.asList(load()));
    }

    /**
     * Runs a modification on a copy of the content.
     *
     * @param change modifies the copy and returns the result of the call
     * @param stores whether the JDK's method stores a new array, given the result
     */
    private <R> R modify(Function<ArrayList<E>, R> change, Predicate<R> stores) {
        return modify(change, stores, false);
    }

    /**
     * Runs a modification on a copy of the content.
     *
     * @param change modifies the copy and returns the result of the call
     * @param stores whether the JDK's method stores a new array, given the result
     * @param exclusive whether the JDK's method fails if {@code change} itself modified the list
     */
    @SuppressWarnings("unchecked")
    private <R> R modify(
            Function<ArrayList<E>, R> change, Predicate<R> stores, boolean exclusive) {
        return locked(
                () -> {
                    Object[] before = load();
                    ArrayList<E> copy = new ArrayList<>((List<E>) Arrays.asList(before));
                    R result = change.apply(copy);
                    if (exclusive && cell.array != before) {
                        throw new ConcurrentModificationException();
                    }
                    if (stores.test(result)) {
                        storeNew(copy(copy.toArray()));
                    }
                    return result;
                });
    }

    /** Runs a call as a critical section of the list's lock, which the calling thread may hold. */
    private <R> R locked(Supplier<R> call) {
        boolean outermost = owner != Thread.currentThread();
        if (outermost) {
            lock.lock();
            owner = Thread.currentThread();
        }
        try {
            return call.get();
        } finally {
            if (outermost) {
                owner = null;
                lock.unlock();
            }
        }
    }

    private static void checkIndex(int index, int length) {
        if (index < 0 || index >= length) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + index + " out of bounds for length " + length);
        }
    }

    private static RuntimeException unsupported(String method) {
        String name = "java.util.concurrent.CopyOnWriteArrayList." + method;
        JmcRefusal.refuse(name);
        return new UnsupportedOperationException(name);
    }

    @Override
    public int size() {
        return load().length;
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    @Override
    public boolean contains(Object o) {
        return indexOf(o) >= 0;
    }

    @Override
    public int indexOf(Object o) {
        Object[] elements = load();
        return find(o, elements, 0, elements.length);
    }

    @Override
    public int indexOf(E e, int index) {
        Object[] elements = load();
        return find(e, elements, index, elements.length);
    }

    @Override
    public int lastIndexOf(Object o) {
        return snapshot().lastIndexOf(o);
    }

    @Override
    public int lastIndexOf(E e, int index) {
        Object[] elements = load();
        for (int i = index; i >= 0; i--) {
            if (isEqual(e, elements[i])) {
                return i;
            }
        }
        return -1;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object clone() {
        JmcCopyOnWriteArrayList<E> clone = (JmcCopyOnWriteArrayList<E>) super.clone();
        JmcRuntimeUtils.created(clone);
        Object[] content = load();
        clone.cell = new Cell();
        clone.lock = new JmcReentrantLock();
        clone.owner = null;
        clone.store(content);
        return clone;
    }

    @Override
    public Object[] toArray() {
        return load().clone();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T[] toArray(T[] a) {
        return (T[]) JmcArrayMethods.toArray(snapshot(), a);
    }

    @Override
    @SuppressWarnings("unchecked")
    public E get(int index) {
        return (E) load()[index];
    }

    @Override
    @SuppressWarnings("unchecked")
    public E set(int index, E element) {
        return locked(
                () -> {
                    Object[] before = load();
                    checkIndex(index, before.length);
                    E old = (E) before[index];
                    // As in the JDK: the same element keeps the array, which removeIf compares.
                    Object[] after = before;
                    if (old != element) {
                        after = before.clone();
                        after[index] = element;
                        JmcRuntimeUtils.created(after);
                    }
                    store(after);
                    return old;
                });
    }

    @Override
    public boolean add(E e) {
        return modify(list -> list.add(e), added -> true);
    }

    @Override
    public void add(int index, E element) {
        modify(
                list -> {
                    list.add(index, element);
                    return null;
                },
                nothing -> true);
    }

    @Override
    public E remove(int index) {
        return modify(
                list -> {
                    checkIndex(index, list.size());
                    return list.remove(index);
                },
                old -> true);
    }

    /** Calls {@code equals} also for the same object, as the searches of the JDK's list do. */
    private static boolean isEqual(Object o, Object element) {
        return o == null ? element == null : o.equals(element);
    }

    /** The first index from {@code from} to before {@code to} with an equal element, or -1. */
    private static int find(Object o, Object[] elements, int from, int to) {
        for (int i = from; i < to; i++) {
            if (isEqual(o, elements[i])) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Searches the current content after a search in an older one. As in the JDK, an element that is
     * the same object at the same index is not compared again.
     *
     * @param seen the older content
     * @param end where the search of the common part ends
     */
    private static int findChanged(Object o, Object[] current, Object[] seen, int end) {
        for (int i = 0; i < end; i++) {
            if (current[i] != seen[i] && Objects.equals(o, current[i])) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The index of the element that {@code remove} removes from the current content, or -1.
     *
     * @param found where the first search found an equal element in {@code seen}
     */
    private static int findAgain(Object o, Object[] current, Object[] seen, int found) {
        if (current == seen) {
            return found;
        }
        int index = findChanged(o, current, seen, Math.min(found, current.length));
        if (index >= 0 || found >= current.length) {
            return index;
        }
        return current[found] == o ? found : find(o, current, found, current.length);
    }

    private static boolean isStillAbsent(Object o, Object[] current, Object[] seen) {
        int common = Math.min(seen.length, current.length);
        return current == seen
                || findChanged(o, current, seen, common) < 0
                        && find(o, current, common, current.length) < 0;
    }

    @Override
    public boolean remove(Object o) {
        Object[] seen = load();
        int found = find(o, seen, 0, seen.length);
        return found >= 0
                && locked(
                        () -> {
                            Object[] before = load();
                            int index = findAgain(o, before, seen, found);
                            if (index < 0) {
                                return false;
                            }
                            Object[] after = new Object[before.length - 1];
                            System.arraycopy(before, 0, after, 0, index);
                            System.arraycopy(
                                    before, index + 1, after, index, after.length - index);
                            storeNew(after);
                            return true;
                        });
    }

    @Override
    public boolean addIfAbsent(E e) {
        Object[] seen = load();
        return find(e, seen, 0, seen.length) < 0
                && locked(
                        () -> {
                            Object[] before = load();
                            if (!isStillAbsent(e, before, seen)) {
                                return false;
                            }
                            Object[] after = Arrays.copyOf(before, before.length + 1);
                            after[before.length] = e;
                            storeNew(after);
                            return true;
                        });
    }

    @Override
    public int addAllAbsent(Collection<? extends E> c) {
        List<E> elements = new ArrayList<>(c);
        if (elements.isEmpty()) {
            return 0;
        }
        return modify(
                list -> {
                    int added = 0;
                    for (E e : elements) {
                        if (!list.contains(e)) {
                            list.add(e);
                            added++;
                        }
                    }
                    return added;
                },
                added -> added > 0);
    }

    @Override
    public boolean containsAll(Collection<?> c) {
        return snapshot().containsAll(c);
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        Objects.requireNonNull(c);
        return modify(list -> list.removeIf(c::contains), removed -> removed, true);
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        Objects.requireNonNull(c);
        return modify(list -> list.removeIf(e -> !c.contains(e)), removed -> removed, true);
    }

    @Override
    public boolean removeIf(Predicate<? super E> filter) {
        Objects.requireNonNull(filter);
        return modify(list -> list.removeIf(filter), removed -> removed, true);
    }

    @Override
    public void clear() {
        modify(
                list -> {
                    list.clear();
                    return null;
                },
                nothing -> true);
    }

    @Override
    public boolean addAll(Collection<? extends E> c) {
        List<E> elements = new ArrayList<>(c);
        return !elements.isEmpty() && modify(list -> list.addAll(elements), added -> added);
    }

    @Override
    public boolean addAll(int index, Collection<? extends E> c) {
        List<E> elements = new ArrayList<>(c);
        return modify(list -> list.addAll(index, elements), added -> added);
    }

    @Override
    public void replaceAll(UnaryOperator<E> operator) {
        modify(
                list -> {
                    list.replaceAll(operator);
                    return null;
                },
                nothing -> true);
    }

    @Override
    public void sort(Comparator<? super E> c) {
        modify(
                list -> {
                    list.sort(c);
                    return null;
                },
                nothing -> true);
    }

    @Override
    public void forEach(Consumer<? super E> action) {
        Objects.requireNonNull(action);
        snapshot().forEach(action);
    }

    @Override
    public String toString() {
        return Arrays.toString(load());
    }

    @Override
    public boolean equals(Object o) {
        if (o == this) {
            return true;
        }
        if (!(o instanceof List)) {
            return false;
        }
        Iterator<?> others = ((List<?>) o).iterator();
        for (Object element : load()) {
            if (!others.hasNext() || !Objects.equals(element, others.next())) {
                return false;
            }
        }
        return !others.hasNext();
    }

    @Override
    public int hashCode() {
        return snapshot().hashCode();
    }

    @Override
    public Iterator<E> iterator() {
        return new Elements<>(load(), 0);
    }

    @Override
    public ListIterator<E> listIterator() {
        return new Elements<>(load(), 0);
    }

    @Override
    public ListIterator<E> listIterator(int index) {
        Object[] elements = load();
        if (index < 0 || index > elements.length) {
            throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + elements.length);
        }
        return new Elements<>(elements, index);
    }

    @Override
    public Spliterator<E> spliterator() {
        return new Remaining<>(load());
    }

    /**
     * Goes through an array that is never modified. The position is read and written where the JDK's
     * iterator does it: {@code next} reads it twice and writes it. So two threads that share the
     * iterator can get the same element, and {@code next} can fail with either exception.
     */
    private static final class Elements<E> implements ListIterator<E> {
        private final Object[] elements;
        private final JmcIteratorIndex cursor;

        private Elements(Object[] elements, int index) {
            this.elements = elements;
            this.cursor = new JmcIteratorIndex(index, true);
            JmcRuntimeUtils.created(this);
        }

        @Override
        public boolean hasNext() {
            return cursor.get() < elements.length;
        }

        @Override
        public boolean hasPrevious() {
            return cursor.get() > 0;
        }

        @Override
        @SuppressWarnings("unchecked")
        public E next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            int i = cursor.get();
            cursor.set(i + 1);
            return (E) elements[i];
        }

        @Override
        @SuppressWarnings("unchecked")
        public E previous() {
            if (!hasPrevious()) {
                throw new NoSuchElementException();
            }
            int i = cursor.get() - 1;
            cursor.set(i);
            return (E) elements[i];
        }

        @Override
        public int nextIndex() {
            return cursor.get();
        }

        @Override
        public int previousIndex() {
            return cursor.get() - 1;
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void set(E e) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void add(E e) {
            throw new UnsupportedOperationException();
        }

        @Override
        @SuppressWarnings("unchecked")
        public void forEachRemaining(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            int i = cursor.get();
            cursor.set(elements.length);
            for (; i < elements.length; i++) {
                action.accept((E) elements[i]);
            }
        }
    }

    /** As the JDK's spliterator of an array, which reads its position three times in a step. */
    private static final class Remaining<E> implements Spliterator<E> {
        private final Object[] elements;
        private final JmcIteratorIndex index = new JmcIteratorIndex(0, true);

        private Remaining(Object[] elements) {
            this.elements = elements;
            JmcRuntimeUtils.created(this);
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean tryAdvance(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            if (index.get() < 0 || index.get() >= elements.length) {
                return false;
            }
            int i = index.get();
            index.set(i + 1);
            action.accept((E) elements[i]);
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void forEachRemaining(Consumer<? super E> action) {
            Objects.requireNonNull(action);
            int i = index.get();
            index.set(elements.length);
            for (; i < elements.length; i++) {
                action.accept((E) elements[i]);
            }
        }

        /** Called by a parallel stream, whose threads JMC does not control. */
        @Override
        public Spliterator<E> trySplit() {
            throw unsupported(PARALLEL);
        }

        @Override
        public long estimateSize() {
            return elements.length - index.get();
        }

        @Override
        public int characteristics() {
            return IMMUTABLE | ORDERED | SIZED | SUBSIZED;
        }
    }

    @Override
    public <T> T[] toArray(IntFunction<T[]> generator) {
        return toArray(generator.apply(0));
    }

    /**
     * A sequential stream over the content at the time of this call. Whether the program has made it
     * parallel is asked when it runs: one element is not split, but later stages can have more.
     */
    @Override
    public Stream<E> stream() {
        Spliterator<E> elements = spliterator();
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

    /** Not supported: the stream runs on threads of the JDK that the checker does not control. */
    @Override
    public Stream<E> parallelStream() {
        throw unsupported("parallelStream");
    }

    /** Not supported: the JDK's sublist is a live view of the list. */
    @Override
    public List<E> subList(int fromIndex, int toIndex) {
        throw unsupported("subList");
    }

    // Methods of JDK 21. They have no @Override because JMC is compiled with JDK 17.

    /** Not supported: the JDK's reversed list is a live view of the list. */
    public List<E> reversed() {
        throw unsupported("reversed");
    }

    /** Returns the first element. */
    @SuppressWarnings("unchecked")
    public E getFirst() {
        Object[] elements = load();
        checkNotEmpty(elements.length);
        return (E) elements[0];
    }

    /** Returns the last element. */
    @SuppressWarnings("unchecked")
    public E getLast() {
        Object[] elements = load();
        checkNotEmpty(elements.length);
        return (E) elements[elements.length - 1];
    }

    /** Inserts an element at the front. */
    public void addFirst(E e) {
        add(0, e);
    }

    /** Appends an element. */
    public void addLast(E e) {
        locked(
                () -> {
                    add(load().length, e);
                    return null;
                });
    }

    /** Removes and returns the first element. */
    public E removeFirst() {
        return locked(
                () -> {
                    checkNotEmpty(load().length);
                    return remove(0);
                });
    }

    /** Removes and returns the last element. */
    public E removeLast() {
        return locked(
                () -> {
                    int length = load().length;
                    checkNotEmpty(length);
                    return remove(length - 1);
                });
    }

    private static void checkNotEmpty(int length) {
        if (length == 0) {
            throw new NoSuchElementException();
        }
    }

    /**
     * What {@code Object.toString} shows of the list; it must not depend on the content.
     *
     * @return the identity hash code
     */
    public int jmcHashCode() {
        return System.identityHashCode(this);
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        throw unsupported("writeObject");
    }
}
