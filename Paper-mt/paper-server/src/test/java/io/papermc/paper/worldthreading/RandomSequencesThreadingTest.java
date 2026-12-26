package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomSequences;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: loot random sequences, which are saved and shared by all worlds, never skip or repeat values. */
@Normal
class RandomSequencesThreadingTest {

    @Test
    void parallelDrawsAreTheSequentialOnes() {
        final Identifier key = Identifier.withDefaultNamespace("test");
        final int threads = 4;
        final int draws = 20_000;
        final long[] expected = new long[threads * draws];
        final RandomSource reference = new RandomSequences().get(key, 42L);
        for (int i = 0; i < expected.length; ++i) {
            expected[i] = reference.nextLong();
        }

        final RandomSequences shared = new RandomSequences();
        final List<long[]> drawn = new ArrayList<>();
        for (int i = 0; i < threads; ++i) {
            drawn.add(new long[draws]);
        }
        Threads.run(threads, thread -> {
            final RandomSource random = shared.get(key, 42L);
            for (int i = 0; i < draws; ++i) {
                drawn.get(thread)[i] = random.nextLong();
            }
        });
        final long[] actual = drawn.stream().flatMapToLong(Arrays::stream).sorted().toArray();
        Arrays.sort(expected);
        assertArrayEquals(expected, actual);
    }
}
