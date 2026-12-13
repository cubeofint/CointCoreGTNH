package coint.ae2;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

/**
 * One snapshot per monitor, shared by broadcasts until a subscription changes. Each iterator keeps its own
 * generation alive during callbacks, including nested broadcasts after an add or remove.
 */
public final class ListenerSnapshot<K, V> implements Iterable<Entry<K, V>> {

    private final Map<K, V> live;
    private List<Entry<K, V>> snapshot;

    public ListenerSnapshot(Map<K, V> live) {
        this.live = live;
    }

    public void invalidate() {
        snapshot = null;
    }

    @Override
    public Iterator<Entry<K, V>> iterator() {
        if (snapshot == null) {
            List<Entry<K, V>> copy = new ArrayList<>(live.size());
            for (Entry<K, V> entry : live.entrySet()) {
                copy.add(new AbstractMap.SimpleImmutableEntry<>(entry));
            }
            snapshot = copy;
        }
        return new Iterator<Entry<K, V>>() {

            private final Iterator<Entry<K, V>> entries = snapshot.iterator();
            private Entry<K, V> last;

            @Override
            public boolean hasNext() {
                return entries.hasNext();
            }

            @Override
            public Entry<K, V> next() {
                last = entries.next();
                return last;
            }

            @Override
            public void remove() {
                if (last == null) throw new IllegalStateException();
                // A callback may already have registered this receiver again with a different token.
                if (live.get(last.getKey()) == last.getValue()) {
                    live.remove(last.getKey());
                    invalidate();
                }
                last = null;
            }
        };
    }
}
