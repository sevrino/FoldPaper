package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.util.SimpleThreadUnsafeRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import net.minecraft.world.level.redstone.NeighborUpdater;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: scheduled ticks, block events and other work in blocks run per region, in the same order as before. */
@Normal
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BlockRegionTest {

    private static final int AREAS = 4;
    private final ServerLevel level = EventThreadingTest.levels(1).getFirst();

    /** Far apart areas of 3x3 chunks. */
    private static BlockPos pos(final int area, final Random random) {
        return new BlockPos(area * 1024 + random.nextInt(48), random.nextInt(4), random.nextInt(48));
    }

    private static int area(final BlockPos pos) {
        return pos.getX() / 1024;
    }

    private record Run(long tick, BlockPos pos, int type, boolean pendingAfter) {}

    /** Every tick schedules others depending on its own position only, like repeaters do. */
    private Map<Integer, List<Run>> runTicks(final boolean regions) {
        final LevelTicks<Integer> ticks = new LevelTicks<>(chunk -> true);
        for (int area = 0; area < AREAS; ++area) {
            for (int x = 0; x < 3; ++x) {
                for (int z = 0; z < 3; ++z) {
                    ticks.addContainer(new ChunkPos(area * 64 + x, z), new LevelChunkTicks<>());
                }
            }
        }
        // the order is only defined within an area, so number them per area
        final long[] order = new long[AREAS];
        final Random random = new Random(5L);
        for (int i = 0; i < 2000; ++i) {
            final int area = i % AREAS;
            ticks.schedule(new ScheduledTick<>(random.nextInt(3), pos(area, random), 1L + random.nextInt(3), TickPriority.values()[random.nextInt(7)], order[area]++));
        }
        final Map<Integer, List<Run>> ran = new ConcurrentHashMap<>();
        for (int area = 0; area < AREAS; ++area) {
            ran.put(area, Collections.synchronizedList(new ArrayList<>()));
        }
        for (long tick = 1L; tick <= 40L; ++tick) {
            final long now = tick;
            final BiConsumer<BlockPos, Integer> output = (pos, type) -> {
                final int area = area(pos);
                ran.get(area).add(new Run(now, pos, type, ticks.willTickThisTick(pos, type)));
                final BlockPos next = new BlockPos(area * 1024 + (pos.getX() - area * 1024 + 7) % 48, pos.getY(), (pos.getZ() + 5) % 48);
                ticks.schedule(new ScheduledTick<>(type, next, now + 1L + pos.getZ() % 3, TickPriority.NORMAL, order[area]++));
            };
            ticks.tick(now, 65536, output, regions ? this.level : null);
        }
        return ran;
    }

    @Test
    void scheduledTicksKeepTheirOrder() {
        final long before = WorldTickCoordinator.getRegionPhases();
        final Map<Integer, List<Run>> expected = this.runTicks(false);
        assertEquals(before, WorldTickCoordinator.getRegionPhases());
        final Map<Integer, List<Run>> actual = this.runTicks(true);
        assertTrue(WorldTickCoordinator.getRegionPhases() - before >= 40L, "was not split");
        assertTrue(expected.get(0).size() > 5000);
        assertEquals(expected, actual);
    }

    private record Event(BlockPos pos, int depth) {}

    @Test
    void addedBlockEventsRunAfterTheOnesBeforeThem() {
        final Random random = new Random(3L);
        final Set<Event> initial = new java.util.LinkedHashSet<>();
        while (initial.size() < 800) {
            initial.add(new Event(pos(initial.size() % AREAS, random), 0));
        }
        final Map<Integer, List<Event>> expected = new HashMap<>();
        final it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<Event> queue = new it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet<>(initial);
        while (!queue.isEmpty()) {
            final Event event = queue.removeFirst();
            expected.computeIfAbsent(area(event.pos()), key -> new ArrayList<>()).add(event);
            follow(event).forEach(queue::add);
        }
        final Map<Integer, List<Event>> actual = new ConcurrentHashMap<>();
        assertTrue(WorldTickCoordinator.tickBlockRegionQueues(this.level, List.copyOf(initial), Event::pos, event -> {
            actual.computeIfAbsent(area(event.pos()), key -> new ArrayList<>()).add(event);
            follow(event).forEach(next -> assertTrue(WorldTickCoordinator.addToRegionQueue(next, next.pos())));
        }, null));
        assertEquals(expected, actual);
        assertFalse(WorldTickCoordinator.addToRegionQueue(initial.iterator().next(), BlockPos.ZERO), "outside of a region");
    }

    private static List<Event> follow(final Event event) {
        // the second one is often queued already
        return event.depth() == 3 ? List.of() : List.of(new Event(event.pos(), event.depth() + 1), new Event(event.pos().atY(0), event.depth() + 1));
    }

    @Test
    void regionsRunAtTheSameTime() {
        final CyclicBarrier barrier = new CyclicBarrier(2);
        assertTrue(WorldTickCoordinator.tickBlockRegions(this.level, List.of(new BlockPos(0, 0, 0), new BlockPos(1024, 0, 0)), pos -> pos, pos -> {
            try {
                barrier.await(10, TimeUnit.SECONDS);
            } catch (final Exception ex) {
                throw new RuntimeException(ex);
            }
        }, null));
        assertFalse(WorldTickCoordinator.tickBlockRegions(this.level, List.of(new BlockPos(0, 0, 0), new BlockPos(32, 0, 0)), pos -> pos, pos -> fail(), null), "too close to be split");
    }

    @Test
    void neighbourUpdatesAndRandomsAreNotShared() {
        final CollectingNeighborUpdater worldUpdater = new CollectingNeighborUpdater(this.level, 1000);
        final SimpleThreadUnsafeRandom worldRandom = new SimpleThreadUnsafeRandom(1L);
        assertSame(worldUpdater, WorldTickContext.neighborUpdater(worldUpdater));
        assertSame(worldRandom, WorldTickContext.simpleRandom(worldRandom));
        final Set<NeighborUpdater> updaters = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        final Map<Thread, Set<SimpleThreadUnsafeRandom>> randoms = new ConcurrentHashMap<>();
        final List<BlockPos> members = new ArrayList<>();
        for (int i = 0; i < 400; ++i) {
            members.add(new BlockPos(i % AREAS * 1024, 0, 0));
        }
        assertTrue(WorldTickCoordinator.tickBlockRegions(this.level, members, pos -> pos, pos -> {
            updaters.add(WorldTickContext.neighborUpdater(worldUpdater));
            randoms.computeIfAbsent(Thread.currentThread(), key -> new HashSet<>()).add(WorldTickContext.simpleRandom(worldRandom));
        }, null));
        assertEquals(AREAS, updaters.size(), "one per region");
        assertFalse(updaters.contains(worldUpdater));
        randoms.values().forEach(used -> assertEquals(1, used.size()));
        assertEquals(randoms.size(), randoms.values().stream().flatMap(Set::stream).distinct().count(), "one per thread");
        assertTrue(randoms.values().stream().noneMatch(used -> used.contains(worldRandom)));
        assertSame(worldUpdater, WorldTickContext.neighborUpdater(worldUpdater));
    }

    @Test
    void stopsSplittingWhileRegionsWaitForEachOther() {
        final SplitLimiter limiter = new SplitLimiter("test");
        final List<BlockPos> members = new ArrayList<>();
        for (int i = 0; i < 40; ++i) {
            members.add(new BlockPos(i % AREAS * 1024, 0, 0));
        }
        final java.util.function.Consumer<BlockPos> plugin = pos -> WorldTickCoordinator.runSerial(() -> {
            final long end = System.nanoTime() + 500_000L;
            while (System.nanoTime() < end) {
                Thread.onSpinWait();
            }
        });
        // this measures real time, so a thread which gets a core late can make it take more than the least number of times
        int split = 0;
        while (WorldTickCoordinator.tickBlockRegions(this.level, members, pos -> pos, plugin, limiter)) {
            assertTrue(++split < 200, "keeps splitting");
        }
        assertTrue(split >= SplitLimiter.MIN_BAD, "gave up after " + split);
        for (int i = 1; i < SplitLimiter.MIN_PAUSE; ++i) {
            assertFalse(WorldTickCoordinator.tickBlockRegions(this.level, members, pos -> pos, plugin, limiter));
        }
        assertTrue(WorldTickCoordinator.tickBlockRegions(this.level, members, pos -> pos, pos -> {}, limiter), "tries again");
        assertTrue(WorldTickCoordinator.tickBlockRegions(this.level, members, pos -> pos, pos -> {}, limiter));
    }

    @Test
    void limiterPausesLongerEachTimeButForgets() {
        final SplitLimiter limiter = new SplitLimiter("test");
        final long time = 100_000_000L;
        int expected = SplitLimiter.MIN_PAUSE;
        for (int i = 0; i < 6; ++i) {
            for (int k = 0; k < SplitLimiter.MIN_BAD; ++k) {
                assertTrue(limiter.allow());
                limiter.record(time * 9 / 10, time);
            }
            for (int k = 0; k < expected; ++k) {
                assertFalse(limiter.allow());
            }
            assertTrue(limiter.allow());
            expected = Math.min(expected * 2, SplitLimiter.MAX_PAUSE);
        }
        limiter.record(0L, time);
        assertTrue(limiter.allow());
        for (int i = 0; i < 60; ++i) {
            limiter.record(0L, time);
        }
        for (int k = 0; k < SplitLimiter.MIN_BAD; ++k) {
            assertTrue(limiter.allow());
            limiter.record(time * 10, time * 10);
        }
        for (int k = 0; k < SplitLimiter.MIN_PAUSE; ++k) {
            assertFalse(limiter.allow());
        }
        assertTrue(limiter.allow());
        limiter.record(1000L, 1000L);
        assertTrue(limiter.allow(), "too short to matter");
    }

    @Test
    void limiterGivesUpAtOnceWhenRegionsAreStopped() {
        final SplitLimiter limiter = new SplitLimiter("test");
        limiter.record(40_000_000L, 100_000_000L, false);
        assertTrue(limiter.allow());
        limiter.record(40_000_000L, 100_000_000L, true);
        assertFalse(limiter.allow());
    }

    @Test
    void limiterIgnoresSingleDelays() {
        final SplitLimiter limiter = new SplitLimiter("test");
        final long time = 10_000_000L;
        for (int i = 0; i < 200; ++i) {
            limiter.record(i % SplitLimiter.MIN_BAD == 0 ? time / 10 : time * 100, i % SplitLimiter.MIN_BAD == 0 ? time : time * 100);
            assertTrue(limiter.allow());
        }
    }
}
