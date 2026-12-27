package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Ticks worlds in parallel while keeping the single threaded contract plugins rely on.
 *
 * <ul>
 *     <li><b>Serial section:</b> held while plugin code runs. Only one thread can be in it, other
 *     worlds keep ticking until they need it themselves.</li>
 *     <li><b>Exclusive section:</b> entered when a thread touches a world it is not ticking. Every
 *     other world is either finished, not started, or parked waiting for the serial section. It is
 *     held until the world tick of the acquiring thread ends, because the code which reached into
 *     the other world may keep using what it found there.</li>
 * </ul>
 *
 * Worlds poll {@link #safepoint()} between ticking entities, blocks and chunks, so exclusive access
 * is granted after the current one of those rather than after the whole world tick.
 *
 * Optionally the entities of one world are split into {@link TickRegion}s which are ticked in parallel
 * under the same rules, see {@link #tickRegions}. Touching a chunk the region does not own is treated
 * like touching another world, and everything which modifies state shared by the world is done with
 * {@link #enterScopedExclusive() exclusive access for the duration of the modification}.
 *
 * <p>All waiting is done on one monitor, and a waiting thread counts as parked, so two worlds which
 * request exclusivity at the same time cannot deadlock on each other.
 *
 * <p>Sections are entered and left for every plugin event, which can be tens of thousands per tick, so
 * that does not take the monitor unless a thread has to wait. This relies on the order of volatile accesses:
 * <ul>
 *     <li>{@link #OWNER} is only taken by {@link #tryOwn()}, and everything guarded by it is written before it is given up.</li>
 *     <li>A waiting thread registers in {@link #sectionWaiters} before it looks at the state, and others change
 *     the state before they look for waiting threads. One of the two notices the other.</li>
 *     <li>In the same way a thread counts itself in {@link #running} before it looks at {@link #exclusive}, see
 *     {@link #joinLocked()}, and an exclusive one sets that before it looks at {@link #running}.</li>
 * </ul>
 */
public final class WorldTickCoordinator {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("paper.world-threading", "true"));
    private static final int PROCESSORS = Runtime.getRuntime().availableProcessors();
    /**
     * Includes the main thread, which takes part in ticking worlds. All of the processor by default: only as many as
     * there is work for take part, and between ticks they sleep and leave it to chunks, network and garbage collection.
     */
    public static final int THREADS = Math.max(1, Integer.getInteger("paper.world-threading.threads", Math.max(2, PROCESSORS)));

    /** Also splits the entities and blocks of a single world. */
    public static final boolean REGIONS = ENABLED && THREADS > 1 && Boolean.parseBoolean(System.getProperty("paper.region-threading", "true"));
    private static final int REGION_MIN_BLOCKS = Integer.getInteger("paper.region-threading.min-blocks", 128);
    private static final int REGION_MIN_TICKS = Integer.getInteger("paper.region-threading.min-ticks", 16);
    private static final int REGION_MIN_ENTITIES = Integer.getInteger("paper.region-threading.min-entities", 100);

    /** Logs every distinct code path which stops the other worlds, once. */
    static final boolean DEBUG = Boolean.getBoolean("paper.world-threading.debug");
    private static final Set<String> SEEN_CALLERS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Whether mobs put off a search for points of interest until those are read from the disk, see PoiManager. */
    public static final boolean DEFER_POI_SEARCHES = ENABLED && Boolean.parseBoolean(System.getProperty("paper.world-threading.defer-poi-searches", "true"));

    private static final Object MONITOR = new Object();
    /** The thread in the serial or exclusive section. */
    private static final AtomicReference<@Nullable Thread> OWNER = new AtomicReference<>();
    /**
     * Guarded by OWNER. The owner writes it for every event, while all other threads keep reading the fields below,
     * so it is kept away from them: otherwise each event would make every thread load those again.
     */
    private static final int[] DEPTH = new int[96];
    private static final int D = 48;
    private static volatile boolean exclusive; // only written by the owner, and never true without one
    /**
     * How long to look for a change before sleeping, as most sections are far shorter than waking up a thread takes. Also if
     * there is a thread for each processor: without this, mobs in many places took twice as long. Only with more threads
     * than that, one which looks for a change may keep the one it waits for from running.
     */
    private static final long SPIN_NANOS = Math.max(0L, Long.getLong("paper.world-threading.spin-nanos", PROCESSORS >= THREADS ? 20_000L : 0L));
    private static final long BRIEF_SPIN_NANOS = Math.max(0L, Long.getLong("paper.world-threading.brief-spin-nanos", 3000L));
    // all written under MONITOR
    /** Threads which are inside a world tick and not parked. */
    private static volatile int running;
    /**
     * Threads waiting for anything but {@link #unfinished} and {@link #SHARED_WORK}. The end of a section only
     * matters to these. The main thread usually waits for the others, and waking it up for each event is expensive.
     */
    private static volatile int sectionWaiters;
    private static final Set<ServerLevel> unfinished = new HashSet<>();
    /** Subset of {@link #unfinished} whose tick has begun. */
    private static final Set<ServerLevel> inTick = new HashSet<>();
    /** world of a thread waiting in {@link #awaitTickEnd} to the world it waits for */
    private static final Map<ServerLevel, ServerLevel> awaiting = new HashMap<>();

    /** Parts of a world which any idle thread can work on, polling a finished one does nothing. */
    private static final ConcurrentLinkedQueue<Runnable> SHARED_WORK = new ConcurrentLinkedQueue<>();
    /** What each thread is ticking, for {@link #describeState()} only. */
    private static final Map<Thread, WorldTickContext> TICKING = new java.util.concurrent.ConcurrentHashMap<>();

    private static volatile long parallelPhases;
    private static volatile long exclusiveSections;
    private static volatile long regionPhases;
    private static volatile long regionsTicked;
    private static volatile long scopedExclusiveSections;
    private static volatile long isolatedSections; // only written by the owner
    private static volatile long regionEntityChanges; // only written by the owner

    private WorldTickCoordinator() {}

    private static final class Pool {
        private static final AtomicInteger ID = new AtomicInteger();
        private static final ExecutorService EXECUTOR = create();

        private static ExecutorService create() {
            final int workers = THREADS - 1;
            final ThreadPoolExecutor ret = new ThreadPoolExecutor(workers, workers, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), run -> {
                final TickThread thread = new TickThread(run, "Paper World Tick Thread #" + ID.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });
            ret.allowCoreThreadTimeOut(true);
            return ret;
        }
    }

    public static long getParallelPhases() {
        return parallelPhases;
    }

    public static long getExclusiveSections() {
        return exclusiveSections;
    }

    public static long getRegionPhases() {
        return regionPhases;
    }

    public static long getRegionsTicked() {
        return regionsTicked;
    }

    public static long getScopedExclusiveSections() {
        return scopedExclusiveSections;
    }

    /** How often an entity was added to or removed from a region without stopping the other ones. */
    public static long getRegionEntityChanges() {
        return regionEntityChanges;
    }

    /**
     * What the threads ticking worlds and regions are doing, for the watchdog: when the server hangs, the main thread only
     * waits for them. Read without any lock, so that it works while everything is stuck, and may thus be slightly off.
     */
    public static List<String> describeState() {
        final List<String> ret = new ArrayList<>();
        if (!ENABLED || TICKING.isEmpty()) {
            return ret;
        }
        final Thread owner = OWNER.get();
        ret.add("World tick threads: " + TICKING.size() + ", of which " + running + " are not waiting"
            + ", section owner: " + (owner == null ? "none" : owner.getName() + (exclusive ? " (has stopped all other worlds and regions)" : " (runs plugin code or changes entities)")));
        TICKING.forEach((thread, context) -> {
            final ServerLevel level = context.level;
            final TickRegion<?> region = context.region;
            ret.add("  " + thread.getName() + ": " + (level == null ? "nothing" : String.valueOf(level))
                + (region == null ? ", whole world" : ", " + region.describe())
                + (context.exclusiveHeld ? ", keeps the others stopped until its current entity or block was ticked" : "")
                + ", state " + thread.getState());
        });
        return ret;
    }

    /** The threads {@link #describeState()} is about. */
    public static List<Thread> tickingThreads() {
        return new ArrayList<>(TICKING.keySet());
    }

    /** Must be called on the main thread. Returns once every world was ticked. */
    public static void tickWorlds(final Iterable<ServerLevel> worlds, final Consumer<ServerLevel> tick) {
        final List<ServerLevel> levels = new ArrayList<>();
        worlds.forEach(levels::add);

        if (!ENABLED || THREADS == 1 || levels.size() < 2) {
            levels.forEach(tick);
            return;
        }

        ++parallelPhases;
        synchronized (MONITOR) {
            unfinished.addAll(levels);
        }

        final Thread mainThread = Thread.currentThread();
        final ConcurrentLinkedQueue<ServerLevel> queue = new ConcurrentLinkedQueue<>(levels);
        final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        final Runnable worker = () -> {
            ServerLevel level;
            while ((level = queue.poll()) != null) {
                tickWorld(level, tick, failures);
            }
        };

        final int helpers = Math.min(THREADS, levels.size()) - 1;
        for (int i = 0; i < helpers; ++i) {
            Pool.EXECUTOR.execute(worker);
        }
        worker.run();
        // help the worlds which are not done yet
        for (;;) {
            waitForWork(() -> unfinished.isEmpty() || !SHARED_WORK.isEmpty());
            final Runnable work = SHARED_WORK.poll();
            if (work != null) {
                work.run();
            } else if (isDone()) {
                break;
            }
        }

        for (final ServerLevel level : levels) { // also the ones which were unloaded
            level.getChunkSource().setTickingThread(mainThread);
        }
        // includes worlds which were loaded by plugins during the phase
        for (final ServerLevel level : levels.getFirst().getServer().getAllLevels()) {
            level.getChunkSource().setTickingThread(mainThread);
        }

        final Throwable first = failures.poll();
        if (first != null) {
            failures.forEach(first::addSuppressed);
            throw WorldTickCoordinator.<RuntimeException>sneaky(first);
        }
    }

    private static boolean isDone() {
        synchronized (MONITOR) {
            return unfinished.isEmpty();
        }
    }

    /** Lets up to {@code helpers} other threads run {@code work}, which must return at once if nothing is left. */
    private static void share(final Runnable work, final int helpers) {
        for (int i = 0; i < helpers; ++i) {
            SHARED_WORK.add(work);
            Pool.EXECUTOR.execute(() -> {
                final Runnable next = SHARED_WORK.poll();
                if (next != null) {
                    next.run();
                }
            });
        }
        synchronized (MONITOR) {
            MONITOR.notifyAll(); // the main thread may be waiting for work
        }
    }

    /** Fewer things than this are done faster by one thread, see {@link #canShare(int)}. */
    private static final int SHARE_MIN = 512;
    /** Waking up the other threads takes longer than reading a few fields of 1024 entities, see {@link #canShareReads(int)}. */
    private static final int SHARE_MIN_READS = 2048;
    private static final int SHARE_BATCH = 64;

    /** Whether {@code count} small things are worth being shared between threads with {@link #share(int, java.util.function.IntConsumer)}. */
    public static boolean canShare(final int count) {
        return REGIONS && THREADS > 1 && count >= SHARE_MIN;
    }

    /** Same, for work which only reads a few fields each and is therefore not worth being shared as early. */
    public static boolean canShareReads(final int count) {
        return canShare(count) && count >= SHARE_MIN_READS;
    }

    /**
     * Runs {@code work} for all numbers below {@code count} on all threads and returns when it is done. It may only read what
     * others use, and modify what belongs to its number alone. It must not call events or anything which asks for access.
     */
    public static void share(final int count, final java.util.function.IntConsumer work) {
        share(count, SHARE_BATCH, work);
    }

    /** @param size how many are done by a thread before it looks for more */
    public static void share(final int count, final int size, final java.util.function.IntConsumer work) {
        runReadOnly((count + size - 1) / size, new AtomicInteger(), batch -> {
            for (int i = batch * size, end = Math.min(count, i + size); i < end; ++i) {
                work.accept(i);
            }
        });
    }

    /**
     * Computes something for every index on several threads, while the world ticked by the current thread
     * does not change. The computation must only read, and must not call back into this class.
     */
    static void runReadOnly(final int count, final AtomicInteger next, final java.util.function.IntConsumer compute) {
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(count);
        final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        final Runnable worker = () -> {
            int index;
            while ((index = next.getAndIncrement()) < count) {
                try {
                    compute.accept(index);
                } catch (final Throwable throwable) {
                    failures.add(throwable);
                } finally {
                    done.countDown();
                }
            }
        };
        share(worker, Math.min(THREADS, count) - 1);
        worker.run();
        boolean interrupted = false;
        for (;;) {
            try {
                done.await();
                break;
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        final Throwable first = failures.poll();
        if (first != null) {
            failures.forEach(first::addSuppressed);
            throw WorldTickCoordinator.<RuntimeException>sneaky(first);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(final Throwable throwable) throws T {
        throw (T)throwable;
    }

    private static void tickWorld(final ServerLevel level, final Consumer<ServerLevel> tick, final ConcurrentLinkedQueue<Throwable> failures) {
        final WorldTickContext context = WorldTickContext.get();
        synchronized (MONITOR) {
            joinLocked();
            inTick.add(level);
            context.level = level;
            TICKING.put(Thread.currentThread(), context);
        }
        try {
            // a world which was unloaded by a plugin before its turn is still ticked once, like on a single thread
            level.getChunkSource().setTickingThread(Thread.currentThread());
            tick.accept(level);
        } catch (final Throwable throwable) {
            failures.add(throwable);
        } finally {
            synchronized (MONITOR) {
                if (isOwner()) {
                    disown();
                }
                context.level = null;
                context.exclusiveHeld = false;
                context.clearReferences();
                TICKING.remove(Thread.currentThread());
                --running;
                unfinished.remove(level);
                inTick.remove(level);
                MONITOR.notifyAll();
            }
        }
    }

    /**
     * Ticks the entities of {@code level} grouped by region. Must be called by the thread ticking it.
     *
     * @param sequential selects entities which cannot be ticked in parallel, they are ticked last
     * @return false if nothing was done because splitting is not possible or not worth it
     */
    public static boolean tickRegions(final ServerLevel level, final List<Entity> entities, final Predicate<Entity> sequential, final Consumer<Entity> tick, final @Nullable SplitLimiter limiter) {
        if (!REGIONS || entities.size() < REGION_MIN_ENTITIES || !SplitLimiter.allow(limiter)) {
            return false;
        }
        final int count = entities.size();
        final long[] cells = new long[count];
        final boolean[] sequentially = new boolean[count];
        final java.util.function.IntConsumer locate = i -> {
            final Entity entity = entities.get(i);
            if (sequential.test(entity)) {
                sequentially[i] = true;
            } else {
                final Entity root = entity.getRootVehicle();
                cells[i] = TickRegion.cellOf(root.getBlockX() >> 4, root.getBlockZ() >> 4);
            }
        };
        if (canShareReads(count)) {
            share(count, locate);
        } else {
            for (int i = 0; i < count; ++i) {
                locate.accept(i);
            }
        }
        final List<Entity> parallel = new ArrayList<>(count);
        final List<Entity> last = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            if (sequentially[i]) {
                last.add(entities.get(i));
            } else {
                cells[parallel.size()] = cells[i];
                parallel.add(entities.get(i));
            }
        }
        final List<TickRegion<Entity>> regions = TickRegion.split(parallel, cells);
        if (regions.size() < 2 || !runRegions(level, regions, tick, limiter)) {
            return false;
        }
        last.forEach(tick);
        return true;
    }

    /** Whether {@code count} chunks or block entities, of which most have little to do, are worth the effort of splitting them. */
    public static boolean canSplitBlocks(final int count) {
        return REGIONS && count >= REGION_MIN_BLOCKS;
    }

    /** Same for scheduled ticks and block events. A single one can update hundreds of blocks. */
    public static boolean canSplitTicks(final int count) {
        return REGIONS && count >= REGION_MIN_TICKS;
    }

    /** @param cache of the regions of {@code level}, they are the same as long as no chunk is loaded or unloaded */
    public static boolean tickChunkRegions(final ServerLevel level, final List<LevelChunk> chunks, final Consumer<LevelChunk> tick, final @Nullable SplitLimiter limiter,
                                           final RegionCache<LevelChunk> cache) {
        if (!SplitLimiter.allow(limiter)) {
            return false;
        }
        final List<TickRegion<LevelChunk>> regions = cache.split(chunks, chunk -> chunk.getPos().x(), chunk -> chunk.getPos().z());
        return regions.size() > 1 && runRegions(level, regions, tick, limiter);
    }

    /** The result may be used again as long as the members stay the same. */
    public static <T> List<TickRegion<T>> splitBlocks(final List<T> members, final Function<T, BlockPos> pos) {
        return TickRegion.splitBlocks(members, pos);
    }

    /** @return false if nothing was done because there are not enough regions, or everything else is stopped */
    public static <T> boolean tickRegions(final ServerLevel level, final List<TickRegion<T>> regions, final Consumer<T> tick, final @Nullable SplitLimiter limiter) {
        return regions.size() > 1 && SplitLimiter.allow(limiter) && runRegions(level, regions, tick, limiter);
    }

    /** Same as {@link #tickRegions} for things in blocks. Things of one region are ticked in the given order. */
    public static <T> boolean tickBlockRegions(final ServerLevel level, final List<T> members, final Function<T, BlockPos> pos, final Consumer<T> tick, final @Nullable SplitLimiter limiter) {
        if (!SplitLimiter.allow(limiter)) {
            return false;
        }
        final List<TickRegion<T>> regions = splitBlocks(members, pos);
        return regions.size() > 1 && runRegions(level, regions, tick, limiter);
    }

    /** Same, but {@code prepare} is given the regions before they are ticked, to set {@link TickRegion#attachment}. */
    public static <T> boolean tickBlockRegions(final ServerLevel level, final List<T> members, final Function<T, BlockPos> pos, final Consumer<T> tick, final @Nullable SplitLimiter limiter,
                                               final Consumer<List<TickRegion<T>>> prepare) {
        if (!SplitLimiter.allow(limiter)) {
            return false;
        }
        final List<TickRegion<T>> regions = splitBlocks(members, pos);
        if (regions.size() < 2) {
            return false;
        }
        prepare.accept(regions);
        return runRegions(level, regions, tick, limiter);
    }

    /** @return the regions of things in chunks if there are several and they may be ticked on their own, otherwise null */
    public static <T> @Nullable List<TickRegion<T>> splitChunkMembers(final List<T> members, final java.util.function.ToIntFunction<T> chunkX, final java.util.function.ToIntFunction<T> chunkZ,
                                                                    final @Nullable SplitLimiter limiter) {
        if (!REGIONS || !SplitLimiter.allow(limiter)) {
            return null;
        }
        final List<TickRegion<T>> regions = TickRegion.split(members, chunkX, chunkZ);
        return regions.size() > 1 ? regions : null;
    }

    /** @return false if nothing was done because everything else is stopped */
    public static <T> boolean tickSplitRegions(final ServerLevel level, final List<TickRegion<T>> regions, final Consumer<T> tick, final @Nullable SplitLimiter limiter) {
        return runRegions(level, regions, tick, limiter);
    }

    /** @return the region being ticked by the current thread, or null */
    public static @Nullable TickRegion<?> currentRegion() {
        return REGIONS ? WorldTickContext.get().region : null;
    }

    /** Same, but what is added by {@link #addToRegionQueue} in the meantime is ticked too, after everything before it. */
    public static <T> boolean tickBlockRegionQueues(final ServerLevel level, final List<T> members, final Function<T, BlockPos> pos, final Consumer<T> tick, final @Nullable SplitLimiter limiter) {
        if (!SplitLimiter.allow(limiter)) {
            return false;
        }
        final List<TickRegion<T>> regions = splitBlocks(members, pos);
        if (regions.size() < 2) {
            return false;
        }
        regions.forEach(TickRegion::useQueue);
        return runRegions(level, regions, tick, limiter);
    }

    /** @return false if the current thread does not tick a region with a queue, or not the one at {@code pos} */
    @SuppressWarnings("unchecked")
    public static <T> boolean addToRegionQueue(final T member, final BlockPos pos) {
        final WorldTickContext context = WorldTickContext.get();
        if (context.region == null || context.region.queue == null || !context.ownsChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        ((TickRegion<T>)context.region).queue.add(member);
        return true;
    }

    /** Whether the current thread may use {@code entity} without stopping other regions. */
    public static boolean ownsEntity(final Entity entity) {
        final WorldTickContext context = WorldTickContext.get();
        return context.region == null || context.ownsChunk(entity.getBlockX() >> 4, entity.getBlockZ() >> 4);
    }

    static <T> boolean runRegions(final ServerLevel level, final List<TickRegion<T>> regions, final Consumer<T> tick) {
        return runRegions(level, regions, tick, null);
    }

    static <T> boolean runRegions(final ServerLevel level, final List<TickRegion<T>> regions, final Consumer<T> tick, final @Nullable SplitLimiter limiter) {
        final WorldTickContext context = WorldTickContext.get();
        final boolean nested = context.level != null;
        final boolean skipHopperEvents = context.skipHopperEvents;
        final Thread worldThread = Thread.currentThread();
        final ConcurrentLinkedQueue<TickRegion<T>> queue = new ConcurrentLinkedQueue<>(regions);
        final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        final AtomicInteger remaining = new AtomicInteger(regions.size());
        final AtomicLong waited = new AtomicLong();
        final AtomicLong total = new AtomicLong();
        final long isolatedBefore = isolatedSections;
        synchronized (MONITOR) {
            if (OWNER.get() == worldThread) {
                return false; // everything else is stopped until this world is done
            }
            if (nested) {
                --running; // counted per region instead
                notifySections();
            }
            ++regionPhases;
            regionsTicked += regions.size();
        }
        final Runnable worker = () -> {
            TickRegion<T> region;
            while ((region = queue.poll()) != null) {
                tickRegion(level, region, tick, worldThread, skipHopperEvents, failures, remaining, waited, total);
            }
        };
        share(worker, Math.min(THREADS, regions.size()) - 1);
        worker.run();
        synchronized (MONITOR) {
            waitForLocked(() -> remaining.get() == 0 && !exclusive);
            if (nested) {
                joinLocked();
            }
        }
        if (limiter != null) {
            limiter.record(waited.get(), total.get(), isolatedSections != isolatedBefore);
        }
        final Throwable first = failures.poll();
        if (first != null) {
            failures.forEach(first::addSuppressed);
            throw WorldTickCoordinator.<RuntimeException>sneaky(first);
        }
        return true;
    }

    private static <T> void tickRegion(final ServerLevel level, final TickRegion<T> region, final Consumer<T> tick, final Thread worldThread,
                                       final boolean skipHopperEvents, final ConcurrentLinkedQueue<Throwable> failures, final AtomicInteger remaining,
                                       final AtomicLong waited, final AtomicLong total) {
        final WorldTickContext context = WorldTickContext.get();
        final ServerLevel previousLevel = context.level;
        final boolean previousSkipHopperEvents = context.skipHopperEvents;
        synchronized (MONITOR) {
            joinLocked();
            context.level = level;
            context.enterRegion(region, worldThread);
            context.skipHopperEvents = skipHopperEvents;
            TICKING.put(Thread.currentThread(), context);
        }
        context.waitedNanos = 0L;
        final long start = System.nanoTime();
        try {
            for (final java.util.Iterator<T> members = region.iterator(); members.hasNext();) {
                try {
                    tick.accept(members.next());
                } finally {
                    releaseRegionExclusive(context, level);
                }
                safepoint();
            }
        } catch (final Throwable throwable) {
            failures.add(throwable);
        } finally {
            total.addAndGet(System.nanoTime() - start);
            waited.addAndGet(context.waitedNanos);
            synchronized (MONITOR) {
                context.enterRegion(null, null);
                context.clearReferences();
                context.level = previousLevel;
                context.skipHopperEvents = previousSkipHopperEvents;
                if (previousLevel == null) {
                    TICKING.remove(Thread.currentThread());
                }
                --running;
                remaining.decrementAndGet();
                notifySections();
            }
        }
    }

    /** Nothing found in another region is used after the entity which looked for it was ticked. */
    private static void releaseRegionExclusive(final WorldTickContext context, final ServerLevel level) {
        if (!context.exclusiveHeld) {
            return;
        }
        synchronized (MONITOR) {
            context.exclusiveHeld = false;
            level.getChunkSource().setTickingThread(context.worldThread);
            disown();
            notifySections();
        }
    }

    /**
     * Stops all other regions and worlds while state shared by the whole world is modified. Only does
     * something while regions are ticked, as a world ticked by one thread needs no protection from itself.
     *
     * @return whether {@link #exitScopedExclusive()} must be called
     */
    public static boolean enterScopedExclusive() {
        if (!REGIONS) {
            return false;
        }
        final WorldTickContext context = WorldTickContext.get();
        return context.region != null && enterTemporaryExclusive(context);
    }

    /** Same, but before modifying {@code level}, which may be another one than the thread is ticking. */
    public static boolean enterScopedExclusive(final Level level) {
        ensureAccess(level);
        return enterScopedExclusive();
    }

    /**
     * Same, but before damaging {@code entity}. Burning, falling, drowning and the like only change the entity itself, so the
     * others keep running. Attacks may change the attacker, which may be anywhere, and players have statistics and advancements.
     * Dying asks for access by itself, and so do listeners of events.
     */
    public static boolean enterDamage(final net.minecraft.world.entity.LivingEntity entity, final net.minecraft.world.damagesource.DamageSource source) {
        if (!isOwnDamage(entity, source)) {
            return enterScopedExclusive(entity.level());
        }
        ensureAccess(entity.level());
        return false;
    }

    static boolean isOwnDamage(final net.minecraft.world.entity.LivingEntity entity, final net.minecraft.world.damagesource.DamageSource source) {
        return source.getEntity() == null && source.getDirectEntity() == null && source.eventEntityDamager() == null
            && !(entity instanceof net.minecraft.world.entity.player.Player)
            && !entity.isSleeping() // changes the bed
            && !PluginCode.isForeign(entity)
            && ownsEntity(entity);
    }

    /**
     * Stops all other regions and worlds while code runs which does not ask for access by itself.
     *
     * @return whether {@link #exitScopedExclusive()} must be called
     */
    public static boolean enterIsolated() {
        final WorldTickContext context = WorldTickContext.get();
        if (context.level == null || !enterTemporaryExclusive(context)) {
            return false;
        }
        ++isolatedSections;
        return true;
    }

    public static void runScopedExclusive(final Runnable run) {
        final boolean entered = enterScopedExclusive();
        try {
            run.run();
        } finally {
            if (entered) {
                exitScopedExclusive();
            }
        }
    }

    public static void runIsolated(final Runnable run) {
        final boolean entered = enterIsolated();
        try {
            run.run();
        } finally {
            if (entered) {
                exitScopedExclusive();
            }
        }
    }

    /**
     * Must be called before {@code entity} is added to, removed from, or changes whether it is ticked in the chunk
     * {@code chunkX, chunkZ} of {@code level}.
     *
     * <p>The lists of a world which this modifies are only read by other regions in ways which are safe while one thread
     * writes them. So if the chunk belongs to the region of the current thread, it is enough that no other thread does the
     * same at the same time, which is what the serial section is for: the events called on the way need it anyway. As its
     * owner is also the only one who can get exclusive access, nothing else changes those lists in the middle of it.
     * Everything else stops all other regions and worlds, like {@link #enterScopedExclusive(Level)}.
     *
     * <p>The current thread may have waited when this returns, so the caller has to check that the entity is still in the
     * state it expects.
     *
     * @return what to pass to {@link #exitEntityChange}
     */
    public static int enterEntityChange(final Level level, final Entity entity, final int chunkX, final int chunkZ) {
        if (REGIONS) {
            final WorldTickContext context = WorldTickContext.get();
            if (context.region != null && context.level == level && !context.exclusiveHeld && !(exclusive && isOwner())
                && !changesWorldLists(entity) && context.ownsChunk(chunkX, chunkZ)) {
                acquire();
                ++regionEntityChanges;
                return ENTITY_CHANGE_SERIAL;
            }
        }
        return enterScopedExclusive(level) ? ENTITY_CHANGE_EXCLUSIVE : 0;
    }

    public static void exitEntityChange(final int entered) {
        if (entered == ENTITY_CHANGE_SERIAL) {
            exitSerial();
        } else if (entered == ENTITY_CHANGE_EXCLUSIVE) {
            exitScopedExclusive();
        }
    }

    private static final int ENTITY_CHANGE_EXCLUSIVE = 1;
    private static final int ENTITY_CHANGE_SERIAL = 2;

    /** Whether adding or removing {@code entity} modifies something which other regions use without any protection. */
    private static boolean changesWorldLists(final Entity entity) {
        return entity instanceof Player // list of players, which everything reads
            || entity instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon
            || entity instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragonPart
            || entity instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl // chunk tickets
            || entity instanceof net.minecraft.world.waypoints.WaypointTransmitter waypoint && waypoint.isTransmittingWaypoint();
    }

    private static boolean enterTemporaryExclusive(final WorldTickContext context) {
        if (context.exclusiveHeld) {
            return false;
        }
        if (exclusive && isOwner()) {
            return false; // nested
        }
        acquire();
        exclusive = true;
        ++scopedExclusiveSections;
        if (DEBUG) {
            countCaller();
        }
        awaitOthersParked();
        return true;
    }

    public static void exitScopedExclusive() {
        if (!isOwner()) {
            throw new IllegalStateException("Not in an exclusive section");
        }
        --DEPTH[D];
        if (WorldTickContext.get().exclusiveHeld) {
            return; // extended until the current entity or world was ticked
        }
        exclusive = false;
        if (DEPTH[D] == 0) {
            OWNER.set(null);
        }
        signalSections();
    }

    /** Must be called before touching a chunk or anything in it. */
    public static void ensureChunkAccess(final Level level, final int chunkX, final int chunkZ) {
        if (!ENABLED) {
            return;
        }
        final WorldTickContext context = WorldTickContext.get();
        if (context.level != null && !context.exclusiveHeld && (level != context.level || context.region != null && !context.ownsChunk(chunkX, chunkZ))) {
            enterExclusive();
        }
    }

    public static void ensureChunkAccess(final Level level, final int minChunkX, final int minChunkZ, final int maxChunkX, final int maxChunkZ) {
        if (!ENABLED) {
            return;
        }
        final WorldTickContext context = WorldTickContext.get();
        if (context.level == null || context.exclusiveHeld) {
            return;
        }
        if (level != context.level) {
            enterExclusive();
            return;
        }
        if (context.region == null) {
            return;
        }
        // ownership is decided per 4x4 chunks
        for (int z = minChunkZ & ~3; z <= maxChunkZ; z += 4) {
            for (int x = minChunkX & ~3; x <= maxChunkX; x += 4) {
                if (!context.ownsChunk(x, z)) {
                    enterExclusive();
                    return;
                }
            }
        }
    }

    /** For plugin code which may touch any part of {@code level}. */
    public static void ensureWholeAccess(final @Nullable Level level) {
        final WorldTickContext context = WorldTickContext.get();
        if (context.level != null && (context.level != level || context.region != null)) {
            enterExclusive();
        }
    }

    public static void ensureEntityAccess(final Entity entity) {
        ensureAccess(entity.level());
        ensureChunkAccess(entity.level(), entity.getBlockX() >> 4, entity.getBlockZ() >> 4);
    }

    /**
     * Must be called before using an entity which was not found by its position, but by its id or from a stored reference.
     * It can be anywhere by now, and Folia hides those of other regions, which would change what the game does.
     *
     * <p>Players are left out: they are ticked after all regions of their world, so their state does not change while a region
     * looks at it, and pets would otherwise stop the server in every tick in which their owner is far away. Modifying one
     * needs access like anything else, see {@link #ensureEntityAccess}.
     *
     * @return {@code entity}
     */
    public static <T extends Entity> @Nullable T accessReference(final @Nullable T entity) {
        if (entity != null && !(entity instanceof Player) && !entity.isRemoved()) {
            ensureEntityAccess(entity);
        }
        return entity;
    }

    /** Whether the current thread is ticking only a part of a world. */
    public static boolean isTickingRegion() {
        return REGIONS && WorldTickContext.get().region != null;
    }

    /** Whether the current thread is ticking a world in the parallel phase. */
    public static boolean isTickingWorld() {
        return WorldTickContext.get().level != null;
    }

    /** Runs plugin code. Does nothing special outside the parallel phase. */
    public static void runSerial(final Runnable run) {
        final boolean entered = enterSerial();
        try {
            run.run();
        } finally {
            if (entered) {
                exitSerial();
            }
        }
    }

    public static boolean testSerial(final BooleanSupplier test) {
        final boolean entered = enterSerial();
        try {
            return test.getAsBoolean();
        } finally {
            if (entered) {
                exitSerial();
            }
        }
    }

    public static void runPluginCode(final Object code, final Runnable run) {
        if (isTickingWorld() && PluginCode.needsIsolation(code)) {
            runIsolated(run);
        } else {
            runSerial(run);
        }
    }

    public static boolean testPluginCode(final Object code, final BooleanSupplier test) {
        final boolean isolated = isTickingWorld() && PluginCode.needsIsolation(code) && enterIsolated();
        try {
            return testSerial(test);
        } finally {
            if (isolated) {
                exitScopedExclusive();
            }
        }
    }

    /** @return whether {@link #exitSerial()} must be called */
    public static boolean enterSerial() {
        if (!isTickingWorld()) {
            return false;
        }
        acquire();
        return true;
    }

    public static void exitSerial() {
        if (!isOwner()) {
            throw new IllegalStateException("Not in the serial section");
        }
        if (--DEPTH[D] == 0) {
            OWNER.set(null);
            signalSections();
        }
    }

    /**
     * To be called before a block of a loaded chunk is changed. Changing one with physics fails on threads which do not tick
     * worlds, but the checks for that are only reached once the block was changed, and not by every block. Changes without
     * physics are left alone, as plugins may do them from any thread.
     */
    public static void checkBlockChange(final net.minecraft.world.level.block.state.BlockState from, final net.minecraft.world.level.block.state.BlockState to, final int flags) {
        if (from != to && (flags & (net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS | net.minecraft.world.level.block.Block.UPDATE_SKIP_ON_PLACE)) == net.minecraft.world.level.block.Block.UPDATE_NEIGHBORS) {
            org.spigotmc.AsyncCatcher.catchOp("block onPlace");
        }
    }

    /** Must be called before touching {@code level}, unless the caller is known to be ticking it. */
    public static void ensureAccess(final @Nullable Level level) {
        final ServerLevel ticking = WorldTickContext.get().level;
        if (ticking != null && ticking != level) {
            enterExclusive();
        }
    }

    /**
     * Parks the current thread while another one has, or waits for, exclusive access. Only called where
     * the world is consistent: single threaded code could have modified it at the same place.
     */
    public static void safepoint() {
        if (!exclusive || !isTickingWorld()) {
            return;
        }
        if (isOwner()) {
            return;
        }
        synchronized (MONITOR) {
            --running;
            notifySections();
        }
        spin(() -> !exclusive);
        synchronized (MONITOR) {
            joinLocked();
        }
        WorldTickContext.get().wireStrengths.forget();
    }

    /**
     * Runs {@code wait}, which waits for something that needs no other thread of the tick, such as the disk. Others can stop
     * everything in the meantime as if the current thread was at a {@link #safepoint()}, so the same rules apply to where this
     * is called. If the current thread is the one which stopped the others, or is calling an event, they have to wait too.
     */
    public static void runStopped(final Runnable wait) {
        if (!isTickingWorld() || isOwner()) {
            wait.run();
            return;
        }
        synchronized (MONITOR) {
            --running;
            notifySections();
        }
        try {
            wait.run();
        } finally {
            synchronized (MONITOR) {
                joinLocked();
            }
            WorldTickContext.get().wireStrengths.forget();
        }
    }

    /**
     * Stops all other worlds and regions until the current thread is done with its world tick, or with
     * its current entity if it is ticking a region.
     */
    public static void enterExclusive() {
        final WorldTickContext context = WorldTickContext.get();
        if (context.level == null || context.exclusiveHeld) {
            return;
        }
        final boolean alreadyExclusive = exclusive && isOwner();
        acquire(); // released at the end of the world or entity tick
        context.exclusiveHeld = true;
        if (context.region != null) {
            context.level.getChunkSource().setTickingThread(Thread.currentThread());
        }
        if (alreadyExclusive) {
            return; // extends a scoped section
        }
        exclusive = true;
        ++exclusiveSections;
        if (DEBUG) {
            logCaller();
        }
        awaitOthersParked();
    }

    /**
     * Lets the tick of {@code level} complete if another thread is in the middle of it, so that the
     * world can be unloaded. Must be called with exclusive access, which is held again on return.
     *
     * <p>If that tick is itself waiting here for the world of the current thread, this returns at once.
     * Then the other thread is stopped inside of the unload call of its plugin, like the outer call of
     * two nested ones on a single thread, where the inner one unloads the world right away too. The
     * outer one continues when the tick of the inner one is done.
     */
    public static void awaitTickEnd(final ServerLevel level) {
        final ServerLevel ticking = WorldTickContext.get().level;
        if (ticking == null || ticking == level) {
            return;
        }
        synchronized (MONITOR) {
            if (!exclusive || !isOwner()) {
                throw new IllegalStateException("Exclusive access required");
            }
            final int savedDepth = DEPTH[D];
            boolean registered = false;
            // checked again after each wait, as other plugin code ran in the meantime
            while (inTick.contains(level) && !isAwaiting(level, ticking)) {
                if (!registered && !awaiting.containsKey(ticking)) { // otherwise another region of this world waits, take turns
                    awaiting.put(ticking, level);
                    registered = true;
                }
                disown();
                --running;
                notifySections();
                final boolean waiting = registered;
                waitForLocked(() -> isOwner() // from the last time this was evaluated
                    || (!inTick.contains(level) || isAwaiting(level, ticking) || !waiting && !awaiting.containsKey(ticking)) && tryOwn());
                ++running;
                DEPTH[D] = savedDepth;
                exclusive = true;
                waitForLocked(() -> running == 1);
            }
            if (registered) {
                awaiting.remove(ticking);
                notifySections();
            }
        }
    }

    /** Whether the tick of {@code level} waits for the one of {@code target}, directly or through others. */
    private static boolean isAwaiting(final ServerLevel level, final ServerLevel target) {
        ServerLevel next = awaiting.get(level);
        for (int i = awaiting.size(); next != null && i > 0; --i) {
            if (next == target) {
                return true;
            }
            next = awaiting.get(next);
        }
        return false;
    }

    private static void logCaller() {
        final String caller = StackWalker.getInstance().walk(frames -> frames
            .filter(frame -> !frame.getClassName().startsWith("io.papermc.paper.worldthreading."))
            .limit(8)
            .map(frame -> frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber())
            .collect(java.util.stream.Collectors.joining(" <- ")));
        if (SEEN_CALLERS.size() < 1000 && SEEN_CALLERS.add(caller)) {
            LOGGER.info("Exclusive world access by {}", caller);
        }
    }

    /** How often each caller stopped the others for a moment, logged every 10000 times. Only with the debug option. */
    private static final Map<String, AtomicLong> SCOPED_CALLERS = new java.util.concurrent.ConcurrentHashMap<>();

    private static void countCaller() {
        final String caller = StackWalker.getInstance().walk(frames -> frames
            .filter(frame -> !frame.getClassName().startsWith("io.papermc.paper.worldthreading."))
            .limit(5)
            .map(frame -> frame.getClassName().substring(frame.getClassName().lastIndexOf('.') + 1) + "." + frame.getMethodName() + ":" + frame.getLineNumber())
            .collect(java.util.stream.Collectors.joining(" <- ")));
        SCOPED_CALLERS.computeIfAbsent(caller, key -> new AtomicLong()).incrementAndGet();
        if (scopedExclusiveSections % 10_000L == 0L) {
            SCOPED_CALLERS.entrySet().stream()
                .sorted((e1, e2) -> Long.compare(e2.getValue().get(), e1.getValue().get()))
                .limit(12)
                .forEach(entry -> LOGGER.info("Stopped the others {} times for a moment: {}", entry.getValue(), entry.getKey()));
        }
    }

    private static boolean isOwner() {
        return OWNER.get() == Thread.currentThread();
    }

    /** Can be repeated. */
    private static boolean tryOwn() {
        final Thread current = Thread.currentThread();
        final Thread owner = OWNER.get();
        return owner == current || owner == null && OWNER.compareAndSet(null, current);
    }

    /** Leaves all sections of the current thread, without waking up those waiting for it. */
    private static void disown() {
        exclusive = false;
        DEPTH[D] = 0;
        OWNER.set(null);
    }

    /** Must be called without holding the monitor, as others need it to let go. */
    private static void acquire() {
        if (!tryOwn() && !tryOwnSoon()) {
            synchronized (MONITOR) {
                --running;
                notifySections();
            }
            spin(WorldTickCoordinator::tryOwn);
            synchronized (MONITOR) {
                waitForLocked(WorldTickCoordinator::tryOwn);
                ++running; // nobody else can be exclusive now
            }
            WorldTickContext.get().wireStrengths.forget();
        }
        ++DEPTH[D];
    }

    /**
     * Most sections are an event handler which is done within a fraction of a microsecond, and with many events
     * several threads ask all the time. Giving up the place among the running threads takes the monitor twice, which
     * costs far more than such a section, so the thread first waits for a moment as it is. It still counts as running
     * then, and therefore stops as soon as another thread wants to be exclusive.
     */
    private static boolean tryOwnSoon() {
        if (BRIEF_SPIN_NANOS == 0L) {
            return false;
        }
        final long start = System.nanoTime();
        boolean owned = false;
        for (int i = 1; !exclusive; ++i) {
            Thread.onSpinWait();
            if (tryOwn()) {
                owned = true;
                break;
            }
            if ((i & 15) == 0 && System.nanoTime() - start > BRIEF_SPIN_NANOS) {
                break;
            }
        }
        WorldTickContext.get().waitedNanos += System.nanoTime() - start;
        return owned;
    }

    /** Must be called after setting {@link #exclusive}. */
    private static void awaitOthersParked() {
        if (running == 1) {
            return;
        }
        spin(() -> running == 1);
        synchronized (MONITOR) {
            waitForLocked(() -> running == 1);
        }
    }

    /** Counts the current thread as running as soon as no other one is exclusive. */
    private static void joinLocked() {
        for (;;) {
            ++running;
            if (!exclusive) {
                return;
            }
            --running;
            notifySections();
            waitForLocked(() -> !exclusive);
        }
    }

    /** Waits a moment without sleeping. The condition has to be checked again afterwards. */
    private static void spin(final BooleanSupplier condition) {
        if (SPIN_NANOS == 0L) {
            return;
        }
        final long start = System.nanoTime();
        long waited = 0L;
        while (!condition.getAsBoolean() && waited < SPIN_NANOS) {
            Thread.onSpinWait();
            waited = System.nanoTime() - start;
        }
        WorldTickContext.get().waitedNanos += waited;
    }

    /** Same as {@link #notifySections()}, without holding the monitor. */
    private static void signalSections() {
        if (sectionWaiters > 0) {
            synchronized (MONITOR) {
                MONITOR.notifyAll();
            }
        }
    }

    private static void notifySections() {
        if (sectionWaiters > 0) {
            MONITOR.notifyAll();
        }
    }

    /** For conditions on {@link #unfinished} and {@link #SHARED_WORK} only, see {@link #sectionWaiters}. */
    private static void waitForWork(final BooleanSupplier condition) {
        synchronized (MONITOR) {
            awaitLocked(condition);
        }
    }

    private static void waitForLocked(final BooleanSupplier condition) {
        ++sectionWaiters;
        try {
            awaitLocked(condition);
        } finally {
            --sectionWaiters;
        }
    }

    private static void awaitLocked(final BooleanSupplier condition) {
        if (condition.getAsBoolean()) {
            return;
        }
        boolean interrupted = false;
        final long start = System.nanoTime();
        long warnAt = start + TimeUnit.SECONDS.toNanos(10L);
        while (!condition.getAsBoolean()) {
            try {
                MONITOR.wait(1000L);
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
            if (System.nanoTime() - warnAt > 0L && !condition.getAsBoolean()) {
                warnAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
                final Thread holder = OWNER.get();
                LOGGER.warn("{} has waited over 10s for other worlds: running={}, exclusive={}, unfinished={}, owner={}",
                    Thread.currentThread().getName(), running, exclusive, unfinished, holder);
                if (holder != null) {
                    final Throwable trace = new Throwable("Stack of " + holder.getName());
                    trace.setStackTrace(holder.getStackTrace());
                    LOGGER.warn("Serial section holder", trace);
                }
            }
        }
        WorldTickContext.get().waitedNanos += System.nanoTime() - start;
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
