package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.MissingPaletteEntryException;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Feature: other threads, such as the ones which calculate light, can read a section while blocks which it did not have before are set.
 * On processors which reorder memory accesses, such as ARM, they saw the id of a block before the palette knew it.
 */
@AllFeatures
class PaletteReadTest {

    private static final long NANOS = Long.getLong("paper.test.palette-millis", 2000L) * 1_000_000L;

    @Test
    void readsWhileNewBlocksAreSet() throws InterruptedException {
        final List<BlockState> states = new ArrayList<>();
        for (int id = 1; states.size() < 200; ++id) { // goes through all kinds of palettes which have entries
            states.add(Block.BLOCK_STATE_REGISTRY.byId(id));
        }
        final BlockState air = Blocks.AIR.defaultBlockState();
        final Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        final AtomicReference<PalettedContainer<BlockState>> current = new AtomicReference<>(new PalettedContainer<>(air, strategy, null));
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final long[] reads = new long[3];
        final List<Thread> readers = new ArrayList<>();
        for (int reader = 0; reader < reads.length; ++reader) {
            final int number = reader;
            readers.add(Thread.ofPlatform().daemon().start(() -> {
                try {
                    PalettedContainer<BlockState> section;
                    while ((section = current.get()) != null) {
                        for (int i = states.size() - 1; i >= 0; --i) {
                            final BlockState state = section.get(i);
                            if (state != air && state != states.get(i)) {
                                throw new AssertionError("read " + state + " instead of " + states.get(i));
                            }
                        }
                        reads[number] += states.size();
                    }
                } catch (final Throwable thrown) {
                    failure.compareAndSet(null, thrown);
                }
            }));
        }
        final long end = System.nanoTime() + NANOS;
        int sections = 0;
        while (failure.get() == null && System.nanoTime() < end) {
            final PalettedContainer<BlockState> section = new PalettedContainer<>(air, strategy, null);
            current.set(section);
            for (int i = 0; i < states.size(); ++i) {
                section.getAndSet(i & 15, 0, i >> 4, states.get(i));
            }
            ++sections;
        }
        current.set(null);
        for (final Thread reader : readers) {
            reader.join();
        }
        if (failure.get() != null) {
            throw new AssertionError("after " + sections + " sections", failure.get());
        }
        for (final long count : reads) {
            assertTrue(count > 100_000L, "a reader only read " + count + " blocks");
        }
    }

    @Test
    void anUnknownIdIsStillAnError() {
        final var linear = net.minecraft.world.level.chunk.LinearPalette.create(4, List.of(Blocks.STONE));
        final var map = ca.spottedleaf.moonrise.patches.fast_palette.FastHashMapPalette.create(5, List.of(Blocks.STONE));
        for (final var palette : List.of(linear, map)) {
            assertSame(Blocks.STONE, palette.valueFor(0));
            for (final int id : new int[]{-1, 1, 15, 1000}) {
                assertThrows(MissingPaletteEntryException.class, () -> palette.valueFor(id));
            }
        }
    }
}
