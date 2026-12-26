package io.papermc.paper.worldthreading;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.ToIntFunction;
import org.jspecify.annotations.Nullable;

/**
 * Things of one world which are far enough from all others to be ticked on their own thread.
 *
 * <p>Chunks are grouped into 4x4 cells, and cells with less than two others between them end up in the same region, so there
 * are at least 8 unused chunks between two regions. A region owns the 4 chunks around its cells, which makes
 * the owned areas disjoint. Everything else needs exclusive access.
 */
public final class TickRegion<T> {

    private static final int CELL_SHIFT = 2;
    /** Cells up to this far away from each other belong to the same region. */
    private static final int REACH = 2;
    private static final int OWNED_SHIFT = 2;

    /** In insertion order. */
    public final List<T> members = new ArrayList<>();
    private final LongOpenHashSet owned;

    /** If not null, contains all members which were not ticked yet, and may be added to by the thread ticking the region. */
    @Nullable ObjectLinkedOpenHashSet<T> queue;

    /** State kept by whatever ticks the members, only used by the thread ticking the region or with everything else stopped. */
    public @Nullable Object attachment;

    private TickRegion() {
        this.owned = new LongOpenHashSet();
    }

    private TickRegion(final LongOpenHashSet owned) {
        this.owned = owned;
    }

    /** @return a region of the same area for other things in it */
    public <U> TickRegion<U> withMembers(final List<U> members) {
        final TickRegion<U> ret = new TickRegion<>(this.owned);
        ret.members.addAll(members);
        return ret;
    }

    void useQueue() {
        this.queue = new ObjectLinkedOpenHashSet<>(this.members);
    }

    Iterator<T> iterator() {
        final ObjectLinkedOpenHashSet<T> queue = this.queue;
        return queue == null ? this.members.iterator() : new Iterator<>() {
            @Override
            public boolean hasNext() {
                return !queue.isEmpty();
            }

            @Override
            public T next() {
                return queue.removeFirst();
            }
        };
    }

    private static final int RECENT_CELLS = 256;

    private static int recentSlot(final long cell) {
        return (int)(cell & 15 | (cell >>> 28) & 240) & (RECENT_CELLS - 1); // x and z in 4 bits each
    }

    private static long key(final int x, final int z) {
        return ((long)z << 32) | (x & 0xFFFFFFFFL);
    }

    static long ownedKey(final int chunkX, final int chunkZ) {
        return key(chunkX >> OWNED_SHIFT, chunkZ >> OWNED_SHIFT);
    }

    boolean owns(final long ownedKey) {
        return this.owned.contains(ownedKey);
    }

    public boolean owns(final int chunkX, final int chunkZ) {
        return this.owns(ownedKey(chunkX, chunkZ));
    }

    /** @return the regions, largest first */
    public static <T> List<TickRegion<T>> split(final List<T> members, final ToIntFunction<T> chunkX, final ToIntFunction<T> chunkZ) {
        return split(members, member -> key(chunkX.applyAsInt(member) >> CELL_SHIFT, chunkZ.applyAsInt(member) >> CELL_SHIFT));
    }

    /** Same for things in blocks, of which the position is only asked for once. */
    static <T> List<TickRegion<T>> splitBlocks(final List<T> members, final java.util.function.Function<T, net.minecraft.core.BlockPos> pos) {
        return split(members, member -> {
            final net.minecraft.core.BlockPos at = pos.apply(member);
            return key(at.getX() >> (4 + CELL_SHIFT), at.getZ() >> (4 + CELL_SHIFT));
        });
    }

    private static <T> List<TickRegion<T>> split(final List<T> members, final java.util.function.ToLongFunction<T> cellOf) {
        final long[] cells = new long[members.size()];
        for (int i = 0; i < cells.length; ++i) {
            cells[i] = cellOf.applyAsLong(members.get(i));
        }
        return split(members, cells);
    }

    static long cellOf(final int chunkX, final int chunkZ) {
        return key(chunkX >> CELL_SHIFT, chunkZ >> CELL_SHIFT);
    }

    /** @param cells of the members, may be longer */
    static <T> List<TickRegion<T>> split(final List<T> members, final long[] cells) {
        final int count = members.size();
        final Long2ObjectLinkedOpenHashMap<TickRegion<T>> regionByCell = new Long2ObjectLinkedOpenHashMap<>();
        // members of different regions alternate when they are sorted by time, so the last few cells are remembered
        final long[] recent = new long[RECENT_CELLS];
        java.util.Arrays.fill(recent, Long.MIN_VALUE);
        for (int i = 0; i < count; ++i) {
            final long cell = cells[i];
            final int slot = recentSlot(cell);
            if (recent[slot] != cell) {
                recent[slot] = cell;
                regionByCell.put(cell, null);
            }
        }

        final List<TickRegion<T>> ret = new ArrayList<>();
        final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        final long[] starts = regionByCell.keySet().toLongArray();
        final LongOpenHashSet unassigned = new LongOpenHashSet(starts);
        for (final long start : starts) {
            if (!unassigned.remove(start)) {
                continue;
            }
            final TickRegion<T> created = new TickRegion<>();
            ret.add(created);
            regionByCell.put(start, created);
            queue.enqueue(start);
            while (!queue.isEmpty()) {
                final long cell = queue.dequeueLong();
                final int x = (int)cell;
                final int z = (int)(cell >>> 32);
                created.own(x, z);
                for (int dz = -REACH; dz <= REACH; ++dz) {
                    for (int dx = -REACH; dx <= REACH; ++dx) {
                        final long neighbour = key(x + dx, z + dz);
                        if (unassigned.remove(neighbour)) {
                            regionByCell.put(neighbour, created);
                            queue.enqueue(neighbour);
                        }
                    }
                }
            }
        }

        @SuppressWarnings("unchecked")
        final TickRegion<T>[] recentRegions = new TickRegion[RECENT_CELLS];
        java.util.Arrays.fill(recent, Long.MIN_VALUE);
        for (int i = 0; i < count; ++i) {
            final long cell = cells[i];
            final int slot = recentSlot(cell);
            if (recent[slot] != cell) {
                recent[slot] = cell;
                recentRegions[slot] = regionByCell.get(cell);
            }
            recentRegions[slot].members.add(members.get(i));
        }
        ret.sort((r1, r2) -> Integer.compare(r2.members.size(), r1.members.size()));
        return ret;
    }

    /** For diagnostics, may be called by any thread once the region is ticked. */
    String describe() {
        final StringBuilder ret = new StringBuilder("region of ").append(this.members.size()).append(" members");
        if (!this.owned.isEmpty()) {
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (final long key : this.owned) {
                final int x = (int)key;
                final int z = (int)(key >>> 32);
                minX = Math.min(minX, x);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxZ = Math.max(maxZ, z);
            }
            ret.append(" within chunks ").append(minX << OWNED_SHIFT).append(',').append(minZ << OWNED_SHIFT)
                .append(" to ").append((maxX << OWNED_SHIFT) + (1 << OWNED_SHIFT) - 1).append(',').append((maxZ << OWNED_SHIFT) + (1 << OWNED_SHIFT) - 1);
        }
        return ret.toString();
    }

    private void own(final int cellX, final int cellZ) {
        final int scale = 1 << (CELL_SHIFT - OWNED_SHIFT);
        for (int z = cellZ * scale - 1; z <= cellZ * scale + scale; ++z) {
            for (int x = cellX * scale - 1; x <= cellX * scale + scale; ++x) {
                this.owned.add(key(x, z));
            }
        }
    }
}
