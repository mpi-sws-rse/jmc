package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.JmcArrayMethods;
import org.mpi_sws.jmc.runtime.JmcArrays;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.ReportsArrayWrites;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.reflect.Array;
import java.util.AbstractCollection;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.Spliterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Replacement of {@link ConcurrentHashMap} whose accesses are visible to the strategy.
 *
 * <p>The content is one field that refers to a list that is never modified. A call that only reads
 * raises one read event on that field. A call that may modify one entry is a critical section of the
 * map's lock: a read event, and a write event if the content changes. Two reading calls are
 * therefore independent; every other pair of calls is ordered, also if their keys differ, so a
 * strategy may explore executions that a finer model would not tell apart.
 *
 * <p>{@code compute}, {@code computeIfAbsent}, {@code computeIfPresent} and {@code merge} run the
 * function once, inside the critical section, as the JDK does. An iterator raises a read event for
 * each step, looks ahead by one entry and sees changes made meanwhile; {@code clear}, {@code
 * putAll}, {@code containsValue}, {@code equals}, {@code forEach}, {@code replaceAll} and the calls
 * of the views go through the entries one by one. A stream does so too, and does not look ahead.
 * Threads can share an iterator, an enumeration or a spliterator, so the accesses to its fields are
 * events too.
 *
 * <p>Three differences, which the report of a check that uses such a call names. {@code size} and
 * {@code isEmpty} are exact here; in the JDK they can miss modifications that other threads have not
 * finished. The entries come in the order in which their keys were first added, not in the order of
 * the hash codes, which can differ from one execution to the next; and a step of an iterator takes a
 * value and looks for the next entry at once. While a function runs, every other modification waits;
 * in the JDK only those wait whose keys fall into the same bin, and {@code putIfAbsent} and {@code
 * computeIfAbsent} for a key that is there do not wait even then if it is the first of its bin. So a
 * check can miss that such a call returns while a function runs, and can find a deadlock that the JDK
 * has for other hash codes only, or does not have.
 *
 * <p>{@code equals} of the keys, and of the values in {@code remove(key, value)} and {@code
 * replace(key, old, new)}, run inside the critical section, as in the JDK.
 *
 * <p>A removed key keeps its place in the list, so that it comes back there. The memory of a map and
 * the time of each call grow with the number of different keys that it has ever had, and an entry
 * that is added again refers to the removed ones before it.
 *
 * <p>A stream of a map that has never had an entry sees those that are added before it runs; the
 * JDK's stream does not. The estimated size of a spliterator is unknown. The report names both.
 *
 * <p>The bulk calls with a parallelism threshold, parallel streams, serialization and a
 * modification of the map by a function that the map runs are not supported and end the check.
 *
 * <p>Under the strategy {@code jmt} the content is a {@link JmcMapByKey} instead: with all entries in
 * one location the strategy would see a synchronization between threads that use different keys, and
 * miss weak outcomes. Only a new empty map, {@code get}, {@code put}, {@code putIfAbsent}, {@code
 * containsKey} and {@code getOrDefault} are supported there, and a key that is no string, boxed
 * value, enum constant or class only if main has put it into the map before it made a thread.
 *
 * @param <K> the type of the keys
 * @param <V> the type of the values
 */
public class JmcConcurrentHashMap<K, V> extends AbstractMap<K, V>
        implements ConcurrentMap<K, V>, Serializable {

    private static final String OWNER =
            "org/mpi_sws/jmc/api/util/concurrent/JmcConcurrentHashMap$Cell";
    private static final String FIELD = "content";
    private static final String DESCRIPTOR = "Ljava/util/List;";

    /** What a check that calls {@link #size} or {@link #isEmpty} does not cover. */
    static final String SIZE_LIMIT =
            "ConcurrentHashMap: size(), isEmpty(), mappingCount() and the size that toArray(T[]) of a"
                    + " view starts from are exact; behaviour that needs a size from which"
                    + " unfinished modifications of other threads are missing is not covered.";

    /** What a check that goes through the map does not cover. */
    static final String ORDER_LIMIT =
            "ConcurrentHashMap: the entries come in the order in which their keys were first added, and"
                    + " an iterator takes a value and finds the next entry in one step; behaviour that"
                    + " needs another order, or a change of the map between the two, is not covered."
                    + " A stream that is made before the map has had an entry sees later entries, which"
                    + " the JDK's does not, and estimateSize() of a spliterator is Long.MAX_VALUE."
                    + " toArray(T[]) of a wrapper of a view, such as Collections.unmodifiableSet, writes"
                    + " the array after it has gone through the map, the JDK's while it does.";

    /** What a check that runs a function inside the map has to be read with. */
    static final String FUNCTION_LIMIT =
            "ConcurrentHashMap: while compute, computeIfAbsent, computeIfPresent or merge runs its"
                    + " function, every other modification of the map waits. In the JDK only those with"
                    + " a key in the same bin wait, and putIfAbsent and computeIfAbsent for a key that"
                    + " is there can return at once even then. So a deadlock found here may need other"
                    + " hash codes or not exist in the JDK, and what the program does if such a call"
                    + " does not wait is not covered.";

    /**
     * An entry, or the place of a removed one if the value is null. Never modified.
     *
     * @param last the value, or the last one before the removal
     * @param id kept when the value changes; an entry that is added again gets a new one
     * @param earlier the removed entry whose place this one took, or null
     */
    private record Node<K, V>(
            K key, int hash, V value, V last, Object id, Node<K, V> earlier) {

        private static <K, V> Node<K, V> added(K key, int hash, V value, Node<K, V> earlier) {
            return new Node<>(key, hash, value, value, new Object(), earlier);
        }

        private Node<K, V> changed(V value) {
            return new Node<>(key, hash, value, value, id, earlier);
        }

        private Node<K, V> removed() {
            return new Node<>(key, hash, null, last, id, earlier);
        }
    }

    /** Holds the content; the events name this object, whose hash code does not change. */
    private static final class Cell {
        /** The list is never modified after it has been stored here. */
        private volatile List<?> content;

        Cell() {
            JmcRuntimeUtils.created(this);
        }
    }

    private final transient Cell cell = new Cell();

    /** The content under the strategy {@code jmt}, which uses nothing else here; otherwise null. */
    private final transient JmcMapByKey<V> byKey;

    /** Held by every call that may modify the map. */
    private final transient JmcReentrantLock lock;

    /** The thread that holds the lock. */
    private transient volatile Thread owner;

    /** Creates an empty map. */
    public JmcConcurrentHashMap() {
        this(Map.of(), true);
    }

    /**
     * Creates an empty map.
     *
     * @param initialCapacity has no effect
     */
    public JmcConcurrentHashMap(int initialCapacity) {
        this(initialCapacity, 0.75f, 1);
    }

    /**
     * Creates an empty map.
     *
     * @param initialCapacity has no effect
     * @param loadFactor has no effect
     */
    public JmcConcurrentHashMap(int initialCapacity, float loadFactor) {
        this(initialCapacity, loadFactor, 1);
    }

    /**
     * Creates an empty map.
     *
     * @param initialCapacity has no effect
     * @param loadFactor has no effect
     * @param concurrencyLevel has no effect
     */
    public JmcConcurrentHashMap(int initialCapacity, float loadFactor, int concurrencyLevel) {
        this(Map.of(), valid(initialCapacity, loadFactor, concurrencyLevel));
    }

    /**
     * Creates a map with the entries of another map.
     *
     * @param m the map
     */
    public JmcConcurrentHashMap(Map<? extends K, ? extends V> m) {
        this(m, true);
    }

    private JmcConcurrentHashMap(Map<? extends K, ? extends V> m, boolean valid) {
        if (isUnderJmt()) {
            if (m != Map.of()) {
                throw unsupported("copy of a map under jmt");
            }
            lock = null;
            byKey = new JmcMapByKey<>(this);
            return;
        }
        byKey = null;
        Place place = null;
        List<Node<K, V>> content = new ArrayList<>();
        for (Map.Entry<? extends K, ? extends V> e : m.entrySet()) {
            place = new Place(content, e.getKey(), e.getKey().hashCode());
            place.set(Objects.requireNonNull(e.getValue()));
            content = place.after;
        }
        lock = new JmcReentrantLock();
        store(content);
    }

    private static boolean valid(int initialCapacity, float loadFactor, int concurrencyLevel) {
        if (!(loadFactor > 0.0f) || initialCapacity < 0 || concurrencyLevel <= 0) {
            throw new IllegalArgumentException();
        }
        return true;
    }

    /** Outside a check, the strategy is still that of the check before. */
    private static boolean isUnderJmt() {
        return JmcRuntime.strategy() instanceof JmtStrategy && !JmcRuntime.isOutside();
    }

    /** Reads the content: one read event. */
    @SuppressWarnings("unchecked")
    private List<Node<K, V>> load() {
        refuseUnderJmt();
        JmcRuntimeUtils.readEventWithoutYield(cell, OWNER, FIELD, DESCRIPTOR);
        List<?> actual = cell.content;
        return (List<Node<K, V>>) JmcRuntimeUtils.yieldRead(actual);
    }

    /** Replaces the content: one write event. */
    private void store(List<Node<K, V>> content) {
        refuseUnderJmt();
        JmcRuntimeUtils.writeEventWithoutYield(cell, content, OWNER, FIELD, DESCRIPTOR);
        cell.content = content;
        JmcRuntime.yield();
    }

    /** The place of a key in a content, and the content after a modification there. */
    private final class Place {
        private final List<Node<K, V>> before;
        private final K key;
        private final int hash;
        private final int index;
        private List<Node<K, V>> after;

        private Place(List<Node<K, V>> before, K key, int hash) {
            this.before = before;
            this.key = key;
            this.hash = hash;
            this.index = find(before, key, hash);
        }

        /** The value, or null. */
        private V value() {
            return index < 0 ? null : before.get(index).value();
        }

        /** Sets the value. The map keeps the key of an entry whose value is replaced. */
        private void set(V value) {
            after = new ArrayList<>(before);
            if (index < 0) {
                after.add(Node.added(key, hash, value, null));
            } else {
                Node<K, V> old = before.get(index);
                after.set(
                        index,
                        value() == null
                                ? Node.added(key, hash, value, old)
                                : old.changed(value));
            }
        }

        /** Removes the entry; a key that is added again gets its old place. */
        private void remove() {
            after = new ArrayList<>(before);
            after.set(index, before.get(index).removed());
        }
    }

    private static <K, V> int find(List<Node<K, V>> content, Object key, int hash) {
        for (int i = 0; i < content.size(); i++) {
            Node<K, V> n = content.get(i);
            if (n.hash() == hash && (n.key() == key || key.equals(n.key()))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Runs a modification of one entry as a critical section of the map's lock.
     *
     * @param change gets the place of the key
     */
    @SuppressWarnings("unchecked")
    private <R> R modify(Object key, Function<Place, R> change) {
        refuseUnderJmt();
        int hash = key.hashCode();
        if (owner == Thread.currentThread()) {
            throw unsupported("modification by a function or equals that the map runs");
        }
        lock.lock();
        owner = Thread.currentThread();
        try {
            Place place = new Place(load(), (K) key, hash);
            R result = change.apply(place);
            if (place.after != null) {
                store(place.after);
            }
            return result;
        } finally {
            owner = null;
            lock.unlock();
        }
    }

    /**
     * Whether the content is {@link #byKey}. A map in a static field can be older than the check, and
     * one that a check has made can be used after it.
     */
    private boolean usesKeys() {
        boolean jmt = isUnderJmt();
        if (jmt && (byKey == null || byKey.isOld())) {
            throw unsupported("under jmt a map that the current execution has not made");
        }
        if (!jmt && byKey != null) {
            throw unsupported("a map made by a check under jmt, used outside it");
        }
        return jmt;
    }

    /** Every call but those that {@link JmcMapByKey} has comes here, by the first access. */
    private void refuseUnderJmt() {
        if (usesKeys()) {
            throw unsupported(
                    "under jmt a call other than get, put, putIfAbsent, containsKey and"
                            + " getOrDefault");
        }
    }

    /** Ends the check, also if the program catches the exception or a thread other than main asks. */
    static RuntimeException unsupported(String what) {
        String name = "java.util.concurrent.ConcurrentHashMap: " + what;
        JmcRefusal.refuse(name);
        return new UnsupportedOperationException(name);
    }

    /**
     * Goes through the entries as the bulk calls of the JDK do: the next entry is looked up when the
     * action for the previous one has ended.
     *
     * @param action returns whether to go on
     * @return whether the action has always returned true
     */
    private boolean traverse(Predicate<Node<K, V>> action) {
        CheckLimits.note(ORDER_LIMIT);
        int next = 0;
        while (true) {
            List<Node<K, V>> content = load();
            next = live(content, next);
            if (next == content.size()) {
                return true;
            }
            if (!action.test(content.get(next))) {
                return false;
            }
            next++;
        }
    }

    /** The first entry that is not removed at a place or after it; the size if there is none. */
    private static <K, V> int live(List<Node<K, V>> content, int from) {
        int i = from;
        while (i < content.size() && content.get(i).value() == null) {
            i++;
        }
        return i;
    }

    @Override
    public V get(Object key) {
        if (usesKeys()) {
            return byKey.get(key);
        }
        int hash = key.hashCode();
        List<Node<K, V>> content = load();
        int i = find(content, key, hash);
        return i < 0 ? null : content.get(i).value();
    }

    @Override
    public boolean containsKey(Object key) {
        return get(key) != null;
    }

    @Override
    public V getOrDefault(Object key, V defaultValue) {
        V v = get(key);
        return v == null ? defaultValue : v;
    }

    @Override
    public boolean containsValue(Object value) {
        Objects.requireNonNull(value);
        return !traverse(n -> n.value() != value && !value.equals(n.value()));
    }

    /**
     * Whether a value is in the map.
     *
     * @param value the value
     * @return whether it is
     */
    public boolean contains(Object value) {
        return containsValue(value);
    }

    /** The number of entries. Private, because a subclass can override the public methods. */
    private int count() {
        CheckLimits.note(SIZE_LIMIT);
        int size = 0;
        for (Node<K, V> n : load()) {
            size += n.value() == null ? 0 : 1;
        }
        return size;
    }

    @Override
    public int size() {
        return count();
    }

    /**
     * The number of entries.
     *
     * @return the number
     */
    public long mappingCount() {
        return count();
    }

    @Override
    public boolean isEmpty() {
        return count() == 0;
    }

    private V put(K key, V value, boolean onlyIfAbsent) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        return modify(
                key,
                p -> {
                    if (p.value() == null || !onlyIfAbsent) {
                        p.set(value);
                    }
                    return p.value();
                });
    }

    @Override
    public V put(K key, V value) {
        return usesKeys() ? byKey.put(key, value, false) : put(key, value, false);
    }

    @Override
    public V putIfAbsent(K key, V value) {
        return usesKeys() ? byKey.put(key, value, true) : put(key, value, true);
    }

    @Override
    public void putAll(Map<? extends K, ? extends V> m) {
        for (Map.Entry<? extends K, ? extends V> e : m.entrySet()) {
            put(e.getKey(), e.getValue(), false);
        }
    }

    @Override
    public V remove(Object key) {
        return delete(key);
    }

    private V delete(Object key) {
        return modify(
                key,
                p -> {
                    if (p.value() != null) {
                        p.remove();
                    }
                    return p.value();
                });
    }

    /** Replaces a value that is the given one or equal to it, or removes it if the new one is null. */
    private boolean exchange(Object key, Object old, V value) {
        return modify(
                key,
                p -> {
                    V v = p.value();
                    if (v == null || v != old && !old.equals(v)) {
                        return false;
                    }
                    if (value == null) {
                        p.remove();
                    } else {
                        p.set(value);
                    }
                    return true;
                });
    }

    @Override
    public boolean remove(Object key, Object value) {
        Objects.requireNonNull(key);
        return value != null && exchange(key, value, null);
    }

    @Override
    public boolean replace(K key, V oldValue, V newValue) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(oldValue);
        Objects.requireNonNull(newValue);
        return exchange(key, oldValue, newValue);
    }

    @Override
    public V replace(K key, V value) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        return modify(
                key,
                p -> {
                    if (p.value() != null) {
                        p.set(value);
                    }
                    return p.value();
                });
    }

    @Override
    public void clear() {
        traverse(
                n -> {
                    delete(n.key());
                    return true;
                });
    }

    /** Runs a function inside the critical section and stores its result; null removes the entry. */
    private V update(K key, Predicate<V> applies, Function<V, ? extends V> f) {
        CheckLimits.note(FUNCTION_LIMIT);
        return modify(
                key,
                p -> {
                    V old = p.value();
                    if (!applies.test(old)) {
                        return old;
                    }
                    V v = f.apply(old);
                    if (v != null) {
                        p.set(v);
                    } else if (old != null) {
                        p.remove();
                    }
                    return v;
                });
    }

    @Override
    public V computeIfAbsent(K key, Function<? super K, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(f);
        return update(key, old -> old == null, old -> f.apply(key));
    }

    @Override
    public V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(f);
        return update(key, old -> old != null, old -> f.apply(key, old));
    }

    @Override
    public V compute(K key, BiFunction<? super K, ? super V, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(f);
        return update(key, old -> true, old -> f.apply(key, old));
    }

    @Override
    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> f) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        Objects.requireNonNull(f);
        return update(key, old -> true, old -> old == null ? value : f.apply(old, value));
    }

    @Override
    public void forEach(BiConsumer<? super K, ? super V> action) {
        Objects.requireNonNull(action);
        each(action);
    }

    private void each(BiConsumer<? super K, ? super V> action) {
        traverse(
                n -> {
                    action.accept(n.key(), n.value());
                    return true;
                });
    }

    @Override
    public void replaceAll(BiFunction<? super K, ? super V, ? extends V> f) {
        Objects.requireNonNull(f);
        traverse(
                n -> {
                    K key = n.key();
                    V v = n.value();
                    while (v != null
                            && !exchange(key, v, Objects.requireNonNull(f.apply(key, v)))) {
                        v = get(key);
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
        if (!traverse(
                n -> {
                    Object v = other.get(n.key());
                    return v != null && (v == n.value() || v.equals(n.value()));
                })) {
            return false;
        }
        for (Map.Entry<?, ?> e : other.entrySet()) {
            Object v = e.getValue();
            if (e.getKey() == null || v == null) {
                return false;
            }
            V own = get(e.getKey());
            if (own == null || v != own && !v.equals(own)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int[] h = new int[1];
        traverse(
                n -> {
                    h[0] += n.key().hashCode() ^ n.value().hashCode();
                    return true;
                });
        return h[0];
    }

    @Override
    public String toString() {
        List<String> entries = new ArrayList<>();
        traverse(
                n ->
                        entries.add(
                                (n.key() == this ? "(this Map)" : n.key())
                                        + "="
                                        + (n.value() == this ? "(this Map)" : n.value())));
        return "{" + String.join(", ", entries) + "}";
    }

    /**
     * The keys, as an enumeration.
     *
     * @return the keys
     */
    public Enumeration<K> keys() {
        return new Steps<>(this, (k, v) -> k);
    }

    /**
     * The values, as an enumeration.
     *
     * @return the values
     */
    public Enumeration<V> elements() {
        return new Steps<>(this, (k, v) -> v);
    }

    @Override
    public KeySetView<K, V> keySet() {
        return new KeySetView<>(this, null);
    }

    /**
     * A view of the keys to which keys can be added.
     *
     * @param mappedValue the value of the added keys
     * @return the view
     */
    public KeySetView<K, V> keySet(V mappedValue) {
        return new KeySetView<>(this, Objects.requireNonNull(mappedValue));
    }

    /**
     * Creates an empty set.
     *
     * @return the set
     * @param <T> the type of the elements
     */
    public static <T> KeySetView<T, Boolean> newKeySet() {
        return new KeySetView<>(new JmcConcurrentHashMap<>(), Boolean.TRUE);
    }

    /**
     * Creates an empty set.
     *
     * @param initialCapacity has no effect
     * @return the set
     * @param <T> the type of the elements
     */
    public static <T> KeySetView<T, Boolean> newKeySet(int initialCapacity) {
        return new KeySetView<>(new JmcConcurrentHashMap<>(initialCapacity), Boolean.TRUE);
    }

    @Override
    public Collection<V> values() {
        return new Values();
    }

    @Override
    public Set<Map.Entry<K, V>> entrySet() {
        return new Entries();
    }

    /** The place of an iterator or a spliterator that has found the end; it does not go on from there. */
    private static final int END = Integer.MAX_VALUE;

    /**
     * Goes through the map as the JDK's spliterators do: nothing is looked up when it is created, and
     * the next entry only when it is asked for, so after the action for the previous one.
     *
     * <p>The JDK's has a next entry and an index of the table. A step reads the next entry and writes
     * it, also at the end, and it reads and writes the index only if the bin of that entry has no more
     * entries. Here the place in the content takes the part of both: a step reads it, and writes it
     * unless the end was found before. For what this leaves out see {@link JmcIteratorMaker}.
     */
    private static final class Walk<K, V, T> implements Spliterator<T> {
        private final JmcConcurrentHashMap<K, V> map;
        private final BiFunction<K, V, T> part;
        private final int characteristics;
        /** Where to look for the next entry, or {@link #END}. */
        private final JmcIteratorIndex place = new JmcIteratorIndex(0, true);
        private final JmcIteratorMaker maker = new JmcIteratorMaker();

        private Walk(JmcConcurrentHashMap<K, V> map, BiFunction<K, V, T> part, int distinct) {
            CheckLimits.note(ORDER_LIMIT);
            this.map = map;
            this.part = part;
            this.characteristics = CONCURRENT | NONNULL | distinct;
        }

        @Override
        public boolean tryAdvance(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            maker.noteUse();
            int from = place.get();
            if (from == END) {
                return false;
            }
            List<Node<K, V>> content = map.load();
            int now = live(content, from);
            if (now == content.size()) {
                place.set(END);
                return false;
            }
            place.set(now + 1);
            action.accept(part.apply(content.get(now).key(), content.get(now).value()));
            return true;
        }

        /** Called by a parallel stream, whose threads JMC does not control. */
        @Override
        public Spliterator<T> trySplit() {
            throw unsupported("parallel stream, or trySplit, of a view");
        }

        /** Unknown; so a parallel stream calls {@link #trySplit} before it reads an entry. */
        @Override
        public long estimateSize() {
            return Long.MAX_VALUE;
        }

        @Override
        public int characteristics() {
            return characteristics;
        }
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        throw unsupported("serialization");
    }

    /**
     * An entry that an iterator has found.
     *
     * @param place its place in the content, which stays the same
     */
    private record Found<K, V>(Node<K, V> node, int place) {}

    /**
     * Goes through the map as the JDK's iterators do: the next entry is looked up when the previous
     * one is handed out, which has the value of that moment, or its last one if it was removed.
     *
     * <p>The fields are those of the JDK's iterator, and {@code next} accesses them in its order: it
     * reads the next entry, writes the last one, reads and writes the index, and writes the next entry.
     * So a thread that shares the iterator can get an entry again, or miss one. The JDK reads the next
     * entry once more, and goes on in its bin; only if that has no more entries, it uses the index. Here
     * each entry has its own place. For what this leaves out see {@link JmcIteratorMaker}.
     */
    private static final class Steps<K, V, T> implements Iterator<T>, Enumeration<T> {
        private final JmcConcurrentHashMap<K, V> map;
        private final BiFunction<K, V, T> part;
        /** Where to look for the entry after the next one, or {@link #END}. */
        private final JmcIteratorIndex index;
        private final JmcIteratorField<Found<K, V>> next;
        private final JmcIteratorField<K> last;
        private final JmcIteratorMaker maker = new JmcIteratorMaker();

        /** Creates an iterator for the program. */
        private Steps(JmcConcurrentHashMap<K, V> map, BiFunction<K, V, T> part) {
            this(map, part, true);
        }

        /**
         * Creates an iterator.
         *
         * @param shared whether the program gets it
         */
        private Steps(JmcConcurrentHashMap<K, V> map, BiFunction<K, V, T> part, boolean shared) {
            CheckLimits.note(ORDER_LIMIT);
            this.map = map;
            this.part = part;
            this.index = new JmcIteratorIndex(0, shared);
            this.next = new JmcIteratorField<>(null, shared);
            this.last = new JmcIteratorField<>(null, shared);
            advance(map.load(), 0);
        }

        private void advance(List<Node<K, V>> content, int from) {
            if (from == END) {
                next.set(null);
                return;
            }
            int place = live(content, from);
            if (place == content.size()) {
                index.set(END);
                next.set(null);
            } else {
                index.set(place + 1);
                next.set(new Found<>(content.get(place), place));
            }
        }

        @Override
        public boolean hasNext() {
            maker.noteUse();
            return next.get() != null;
        }

        @Override
        public T next() {
            maker.noteUse();
            Found<K, V> found = next.get();
            if (found == null) {
                throw new NoSuchElementException();
            }
            K key = found.node().key();
            last.set(key);
            // Read before the map, whose content then has all places that the iterator has seen.
            int from = index.get();
            List<Node<K, V>> content = map.load();
            Node<K, V> now = content.get(found.place());
            while (now.id() != found.node().id()) {
                now = now.earlier(); // removed, and its key added again
            }
            V value = now.last();
            advance(content, from);
            return part.apply(key, value);
        }

        @Override
        public void remove() {
            maker.noteUse();
            K key = last.get();
            if (key == null) {
                throw new IllegalStateException();
            }
            last.set(null);
            map.delete(key);
        }

        @Override
        public boolean hasMoreElements() {
            return hasNext();
        }

        @Override
        public T nextElement() {
            return next();
        }
    }

    private static <T> List<T> list(Iterator<T> elements) {
        List<T> list = new ArrayList<>();
        elements.forEachRemaining(list::add);
        return list;
    }

    /**
     * Writes the elements to the array while it goes through the map, as the JDK does: another
     * thread can see the first ones and then add an entry that the traversal still finds. If the
     * array becomes too small, it keeps what has been written, and the result is a new array.
     */
    @SuppressWarnings("unchecked")
    private static <T> T[] fill(T[] given, long count, Iterator<?> elements) {
        T[] array =
                given.length >= count
                        ? given
                        : (T[]) Array.newInstance(given.getClass().getComponentType(), (int) count);
        int size = 0;
        while (elements.hasNext()) {
            Object element = elements.next();
            if (size == array.length) {
                int larger = 2 * size + 1;
                array =
                        array == given
                                ? (T[]) JmcArrayMethods.copyOf(array, larger)
                                : Arrays.copyOf(array, larger);
            }
            store(array, size++, element, array == given);
        }
        if (array == given) {
            if (size < array.length) {
                store(array, size, null, true);
            }
            return array;
        }
        return size == array.length ? array : Arrays.copyOf(array, size);
    }

    /** An array that no other thread has needs no events. */
    private static void store(Object[] array, int i, Object element, boolean ofTheProgram) {
        if (ofTheProgram) {
            JmcArrays.storeRef(array, i, element);
        } else {
            array[i] = element;
        }
    }

    private static boolean removeEach(Collection<?> from, Collection<?> elements) {
        boolean modified = false;
        for (Object e : elements) {
            modified |= from.remove(e);
        }
        return modified;
    }

    private static boolean sameSet(Set<?> set, Object o) {
        return o == set
                || o instanceof Set<?> other && set.containsAll(other) && other.containsAll(set);
    }

    /** An entry that writes a new value to the map. */
    private final class Entry extends AbstractMap.SimpleEntry<K, V> {
        private Entry(K key, V value) {
            super(key, value);
        }

        @Override
        public V setValue(V value) {
            V old = super.setValue(Objects.requireNonNull(value));
            put(getKey(), value, false);
            return old;
        }
    }

    /**
     * Replacement of the JDK's view of the keys.
     *
     * @param <K> the type of the keys
     * @param <V> the type of the values
     */
    public static final class KeySetView<K, V> extends AbstractSet<K>
            implements Serializable, ReportsArrayWrites {
        private final transient JmcConcurrentHashMap<K, V> map;
        private final transient V value;

        private KeySetView(JmcConcurrentHashMap<K, V> map, V value) {
            this.map = map;
            this.value = value;
        }

        /**
         * The map of this view.
         *
         * @return the map
         */
        public JmcConcurrentHashMap<K, V> getMap() {
            return map;
        }

        /**
         * The value of added keys.
         *
         * @return the value, or null if no key can be added
         */
        public V getMappedValue() {
            return value;
        }

        @Override
        public Iterator<K> iterator() {
            return new Steps<>(map, (k, v) -> k);
        }

        /** An iterator that the program does not get. */
        private Iterator<K> privately() {
            return new Steps<>(map, (k, v) -> k, false);
        }

        @Override
        public int size() {
            return map.size();
        }

        @Override
        public boolean isEmpty() {
            return map.isEmpty();
        }

        @Override
        public boolean contains(Object o) {
            return map.containsKey(o);
        }

        @Override
        public boolean add(K key) {
            if (value == null) {
                throw new UnsupportedOperationException();
            }
            return map.put(key, value, true) == null;
        }

        @Override
        public boolean addAll(Collection<? extends K> keys) {
            if (value == null) {
                throw new UnsupportedOperationException();
            }
            boolean added = false;
            for (K key : keys) {
                added |= add(key);
            }
            return added;
        }

        @Override
        public boolean remove(Object o) {
            return map.remove(o) != null;
        }

        @Override
        public boolean removeAll(Collection<?> elements) {
            return removeEach(this, elements);
        }

        @Override
        public void clear() {
            map.clear();
        }

        @Override
        public boolean equals(Object o) {
            return sameSet(this, o);
        }

        @Override
        public int hashCode() {
            return super.hashCode();
        }

        @Override
        public void forEach(Consumer<? super K> action) {
            Objects.requireNonNull(action);
            map.each((k, v) -> action.accept(k));
        }

        @Override
        public Object[] toArray() {
            return list(privately()).toArray();
        }

        @Override
        public <T> T[] toArray(T[] a) {
            return fill(a, map.mappingCount(), privately());
        }

        @Override
        public Spliterator<K> spliterator() {
            return new Walk<>(map, (k, v) -> k, Spliterator.DISTINCT);
        }

        @Override
        public Stream<K> parallelStream() {
            throw unsupported("parallelStream of a view");
        }

        private void writeObject(ObjectOutputStream out) throws IOException {
            throw unsupported("serialization");
        }
    }

    /** The view of the values. */
    private final class Values extends AbstractCollection<V> implements ReportsArrayWrites {
        @Override
        public Iterator<V> iterator() {
            return new Steps<>(JmcConcurrentHashMap.this, (k, v) -> v);
        }

        /** An iterator that the program does not get. */
        private Iterator<V> privately() {
            return new Steps<>(JmcConcurrentHashMap.this, (k, v) -> v, false);
        }

        @Override
        public int size() {
            return JmcConcurrentHashMap.this.size();
        }

        @Override
        public boolean isEmpty() {
            return JmcConcurrentHashMap.this.isEmpty();
        }

        @Override
        public boolean contains(Object o) {
            return containsValue(o);
        }

        @Override
        public void clear() {
            JmcConcurrentHashMap.this.clear();
        }

        @Override
        public boolean removeIf(Predicate<? super V> filter) {
            Objects.requireNonNull(filter);
            return removeEntries(n -> filter.test(n.value()));
        }

        @Override
        public void forEach(Consumer<? super V> action) {
            Objects.requireNonNull(action);
            each((k, v) -> action.accept(v));
        }

        @Override
        public Object[] toArray() {
            return list(privately()).toArray();
        }

        @Override
        public <T> T[] toArray(T[] a) {
            return fill(a, mappingCount(), privately());
        }

        @Override
        public Spliterator<V> spliterator() {
            return new Walk<>(JmcConcurrentHashMap.this, (k, v) -> v, 0);
        }

        @Override
        public Stream<V> parallelStream() {
            throw unsupported("parallelStream of a view");
        }
    }

    /** Removes the entries that a filter accepts and whose value has not changed meanwhile. */
    private boolean removeEntries(Predicate<Node<K, V>> filter) {
        boolean[] removed = new boolean[1];
        traverse(
                n -> {
                    if (filter.test(n) && exchange(n.key(), n.value(), null)) {
                        removed[0] = true;
                    }
                    return true;
                });
        return removed[0];
    }

    /** The view of the entries. */
    private final class Entries extends AbstractSet<Map.Entry<K, V>>
            implements ReportsArrayWrites {
        @Override
        public Iterator<Map.Entry<K, V>> iterator() {
            return new Steps<>(JmcConcurrentHashMap.this, Entry::new);
        }

        /** An iterator that the program does not get. */
        private Iterator<Map.Entry<K, V>> privately() {
            return new Steps<>(JmcConcurrentHashMap.this, Entry::new, false);
        }

        @Override
        public int size() {
            return JmcConcurrentHashMap.this.size();
        }

        @Override
        public boolean isEmpty() {
            return JmcConcurrentHashMap.this.isEmpty();
        }

        @Override
        public boolean contains(Object o) {
            if (!(o instanceof Map.Entry<?, ?> e) || e.getKey() == null) {
                return false;
            }
            V v = get(e.getKey());
            Object expected = e.getValue();
            return v != null && expected != null && (expected == v || expected.equals(v));
        }

        @Override
        public boolean add(Map.Entry<K, V> e) {
            return put(e.getKey(), e.getValue(), false) == null;
        }

        @Override
        public boolean remove(Object o) {
            return o instanceof Map.Entry<?, ?> e
                    && e.getKey() != null
                    && JmcConcurrentHashMap.this.remove(e.getKey(), e.getValue());
        }

        @Override
        public boolean removeAll(Collection<?> elements) {
            return removeEach(this, elements);
        }

        @Override
        public void clear() {
            JmcConcurrentHashMap.this.clear();
        }

        @Override
        public boolean equals(Object o) {
            return sameSet(this, o);
        }

        @Override
        public int hashCode() {
            return JmcConcurrentHashMap.this.hashCode();
        }

        @Override
        public boolean removeIf(Predicate<? super Map.Entry<K, V>> filter) {
            Objects.requireNonNull(filter);
            return removeEntries(
                    n -> filter.test(new AbstractMap.SimpleImmutableEntry<>(n.key(), n.value())));
        }

        @Override
        public void forEach(Consumer<? super Map.Entry<K, V>> action) {
            Objects.requireNonNull(action);
            each((k, v) -> action.accept(new Entry(k, v)));
        }

        @Override
        public Object[] toArray() {
            return list(privately()).toArray();
        }

        @Override
        public <T> T[] toArray(T[] a) {
            return fill(a, mappingCount(), privately());
        }

        @Override
        public Spliterator<Map.Entry<K, V>> spliterator() {
            return new Walk<>(JmcConcurrentHashMap.this, Entry::new, Spliterator.DISTINCT);
        }

        @Override
        public Stream<Map.Entry<K, V>> parallelStream() {
            throw unsupported("parallelStream of a view");
        }
    }
}
