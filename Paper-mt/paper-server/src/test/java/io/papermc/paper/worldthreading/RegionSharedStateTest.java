package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.maps.MapIndex;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.bukkit.craftbukkit.block.CraftBlockState;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Feature: what regions used to stop the whole server for (adding and removing entities, growing trees, shared counters)
 * is done by each region on its own, without two of them ever modifying the same thing at once.
 */
@Normal
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RegionSharedStateTest {

    record Mob(int x, int z) {}

    private ServerLevel level;

    @BeforeEach
    void setup() {
        assertTrue(WorldTickCoordinator.REGIONS);
        this.level = mock(ServerLevel.class, withSettings().stubOnly());
        final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(this.level.getChunkSource()).thenReturn(chunks);
    }

    /** {@code count} regions which are 32 chunks apart, each owns the chunks -4 to 11 around its first member. */
    private List<TickRegion<Mob>> regions(final int count, final int mobs) {
        final List<Mob> all = new ArrayList<>();
        for (int i = 0; i < mobs; ++i) {
            for (int r = 0; r < count; ++r) {
                all.add(new Mob(r * 32, i % 4));
            }
        }
        final List<TickRegion<Mob>> ret = TickRegion.split(all, Mob::x, Mob::z);
        assertEquals(count, ret.size());
        return ret;
    }

    private static void await(final CyclicBarrier barrier) {
        try {
            barrier.await(20, TimeUnit.SECONDS);
        } catch (final Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    @Test
    void entityChangeInOwnChunkDoesNotStopOtherRegions() {
        final Entity entity = mock(Entity.class, withSettings().stubOnly());
        final long exclusiveBefore = WorldTickCoordinator.getScopedExclusiveSections();
        final long changesBefore = WorldTickCoordinator.getRegionEntityChanges();
        final CyclicBarrier both = new CyclicBarrier(2);
        assertTrue(WorldTickCoordinator.runRegions(this.level, this.regions(2, 1), mob -> {
            if (mob.x() != 0) {
                await(both); // would never get here if the other region had to wait for this one to stop
                return;
            }
            final int entered = WorldTickCoordinator.enterEntityChange(this.level, entity, mob.x(), mob.z());
            try {
                assertNotEquals(0, entered);
                await(both);
            } finally {
                WorldTickCoordinator.exitEntityChange(entered);
            }
        }));
        assertEquals(changesBefore + 1, WorldTickCoordinator.getRegionEntityChanges());
        assertEquals(exclusiveBefore, WorldTickCoordinator.getScopedExclusiveSections());
    }

    @Test
    void entityChangesNeverHappenAtTheSameTime() {
        final Entity entity = mock(Entity.class, withSettings().stubOnly());
        final int[] plain = new int[1];
        final Set<Integer> unsafe = new HashSet<>();
        final AtomicBoolean inside = new AtomicBoolean();
        final AtomicInteger next = new AtomicInteger();
        final long exclusiveBefore = WorldTickCoordinator.getScopedExclusiveSections();
        final long changesBefore = WorldTickCoordinator.getRegionEntityChanges();
        final int regions = 6;
        final int mobs = 2000;
        assertTrue(WorldTickCoordinator.runRegions(this.level, this.regions(regions, mobs), mob -> {
            final int n = next.incrementAndGet();
            // every 5th one is in a chunk which belongs to nobody, which needs everything else to stop
            final int entered = WorldTickCoordinator.enterEntityChange(this.level, entity, mob.x() + (n % 5 == 0 ? 16 : 0), mob.z());
            try {
                assertNotEquals(0, entered);
                assertTrue(inside.compareAndSet(false, true), "two changes at once");
                ++plain[0];
                unsafe.add(n);
                assertTrue(inside.compareAndSet(true, false));
            } finally {
                WorldTickCoordinator.exitEntityChange(entered);
            }
        }));
        final int total = regions * mobs;
        assertEquals(total, plain[0]);
        assertEquals(total, unsafe.size());
        assertEquals(total / 5, WorldTickCoordinator.getScopedExclusiveSections() - exclusiveBefore);
        assertEquals(total - total / 5, WorldTickCoordinator.getRegionEntityChanges() - changesBefore);
    }

    @Test
    void playersAndOtherWorldsStillStopEverything() {
        final Entity entity = mock(Entity.class, withSettings().stubOnly());
        final Entity player = mock(ServerPlayer.class, withSettings().stubOnly());
        final ServerLevel other = mock(ServerLevel.class, withSettings().stubOnly());
        // nothing is ticked: no protection is needed, and nothing waits
        final long changesBefore = WorldTickCoordinator.getRegionEntityChanges();
        assertEquals(0, WorldTickCoordinator.enterEntityChange(this.level, entity, 0, 0));
        WorldTickCoordinator.exitEntityChange(0);

        final AtomicInteger exclusive = new AtomicInteger();
        assertTrue(WorldTickCoordinator.runRegions(this.level, this.regions(2, 20), mob -> {
            final long before = WorldTickCoordinator.getScopedExclusiveSections();
            final int entered = WorldTickCoordinator.enterEntityChange(this.level, mob.z() == 0 ? player : entity, mob.x(), mob.z());
            try {
                if (mob.z() == 0) {
                    // the list of players is read by all regions
                    assertTrue(WorldTickCoordinator.getScopedExclusiveSections() > before);
                    exclusive.incrementAndGet();
                }
            } finally {
                WorldTickCoordinator.exitEntityChange(entered);
            }
            if (mob.z() == 1) {
                final long exclusiveBefore = WorldTickCoordinator.getExclusiveSections();
                final int inOther = WorldTickCoordinator.enterEntityChange(other, entity, mob.x(), mob.z());
                WorldTickCoordinator.exitEntityChange(inOther);
                assertTrue(WorldTickCoordinator.getExclusiveSections() > exclusiveBefore, "another world needs exclusive access");
            }
        }));
        assertEquals(10, exclusive.get());
        assertEquals(3 * 10, WorldTickCoordinator.getRegionEntityChanges() - changesBefore, "only those which are not players");
    }

    @Test
    void splitIsReusedWhileMembersStayTheSame() {
        final RegionCache<Mob> cache = new RegionCache<>();
        final List<Mob> mobs = new ArrayList<>(List.of(new Mob(0, 0), new Mob(1, 0), new Mob(100, 0)));
        final List<TickRegion<Mob>> first = cache.split(mobs, Mob::x, Mob::z);
        assertEquals(2, first.size());
        assertSame(first, cache.split(new ArrayList<>(mobs), Mob::x, Mob::z));
        assertEquals(1, cache.getReused());

        mobs.add(new Mob(200, 0));
        final List<TickRegion<Mob>> second = cache.split(mobs, Mob::x, Mob::z);
        assertEquals(3, second.size());
        assertEquals(1, cache.getReused());
        mobs.set(3, new Mob(200, 0)); // equal, but another one
        assertNotSame(second, cache.split(mobs, Mob::x, Mob::z));
        mobs.remove(3);
        assertEquals(2, cache.split(mobs, Mob::x, Mob::z).size());

        cache.clear();
        assertTrue(cache.split(List.of(), Mob::x, Mob::z).isEmpty());
        final List<TickRegion<Mob>> again = cache.split(mobs, Mob::x, Mob::z);
        assertNotSame(first, again);
        assertEquals(List.of(new Mob(0, 0), new Mob(1, 0)), again.get(0).members);
    }

    @Test
    void stateDescribesTickingThreads() {
        assertTrue(WorldTickCoordinator.describeState().isEmpty());
        final CyclicBarrier both = new CyclicBarrier(2);
        final Set<String> seen = ConcurrentHashMap.newKeySet();
        final Set<Thread> threads = ConcurrentHashMap.newKeySet();
        assertTrue(WorldTickCoordinator.runRegions(this.level, this.regions(2, 1), mob -> {
            await(both);
            final List<String> lines = WorldTickCoordinator.describeState();
            assertTrue(lines.get(0).startsWith("World tick threads: "), lines.get(0));
            assertTrue(lines.stream().anyMatch(line -> line.contains(Thread.currentThread().getName()) && line.contains("region of 1 members within chunks")), lines.toString());
            seen.addAll(lines.subList(1, lines.size()));
            assertTrue(WorldTickCoordinator.tickingThreads().contains(Thread.currentThread()));
            threads.add(Thread.currentThread());
            await(both);
        }));
        assertEquals(2, threads.size());
        assertTrue(seen.size() >= 2);
        assertTrue(WorldTickCoordinator.describeState().isEmpty());
        assertTrue(WorldTickCoordinator.tickingThreads().isEmpty());
    }

    @Test
    void entityRandomIsNotSharedBetweenThreads() {
        assertInstanceOf(EntityRandomSource.class, Entity.SHARED_RANDOM);
        final Map<Integer, Object> states = new ConcurrentHashMap<>();
        Threads.run(4, thread -> {
            states.put(thread, WorldTickContext.entityRandom());
            for (int i = 0; i < 200_000; ++i) {
                final int bounded = Entity.SHARED_RANDOM.nextInt(10);
                assertTrue(bounded >= 0 && bounded < 10);
                final double gaussian = Entity.SHARED_RANDOM.nextGaussian();
                assertFalse(Double.isNaN(gaussian));
                final float fraction = Entity.SHARED_RANDOM.nextFloat();
                assertTrue(fraction >= 0.0F && fraction < 1.0F);
            }
            assertSame(states.get(thread), WorldTickContext.entityRandom());
        });
        assertEquals(4, new HashSet<>(states.values()).size());
    }

    @Test
    void mapIdsAreNeverHandedOutTwice() {
        final MapIndex index = new MapIndex();
        final Set<Integer> ids = ConcurrentHashMap.newKeySet();
        final int perThread = 20_000;
        Threads.run(4, thread -> {
            for (int i = 0; i < perThread; ++i) {
                assertTrue(ids.add(index.getNextMapId().id()));
            }
        });
        assertEquals(4 * perThread, ids.size());
        assertEquals(4 * perThread, index.getNextMapId().id());
    }

    @Test
    void regionsScheduleTicksInTheirOwnChunksAtTheSameTime() {
        final int threads = 4;
        final int perThread = 4000;
        final LevelTicks<String> ticks = new LevelTicks<>(pos -> true);
        for (int thread = 0; thread < threads; ++thread) {
            ticks.addContainer(new ChunkPos(thread * 32, 0), new LevelChunkTicks<>());
        }
        Threads.run(threads, thread -> {
            for (int i = 0; i < perThread; ++i) {
                final BlockPos pos = new BlockPos(thread * 32 * 16 + (i & 15), i >> 8, i >> 4 & 15);
                ticks.schedule(new ScheduledTick<>("tick", pos, 1L + (i & 3), (long)thread * perThread + i));
            }
        });
        assertEquals(threads * perThread, ticks.count());
        // every chunk must have been registered as having something to do, or its ticks would never run
        final Set<BlockPos> ran = new HashSet<>();
        ticks.tick(10L, Integer.MAX_VALUE, (pos, type) -> assertTrue(ran.add(pos)));
        assertEquals(threads * perThread, ran.size());
        assertEquals(0, ticks.count());
    }

    @Test
    void everyRegionCollectsItsOwnTree() {
        assertFalse(WorldTickContext.startTreeCapture(this.level), "only regions have their own");
        assertNull(WorldTickContext.treeCapture(this.level));
        final ServerLevel other = mock(ServerLevel.class, withSettings().stubOnly());
        final CyclicBarrier both = new CyclicBarrier(2);
        final List<Map<BlockPos, CraftBlockState>> identities = java.util.Collections.synchronizedList(new ArrayList<>());
        assertTrue(WorldTickCoordinator.runRegions(this.level, this.regions(2, 1), mob -> {
            assertFalse(WorldTickContext.startTreeCapture(other), "a tree of another world");
            assertTrue(WorldTickContext.startTreeCapture(this.level));
            assertFalse(WorldTickContext.startTreeCapture(this.level), "already growing one");
            await(both); // both regions grow a tree now
            final Map<BlockPos, CraftBlockState> capture = WorldTickContext.treeCapture(this.level);
            assertNotNull(capture);
            assertNull(WorldTickContext.treeCapture(other));
            assertTrue(capture.isEmpty());
            capture.put(new BlockPos(mob.x(), 0, 0), null);
            identities.add(capture);
            await(both);
            assertEquals(1, capture.size());
            assertSame(capture, WorldTickContext.endTreeCapture());
            assertNull(WorldTickContext.treeCapture(this.level));
        }));
        assertEquals(2, identities.size());
        assertNotSame(identities.get(0), identities.get(1));
    }

    @Test
    void referencesToEntitiesElsewhereNeedAccess() {
        assertNull(WorldTickCoordinator.accessReference(null));
        final Entity near = this.entityAt(2);
        final Entity far = this.entityAt(20); // not in the region around chunk 0
        final Entity removed = this.entityAt(20);
        when(removed.isRemoved()).thenReturn(true);
        final Entity player = mock(ServerPlayer.class, withSettings().stubOnly()); // could be anywhere
        final AtomicInteger checked = new AtomicInteger();
        assertTrue(WorldTickCoordinator.runRegions(this.level, this.regions(2, 1), mob -> {
            if (mob.x() != 0) {
                return;
            }
            final long before = WorldTickCoordinator.getExclusiveSections();
            assertSame(near, WorldTickCoordinator.accessReference(near));
            assertSame(removed, WorldTickCoordinator.accessReference(removed));
            assertSame(player, WorldTickCoordinator.accessReference(player));
            assertEquals(before, WorldTickCoordinator.getExclusiveSections(), "none of them needs the others to stop");
            assertSame(far, WorldTickCoordinator.accessReference(far));
            assertEquals(before + 1, WorldTickCoordinator.getExclusiveSections());
            checked.incrementAndGet();
        }));
        assertEquals(1, checked.get());
    }

    private Entity entityAt(final int chunkX) {
        final Entity ret = mock(Entity.class, withSettings().stubOnly());
        when(ret.level()).thenReturn(this.level);
        when(ret.getBlockX()).thenReturn(chunkX << 4);
        return ret;
    }
}
