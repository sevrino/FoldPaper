package io.papermc.paper.worldthreading;

import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: regions share the path type cache of their world without mixing up positions. */
@AllFeatures
class PathTypeCacheTest {

    private static BlockState stateAt(final BlockPos pos) {
        return (pos.getX() & 1) == 0 ? Blocks.LAVA.defaultBlockState() : Blocks.AIR.defaultBlockState();
    }

    private static BlockGetter level(final java.util.function.Function<BlockPos, BlockState> states) {
        final BlockGetter level = mock(BlockGetter.class, withSettings().stubOnly());
        when(level.getBlockStateIfLoaded(any())).thenAnswer(call -> states.apply(call.getArgument(0)));
        when(level.getBlockState(any())).thenAnswer(call -> states.apply(call.getArgument(0)));
        when(level.getFluidState(any())).thenAnswer(call -> states.apply(call.getArgument(0)).getFluidState());
        return level;
    }

    @Test
    void neverReturnsTheTypeOfAnotherPosition() {
        final BlockGetter level = level(PathTypeCacheTest::stateAt);
        final PathTypeCache cache = new PathTypeCache();
        Threads.run(4, thread -> {
            final Random random = new Random(thread);
            for (int i = 0; i < 100_000; ++i) { // far more positions than entries, so they are replaced all the time
                final BlockPos pos = new BlockPos(random.nextInt(200), random.nextInt(4), random.nextInt(200));
                assertEquals((pos.getX() & 1) == 0 ? PathType.LAVA : PathType.OPEN, cache.getOrCompute(level, pos));
                if ((i & 15) == 0) {
                    cache.invalidate(pos);
                }
            }
        });
    }

    @Test
    void changedBlockIsSeenAfterInvalidation() {
        final AtomicReference<BlockState> state = new AtomicReference<>(Blocks.LAVA.defaultBlockState());
        final BlockGetter level = level(pos -> state.get());
        final PathTypeCache cache = new PathTypeCache();
        assertEquals(PathType.LAVA, cache.getOrCompute(level, BlockPos.ZERO));
        state.set(Blocks.AIR.defaultBlockState());
        assertEquals(PathType.LAVA, cache.getOrCompute(level, BlockPos.ZERO)); // cached
        cache.invalidate(BlockPos.ZERO);
        assertEquals(PathType.OPEN, cache.getOrCompute(level, BlockPos.ZERO));
    }
}
