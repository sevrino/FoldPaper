package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import ca.spottedleaf.moonrise.common.util.TickThread;
import alternate.current.wire.WireHandler;
import io.papermc.paper.event.block.BlockLockCheckEvent;
import io.papermc.paper.redstone.RedstoneWireTurbo;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import org.bukkit.TreeType;
import org.bukkit.craftbukkit.block.CraftBlockState;
import org.jspecify.annotations.Nullable;

/**
 * Transient per-thread state which used to live in static fields (or on singleton blocks), and
 * was only correct because a single thread ticked every world.
 */
public final class WorldTickContext {

    private static final ThreadLocal<WorldTickContext> NON_TICK_THREADS = ThreadLocal.withInitial(WorldTickContext::new);
    /** Those of all regions which are being ticked. */
    private static final Set<WireHandler> REGION_WIRE_HANDLERS = ConcurrentHashMap.newKeySet();

    /** The world being ticked by the owning thread during the parallel phase, otherwise null. */
    @Nullable ServerLevel level;

    /** The part of {@link #level} being ticked, or null if the thread ticks all of it. */
    @Nullable TickRegion<?> region;
    /** Whether the region has exclusive access until its current entity was ticked. */
    boolean exclusiveHeld;
    @Nullable Thread worldThread;
    /** Time spent waiting for other threads, reset at the start of each region. */
    long waitedNanos;
    private long lastOwned;
    private boolean hasLastOwned;
    /** Chunks owned by {@link #region} which were looked up before, by the lowest bits of their position. */
    private final net.minecraft.world.level.chunk.LevelChunk[] regionChunks = new net.minecraft.world.level.chunk.LevelChunk[4];
    private final long[] regionChunkKeys = new long[4];
    private int regionChunkEpoch;
    private @Nullable RandomSource regionRandom;
    private @Nullable ThreadUnsafeRandom entityRandom;
    private @Nullable SimpleThreadUnsafeRandom regionSimpleRandom;
    private @Nullable CollectingNeighborUpdater regionNeighborUpdater;
    private @Nullable WireHandler regionWireHandler;
    private @Nullable Map<BlockPos, CraftBlockState> regionTreeCapture;

    void enterRegion(final @Nullable TickRegion<?> region, final @Nullable Thread worldThread) {
        this.region = region;
        this.worldThread = worldThread;
        this.exclusiveHeld = false;
        this.hasLastOwned = false;
        java.util.Arrays.fill(this.regionChunks, null);
        this.regionNeighborUpdater = null;
        if (this.regionWireHandler != null) {
            REGION_WIRE_HANDLERS.remove(this.regionWireHandler);
            this.regionWireHandler = null;
        }
    }

    /** Threads outlive worlds, players and plugins, so nothing of them may be left behind. */
    void clearReferences() {
        this.treeType = null;
        this.itemLeftInHandAfterPlayerBucketEmptyEvent = null;
        this.sourceBlockOverride = null;
        this.lastBlockLockCheckEvent = null;
        this.lastHolder = null;
        this.lastHolderManager = null;
    }

    private ca.spottedleaf.moonrise.patches.chunk_system.scheduling.@Nullable NewChunkHolder lastHolder;
    private ca.spottedleaf.moonrise.patches.chunk_system.scheduling.@Nullable ChunkHolderManager lastHolderManager;
    private long lastHolderKey;
    private int lastHolderRemovals;

    /**
     * The same as {@code manager.getChunkHolder(key)}. While this thread ticks a world, the holder found last is
     * kept until any holder is removed, as most lookups are for the chunk of the previous one. Its state is not
     * kept. Not kept otherwise, as nothing would clear it once the world is unloaded.
     */
    public ca.spottedleaf.moonrise.patches.chunk_system.scheduling.@Nullable NewChunkHolder chunkHolder(
        final ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager manager, final long key) {
        if (this.level == null) {
            return manager.getChunkHolder(key);
        }
        final int removals = manager.holderRemovals.get(); // before the lookup, so that a removal in between is noticed the next time
        if (this.lastHolder != null && this.lastHolderKey == key && this.lastHolderManager == manager && this.lastHolderRemovals == removals) {
            return this.lastHolder;
        }
        final ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder ret = manager.getChunkHolder(key);
        this.lastHolder = ret;
        this.lastHolderManager = manager;
        this.lastHolderKey = key;
        this.lastHolderRemovals = removals;
        return ret;
    }

    boolean ownsChunk(final int chunkX, final int chunkZ) {
        final long key = TickRegion.ownedKey(chunkX, chunkZ);
        if (this.hasLastOwned && this.lastOwned == key) {
            return true;
        }
        if (!this.region.owns(key)) {
            return false;
        }
        this.lastOwned = key;
        this.hasLastOwned = true;
        return true;
    }

    private static int regionChunkSlot(final long key) {
        return ((int)key & 1) | (((int)(key >>> 32) & 1) << 1); // neighbours never share one
    }

    /**
     * @param epoch changes whenever a chunk of the world is unloaded
     * @return the chunk if the region being ticked owns it and it was {@link #rememberRegionChunk remembered}, which saves
     *         the check for access and the lookup
     */
    public net.minecraft.world.level.chunk.@Nullable LevelChunk regionChunk(final ServerLevel level, final int epoch, final long key) {
        final int slot = regionChunkSlot(key);
        final net.minecraft.world.level.chunk.LevelChunk ret = this.regionChunks[slot];
        return ret != null && this.regionChunkKeys[slot] == key && this.regionChunkEpoch == epoch && this.level == level ? ret : null;
    }

    /** Only to be called after access to the chunk was ensured. */
    public void rememberRegionChunk(final ServerLevel level, final int epoch, final long key, final net.minecraft.world.level.chunk.LevelChunk chunk) {
        // with exclusive access the chunk may belong to another region, which gets it back after the current member
        if (this.region == null || this.exclusiveHeld || this.level != level) {
            return;
        }
        if (this.regionChunkEpoch != epoch) {
            java.util.Arrays.fill(this.regionChunks, null);
            this.regionChunkEpoch = epoch;
        }
        final int slot = regionChunkSlot(key);
        this.regionChunks[slot] = chunk;
        this.regionChunkKeys[slot] = key;
    }

    /** Replaces the random of the world, which is not thread safe, while a region is ticked. */
    public static RandomSource random(final RandomSource worldRandom) {
        if (!WorldTickCoordinator.REGIONS) {
            return worldRandom;
        }
        final WorldTickContext context = get();
        if (context.region == null) {
            return worldRandom;
        }
        if (context.regionRandom == null) {
            context.regionRandom = new ThreadUnsafeRandom(RandomSupport.generateUniqueSeed());
        }
        return context.regionRandom;
    }

    /** The state of {@link EntityRandomSource} for the current thread. */
    static ThreadUnsafeRandom entityRandom() {
        final WorldTickContext context = get();
        ThreadUnsafeRandom ret = context.entityRandom;
        if (ret == null) {
            context.entityRandom = ret = new ThreadUnsafeRandom(RandomSupport.generateUniqueSeed());
        }
        return ret;
    }

    /** Same as {@link #random}. */
    public static SimpleThreadUnsafeRandom simpleRandom(final SimpleThreadUnsafeRandom worldRandom) {
        final WorldTickContext context = get();
        if (context.region == null) {
            return worldRandom;
        }
        if (context.regionSimpleRandom == null) {
            context.regionSimpleRandom = new SimpleThreadUnsafeRandom(RandomSupport.generateUniqueSeed());
        }
        return context.regionSimpleRandom;
    }

    /** Updates of different regions must not be put into the same queue. */
    public static CollectingNeighborUpdater neighborUpdater(final CollectingNeighborUpdater worldUpdater) {
        final WorldTickContext context = get();
        if (context.region == null || context.level != worldUpdater.level()) {
            return worldUpdater;
        }
        if (context.regionNeighborUpdater == null) {
            context.regionNeighborUpdater = worldUpdater.createForRegion();
        }
        return context.regionNeighborUpdater;
    }

    /** The one to use for the redstone wire at {@code pos}, which the current thread must have access to. */
    public static WireHandler wireHandler(final WireHandler worldHandler, final BlockPos pos) {
        if (!WorldTickCoordinator.REGIONS) {
            return worldHandler;
        }
        final WorldTickContext context = get();
        final boolean ticksRegion = context.region != null && context.level == worldHandler.level();
        if (ticksRegion && context.regionWireHandler == null) {
            context.regionWireHandler = new WireHandler(worldHandler.level());
            REGION_WIRE_HANDLERS.add(context.regionWireHandler);
        }
        final WireHandler ret = ticksRegion ? context.regionWireHandler : worldHandler;
        if (!REGION_WIRE_HANDLERS.isEmpty() && !(ticksRegion && context.ownsChunk(pos.getX() >> 4, pos.getZ() >> 4))) {
            // the region it belongs to is stopped, maybe while calling an event in the middle of updating the same wires
            for (final WireHandler other : REGION_WIRE_HANDLERS) {
                if (other != ret && other.level() == ret.level()) {
                    other.invalidateNodes();
                }
            }
        }
        return ret;
    }

    /** @return false if the thread ticks all of {@code level}, or another one, which means that it must use the fields of the level */
    public static boolean startTreeCapture(final Level level) {
        final WorldTickContext context = get();
        if (context.region == null || context.level != level || context.regionTreeCapture != null) {
            return false;
        }
        context.regionTreeCapture = new LinkedHashMap<>();
        return true;
    }

    /** Blocks which are part of the tree growing in the current region, or null if there is none. */
    public static @Nullable Map<BlockPos, CraftBlockState> treeCapture(final Level level) {
        final WorldTickContext context = get();
        return context.regionTreeCapture != null && context.level == level ? context.regionTreeCapture : null;
    }

    public static Map<BlockPos, CraftBlockState> endTreeCapture() {
        final WorldTickContext context = get();
        final Map<BlockPos, CraftBlockState> ret = context.regionTreeCapture;
        context.regionTreeCapture = null;
        return ret;
    }

    public long lastMidTickExecute;
    public long lastMidTickExecuteFailure;
    public net.minecraft.world.entity.ai.sensing.Sensor.@Nullable Conditions sensorConditions;
    public boolean skipHopperEvents;
    public boolean skipPullModeEventFire;
    public boolean skipPushModeEventFire;
    public boolean ignoreBlockEntityUpdates;
    public boolean wireShouldSignal = true;
    public final WireStrengths wireStrengths = new WireStrengths();
    public @Nullable RedstoneWireTurbo wireTurbo;
    public @Nullable TreeType treeType;
    public @Nullable ItemStack itemLeftInHandAfterPlayerBucketEmptyEvent;
    public @Nullable BlockPos sourceBlockOverride;
    public @Nullable BlockLockCheckEvent lastBlockLockCheckEvent;

    /** The world being ticked by the owning thread during the parallel phase, otherwise null. */
    public @Nullable ServerLevel tickingLevel() {
        return this.level;
    }

    public static WorldTickContext get() {
        return Thread.currentThread() instanceof TickThread tickThread ? tickThread.worldTickContext : NON_TICK_THREADS.get();
    }
}
