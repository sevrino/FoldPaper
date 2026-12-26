package io.papermc.paper.worldthreading;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.SignalGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

/**
 * Whether a piston is powered. Asks the same blocks as {@link SignalGetter#hasSignal} would, but only looks up the
 * chunk of the piston once, creates no positions for air, and stops at the first signal of any strength.
 */
public final class PistonSignals {

    private static final Direction[] DIRECTIONS = Direction.values();

    private PistonSignals() {}

    /**
     * @param chunk the one {@code pos} is in, or null to read everything from {@code level}
     */
    public static boolean isPowered(final SignalGetter level, final @Nullable LevelChunk chunk, final BlockPos pos, final Direction pushDirection) {
        final int x = pos.getX();
        final int y = pos.getY();
        final int z = pos.getZ();
        for (final Direction direction : DIRECTIONS) {
            if (direction != pushDirection && hasSignal(level, chunk, x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ(), direction)) {
                return true;
            }
        }
        if (hasSignal(level, chunk, x, y, z, Direction.DOWN)) {
            return true;
        }
        for (final Direction direction : DIRECTIONS) {
            if (direction != Direction.DOWN && hasSignal(level, chunk, x + direction.getStepX(), y + 1 + direction.getStepY(), z + direction.getStepZ(), direction)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSignal(final SignalGetter level, final @Nullable LevelChunk chunk, final int x, final int y, final int z, final Direction direction) {
        final BlockPos pos;
        final BlockState state;
        if (chunk != null && x >> 4 == chunk.locX && z >> 4 == chunk.locZ) {
            state = chunk.getBlockStateFinal(x, y, z);
            if (state.getBlock() == Blocks.AIR) {
                return false;
            }
            pos = new BlockPos(x, y, z);
        } else {
            pos = new BlockPos(x, y, z);
            state = level.getBlockState(pos);
        }
        if (state.getSignal(level, pos, direction) > 0) {
            return true;
        }
        if (!state.isRedstoneConductor(level, pos)) {
            return false;
        }
        for (final Direction from : DIRECTIONS) {
            final int fromX = x + from.getStepX();
            final int fromY = y + from.getStepY();
            final int fromZ = z + from.getStepZ();
            final BlockPos fromPos;
            final BlockState fromState;
            if (chunk != null && fromX >> 4 == chunk.locX && fromZ >> 4 == chunk.locZ) {
                fromState = chunk.getBlockStateFinal(fromX, fromY, fromZ);
                if (fromState.getBlock() == Blocks.AIR) {
                    continue;
                }
                fromPos = new BlockPos(fromX, fromY, fromZ);
            } else {
                fromPos = new BlockPos(fromX, fromY, fromZ);
                fromState = level.getBlockState(fromPos);
            }
            if (fromState.getDirectSignal(level, fromPos, from) > 0) {
                return true;
            }
        }
        return false;
    }
}
