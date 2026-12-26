package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: computations of one world are shared by several threads, including an otherwise idle main thread. */
@Normal
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ReadOnlyWorkTest {

    private static void await(final CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (final Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    @Test
    void everyIndexIsComputedOnceBeforeReturning() {
        for (int round = 0; round < 500; ++round) {
            final AtomicIntegerArray computed = new AtomicIntegerArray(200);
            WorldTickCoordinator.runReadOnly(200, new AtomicInteger(), computed::incrementAndGet);
            for (int i = 0; i < 200; ++i) {
                assertEquals(1, computed.get(i));
            }
        }
    }

    @Test
    void everythingIsSharedOnce() {
        for (final int count : new int[]{0, 1, 63, 64, 65, 1000, 5000}) {
            for (final int size : new int[]{1, 8, 64}) {
                final int[] done = new int[count]; // each belongs to one thread, and is visible after returning
                WorldTickCoordinator.share(count, size, i -> ++done[i]);
                for (final int times : done) {
                    assertEquals(1, times);
                }
            }
        }
    }

    @Test
    void runsInParallel() {
        final CyclicBarrier barrier = new CyclicBarrier(2);
        WorldTickCoordinator.runReadOnly(2, new AtomicInteger(), index -> await(barrier));
    }

    @Test
    void failureIsRethrownAfterTheRestWasComputed() {
        final AtomicInteger computed = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> WorldTickCoordinator.runReadOnly(50, new AtomicInteger(), index -> {
            if (index == 7) {
                throw new IllegalStateException();
            }
            computed.incrementAndGet();
        }));
        assertEquals(49, computed.get());
    }

    @Test
    void allThreadsHelpTheLastWorld() {
        final MinecraftServer server = mock(MinecraftServer.class, withSettings().stubOnly());
        final List<ServerLevel> levels = new ArrayList<>();
        for (int i = 0; i < 2; ++i) {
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
        final int threads = WorldTickCoordinator.THREADS;
        final List<Integer> chunks = new ArrayList<>();
        for (int i = 0; i < threads; ++i) {
            chunks.add(i * 100);
        }
        for (int round = 0; round < 50; ++round) {
            // only passes if the thread which is done with the other world, usually the main thread, takes a region too
            final CyclicBarrier all = new CyclicBarrier(threads);
            WorldTickCoordinator.tickWorlds(levels, level -> {
                if (level == levels.get(1)) {
                    assertTrue(WorldTickCoordinator.runRegions(level, TickRegion.split(chunks, x -> x, x -> 0), x -> await(all)));
                }
            });
        }
    }
}
