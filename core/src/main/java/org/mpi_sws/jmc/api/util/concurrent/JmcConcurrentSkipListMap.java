package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.JmcArrayMethods;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.AbstractCollection;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.Spliterator;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Replacement of {@link ConcurrentSkipListMap} whose accesses are visible to the strategy.
 *
 * <p>The content is one field that refers to a sorted map that is never modified. A call that only
 * reads one entry raises one read event on that field. A call that may modify one entry is a
 * critical section of the map's lock: a read event, and a write event if the content changes. Two
 * reading calls are therefore independent; every other pair of calls is ordered, also if their keys
 * differ, so a strategy may explore executions that a finer model would not tell apart.
 *
 * <p>Calls that the JDK composes of several accesses are composed here in the same way: an iterator
 * raises a read event for each step, looks ahead by one entry and sees changes made meanwhile;
 * {@code clear}, {@code putAll}, {@code containsValue}, {@code equals}, {@code forEach},
 * {@code replaceAll} and the calls of the views go through the entries one by one; {@code compute},
 * {@code merge} and their relatives run the function outside the critical section, and again if the
 * entry has changed. Threads can share an iterator or a spliterator, so the accesses to its fields
 * are events too.
 *
 * <p>Three exceptions, which the report of a check that uses such a call names. {@code size} is
 * exact here; in the JDK it can miss modifications that other threads have not finished. Calls that
 * poll or return an entry, and iterators, take one step here; the JDK first finds the entry and
 * then takes its value, so another thread can change the map in between, and {@code pollFirstEntry}
 * can remove an entry that is no longer the first. A thread that goes through the map while the
 * entry it stands on is removed goes on with the entries that are there then; the JDK goes on from
 * the removed entry. A failure that needs one of these is not found.
 *
 * <p>The comparator of the map, and {@code equals} of its values in {@code remove(key, value)} and
 * {@code replace(key, old, new)}, run inside the critical section; the JDK holds nothing there. If
 * they take a lock, a check can find a deadlock that the JDK does not have.
 *
 * <p>The class extends the JDK's class, so only instance creations have to be rewritten; the map
 * inherited from the superclass stays empty. Submaps, descending views, {@code clone}, parallel
 * streams and serialization are not supported and end the check with an error. So does the
 * strategy {@code jmt}: with all entries in one location it would see a synchronization between
 * threads that use different keys, and miss weak outcomes.
 *
 * @param <K> the type of the keys
 * @param <V> the type of the values
 */
public class JmcConcurrentSkipListMap<K, V> extends ConcurrentSkipListMap<K, V> {

    private static final String OWNER =
            "org/mpi_sws/jmc/api/util/concurrent/JmcConcurrentSkipListMap$Cell";
    private static final String FIELD = "content";
    private static final String DESCRIPTOR = "Ljava/util/TreeMap;";

    /** What a check that calls {@link #size} does not cover. */
    static final String SIZE_LIMIT =
            "ConcurrentSkipListMap.size() is exact; behaviour that needs a size from which"
                    + " unfinished modifications of other threads are missing is not covered.";

    /** What a check that polls or reads entries, or iterates, does not cover. */
    static final String ENTRY_LIMIT =
            "ConcurrentSkipListMap finds an entry and takes its value in one step when it polls,"
                    + " returns an entry or iterates; behaviour that needs a change of the map"
                    + " between the two is not covered.";

    /** What a check of a map with a comparator does not cover. */
    static final String ORDER_LIMIT =
            "ConcurrentSkipListMap holds a lock while it calls the comparator or compareTo of the"
                    + " keys in a modification; if these take a lock themselves, a deadlock can be"
                    + " found that the JDK does not have.";

    /** What a check that goes through the map does not cover. */
    static final String REMOVED_LIMIT =
            "ConcurrentSkipListMap: a thread that goes through the map while the entry it stands on"
                    + " is removed goes on with the entries that are there then; the JDK goes on from"
                    + " the removed entry and can miss later insertions.";

    /** Holds the content; the events name this object, whose hash code does not change. */
    private static final class Cell {
        /** The map is never modified after it has been stored here. */
        private volatile TreeMap<?, ?> content;

        Cell() {
            JmcRuntimeUtils.created(this);
        }
    }

    private final transient Cell cell = new Cell();

    /**
     * The first content, if it is empty; else null. The JDK's map has no list then, whatever its
     * constructor. It gets one with the first entry and keeps it when the map becomes empty again. A
     * modification stores a new object here.
     *
     * <p>The JDK's first {@code put} makes the list before it links the entry. So another thread can
     * make a stream after the first step and find the map empty, and the stream then finds the entry.
     * Here both happen at once, and a stream of a map that is still empty finds nothing.
     */
    private final transient TreeMap<K, V> withoutList;

    /** Held by every call that may modify the map. */
    private final transient JmcReentrantLock lock;

    /** The thread that holds the lock. */
    private transient volatile Thread owner;

    /** Creates an empty map that orders its keys by their natural order. */
    public JmcConcurrentSkipListMap() {
        this((Comparator<? super K>) null);
    }

    /**
     * Creates an empty map.
     *
     * @param comparator orders the keys, or null for their natural order
     */
    public JmcConcurrentSkipListMap(Comparator<? super K> comparator) {
        this(new TreeMap<>(comparator), true);
    }

    /**
     * Creates a map with the entries of another map, ordered by the natural order of the keys.
     *
     * @param m the map
     */
    public JmcConcurrentSkipListMap(Map<? extends K, ? extends V> m) {
        this(copy(new TreeMap<>(), m), true);
    }

    /**
     * Creates a map with the entries and the order of a sorted map.
     *
     * @param m the map
     */
    public JmcConcurrentSkipListMap(SortedMap<K, ? extends V> m) {
        this(copy(new TreeMap<>(m.comparator()), m), true);
    }

    private JmcConcurrentSkipListMap(TreeMap<K, V> content, boolean owned) {
        super(content.comparator());
        refuseUnderJmt();
        if (content.comparator() != null) {
            CheckLimits.note(ORDER_LIMIT);
        }
        content.keySet().forEach(JmcConcurrentSkipListMap::noteOrder);
        withoutList = content.isEmpty() ? content : null;
        lock = new JmcReentrantLock();
        store(content);
    }

    private static <K, V> TreeMap<K, V> copy(
            TreeMap<K, V> empty, Map<? extends K, ? extends V> m) {
        for (Map.Entry<? extends K, ? extends V> e : m.entrySet()) {
            empty.put(Objects.requireNonNull(e.getKey()), Objects.requireNonNull(e.getValue()));
        }
        return empty;
    }

    /**
     * Not only when the map is made: that can be before the check. Outside a check, the strategy is
     * still that of the check before.
     */
    private static void refuseUnderJmt() {
        if (JmcRuntime.strategy() instanceof JmtStrategy && !JmcRuntime.isOutside()) {
            throw unsupported("use under jmt");
        }
    }

    /** Reads the content: one read event. */
    @SuppressWarnings("unchecked")
    private TreeMap<K, V> load() {
        refuseUnderJmt();
        JmcRuntimeUtils.readEventWithoutYield(cell, OWNER, FIELD, DESCRIPTOR);
        TreeMap<?, ?> actual = cell.content;
        return (TreeMap<K, V>) JmcRuntimeUtils.yieldRead(actual);
    }

    /** Replaces the content: one write event. */
    private void store(TreeMap<K, V> content) {
        refuseUnderJmt();
        JmcRuntimeUtils.writeEventWithoutYield(cell, content, OWNER, FIELD, DESCRIPTOR);
        cell.content = content;
        JmcRuntime.yield();
    }

    /**
     * Runs a modification as a critical section of the map's lock.
     *
     * @param change gets the content, and a copy to modify on demand
     */
    private <R> R modify(Function<Change<K, V>, R> change) {
        if (owner == Thread.currentThread()) {
            throw unsupported("modification from the comparator or compareTo of its keys");
        }
        lock.lock();
        owner = Thread.currentThread();
        try {
            Change<K, V> c = new Change<>(load());
            R result = change.apply(c);
            if (c.after != null) {
                store(c.after);
            }
            return result;
        } finally {
            owner = null;
            lock.unlock();
        }
    }

    /** The content before a modification and, if there is one, after it. */
    private static final class Change<K, V> {
        private final TreeMap<K, V> before;
        private TreeMap<K, V> after;

        private Change(TreeMap<K, V> before) {
            this.before = before;
        }

        @SuppressWarnings("unchecked")
        private TreeMap<K, V> after() {
            if (after == null) {
                after = (TreeMap<K, V>) before.clone();
            }
            return after;
        }
    }

    /** Replaces a value if it is still the same object. */
    private boolean replaceSame(K key, V old, V value) {
        return modify(
                c -> {
                    if (c.before.get(key) != old) {
                        return false;
                    }
                    c.after().put(key, value);
                    return true;
                });
    }

    /**
     * Ends the check, also if the program catches the exception or a thread other than main asks.
     */
    private static RuntimeException unsupported(String what) {
        String name = "java.util.concurrent.ConcurrentSkipListMap: " + what;
        JmcRefusal.refuse(name);
        return new UnsupportedOperationException(name);
    }

    /** The order of the entries: that of their keys. */
    @SuppressWarnings("unchecked")
    private Comparator<Map.Entry<K, V>> entryOrder() {
        Comparator<? super K> order = super.comparator();
        return order != null
                ? Map.Entry.comparingByKey(order)
                : (a, b) -> ((Comparable<? super K>) a.getKey()).compareTo(b.getKey());
    }

    private static <K, V> Map.Entry<K, V> snapshot(Map.Entry<K, V> e) {
        return e == null ? null : new AbstractMap.SimpleImmutableEntry<>(e);
    }

    /** The first entry. Private, because a subclass can override the public method. */
    private Map.Entry<K, V> first() {
        CheckLimits.note(ENTRY_LIMIT);
        return snapshot(load().firstEntry());
    }

    /** The entry after a key. */
    private Map.Entry<K, V> after(K key) {
        CheckLimits.note(ENTRY_LIMIT);
        return snapshot(load().higherEntry(key));
    }

    /**
     * Goes through the entries as the bulk calls of the JDK do: the next entry is looked up when
     * the action for the previous one has ended.
     *
     * @param action returns whether to go on
     * @return whether the action has always returned true
     */
    private boolean traverse(Predicate<Map.Entry<K, V>> action) {
        CheckLimits.note(REMOVED_LIMIT);
        for (Map.Entry<K, V> e = first(); e != null; e = after(e.getKey())) {
            if (!action.test(e)) {
                return false;
            }
        }
        return true;
    }

    private static <K> K keyOrThrow(Map.Entry<K, ?> e) {
        if (e == null) {
            throw new NoSuchElementException();
        }
        return e.getKey();
    }

    private static <K> K keyOrNull(Map.Entry<K, ?> e) {
        return e == null ? null : e.getKey();
    }

    @Override
    public ConcurrentSkipListMap<K, V> clone() {
        throw unsupported("clone");
    }

    @Override
    public boolean containsKey(Object key) {
        return lookup(key) != null;
    }

    // As in the JDK, the calls below do not use each other's public methods, which a subclass can
    // override; they share these private ones.

    /** The value of a key. As in the JDK, an empty map does not look at the class of the key. */
    private V lookup(Object key) {
        Objects.requireNonNull(key);
        TreeMap<K, V> content = load();
        return content.isEmpty() ? null : content.get(key);
    }

    /** Names the limit for keys whose {@code compareTo} is not the JDK's. */
    private static void noteOrder(Object key) {
        if (key.getClass().getClassLoader() != null) {
            CheckLimits.note(ORDER_LIMIT);
        }
    }

    private V addIfAbsent(K key, V value) {
        noteOrder(key);
        return modify(
                c -> {
                    V old = c.before.get(key);
                    if (old == null) {
                        c.after().put(key, value);
                    }
                    return old;
                });
    }

    /** Removes an entry whose value equals the given one. */
    private boolean removeEqual(Object key, Object value) {
        for (V old = lookup(key); old != null && value.equals(old); old = lookup(key)) {
            if (removeSame(key, old)) {
                return true;
            }
        }
        return false;
    }

    /** Removes an entry if its value is still the same object. */
    private boolean removeSame(Object key, V old) {
        return modify(
                c -> {
                    if (c.before.isEmpty() || c.before.get(key) != old) {
                        return false;
                    }
                    c.after().remove(key);
                    return true;
                });
    }

    private Map.Entry<K, V> pollFirst() {
        CheckLimits.note(ENTRY_LIMIT);
        return modify(c -> c.before.isEmpty() ? null : snapshot(c.after().pollFirstEntry()));
    }

    @Override
    public V get(Object key) {
        return lookup(key);
    }

    @Override
    public V getOrDefault(Object key, V defaultValue) {
        V v = lookup(key);
        return v == null ? defaultValue : v;
    }

    @Override
    public V put(K key, V value) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        noteOrder(key);
        return modify(c -> c.after().put(key, value));
    }

    @Override
    public V putIfAbsent(K key, V value) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        return addIfAbsent(key, value);
    }

    @Override
    public V remove(Object key) {
        Objects.requireNonNull(key);
        return modify(
                c ->
                        c.before.isEmpty() || c.before.get(key) == null
                                ? null
                                : c.after().remove(key));
    }

    @Override
    public boolean remove(Object key, Object value) {
        Objects.requireNonNull(key);
        return value != null && removeEqual(key, value);
    }

    @Override
    public boolean replace(K key, V oldValue, V newValue) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(oldValue);
        Objects.requireNonNull(newValue);
        for (V old = lookup(key); old != null && oldValue.equals(old); old = lookup(key)) {
            if (replaceSame(key, old, newValue)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public V replace(K key, V value) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        return modify(c ->
                        c.before.isEmpty() || c.before.get(key) == null
                                ? null
                                : c.after().put(key, value));
    }

    @Override
    public boolean containsValue(Object value) {
        Objects.requireNonNull(value);
        return !traverse(e -> !value.equals(e.getValue()));
    }

    @Override
    public int size() {
        CheckLimits.note(SIZE_LIMIT);
        return load().size();
    }

    @Override
    public boolean isEmpty() {
        return load().isEmpty();
    }

    @Override
    public void clear() {
        while (pollFirst() != null) {
            // one entry after the other, as in the JDK
        }
    }

    @Override
    public void putAll(Map<? extends K, ? extends V> m) {
        for (Map.Entry<? extends K, ? extends V> e : m.entrySet()) {
            put(e.getKey(), e.getValue());
        }
    }

    @Override
    public V computeIfAbsent(K key, Function<? super K, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(f);
        V v = lookup(key);
        if (v == null) {
            V r = f.apply(key);
            if (r != null) {
                V other = addIfAbsent(key, r);
                v = other == null ? r : other;
            }
        }
        return v;
    }

    @Override
    public V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(f);
        for (V v = lookup(key); v != null; v = lookup(key)) {
            V r = f.apply(key, v);
            if (r != null) {
                if (replaceSame(key, v, r)) {
                    return r;
                }
            } else if (removeEqual(key, v)) {
                break;
            }
        }
        return null;
    }

    @Override
    public V compute(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(f);
        while (true) {
            V v = lookup(key);
            V r = f.apply(key, v);
            if (v == null) {
                if (r == null || addIfAbsent(key, r) == null) {
                    return r;
                }
            } else if (r != null) {
                if (replaceSame(key, v, r)) {
                    return r;
                }
            } else if (removeEqual(key, v)) {
                return null;
            }
        }
    }

    @Override
    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        Objects.requireNonNull(f);
        while (true) {
            V v = lookup(key);
            if (v == null) {
                if (addIfAbsent(key, value) == null) {
                    return value;
                }
                continue;
            }
            V r = f.apply(v, value);
            if (r != null) {
                if (replaceSame(key, v, r)) {
                    return r;
                }
            } else if (removeEqual(key, v)) {
                return null;
            }
        }
    }

    @Override
    public void forEach(BiConsumer<? super K, ? super V> action) {
        Objects.requireNonNull(action);
        traverse(
                e -> {
                    action.accept(e.getKey(), e.getValue());
                    return true;
                });
    }

    @Override
    public void replaceAll(BiFunction<? super K, ? super V, ? extends V> f) {
        Objects.requireNonNull(f);
        traverse(
                e -> {
                    K key = e.getKey();
                    V v = e.getValue();
                    while (v != null
                            && !replaceSame(key, v, Objects.requireNonNull(f.apply(key, v)))) {
                        v = lookup(key);
                    }
                    return true;
                });
    }

    @Override
    public boolean equals(Object o) {
        if (o == this) {
            return true;
        }
        if (!(o instanceof Map<?, ?> other)) {
            return false;
        }
        try {
            if (!traverse(e -> e.getValue().equals(other.get(e.getKey())))) {
                return false;
            }
            for (Map.Entry<?, ?> e : other.entrySet()) {
                if (e.getKey() == null
                        || e.getValue() == null
                        || !e.getValue().equals(get(e.getKey()))) {
                    return false;
                }
            }
            return true;
        } catch (ClassCastException | NullPointerException unused) {
            return false;
        }
    }

    @Override
    public int hashCode() {
        int h = 0;
        for (Steps s = new Steps(false); s.hasNext(); ) {
            h += s.step().hashCode();
        }
        return h;
    }

    @Override
    public String toString() {
        List<String> entries = new ArrayList<>();
        for (Steps s = new Steps(false); s.hasNext(); ) {
            Map.Entry<K, V> e = s.step();
            entries.add(
                    (e.getKey() == this ? "(this Map)" : e.getKey())
                            + "="
                            + (e.getValue() == this ? "(this Map)" : e.getValue()));
        }
        return "{" + String.join(", ", entries) + "}";
    }

    @Override
    public Comparator<? super K> comparator() {
        return super.comparator();
    }

    @Override
    public K firstKey() {
        return keyOrThrow(load().firstEntry());
    }

    @Override
    public K lastKey() {
        return keyOrThrow(load().lastEntry());
    }

    @Override
    public Map.Entry<K, V> firstEntry() {
        return first();
    }

    @Override
    public Map.Entry<K, V> lastEntry() {
        CheckLimits.note(ENTRY_LIMIT);
        return snapshot(load().lastEntry());
    }

    @Override
    public Map.Entry<K, V> lowerEntry(K key) {
        Objects.requireNonNull(key);
        CheckLimits.note(ENTRY_LIMIT);
        return snapshot(load().lowerEntry(key));
    }

    @Override
    public K lowerKey(K key) {
        Objects.requireNonNull(key);
        return keyOrNull(load().lowerEntry(key));
    }

    @Override
    public Map.Entry<K, V> floorEntry(K key) {
        Objects.requireNonNull(key);
        CheckLimits.note(ENTRY_LIMIT);
        return snapshot(load().floorEntry(key));
    }

    @Override
    public K floorKey(K key) {
        Objects.requireNonNull(key);
        return keyOrNull(load().floorEntry(key));
    }

    @Override
    public Map.Entry<K, V> ceilingEntry(K key) {
        Objects.requireNonNull(key);
        CheckLimits.note(ENTRY_LIMIT);
        return snapshot(load().ceilingEntry(key));
    }

    @Override
    public K ceilingKey(K key) {
        Objects.requireNonNull(key);
        return keyOrNull(load().ceilingEntry(key));
    }

    @Override
    public Map.Entry<K, V> higherEntry(K key) {
        Objects.requireNonNull(key);
        return after(key);
    }

    @Override
    public K higherKey(K key) {
        Objects.requireNonNull(key);
        return keyOrNull(load().higherEntry(key));
    }

    @Override
    public Map.Entry<K, V> pollFirstEntry() {
        return pollFirst();
    }

    @Override
    public Map.Entry<K, V> pollLastEntry() {
        CheckLimits.note(ENTRY_LIMIT);
        return modify(c -> c.before.isEmpty() ? null : snapshot(c.after().pollLastEntry()));
    }

    @Override
    public ConcurrentNavigableMap<K, V> subMap(K from, boolean fromIn, K to, boolean toIn) {
        throw unsupported("subMap");
    }

    @Override
    public ConcurrentNavigableMap<K, V> subMap(K from, K to) {
        throw unsupported("subMap");
    }

    @Override
    public ConcurrentNavigableMap<K, V> headMap(K to, boolean inclusive) {
        throw unsupported("headMap");
    }

    @Override
    public ConcurrentNavigableMap<K, V> headMap(K to) {
        throw unsupported("headMap");
    }

    @Override
    public ConcurrentNavigableMap<K, V> tailMap(K from, boolean inclusive) {
        throw unsupported("tailMap");
    }

    @Override
    public ConcurrentNavigableMap<K, V> tailMap(K from) {
        throw unsupported("tailMap");
    }

    @Override
    public ConcurrentNavigableMap<K, V> descendingMap() {
        throw unsupported("descendingMap");
    }

    @Override
    public NavigableSet<K> descendingKeySet() {
        throw unsupported("descendingKeySet");
    }

    @Override
    public NavigableSet<K> keySet() {
        return new Keys();
    }

    @Override
    public NavigableSet<K> navigableKeySet() {
        return new Keys();
    }

    @Override
    public Collection<V> values() {
        return new Values();
    }

    @Override
    public Set<Map.Entry<K, V>> entrySet() {
        return new Entries();
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        throw unsupported("serialization");
    }

    /**
     * Goes through the map as the JDK's iterators do: the next entry is looked up when the previous
     * one is handed out, with the value it has then.
     *
     * <p>As in the JDK, a step reads the next entry, writes the last one and then writes the next one.
     * The JDK has the value of the next entry in a field of its own, which it writes just before the
     * entry. An iterator of the values reads it before the entry, one of the entries after it, and one
     * of the keys not at all. One field stands for both here. For what this leaves out see {@link
     * JmcIteratorMaker}.
     */
    private final class Steps {
        private final JmcIteratorField<Map.Entry<K, V>> next;
        private final JmcIteratorField<K> last;
        private final JmcIteratorMaker maker = new JmcIteratorMaker();

        /**
         * Creates an iterator.
         *
         * @param shared whether the program gets it
         */
        private Steps(boolean shared) {
            CheckLimits.note(REMOVED_LIMIT);
            next = new JmcIteratorField<>(first(), shared);
            last = new JmcIteratorField<>(null, shared);
        }

        private boolean hasNext() {
            maker.noteUse();
            return next.get() != null;
        }

        private Map.Entry<K, V> step() {
            maker.noteUse();
            Map.Entry<K, V> e = next.get();
            if (e == null) {
                throw new NoSuchElementException();
            }
            last.set(e.getKey());
            next.set(after(e.getKey()));
            return e;
        }

        private void remove() {
            maker.noteUse();
            K key = last.get();
            if (key == null) {
                throw new IllegalStateException();
            }
            JmcConcurrentSkipListMap.this.remove(key);
            last.set(null);
        }
    }

    /** Hands out one part of each entry, to the program. */
    private <T> Iterator<T> iterator(Function<Map.Entry<K, V>, T> part) {
        return iterator(part, true);
    }

    /**
     * Hands out one part of each entry.
     *
     * @param shared whether the program gets the iterator
     */
    private <T> Iterator<T> iterator(Function<Map.Entry<K, V>, T> part, boolean shared) {
        Steps steps = new Steps(shared);
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return steps.hasNext();
            }

            @Override
            public T next() {
                return part.apply(steps.step());
            }

            @Override
            public void remove() {
                steps.remove();
            }
        };
    }

    /** The position of a spliterator that has not moved: before the first entry, whatever its key. */
    private static final Object START = new Object();

    /**
     * Goes through the map as the JDK's spliterators do: a step keeps the next key, but the value
     * is read when the entry is handed out, and an entry that has been removed by then is left out. As
     * in the JDK, each step reads the position and writes it, also at the end. A new spliterator stands
     * before the first entry, so it finds smaller keys that are added later; that of a map that has never
     * had an entry finds nothing.
     */
    private class Parts<T> implements Spliterator<T> {
        private final Function<Map.Entry<K, V>, T> part;
        private final int characteristics;
        /** The next key, or {@link #START}, or null at the end. */
        private final JmcIteratorField<Object> next =
                new JmcIteratorField<>(load() == withoutList ? null : START, true);
        private final JmcIteratorMaker maker = new JmcIteratorMaker();

        private Parts(Function<Map.Entry<K, V>, T> part, int characteristics) {
            CheckLimits.note(REMOVED_LIMIT);
            this.part = part;
            this.characteristics = CONCURRENT | NONNULL | characteristics;
        }

        /** The entry of the next key, or the one after it if that has been removed. */
        @SuppressWarnings("unchecked")
        private Map.Entry<K, V> current() {
            CheckLimits.note(ENTRY_LIMIT);
            maker.noteUse();
            Object position = next.get();
            if (position == null) {
                return null;
            }
            TreeMap<K, V> content = load();
            return snapshot(
                    position == START
                            ? content.firstEntry()
                            : content.ceilingEntry((K) position));
        }

        @Override
        public boolean tryAdvance(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            Map.Entry<K, V> e = current();
            next.set(e == null ? null : keyOrNull(load().higherEntry(e.getKey())));
            if (e == null) {
                return false;
            }
            action.accept(part.apply(e));
            return true;
        }

        @Override
        public void forEachRemaining(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            Map.Entry<K, V> e = current();
            next.set(null);
            for (; e != null; e = after(e.getKey())) {
                action.accept(part.apply(e));
            }
        }

        /**
         * Called by a parallel stream. Its later stages can run on threads that JMC does not control,
         * also if this one is not split.
         */
        @Override
        public Spliterator<T> trySplit() {
            throw unsupportedView("parallel stream, or trySplit,");
        }

        @Override
        public long estimateSize() {
            return Long.MAX_VALUE;
        }

        @Override
        public int characteristics() {
            return characteristics;
        }
    }

    private static <T> List<T> list(Iterator<T> elements) {
        List<T> list = new ArrayList<>();
        elements.forEachRemaining(list::add);
        return list;
    }

    private boolean removeEntries(Predicate<Map.Entry<K, V>> filter) {
        Objects.requireNonNull(filter);
        boolean[] removed = new boolean[1];
        traverse(
                e -> {
                    if (filter.test(e) && remove(e.getKey(), e.getValue())) {
                        removed[0] = true;
                    }
                    return true;
                });
        return removed[0];
    }

    private static RuntimeException unsupportedView(String method) {
        return unsupported(method + " of a view");
    }

    /** The view of the values. */
    private final class Values extends AbstractCollection<V> {
        @Override
        public Iterator<V> iterator() {
            return JmcConcurrentSkipListMap.this.iterator(Map.Entry::getValue);
        }

        @Override
        public int size() {
            return JmcConcurrentSkipListMap.this.size();
        }

        @Override
        public boolean isEmpty() {
            return JmcConcurrentSkipListMap.this.isEmpty();
        }

        @Override
        public boolean contains(Object o) {
            return containsValue(o);
        }

        @Override
        public void clear() {
            JmcConcurrentSkipListMap.this.clear();
        }

        /** The elements, from an iterator that the program does not get. */
        private List<V> elements() {
            return list(JmcConcurrentSkipListMap.this.iterator(Map.Entry::getValue, false));
        }

        @Override
        public Object[] toArray() {
            return elements().toArray();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T[] toArray(T[] a) {
            return (T[]) JmcArrayMethods.toArray(elements(), a);
        }

        @Override
        public boolean removeIf(Predicate<? super V> filter) {
            Objects.requireNonNull(filter);
            return removeEntries(e -> filter.test(e.getValue()));
        }

        @Override
        public Spliterator<V> spliterator() {
            return new Parts<>(Map.Entry::getValue, Spliterator.ORDERED);
        }

        @Override
        public Stream<V> parallelStream() {
            throw unsupportedView("parallelStream");
        }
    }

    /** The view of the entries. */
    private final class Entries extends AbstractSet<Map.Entry<K, V>> {
        @Override
        public Iterator<Map.Entry<K, V>> iterator() {
            return JmcConcurrentSkipListMap.this.iterator(e -> e);
        }

        @Override
        public int size() {
            return JmcConcurrentSkipListMap.this.size();
        }

        @Override
        public boolean isEmpty() {
            return JmcConcurrentSkipListMap.this.isEmpty();
        }

        @Override
        public boolean contains(Object o) {
            if (!(o instanceof Map.Entry<?, ?> e)) {
                return false;
            }
            V v = get(e.getKey());
            return v != null && v.equals(e.getValue());
        }

        @Override
        public boolean remove(Object o) {
            return o instanceof Map.Entry<?, ?> e
                    && JmcConcurrentSkipListMap.this.remove(e.getKey(), e.getValue());
        }

        @Override
        public void clear() {
            JmcConcurrentSkipListMap.this.clear();
        }

        /** The elements, from an iterator that the program does not get. */
        private List<Map.Entry<K, V>> elements() {
            return list(JmcConcurrentSkipListMap.this.iterator(e -> e, false));
        }

        @Override
        public Object[] toArray() {
            return elements().toArray();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T[] toArray(T[] a) {
            return (T[]) JmcArrayMethods.toArray(elements(), a);
        }

        @Override
        public boolean removeIf(Predicate<? super Map.Entry<K, V>> filter) {
            Objects.requireNonNull(filter);
            return removeEntries(filter::test);
        }

        @Override
        public Spliterator<Map.Entry<K, V>> spliterator() {
            return new Parts<>(
                    e -> e, Spliterator.ORDERED | Spliterator.SORTED | Spliterator.DISTINCT) {
                @Override
                public Comparator<? super Map.Entry<K, V>> getComparator() {
                    return JmcConcurrentSkipListMap.this.entryOrder();
                }
            };
        }

        @Override
        public Stream<Map.Entry<K, V>> parallelStream() {
            throw unsupportedView("parallelStream");
        }
    }

    /** The view of the keys. */
    private final class Keys extends AbstractSet<K> implements NavigableSet<K> {
        @Override
        public Iterator<K> iterator() {
            return JmcConcurrentSkipListMap.this.iterator(Map.Entry::getKey);
        }

        @Override
        public int size() {
            return JmcConcurrentSkipListMap.this.size();
        }

        @Override
        public boolean isEmpty() {
            return JmcConcurrentSkipListMap.this.isEmpty();
        }

        @Override
        public boolean contains(Object o) {
            return containsKey(o);
        }

        @Override
        public boolean remove(Object o) {
            return JmcConcurrentSkipListMap.this.remove(o) != null;
        }

        @Override
        public void clear() {
            JmcConcurrentSkipListMap.this.clear();
        }

        /** The elements, from an iterator that the program does not get. */
        private List<K> elements() {
            return list(JmcConcurrentSkipListMap.this.iterator(Map.Entry::getKey, false));
        }

        @Override
        public Object[] toArray() {
            return elements().toArray();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T[] toArray(T[] a) {
            return (T[]) JmcArrayMethods.toArray(elements(), a);
        }

        @Override
        public K lower(K key) {
            return lowerKey(key);
        }

        @Override
        public K floor(K key) {
            return floorKey(key);
        }

        @Override
        public K ceiling(K key) {
            return ceilingKey(key);
        }

        @Override
        public K higher(K key) {
            return higherKey(key);
        }

        @Override
        public Comparator<? super K> comparator() {
            return JmcConcurrentSkipListMap.this.comparator();
        }

        @Override
        public K first() {
            return firstKey();
        }

        @Override
        public K last() {
            return lastKey();
        }

        @Override
        public K pollFirst() {
            return keyOrNull(pollFirstEntry());
        }

        @Override
        public K pollLast() {
            return keyOrNull(pollLastEntry());
        }

        @Override
        public Spliterator<K> spliterator() {
            return new Parts<>(
                    Map.Entry::getKey,
                    Spliterator.ORDERED | Spliterator.SORTED | Spliterator.DISTINCT) {
                @Override
                public Comparator<? super K> getComparator() {
                    return JmcConcurrentSkipListMap.super.comparator();
                }
            };
        }

        @Override
        public Stream<K> parallelStream() {
            throw unsupportedView("parallelStream");
        }

        @Override
        public Iterator<K> descendingIterator() {
            throw unsupportedView("descendingIterator");
        }

        @Override
        public NavigableSet<K> descendingSet() {
            throw unsupportedView("descendingSet");
        }

        @Override
        public NavigableSet<K> subSet(K from, boolean fromIn, K to, boolean toIn) {
            throw unsupportedView("subSet");
        }

        @Override
        public SortedSet<K> subSet(K from, K to) {
            throw unsupportedView("subSet");
        }

        @Override
        public NavigableSet<K> headSet(K to, boolean inclusive) {
            throw unsupportedView("headSet");
        }

        @Override
        public SortedSet<K> headSet(K to) {
            throw unsupportedView("headSet");
        }

        @Override
        public NavigableSet<K> tailSet(K from, boolean inclusive) {
            throw unsupportedView("tailSet");
        }

        @Override
        public SortedSet<K> tailSet(K from) {
            throw unsupportedView("tailSet");
        }
    }
}
