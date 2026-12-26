package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RegionTickTest {

    record Mob(int x, int z) {}

    private ServerLevel level;

    @BeforeEach
    void setup() {
        assertTrue(WorldTickCoordinator.REGIONS);
        this.level = mock(ServerLevel.class, withSettings().stubOnly());
        final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(this.level.getChunkSource()).thenReturn(chunks);
    }

    private static List<TickRegion<Mob>> split(final List<Mob> mobs) {
        return TickRegion.split(mobs, Mob::x, Mob::z);
    }

    @Test
    void ownedAreasNeverOverlap() {
        final Random random = new Random(5L);
        int multiple = 0;
        for (int round = 0; round < 200; ++round) {
            final Set<Mob> distinct = new java.util.LinkedHashSet<>(); // positions identify mobs below
            final int spread = 40 + random.nextInt(200);
            for (int i = 1 + random.nextInt(60); i > 0; --i) {
                distinct.add(new Mob(random.nextInt(spread * 2) - spread, random.nextInt(spread * 2) - spread));
            }
            final List<Mob> mobs = new ArrayList<>(distinct);
            final List<TickRegion<Mob>> regions = split(mobs);
            final List<Mob> assigned = new ArrayList<>();
            final Map<Mob, TickRegion<Mob>> regionOf = new HashMap<>();
            for (final TickRegion<Mob> region : regions) {
                assigned.addAll(region.members);
                region.members.forEach(mob -> regionOf.put(mob, region));
                int last = -1;
                for (final Mob mob : region.members) { // keeps the order of the world
                    final int index = mobs.indexOf(mob);
                    assertTrue(index >= last);
                    last = index;
                }
            }
            assertEquals(mobs.size(), assigned.size());
            assertEquals(new HashSet<>(mobs), new HashSet<>(assigned));
            for (int z = -spread - 12; z <= spread + 12; ++z) {
                for (int x = -spread - 12; x <= spread + 12; ++x) {
                    int owners = 0;
                    for (final TickRegion<Mob> region : regions) {
                        owners += region.owns(x, z) ? 1 : 0;
                    }
                    assertTrue(owners <= 1, "chunk owned twice");
                }
            }
            for (final Mob mob : mobs) {
                for (int dz = -4; dz <= 4; ++dz) {
                    for (int dx = -4; dx <= 4; ++dx) {
                        assertTrue(regionOf.get(mob).owns(mob.x() + dx, mob.z() + dz));
                    }
                }
            }
            multiple += regions.size() > 1 ? 1 : 0;
        }
        assertTrue(multiple > 50);
    }

    @Test
    void splitsAsSoonAsEightChunksAreUnused() {
        assertEquals(2, split(List.of(new Mob(3, 0), new Mob(12, 0))).size()); // 4 to 11 are between them
        assertEquals(1, split(List.of(new Mob(0, 0), new Mob(11, 0))).size());
        assertEquals(1, split(List.of(new Mob(0, 0), new Mob(8, 8), new Mob(16, 0))).size());
        assertEquals(3, split(List.of(new Mob(-1, 0), new Mob(8, 0), new Mob(8, -13))).size());
    }

    private List<TickRegion<Mob>> regions(final int count, final int mobs) {
        final List<Mob> all = new ArrayList<>();
        for (int i = 0; i < mobs; ++i) {
            for (int r = 0; r < count; ++r) {
                all.add(new Mob(r * 32, i % 4));
            }
        }
        final List<TickRegion<Mob>> ret = split(all);
        assertEquals(count, ret.size());
        return ret;
    }

    @Test
    void regionsTickInParallel() {
        final CyclicBarrier barrier = new CyclicBarrier(2);
        assertTrue(WorldTickCoordinator.runRegions(this.level, this.regions(2, 1), mob -> {
            try {
                barrier.await(10, TimeUnit.SECONDS);
            } catch (final Exception ex) {
                throw new RuntimeException(ex);
            }
        }));
        assertFalse(WorldTickCoordinator.isTickingWorld());
    }

    @Test
    void sharedStateIsNeverTouchedConcurrently() {
        final int[] plain = new int[1];
        final Set<Integer> unsafe = new HashSet<>();
        final AtomicInteger expected = new AtomicInteger();
        final AtomicInteger owned = new AtomicInteger();
        final AtomicBoolean inside = new AtomicBoolean();
        final AtomicInteger ticking = new AtomicInteger(); // threads outside of a safepoint
        WorldTickCoordinator.runRegions(this.level, this.regions(6, 3000), mob -> {
            ticking.incrementAndGet();
            final int n = expected.incrementAndGet();
            WorldTickCoordinator.ensureChunkAccess(this.level, mob.x() + 3, mob.z());
            owned.incrementAndGet();
            ticking.decrementAndGet(); // from here on this thread may be parked
            switch (n % 4) {
                case 0 -> {
                    final boolean entered = WorldTickCoordinator.enterScopedExclusive();
                    assertTrue(entered);
                    assertFalse(WorldTickCoordinator.enterScopedExclusive()); // nested
                    this.modify(inside, ticking, plain, unsafe, n);
                    WorldTickCoordinator.exitScopedExclusive();
                }
                case 1 -> { // chunk of another region
                    WorldTickCoordinator.ensureChunkAccess(this.level, mob.x() + 32, mob.z());
                    this.modify(inside, ticking, plain, unsafe, n);
                }
                case 2 -> { // a scoped section which is extended by reaching out of the region
                    assertTrue(WorldTickCoordinator.enterScopedExclusive());
                    WorldTickCoordinator.ensureChunkAccess(this.level, mob.x() - 5, mob.z(), mob.x() + 40, mob.z());
                    WorldTickCoordinator.exitScopedExclusive();
                    this.modify(inside, ticking, plain, unsafe, n);
                }
                default -> WorldTickCoordinator.runSerial(() -> { // plugin code which then touches the whole world
                    WorldTickCoordinator.ensureWholeAccess(this.level);
                    this.modify(inside, ticking, plain, unsafe, n);
                });
            }
        });
        assertEquals(6 * 3000, expected.get());
        assertEquals(expected.get(), owned.get());
        assertEquals(expected.get(), plain[0]);
        assertEquals(expected.get(), unsafe.size());
    }

    private void modify(final AtomicBoolean inside, final AtomicInteger ticking, final int[] plain, final Set<Integer> unsafe, final int n) {
        assertTrue(inside.compareAndSet(false, true));
        assertEquals(0, ticking.get(), "another region was not stopped");
        ++plain[0];
        unsafe.add(n);
        inside.set(false);
    }

    @Test
    void worldsAndRegionsTogether() {
        final List<ServerLevel> levels = new ArrayList<>();
        final net.minecraft.server.MinecraftServer server = mock(net.minecraft.server.MinecraftServer.class, withSettings().stubOnly());
        for (int i = 0; i < 4; ++i) {
            final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
            final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
            final var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, net.minecraft.resources.Identifier.withDefaultNamespace("test_" + i));
            when(level.getServer()).thenReturn(server);
            when(level.dimension()).thenReturn(key);
            when(level.getChunkSource()).thenReturn(chunks);
            when(server.getLevel(key)).thenReturn(level);
            levels.add(level);
        }
        when(server.getAllLevels()).thenReturn(levels);
        final int[] plain = new int[1];
        final int rounds = 100;
        for (int round = 0; round < rounds; ++round) {
            WorldTickCoordinator.tickWorlds(levels, level -> {
                assertTrue(WorldTickCoordinator.runRegions(level, this.regions(4, 20), mob -> {
                    final int other = (levels.indexOf(level) + 1) % levels.size();
                    if (mob.z() == 0) {
                        WorldTickCoordinator.ensureAccess(levels.get(other));
                    } else {
                        assertTrue(WorldTickCoordinator.enterScopedExclusive());
                    }
                    ++plain[0];
                    if (mob.z() != 0) {
                        WorldTickCoordinator.exitScopedExclusive();
                    }
                }));
                WorldTickCoordinator.enterExclusive();
                assertFalse(WorldTickCoordinator.runRegions(level, this.regions(2, 1), mob -> {}));
                ++plain[0];
            });
        }
        assertEquals(rounds * 4 * (4 * 20 + 1), plain[0]);
    }

    @Test
    void failureInOneRegionDoesNotStopTheOthers() {
        final AtomicInteger ticked = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> WorldTickCoordinator.runRegions(this.level, this.regions(3, 10), mob -> {
            if (mob.x() == 0) {
                WorldTickCoordinator.enterExclusive();
                throw new IllegalStateException();
            }
            ticked.incrementAndGet();
        }));
        assertEquals(20, ticked.get());
    }
}
