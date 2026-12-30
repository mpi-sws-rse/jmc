package scala;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** The cache, with the lock and the map of Scala 2.13.16; {@code unapply} is left out. */
public abstract class UniquenessCache<K, V> {
    private final ReentrantReadWriteLock rwl = new ReentrantReadWriteLock();
    private final ReentrantReadWriteLock.ReadLock rlock = rwl.readLock();
    private final ReentrantReadWriteLock.WriteLock wlock = rwl.writeLock();
    private final WeakHashMap<K, WeakReference<V>> map = new WeakHashMap<>();

    public abstract V valueFromKey(K key);

    private V cached(K key) {
        rlock.lock();
        try {
            WeakReference<V> reference = map.get(key);
            return reference == null ? null : reference.get();
        } finally {
            rlock.unlock();
        }
    }

    private V updateCache(K key) {
        wlock.lock();
        try {
            V found = cached(key);
            if (found != null) {
                return found;
            }
            map.remove(key);
            V made = valueFromKey(key);
            map.put(key, new WeakReference<>(made));
            return made;
        } finally {
            wlock.unlock();
        }
    }

    public V apply(K key) {
        V found = cached(key);
        return found == null ? updateCache(key) : found;
    }
}
