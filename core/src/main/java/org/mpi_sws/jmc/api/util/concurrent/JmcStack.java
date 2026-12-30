package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.ReportsArrayWrites;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.Collection;
import java.util.Comparator;
import java.util.EmptyStackException;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Spliterator;
import java.util.Stack;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Replacement of {@link Stack} whose accesses are visible to the strategy. It has to extend the JDK's
 * class, so it cannot extend {@link JmcVector}; everything said there holds here too.
 *
 * @param <E> the type of the elements
 */
public class JmcStack<E> extends Stack<E> implements ReportsArrayWrites {

    private transient JmcVectorContent<E> content;

    /** Creates an empty stack. */
    public JmcStack() {
        this.content = new JmcVectorContent<>(this, 10, 0);
    }

    @Override
    public E push(E item) {
        addElement(item);
        return item;
    }

    @Override
    public E pop() {
        return content.locked(
                () -> {
                    int size = size();
                    E item = peek();
                    removeElementAt(size - 1);
                    return item;
                });
    }

    @Override
    public E peek() {
        return content.locked(
                () -> {
                    int size = size();
                    if (size == 0) {
                        throw new EmptyStackException();
                    }
                    return elementAt(size - 1);
                });
    }

    @Override
    public boolean empty() {
        return size() == 0;
    }

    @Override
    public int search(Object o) {
        return content.locked(
                () -> {
                    int index = lastIndexOf(o);
                    return index < 0 ? -1 : size() - index;
                });
    }

    @Override
    public void copyInto(Object[] anArray) {
        content.copyInto(anArray);
    }

    @Override
    public void trimToSize() {
        content.trimToSize();
    }

    @Override
    public void ensureCapacity(int minCapacity) {
        content.ensureCapacity(minCapacity);
    }

    @Override
    public void setSize(int newSize) {
        content.setSize(newSize);
    }

    @Override
    public int capacity() {
        return content.capacity();
    }

    @Override
    public int size() {
        return content.size();
    }

    @Override
    public boolean isEmpty() {
        return content.size() == 0;
    }

    @Override
    public Enumeration<E> elements() {
        return content.elements();
    }

    @Override
    public boolean contains(Object o) {
        return indexOf(o, 0) >= 0;
    }

    @Override
    public int indexOf(Object o) {
        return indexOf(o, 0);
    }

    @Override
    public int indexOf(Object o, int index) {
        return content.indexOf(o, index);
    }

    @Override
    public int lastIndexOf(Object o) {
        return content.lastIndexOf(o);
    }

    @Override
    public int lastIndexOf(Object o, int index) {
        return content.lastIndexOf(o, index);
    }

    @Override
    public E elementAt(int index) {
        return content.elementAt(index);
    }

    @Override
    public E firstElement() {
        return content.firstElement();
    }

    @Override
    public E lastElement() {
        return content.lastElement();
    }

    @Override
    public void setElementAt(E obj, int index) {
        content.setElementAt(obj, index);
    }

    @Override
    public void removeElementAt(int index) {
        content.removeElementAt(index);
    }

    @Override
    public void insertElementAt(E obj, int index) {
        content.insertElementAt(obj, index);
    }

    @Override
    public void addElement(E obj) {
        content.add(obj);
    }

    @Override
    public boolean removeElement(Object obj) {
        return content.removeElement(obj);
    }

    @Override
    public void removeAllElements() {
        content.removeAllElements();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object clone() {
        return content.locked(
                () -> {
                    JmcStack<E> clone = (JmcStack<E>) super.clone();
                    clone.content = content.copyFor(clone);
                    return clone;
                });
    }

    @Override
    public Object[] toArray() {
        return content.toArray();
    }

    @Override
    public <T> T[] toArray(T[] a) {
        return content.toArray(a);
    }

    @Override
    public <T> T[] toArray(IntFunction<T[]> generator) {
        return toArray(generator.apply(0));
    }

    @Override
    public E get(int index) {
        return content.get(index);
    }

    @Override
    public E set(int index, E element) {
        return content.set(index, element);
    }

    @Override
    public boolean add(E e) {
        content.add(e);
        return true;
    }

    @Override
    public void add(int index, E element) {
        insertElementAt(element, index);
    }

    @Override
    public boolean remove(Object o) {
        return removeElement(o);
    }

    @Override
    public E remove(int index) {
        return content.remove(index);
    }

    @Override
    public void clear() {
        removeAllElements();
    }

    @Override
    public boolean containsAll(Collection<?> c) {
        return content.containsAll(c);
    }

    @Override
    public boolean addAll(Collection<? extends E> c) {
        return content.addAll(c);
    }

    @Override
    public boolean addAll(int index, Collection<? extends E> c) {
        return content.addAll(index, c);
    }

    @Override
    public boolean removeAll(Collection<?> c) {
        return content.removeAll(c);
    }

    @Override
    public boolean retainAll(Collection<?> c) {
        return content.retainAll(c);
    }

    @Override
    public boolean removeIf(Predicate<? super E> filter) {
        return content.removeIf(filter);
    }

    @Override
    protected void removeRange(int fromIndex, int toIndex) {
        content.removeRange(fromIndex, toIndex);
    }

    @Override
    public boolean equals(Object o) {
        return content.isEqualTo(o);
    }

    @Override
    public int hashCode() {
        return content.hashOfElements();
    }

    @Override
    public String toString() {
        return content.text();
    }

    @Override
    public Iterator<E> iterator() {
        return content.iterator();
    }

    @Override
    public ListIterator<E> listIterator() {
        return content.listIterator(0);
    }

    @Override
    public ListIterator<E> listIterator(int index) {
        return content.listIterator(index);
    }

    @Override
    public void forEach(Consumer<? super E> action) {
        content.forEach(action);
    }

    @Override
    public void replaceAll(UnaryOperator<E> operator) {
        content.replaceAll(operator);
    }

    @Override
    public void sort(Comparator<? super E> c) {
        content.sort(c);
    }

    @Override
    public Spliterator<E> spliterator() {
        return content.spliterator();
    }

    @Override
    public Stream<E> stream() {
        return content.stream();
    }

    /** Not supported: the stream runs on threads of the JDK that the checker does not control. */
    @Override
    public Stream<E> parallelStream() {
        throw JmcVectorContent.unsupported("parallelStream");
    }

    /** Not supported: the JDK's sublist is a live view of the vector. */
    @Override
    public List<E> subList(int fromIndex, int toIndex) {
        throw JmcVectorContent.unsupported("subList");
    }

    // Methods of JDK 21. They have no @Override because JMC is compiled with JDK 17. In the JDK they are
    // those of List, which call other methods one after the other, without the monitor in between.

    /** Not supported: the JDK's reversed list is a live view of the vector. */
    public List<E> reversed() {
        throw JmcVectorContent.unsupported("reversed");
    }

    /** Returns the first element. */
    public E getFirst() {
        checkNotEmpty();
        return get(0);
    }

    /** Returns the last element. */
    public E getLast() {
        checkNotEmpty();
        return get(size() - 1);
    }

    /** Inserts an element at the front. */
    public void addFirst(E e) {
        add(0, e);
    }

    /** Appends an element. */
    public void addLast(E e) {
        add(e);
    }

    /** Removes and returns the first element. */
    public E removeFirst() {
        checkNotEmpty();
        return remove(0);
    }

    /** Removes and returns the last element. */
    public E removeLast() {
        checkNotEmpty();
        return remove(size() - 1);
    }

    private void checkNotEmpty() {
        if (isEmpty()) {
            throw new NoSuchElementException();
        }
    }

    /**
     * What {@code Object.toString} shows of the vector; it must not depend on the content.
     *
     * @return the identity hash code
     */
    public int jmcHashCode() {
        return System.identityHashCode(this);
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        throw JmcVectorContent.unsupported("writeObject");
    }
}
