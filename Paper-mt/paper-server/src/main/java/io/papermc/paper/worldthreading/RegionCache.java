package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * Remembers how a list of things which do not move was split into regions. Comparing the list with the one of the last
 * tick is far cheaper than splitting it again, and for example the chunks of a world are the same in most ticks.
 *
 * <p>Only used by the thread ticking the world.
 */
public final class RegionCache<T> {

    private Object[] members = new Object[0];
    private List<TickRegion<T>> regions = List.of();
    private long reused;

    /** @return the regions of {@code current}, which must not be modified */
    List<TickRegion<T>> split(final List<T> current, final ToIntFunction<T> chunkX, final ToIntFunction<T> chunkZ) {
        if (this.isSame(current)) {
            ++this.reused;
            return this.regions;
        }
        final List<T> copy = new ArrayList<>(current); // the caller may reuse its list
        this.members = copy.toArray();
        this.regions = TickRegion.split(copy, chunkX, chunkZ);
        return this.regions;
    }

    private boolean isSame(final List<T> current) {
        final Object[] members = this.members;
        if (members.length != current.size()) {
            return false;
        }
        for (int i = 0; i < members.length; ++i) {
            if (members[i] != current.get(i)) {
                return false;
            }
        }
        return true;
    }

    /** Lets go of the members, to be called when they are no longer split. */
    public void clear() {
        this.members = new Object[0];
        this.regions = List.of();
    }

    /** How often a split was avoided. */
    public long getReused() {
        return this.reused;
    }
}
