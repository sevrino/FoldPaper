package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@Normal
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WorldTickCoordinatorTest {

    private final List<ServerLevel> levels = new ArrayList<>();

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setup() {
        assumeTrue(WorldTickCoordinator.ENABLED && WorldTickCoordinator.THREADS >= 2);
        final Map<ResourceKey<Level>, ServerLevel> byKey = new ConcurrentHashMap<>();
        final MinecraftServer server = mock(MinecraftServer.class, withSettings().stubOnly());
        for (int i = 0; i < 5; ++i) {
            final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
            final ResourceKey<Level> key = ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, net.minecraft.resources.Identifier.withDefaultNamespace("test_" + i));
            final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
            when(level.getServer()).thenReturn(server);
            when(level.dimension()).thenReturn(key);
            when(level.getChunkSource()).thenReturn(chunks);
            byKey.put(key, level);
            this.levels.add(level);
        }
        when(server.getLevel(any())).thenAnswer(call -> byKey.get(call.<ResourceKey<Level>>getArgument(0)));
        when(server.getAllLevels()).thenReturn(this.levels);
    }

    @Test
    void ticksWorldsInParallel() {
        final CyclicBarrier barrier = new CyclicBarrier(2);
        WorldTickCoordinator.tickWorlds(this.levels.subList(0, 2), level -> {
            try {
                barrier.await(10, TimeUnit.SECONDS); // only passes if both are inside at once
            } catch (final Exception ex) {
                throw new RuntimeException(ex);
            }
        });
    }

    @Test
    void othersCanGetExclusiveAccessWhileOneWaitsForTheDisk() {
        final java.util.concurrent.CountDownLatch waiting = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch read = new java.util.concurrent.CountDownLatch(1);
        final AtomicBoolean stopped = new AtomicBoolean();
        final AtomicBoolean overlapped = new AtomicBoolean();
        WorldTickCoordinator.tickWorlds(this.levels.subList(0, 2), level -> {
            try {
                if (level == this.levels.get(0)) {
                    WorldTickCoordinator.runStopped(() -> {
                        waiting.countDown();
                        try {
                            assertTrue(read.await(10, TimeUnit.SECONDS), "the other world had to wait for this one");
                        } catch (final InterruptedException ex) {
                            throw new RuntimeException(ex);
                        }
                    });
                    overlapped.set(stopped.get()); // must only continue once the other one is done
                } else {
                    assertTrue(waiting.await(10, TimeUnit.SECONDS));
                    WorldTickCoordinator.enterExclusive();
                    stopped.set(true);
                    read.countDown();
                    Thread.sleep(50L);
                    stopped.set(false);
                }
            } catch (final InterruptedException ex) {
                throw new RuntimeException(ex);
            }
        });
        assertFalse(overlapped.get());
    }

    @Test
    void twoWorldsRequestingExclusiveAccessDoNotDeadlock() throws Exception {
        final CyclicBarrier barrier = new CyclicBarrier(2);
        final AtomicInteger inside = new AtomicInteger();
        WorldTickCoordinator.tickWorlds(this.levels.subList(0, 2), level -> {
            final ServerLevel other = this.levels.get(level == this.levels.get(0) ? 1 : 0);
            await(barrier);
            WorldTickCoordinator.runSerial(() -> {
                WorldTickCoordinator.ensureAccess(other);
                assertEquals(1, inside.incrementAndGet());
            });
            LockSupportSleep.millis(20); // still exclusive after the plugin callback returned
            assertEquals(0, inside.decrementAndGet());
        });
    }

    @Test
    void exclusiveAccessDoesNotWaitForTheWholeWorldTick() {
        final CyclicBarrier barrier = new CyclicBarrier(2);
        final AtomicBoolean granted = new AtomicBoolean();
        WorldTickCoordinator.tickWorlds(this.levels.subList(0, 2), level -> {
            await(barrier);
            if (level == this.levels.get(0)) {
                WorldTickCoordinator.enterExclusive();
                granted.set(true);
            } else {
                // this tick only ends once the other world got access in the middle of it
                while (!granted.get()) {
                    WorldTickCoordinator.safepoint();
                }
            }
        });
    }

    @Test
    void mutualUnloadBehavesLikeNestedCalls() {
        for (int round = 0; round < 200; ++round) {
            final CyclicBarrier barrier = new CyclicBarrier(2);
            final List<String> order = new ArrayList<>(); // only touched with exclusive access
            WorldTickCoordinator.tickWorlds(this.levels.subList(0, 2), level -> {
                final ServerLevel other = this.levels.get(level == this.levels.get(0) ? 1 : 0);
                await(barrier);
                WorldTickCoordinator.runSerial(() -> {
                    WorldTickCoordinator.enterExclusive();
                    final String name = level == this.levels.get(0) ? "0" : "1";
                    order.add("call " + name);
                    WorldTickCoordinator.awaitTickEnd(other);
                    order.add("unloaded by " + name);
                });
            });
            final String outer = order.getFirst().substring(5);
            final String inner = outer.equals("0") ? "1" : "0";
            assertEquals(List.of("call " + outer, "call " + inner, "unloaded by " + inner, "unloaded by " + outer), order);
        }
    }

    @Test
    void worldsUnloadedBeforeTheirTurnAreStillTickedOnce() {
        final MinecraftServer server = this.levels.getFirst().getServer();
        doReturn(null).when(server).getLevel(any()); // all of them are gone
        final List<ServerLevel> ticked = java.util.Collections.synchronizedList(new ArrayList<>());
        WorldTickCoordinator.tickWorlds(this.levels, ticked::add);
        assertEquals(5, ticked.size());
        assertEquals(java.util.Set.copyOf(this.levels), java.util.Set.copyOf(ticked));
    }

    @Test
    void unloadingInACircleDoesNotDeadlock() {
        assumeTrue(WorldTickCoordinator.THREADS >= 3);
        for (int round = 0; round < 200; ++round) {
            final CyclicBarrier barrier = new CyclicBarrier(3);
            final int[] unloaded = new int[1];
            WorldTickCoordinator.tickWorlds(this.levels.subList(0, 3), level -> {
                final int index = this.levels.indexOf(level);
                await(barrier);
                WorldTickCoordinator.runSerial(() -> {
                    WorldTickCoordinator.enterExclusive();
                    WorldTickCoordinator.awaitTickEnd(this.levels.get((index + 1) % 3));
                    ++unloaded[0];
                });
            });
            assertEquals(3, unloaded[0]);
        }
    }

    @Test
    void isolatedCodeRunsAloneAndOnlyForItsDuration() {
        final AtomicInteger running = new AtomicInteger();
        final int[] plain = new int[1];
        WorldTickCoordinator.tickWorlds(this.levels, level -> {
            for (int i = 0; i < 2000; ++i) {
                running.incrementAndGet();
                Thread.onSpinWait();
                running.decrementAndGet();
                WorldTickCoordinator.runIsolated(() -> {
                    assertEquals(0, running.get());
                    WorldTickCoordinator.runIsolated(() -> ++plain[0]);
                });
            }
        });
        assertEquals(5 * 2000, plain[0]);
        // the others go on as soon as it returns, without waiting for the end of this world
        final AtomicInteger stage = new AtomicInteger();
        WorldTickCoordinator.tickWorlds(this.levels.subList(0, 2), level -> {
            if (level == this.levels.get(0)) {
                while (stage.get() == 0) { // until the other one runs too
                    WorldTickCoordinator.safepoint();
                }
                WorldTickCoordinator.runIsolated(() -> ++plain[0]);
                stage.set(2);
                while (stage.get() != 3) { // still inside of this world's tick
                    Thread.onSpinWait();
                }
            } else {
                stage.set(1);
                while (stage.get() != 2) {
                    WorldTickCoordinator.safepoint();
                }
                stage.set(3);
            }
        });
    }

    @Test
    void chunksOfOtherWorldsAreGuardedAtTheLowestLevel() {
        final int[] plain = new int[1];
        WorldTickCoordinator.tickWorlds(this.levels, level -> {
            WorldTickCoordinator.ensureChunkAccess(level, 0, 0); // its own
            WorldTickCoordinator.ensureChunkAccess(this.levels.get((this.levels.indexOf(level) + 1) % 5), 0, 0);
            for (int i = 0; i < 1000; ++i) {
                ++plain[0];
                WorldTickCoordinator.safepoint(); // must not let another world in
            }
        });
        assertEquals(5 * 1000, plain[0]);
    }

    @Test
    void finishedWorldsCanBeCollected() throws Exception {
        List<ServerLevel> worlds = new ArrayList<>();
        final MinecraftServer server = this.levels.getFirst().getServer();
        final List<java.lang.ref.WeakReference<Object>> references = new ArrayList<>();
        for (int i = 0; i < 4; ++i) {
            final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
            final ResourceKey<Level> key = this.levels.get(i).dimension();
            final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
            when(level.getServer()).thenReturn(server);
            when(level.dimension()).thenReturn(key);
            when(level.getChunkSource()).thenReturn(chunks);
            worlds.add(level);
            references.add(new java.lang.ref.WeakReference<>(level));
        }
        final List<ServerLevel> ticked = worlds;
        doAnswer(call -> {
            for (final ServerLevel level : ticked) {
                if (level.dimension() == call.getArgument(0)) {
                    return level;
                }
            }
            return null;
        }).when(server).getLevel(any());
        WorldTickCoordinator.tickWorlds(worlds, level -> {
            WorldTickCoordinator.enterExclusive();
            WorldTickContext.get().sourceBlockOverride = net.minecraft.core.BlockPos.ZERO;
        });
        assertNull(WorldTickContext.get().sourceBlockOverride);
        worlds.clear();
        worlds = null;
        reset(server);
        for (int i = 0; i < 100 && references.stream().anyMatch(reference -> reference.get() != null); ++i) {
            System.gc();
            Thread.sleep(20L);
        }
        assertTrue(references.stream().allMatch(reference -> reference.get() == null), "a ticked world is still referenced");
    }

    @Test
    void failureIsRethrownAfterAllWorldsFinished() {
        final AtomicInteger ticked = new AtomicInteger();
        final IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> WorldTickCoordinator.tickWorlds(this.levels, level -> {
            ticked.incrementAndGet();
            if (level == this.levels.get(1)) {
                WorldTickCoordinator.enterExclusive();
                throw new IllegalStateException("expected");
            }
        }));
        assertEquals("expected", thrown.getMessage());
        assertEquals(5, ticked.get());
        // the exclusive section must not leak into the next phase
        ticked.set(0);
        WorldTickCoordinator.tickWorlds(this.levels, level -> ticked.incrementAndGet());
        assertEquals(5, ticked.get());
    }

    @Test
    void randomisedStress() {
        final Map<ServerLevel, AtomicBoolean> working = new ConcurrentHashMap<>();
        this.levels.forEach(level -> working.put(level, new AtomicBoolean()));
        final AtomicInteger inPlugin = new AtomicInteger();
        final int[] unguarded = new int[1]; // lost updates would show up here
        final AtomicInteger expected = new AtomicInteger();
        for (int tick = 0; tick < 3000; ++tick) {
            WorldTickCoordinator.tickWorlds(this.levels, level -> {
                final ThreadLocalRandom random = ThreadLocalRandom.current();
                for (int i = 0; i < 20; ++i) {
                    working.get(level).set(true);
                    if (random.nextInt(8) == 0) {
                        Thread.yield();
                    }
                    working.get(level).set(false);
                    WorldTickCoordinator.safepoint();
                    final int roll = random.nextInt(200);
                    if (roll < 20) {
                        WorldTickCoordinator.runSerial(() -> {
                            assertEquals(1, inPlugin.incrementAndGet());
                            WorldTickCoordinator.runSerial(() -> unguarded[0]++); // nested event
                            expected.incrementAndGet();
                            if (roll == 0) {
                                final ServerLevel other = this.levels.get(random.nextInt(this.levels.size()));
                                WorldTickCoordinator.ensureAccess(other);
                                if (other != level) {
                                    working.forEach((key, busy) -> assertFalse(busy.get(), "world ran during exclusive access"));
                                }
                            }
                            assertEquals(0, inPlugin.decrementAndGet());
                        });
                    }
                }
            });
        }
        assertEquals(expected.get(), unguarded[0]);
        assertTrue(WorldTickCoordinator.getExclusiveSections() > 0);
    }

    private static void await(final CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (final Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static final class LockSupportSleep {
        static void millis(final long millis) {
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(millis));
        }
    }
}
