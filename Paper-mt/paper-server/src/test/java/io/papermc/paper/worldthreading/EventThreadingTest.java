package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.PaperTestPlugin;
import io.papermc.paper.plugin.TestEvent;
import io.papermc.paper.plugin.manager.PaperPluginManagerImpl;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Server;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: unmodified plugins never have two of their event handlers running at once. */
@Normal
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class EventThreadingTest {

    public static final class Handler implements Listener {
        final AtomicInteger inside = new AtomicInteger();
        final AtomicInteger overlapping = new AtomicInteger();
        int plainCounter; // like in a plugin which knows nothing about threads

        @EventHandler
        public void on(final TestEvent event) {
            if (this.inside.incrementAndGet() != 1) {
                this.overlapping.incrementAndGet();
            }
            final int read = this.plainCounter;
            Thread.yield();
            this.plainCounter = read + 1;
            this.inside.decrementAndGet();
        }
    }

    private final Handler handler = new Handler();

    @AfterEach
    void unregister() {
        HandlerList.unregisterAll(this.handler);
    }

    private PaperPluginManagerImpl manager() {
        final Server server = mock(Server.class, withSettings().stubOnly());
        when(server.isPrimaryThread()).thenAnswer(call -> TickThread.isTickThread()); // like CraftServer
        when(server.getLogger()).thenReturn(java.util.logging.Logger.getLogger("test"));
        final PaperPluginManagerImpl manager = new PaperPluginManagerImpl(server, null, null);
        manager.registerEvents(this.handler, new PaperTestPlugin("threading-test"));
        return manager;
    }

    static List<ServerLevel> levels(final int count) {
        final MinecraftServer server = mock(MinecraftServer.class, withSettings().stubOnly());
        final List<ServerLevel> levels = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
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
        return levels;
    }

    @Test
    void handlersOfParallelWorldsDoNotOverlap() {
        final PaperPluginManagerImpl manager = this.manager();
        final List<ServerLevel> levels = levels(4);
        Threads.run(1, thread -> WorldTickCoordinator.tickWorlds(levels, level -> {
            for (int i = 0; i < 2000; ++i) {
                manager.callEvent(new TestEvent(false));
            }
        }));
        assertEquals(0, this.handler.overlapping.get());
        assertEquals(4 * 2000, this.handler.plainCounter);
    }

    @Test
    void handlersOfParallelRegionsDoNotOverlap() {
        final PaperPluginManagerImpl manager = this.manager();
        final List<Integer> chunks = new ArrayList<>();
        for (int i = 0; i < 4 * 2000; ++i) {
            chunks.add(i % 4 * 100);
        }
        final ServerLevel level = levels(1).getFirst();
        Threads.run(1, thread -> assertTrue(WorldTickCoordinator.runRegions(level, TickRegion.split(chunks, x -> x, x -> 0), x -> manager.callEvent(new TestEvent(false)))));
        assertEquals(0, this.handler.overlapping.get());
        assertEquals(4 * 2000, this.handler.plainCounter);
    }

    /** Threads only wait for each other now and then, so entering a section with and without waiting is mixed. */
    @Test
    void nothingRunsDuringIsolatedCode() {
        final ServerLevel level = levels(1).getFirst();
        final List<Integer> chunks = new ArrayList<>();
        final int perRegion = 100_000;
        for (int i = 0; i < 4 * perRegion; ++i) {
            chunks.add(i % 4 * 100);
        }
        final AtomicInteger outside = new AtomicInteger(); // threads which are between two safepoints and in no section
        final AtomicInteger violations = new AtomicInteger();
        final int[] plain = new int[2];
        Threads.run(1, thread -> assertTrue(WorldTickCoordinator.runRegions(level, TickRegion.split(chunks, x -> x, x -> 0), x -> {
            final int random = java.util.concurrent.ThreadLocalRandom.current().nextInt(64);
            outside.incrementAndGet();
            for (int i = 0; i < random; ++i) {
                Thread.onSpinWait();
            }
            outside.decrementAndGet();
            final boolean serial = WorldTickCoordinator.enterSerial();
            ++plain[0];
            if (random % 2 == 0) {
                final boolean isolated = WorldTickCoordinator.enterIsolated();
                if (!serial || !isolated || outside.get() != 0) {
                    violations.incrementAndGet();
                }
                ++plain[1];
                if (WorldTickCoordinator.enterIsolated()) { // nested
                    violations.incrementAndGet();
                }
                if (outside.get() != 0) {
                    violations.incrementAndGet();
                }
                WorldTickCoordinator.exitScopedExclusive();
            }
            ++plain[0];
            WorldTickCoordinator.exitSerial();
            if (random == 1) {
                WorldTickCoordinator.enterExclusive(); // until this member was ticked
                if (outside.get() != 0) {
                    violations.incrementAndGet();
                }
            }
        })));
        assertEquals(0, violations.get());
        assertEquals(2 * 4 * perRegion, plain[0]);
        assertTrue(plain[1] > 0);
    }

    @Test
    void sectionsAreLeftWhenAHandlerThrows() {
        final ServerLevel level = levels(1).getFirst();
        final List<Integer> chunks = new ArrayList<>(List.of(0, 100, 200, 300));
        for (int round = 0; round < 500; ++round) {
            Threads.run(1, thread -> assertThrows(IllegalStateException.class, () -> WorldTickCoordinator.runRegions(level, TickRegion.split(chunks, x -> x, x -> 0), x ->
                WorldTickCoordinator.runSerial(() -> WorldTickCoordinator.runIsolated(() -> {
                    throw new IllegalStateException("test");
                })))));
        }
        final int[] count = new int[1];
        Threads.run(1, thread -> WorldTickCoordinator.runRegions(level, TickRegion.split(chunks, x -> x, x -> 0), x -> WorldTickCoordinator.runSerial(() -> ++count[0])));
        assertEquals(4, count[0]);
    }
}
