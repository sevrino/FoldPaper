package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Feature: scheduled ticks (redstone, pistons, liquids) of far apart areas are collected and run by one thread per area,
 * and every area gets its ticks in the order vanilla runs them in.
 */
@Normal
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RegionScheduledTickTest {

    private static final int AREAS = 3;
    private static final int AREA_BLOCKS = 32 * 16;

    private ServerLevel level;

    @BeforeEach
    void setup() {
        assertTrue(WorldTickCoordinator.REGIONS);
        this.level = mock(ServerLevel.class, withSettings().stubOnly());
        final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(this.level.getChunkSource()).thenReturn(chunks);
    }

    /** 3 areas of 3x3 chunks, 32 chunks apart. */
    private static LevelTicks<String> emptyTicks() {
        final LevelTicks<String> ret = new LevelTicks<>(pos -> true);
        for (int area = 0; area < AREAS; ++area) {
            for (int x = 0; x < 3; ++x) {
                for (int z = 0; z < 3; ++z) {
                    ret.addContainer(new ChunkPos(area * 32 + x, z), new LevelChunkTicks<>());
                }
            }
        }
        return ret;
    }

    /** Ticks in all chunks which are late, due now or due later, in an order of creation unrelated to where they are. */
    private static List<ScheduledTick<String>> randomTicks(final long seed, final int perChunk, final long from, final long to) {
        final Random random = new Random(seed);
        final List<ScheduledTick<String>> ret = new ArrayList<>();
        for (int area = 0; area < AREAS; ++area) {
            for (int x = 0; x < 3; ++x) {
                for (int z = 0; z < 3; ++z) {
                    for (int i = 0; i < perChunk; ++i) {
                        final BlockPos pos = new BlockPos(area * AREA_BLOCKS + x * 16 + (i & 15), i >> 4, z * 16 + random.nextInt(16));
                        ret.add(new ScheduledTick<>("tick", pos, from + random.nextInt((int)(to - from + 1)), TickPriority.values()[random.nextInt(TickPriority.values().length)], 0L));
                    }
                }
            }
        }
        Collections.shuffle(ret, random);
        for (int i = 0; i < ret.size(); ++i) {
            final ScheduledTick<String> tick = ret.get(i);
            ret.set(i, new ScheduledTick<>(tick.type(), tick.pos(), tick.triggerTick(), tick.priority(), i));
        }
        return ret;
    }

    private static int area(final BlockPos pos) {
        return pos.getX() / AREA_BLOCKS;
    }

    private static List<List<BlockPos>> byArea(final List<BlockPos> all) {
        final List<List<BlockPos>> ret = new ArrayList<>();
        for (int area = 0; area < AREAS; ++area) {
            ret.add(new ArrayList<>());
        }
        all.forEach(pos -> ret.get(area(pos)).add(pos));
        return ret;
    }

    /** Runs a tick with regions and returns what each area ran, which is only ever added to by one thread at a time. */
    private List<List<BlockPos>> tickRegions(final LevelTicks<String> ticks, final long time, final BiConsumer<BlockPos, List<BlockPos>> during) {
        final List<List<BlockPos>> ret = new ArrayList<>();
        final List<Thread> owners = new ArrayList<>();
        for (int area = 0; area < AREAS; ++area) {
            ret.add(Collections.synchronizedList(new ArrayList<>()));
            owners.add(null);
        }
        ticks.tick(time, 65536, (pos, type) -> {
            final List<BlockPos> ran = ret.get(area(pos));
            synchronized (owners) {
                final Thread owner = owners.get(area(pos));
                assertTrue(owner == null || owner == Thread.currentThread(), "an area is ticked by one thread");
                owners.set(area(pos), Thread.currentThread());
            }
            ran.add(pos);
            during.accept(pos, ran);
        }, this.level);
        return ret;
    }

    @Test
    void everyAreaRunsItsTicksInVanillaOrder() {
        for (long seed = 1L; seed <= 20L; ++seed) {
            final List<ScheduledTick<String>> all = randomTicks(seed, 60, 8L, 12L);
            final LevelTicks<String> vanilla = emptyTicks();
            final LevelTicks<String> regions = emptyTicks();
            all.forEach(vanilla::schedule);
            all.forEach(regions::schedule);

            final long before = WorldTickCoordinator.getRegionPhases();
            for (final long time : new long[] {10L, 11L, 12L}) {
                final List<BlockPos> expected = new ArrayList<>();
                vanilla.tick(time, 65536, (pos, type) -> expected.add(pos));
                assertFalse(expected.isEmpty());
                assertEquals(byArea(expected), tickRegions(regions, time, (pos, ran) -> {}), "seed " + seed + " at " + time);
                assertEquals(vanilla.count(), regions.count());
            }
            assertEquals(0, regions.count());
            assertEquals(before + 6, WorldTickCoordinator.getRegionPhases(), "collected and run by regions in every tick");
        }
    }

    @Test
    void fewDueTicksRunInVanillaOrderOnOneThread() {
        // enough ticks in the chunks to collect them by region, but too few of them are due to run them by region
        final List<ScheduledTick<String>> all = randomTicks(7L, 60, 20L, 30L);
        final Random random = new Random(3L);
        for (int i = 0; i < 9; ++i) {
            final BlockPos pos = new BlockPos(i % AREAS * AREA_BLOCKS + random.nextInt(48), 100 + i, random.nextInt(48));
            all.add(new ScheduledTick<>("tick", pos, 9L + (i & 1), TickPriority.values()[random.nextInt(TickPriority.values().length)], 100000L + (i * 7 % 9)));
        }
        final LevelTicks<String> vanilla = emptyTicks();
        final LevelTicks<String> regions = emptyTicks();
        all.forEach(vanilla::schedule);
        all.forEach(regions::schedule);

        final List<BlockPos> expected = new ArrayList<>();
        vanilla.tick(10L, 65536, (pos, type) -> expected.add(pos));
        assertEquals(9, expected.size());
        final List<BlockPos> ran = new ArrayList<>();
        final Thread thread = Thread.currentThread();
        regions.tick(10L, 65536, (pos, type) -> {
            assertSame(thread, Thread.currentThread());
            ran.add(pos);
        }, this.level);
        assertEquals(expected, ran);
        assertEquals(vanilla.count(), regions.count());

        // what is left is found again later
        final List<BlockPos> later = new ArrayList<>();
        vanilla.tick(30L, 65536, (pos, type) -> later.add(pos));
        assertEquals(byArea(later), tickRegions(regions, 30L, (pos, list) -> {}));
        assertEquals(0, regions.count());
    }

    @Test
    void aRegionKnowsWhichOfItsTicksAreStillToRun() {
        final List<ScheduledTick<String>> all = randomTicks(5L, 40, 10L, 10L);
        final LevelTicks<String> ticks = emptyTicks();
        all.forEach(ticks::schedule);
        final List<List<BlockPos>> positions = byArea(all.stream().map(ScheduledTick::pos).toList());
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        final List<List<BlockPos>> ran = this.tickRegions(ticks, 10L, (pos, done) -> {
            try {
                assertFalse(ticks.willTickThisTick(pos, "tick"), "the one being run");
                assertFalse(ticks.willTickThisTick(pos, "other"));
                final List<BlockPos> mine = positions.get(area(pos));
                int left = 0;
                for (final BlockPos other : mine) {
                    if (ticks.willTickThisTick(other, "tick")) {
                        ++left;
                        assertFalse(done.contains(other));
                    }
                }
                assertEquals(mine.size() - done.size(), left);
            } catch (final Throwable throwable) {
                failure.compareAndSet(null, throwable);
            }
        });
        assertNull(failure.get());
        for (int area = 0; area < AREAS; ++area) {
            assertEquals(positions.get(area).size(), ran.get(area).size());
        }
    }

    @Test
    void clearedTicksOfAnyRegionDoNotRun() {
        final List<ScheduledTick<String>> all = randomTicks(9L, 40, 10L, 10L);
        final LevelTicks<String> ticks = emptyTicks();
        all.forEach(ticks::schedule);
        // the first tick of area 0 clears a chunk of area 1 and one of its own
        final BoundingBox other = new BoundingBox(AREA_BLOCKS, -64, 0, AREA_BLOCKS + 15, 320, 15);
        final BoundingBox own = new BoundingBox(16, -64, 16, 31, 320, 31);
        final AtomicReference<BlockPos> clearedBy = new AtomicReference<>();
        final java.util.concurrent.atomic.AtomicBoolean cleared = new java.util.concurrent.atomic.AtomicBoolean();
        final List<BlockPos> ranBeforeInOther = new ArrayList<>();

        final List<List<BlockPos>> ran = this.tickRegions(ticks, 10L, (pos, done) -> {
            if (area(pos) == 0 && clearedBy.compareAndSet(null, pos)) {
                ticks.clearArea(other); // stops the other regions
                ticks.clearArea(own);
                assertFalse(all.stream().anyMatch(tick -> (other.isInside(tick.pos()) || own.isInside(tick.pos())) && ticks.willTickThisTick(tick.pos(), "tick")));
                cleared.set(true); // the other regions are still stopped
            }
            if (!cleared.get() && other.isInside(pos)) {
                synchronized (ranBeforeInOther) {
                    ranBeforeInOther.add(pos);
                }
            }
        });
        final BlockPos first = clearedBy.get();
        assertNotNull(first);
        int expected = 0;
        for (final ScheduledTick<String> tick : all) {
            final boolean removed = !tick.pos().equals(first) && (own.isInside(tick.pos()) || other.isInside(tick.pos()) && !ranBeforeInOther.contains(tick.pos()));
            assertEquals(!removed, ran.get(area(tick.pos())).contains(tick.pos()), "ran " + tick);
            expected += removed ? 0 : 1;
        }
        assertEquals(expected, ran.stream().mapToInt(List::size).sum());
        assertEquals(0, ticks.count());
    }

    @Test
    void blocksAreSplitLikeTheirChunks() {
        final List<BlockPos> blocks = randomTicks(11L, 30, 1L, 1L).stream().map(ScheduledTick::pos).toList();
        final List<TickRegion<BlockPos>> byBlock = WorldTickCoordinator.splitBlocks(blocks, pos -> pos);
        final List<TickRegion<BlockPos>> byChunk = TickRegion.split(blocks, pos -> pos.getX() >> 4, pos -> pos.getZ() >> 4);
        assertEquals(AREAS, byBlock.size());
        assertEquals(byChunk.stream().map(region -> region.members).toList(), byBlock.stream().map(region -> region.members).toList());
        for (final TickRegion<BlockPos> region : byBlock) {
            final int area = area(region.members.get(0));
            assertEquals(blocks.stream().filter(pos -> area(pos) == area).toList(), region.members, "in the order given");
            assertTrue(region.owns(area * 32 - 4, -4) && region.owns(area * 32 + 6, 6));
            assertFalse(region.owns(area * 32 + 16, 0));
        }
    }

    @Test
    void chunksOfTheOwnRegionAreRemembered() {
        final LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly());
        final WorldTickContext outside = WorldTickContext.get();
        outside.rememberRegionChunk(this.level, 0, ChunkPos.pack(1, 1), chunk);
        assertNull(outside.regionChunk(this.level, 0, ChunkPos.pack(1, 1)), "only while a region is ticked");

        final List<BlockPos> members = List.of(new BlockPos(0, 0, 0), new BlockPos(AREA_BLOCKS, 0, 0));
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        assertTrue(WorldTickCoordinator.tickBlockRegions(this.level, members, pos -> pos, pos -> {
            try {
                final WorldTickContext context = WorldTickContext.get();
                final int x = pos.getX() >> 4;
                assertNull(context.regionChunk(this.level, 0, ChunkPos.pack(x, 0)), "nothing is left of the last region");
                context.rememberRegionChunk(this.level, 0, ChunkPos.pack(x, 0), chunk);
                context.rememberRegionChunk(this.level, 0, ChunkPos.pack(x + 1, 0), chunk);
                assertSame(chunk, context.regionChunk(this.level, 0, ChunkPos.pack(x, 0)));
                assertSame(chunk, context.regionChunk(this.level, 0, ChunkPos.pack(x + 1, 0)), "neighbours do not replace each other");
                assertNull(context.regionChunk(this.level, 0, ChunkPos.pack(x + 2, 0)));
                assertNull(context.regionChunk(this.level, 1, ChunkPos.pack(x, 0)), "a chunk was unloaded since");
                assertNull(context.regionChunk(mock(ServerLevel.class, withSettings().stubOnly()), 0, ChunkPos.pack(x, 0)));

                WorldTickCoordinator.enterExclusive();
                context.rememberRegionChunk(this.level, 0, ChunkPos.pack(x + 20, 0), chunk);
                assertNull(context.regionChunk(this.level, 0, ChunkPos.pack(x + 20, 0)), "chunks of other regions are only lent");
            } catch (final Throwable throwable) {
                failure.compareAndSet(null, throwable);
            }
        }, null));
        assertNull(failure.get());
        assertNull(outside.regionChunk(this.level, 0, ChunkPos.pack(0, 0)));
    }
}
