package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntry;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: worlds which use the same loot table with different luck at the same time get their own weights. */
@AllFeatures
class LootWeightThreadingTest {

    @Test
    void weightsBelongToTheirLuck() throws Exception {
        final List<LootPoolEntry> entries = new ArrayList<>();
        LootItem.lootTableItem(Items.STONE).setWeight(10).setQuality(5).build().expand(null, entries::add);
        final LootPoolEntry entry = entries.getFirst();
        final ExecutorService threads = Executors.newFixedThreadPool(4);
        try {
            final List<Future<Integer>> wrong = new ArrayList<>();
            for (int thread = 0; thread < 4; ++thread) {
                final int luck = thread % 2;
                wrong.add(threads.submit((Callable<Integer>) () -> {
                    int count = 0;
                    for (int i = 0; i < 2_000_000; ++i) {
                        count += entry.getWeight(luck) == 10 + 5 * luck ? 0 : 1;
                    }
                    return count;
                }));
            }
            for (final Future<Integer> count : wrong) {
                assertEquals(0, count.get());
            }
        } finally {
            threads.shutdownNow();
        }
    }
}
