package io.papermc.paper.worldthreading;

import java.lang.reflect.Method;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: hoppers and containers count as empty or full exactly when all of their slots are. */
@AllFeatures
class HopperFullnessTest {

    @Test
    void sameAsLookingAtEverySlot() throws ReflectiveOperationException {
        final Method state = HopperBlockEntity.class.getDeclaredMethod("getFullState", HopperBlockEntity.class);
        final Method full = HopperBlockEntity.class.getDeclaredMethod("isFullContainer", Container.class, Direction.class);
        state.setAccessible(true);
        full.setAccessible(true);
        final Item[] items = {Items.STONE, Items.ENDER_PEARL, Items.DIAMOND_SWORD};
        final int[] found = new int[3];
        for (int seed = 0; seed < 5000; ++seed) {
            final Random random = new Random(seed);
            final HopperBlockEntity hopper = new HopperBlockEntity(BlockPos.ZERO, Blocks.HOPPER.defaultBlockState());
            final int filled = random.nextInt(4); // out of 3, how likely a slot has items and how likely those are as many as fit
            boolean isEmpty = true;
            boolean isFull = true;
            for (int slot = 0; slot < hopper.getContainerSize(); ++slot) {
                final ItemStack stack = random.nextInt(3) < filled ? new ItemStack(items[random.nextInt(items.length)]) : ItemStack.EMPTY;
                if (!stack.isEmpty()) {
                    stack.setCount(random.nextInt(6) < 2 * filled ? stack.getMaxStackSize() : 1 + random.nextInt(stack.getMaxStackSize()));
                }
                hopper.getContents().set(slot, stack);
                isEmpty &= stack.isEmpty();
                isFull &= !stack.isEmpty() && stack.getCount() == stack.getMaxStackSize();
            }
            final int expected = isEmpty ? 0 : isFull ? 2 : 1;
            assertEquals(expected, state.invoke(null, hopper), "seed " + seed);
            assertEquals(isFull, full.invoke(null, hopper, Direction.DOWN), "seed " + seed);
            ++found[expected];
        }
        assertTrue(found[0] > 300 && found[1] > 300 && found[2] > 300);
        assertEquals(false, full.invoke(null, new SimpleContainer(1), Direction.DOWN));
        assertEquals(true, full.invoke(null, new SimpleContainer(0), Direction.DOWN));
    }
}
