package io.papermc.paper.worldthreading;

import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: crops only look at the blocks around if it can make a difference, and grow exactly when they did before. */
@AllFeatures
class CropGrowthTest {

    /** Gives access to protected methods. */
    private static final class Crop extends CropBlock {
        private Crop() {
            super(null);
        }

        static float speed(final BlockGetter level) {
            return getGrowthSpeed(Blocks.WHEAT, level, POS);
        }

        static boolean may(final float roll, final int modifier) {
            return mayGrow(roll, modifier);
        }
    }

    private static final BlockPos POS = new BlockPos(5, 64, -7);

    private static float speed(final java.util.function.Function<BlockPos, BlockState> blocks) {
        final BlockGetter level = mock(BlockGetter.class, withSettings().stubOnly());
        when(level.getBlockState(any())).thenAnswer(call -> blocks.apply(call.getArgument(0)));
        return Crop.speed(level);
    }

    @Test
    void noFieldIsFasterThanAssumed() {
        final BlockState wet = Blocks.FARMLAND.defaultBlockState().setValue(FarmlandBlock.MOISTURE, 7);
        final BlockState air = Blocks.AIR.defaultBlockState();
        assertEquals(10.0F, speed(pos -> pos.getY() == POS.getY() - 1 ? wet : air));
        final BlockState[] below = {wet, Blocks.FARMLAND.defaultBlockState(), Blocks.DIRT.defaultBlockState(), air};
        for (int seed = 0; seed < 2_000; ++seed) {
            final Random random = new Random(seed);
            final float speed = speed(pos -> pos.getY() == POS.getY() - 1 ? below[random.nextInt(4)] : random.nextInt(3) == 0 ? Blocks.WHEAT.defaultBlockState() : air);
            assertTrue(speed >= 0.5F && speed <= 10.0F, "seed " + seed + ": " + speed);
        }
    }

    @Test
    void skippingNeverChangesWhetherACropGrows() {
        final Random random = new Random(1);
        int skipped = 0, grown = 0;
        for (final int modifier : new int[] {-5, 0, 1, 33, 50, 100, 101, 250, 300, 1000, 100_000}) {
            for (float speed = 0.5F; speed <= 10.0F; speed += 0.125F) {
                final double crop = modifier / (100.0F * (Math.floor((25.0F / speed) + 1)));
                final double pitcher = modifier / (100.0F * (Math.floor(25.0F / speed) + 1));
                for (int i = 0; i < 200; ++i) {
                    // also right at the limits
                    final float roll = i == 0 ? 0.0F : i < 6 ? Math.nextAfter((float)crop, (i - 3) * 10.0) : i < 11 ? Math.nextAfter((float)(modifier / 300.0), (i - 8) * 10.0) : random.nextFloat();
                    if (roll < 0.0F || roll >= 1.0F) {
                        continue; // never returned by nextFloat()
                    }
                    final boolean may = Crop.may(roll, modifier);
                    assertEquals(roll < crop, may && roll < crop, modifier + " " + speed + " " + roll);
                    assertEquals(roll < pitcher, may && roll < pitcher, modifier + " " + speed + " " + roll);
                    skipped += may ? 0 : 1;
                    grown += roll < crop ? 1 : 0;
                }
            }
        }
        assertTrue(skipped > 10_000 && grown > 10_000, skipped + " " + grown);
    }
}
