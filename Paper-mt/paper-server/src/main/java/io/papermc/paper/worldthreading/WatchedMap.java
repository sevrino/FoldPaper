package io.papermc.paper.worldthreading;

import com.google.common.collect.ForwardingMap;
import java.util.Map;

/**
 * Hands out a map and remembers whether anyone ever used it. The owner keeps using the wrapped map directly, so
 * {@link #used()} only turns true for others, such as a plugin which gets the field of a server class by reflection.
 * From then on the owner cannot know what the map holds without looking, even for views taken from it earlier.
 */
public final class WatchedMap<K, V> extends ForwardingMap<K, V> {

    private final Map<K, V> map;
    private boolean used;

    public WatchedMap(final Map<K, V> map) {
        this.map = map;
    }

    @Override
    protected Map<K, V> delegate() {
        this.used = true;
        return this.map;
    }

    public boolean used() {
        return this.used;
    }
}
