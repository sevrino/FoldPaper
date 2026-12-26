package io.papermc.paper.worldthreading;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import org.bukkit.TreeType;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: state which used to be static belongs to the thread, so parallel worlds do not see each other's. */
@Normal
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WorldTickContextTest {

    @Test
    void everyThreadHasItsOwnState() {
        final Set<WorldTickContext> contexts = ConcurrentHashMap.newKeySet();
        Threads.run(4, thread -> {
            final WorldTickContext context = WorldTickContext.get();
            contexts.add(context);
            final TreeType type = TreeType.values()[thread];
            for (int i = 0; i < 10_000; ++i) {
                assertSame(context, WorldTickContext.get());
                context.treeType = type;
                context.skipHopperEvents = thread % 2 == 0;
                Thread.onSpinWait();
                assertSame(type, WorldTickContext.get().treeType);
                assertEquals(thread % 2 == 0, WorldTickContext.get().skipHopperEvents);
            }
        });
        assertEquals(4, contexts.size());
        assertNull(WorldTickContext.get().treeType);
    }

    @Test
    void redstoneSignalsByDefault() {
        assertTrue(new WorldTickContext().wireShouldSignal);
    }

    @Test
    void regionsDoNotShareTheRandomOfTheWorld() {
        assertTrue(WorldTickCoordinator.REGIONS);
        final RandomSource worldRandom = RandomSource.create();
        assertSame(worldRandom, WorldTickContext.random(worldRandom));
        final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
        when(level.getChunkSource()).thenReturn(chunks);
        final Set<RandomSource> randoms = ConcurrentHashMap.newKeySet();
        final CyclicBarrier both = new CyclicBarrier(2);
        assertTrue(WorldTickCoordinator.runRegions(level, TickRegion.split(List.of(0, 100), x -> x, x -> 0), x -> {
            try {
                both.await();
            } catch (final Exception ex) {
                throw new RuntimeException(ex);
            }
            randoms.add(WorldTickContext.random(worldRandom));
        }));
        assertEquals(2, randoms.size());
        assertFalse(randoms.contains(worldRandom));
        assertSame(worldRandom, WorldTickContext.random(worldRandom));
    }
}
