package io.papermc.paper.worldthreading;

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.Collection;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;

/**
 * Bits for the tags of blocks and fluids which are asked for all the time. Holders keep them next to the set of their
 * tags, and both change together when tags are reloaded.
 */
public final class HotTags {

    public static final int FENCES = 1;
    public static final int WALLS = 1 << 1;
    public static final int CLIMBABLE = 1 << 2;
    public static final int WASHED_AWAY_BY_FLUIDS = 1 << 3;
    public static final int GROWS_CROPS = 1 << 4;
    public static final int WATER = 1 << 5;
    public static final int LAVA = 1 << 6;

    /** Set for all holders which know their tags, so that a single read tells both. */
    private static final int BOUND = 1 << 31;

    private static final Reference2IntOpenHashMap<TagKey<?>> BITS = new Reference2IntOpenHashMap<>(); // there is only one object for each tag
    static {
        BITS.put(BlockTags.FENCES, FENCES);
        BITS.put(BlockTags.WALLS, WALLS);
        BITS.put(BlockTags.CLIMBABLE, CLIMBABLE);
        BITS.put(BlockTags.WASHED_AWAY_BY_FLUIDS, WASHED_AWAY_BY_FLUIDS);
        BITS.put(BlockTags.GROWS_CROPS, GROWS_CROPS);
        BITS.put(FluidTags.WATER, WATER);
        BITS.put(FluidTags.LAVA, LAVA);
    }

    private HotTags() {
    }

    public static <T> int of(final Collection<TagKey<T>> tags) {
        int bits = BOUND;
        for (final TagKey<T> tag : tags) {
            bits |= BITS.getInt(tag);
        }
        return bits;
    }

    /** @return whether at least one of the tags in {@code mask} is among {@code bits} */
    public static boolean hasAny(final int bits, final int mask) {
        if (bits == 0) {
            throw new IllegalStateException("Tags not bound");
        }
        return (bits & mask) != 0;
    }
}
