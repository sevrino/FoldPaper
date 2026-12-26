package io.papermc.paper.worldthreading;

import com.mojang.logging.LogUtils;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Calculates how strong a redstone wire has to be. A wire which changes updates its neighbours 42 times, and each update
 * makes the wires among them ask for this again, mostly without anything having changed since the last time.
 *
 * <p>So the results are remembered by the thread, but only within one chain of neighbour updates, and only until
 * <ul>
 *   <li>the thread changes any block, see {@link #forget()},</li>
 *   <li>a plugin listened to an event, as it can also change blocks behind the back of the server, or</li>
 *   <li>the thread waited for others, which can change its blocks while it does.</li>
 * </ul>
 * Results which do not only depend on block states are never remembered, for example next to a comparator.
 */
public final class WireStrengths {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Calculates remembered results again and compares them, to look for mistakes. */
    private static final boolean VERIFY = Boolean.getBoolean("paper.redstone.verify");
    private static final AtomicLong VERIFIED = new AtomicLong();
    private static final AtomicLong MISMATCHES = new AtomicLong();
    private static final int SIZE = 256;
    private static final int NOT_REMEMBERED = 16; // added to the strength
    private static final Direction[] DIRECTIONS = Direction.values(); // down, up, and the horizontal ones
    private static final int UP = Direction.UP.ordinal();

    private final long[] positions = new long[SIZE];
    private final long[] times = new long[SIZE]; // the value of time when it was calculated
    private final byte[] strengths = new byte[SIZE];
    private long time = 1L;
    private int chains; // nested ones are of other worlds

    public void enterChain() {
        ++this.chains;
        ++this.time;
    }

    public void exitChain() {
        --this.chains;
        ++this.time; // the positions of the outer chain are in another world
    }

    /** Must be called whenever a block which was looked at may have changed. */
    public void forget() {
        ++this.time;
    }

    /** Nothing is remembered while plugin code runs. Has to be followed by {@link #resume}. */
    public int suspend() {
        final int ret = this.chains;
        this.chains = 0;
        return ret;
    }

    public void resume(final int suspended) {
        this.chains = suspended;
        ++this.time;
    }

    private static int slot(final int x, final int y, final int z) {
        return (x & 15 | (z & 15) << 4) ^ (y * 85 & 255);
    }

    public static int get(final Level level, final BlockPos pos, final RedstoneWireBlock wire) {
        final WorldTickContext context = WorldTickContext.get();
        return context.wireStrengths.get(level, pos, wire, context);
    }

    private int get(final Level level, final BlockPos pos, final RedstoneWireBlock wire, final WorldTickContext context) {
        if (this.chains == 0 || level.isTreeGrowing()) { // which hides blocks from the world
            return calculate(level, pos, wire, context) & 15;
        }
        final long key = pos.asLong();
        final int slot = slot(pos.getX(), pos.getY(), pos.getZ());
        if (this.times[slot] == this.time && this.positions[slot] == key) {
            final int ret = this.strengths[slot];
            if (VERIFY) {
                verify(level, pos, ret, calculate(level, pos, wire, context) & 15);
            }
            return ret;
        }
        final long before = this.time;
        final int result = calculate(level, pos, wire, context);
        if (result < NOT_REMEMBERED && before == this.time) {
            this.positions[slot] = key;
            this.times[slot] = before;
            this.strengths[slot] = (byte)result;
        }
        return result & 15;
    }

    private static void verify(final Level level, final BlockPos pos, final int remembered, final int calculated) {
        final long verified = VERIFIED.incrementAndGet();
        if (verified % 100_000L == 0L) {
            LOGGER.info("Verified {} remembered wire strengths, {} were wrong", verified, MISMATCHES.get());
        }
        if (remembered != calculated && MISMATCHES.incrementAndGet() <= 20L) {
            LOGGER.error("Wire at {} in {} has a strength of {}, but {} was remembered", pos, level, calculated, remembered, new Throwable());
        }
    }

    /**
     * The larger one of the signal of blocks and the one of other wires. Every block is only read once, and
     * directly from the chunk of the wire where possible.
     *
     * @return the strength, plus {@link #NOT_REMEMBERED} if it can change without a block changing
     */
    static int calculate(final Level level, final BlockPos pos, final RedstoneWireBlock wire, final WorldTickContext context) {
        final int x = pos.getX();
        final int y = pos.getY();
        final int z = pos.getZ();
        final LevelChunk chunk = level.isInValidBounds(pos) && !level.isTreeGrowing() ? level.getChunk(x >> 4, z >> 4) : null;
        final BlockState[] states = new BlockState[DIRECTIONS.length];
        int conductors = 0; // a bit for each direction
        int flags = 0;
        int best = 0;

        context.wireShouldSignal = false;
        try {
            for (int i = 0; i < DIRECTIONS.length; ++i) {
                final Direction direction = DIRECTIONS[i];
                final int nextX = x + direction.getStepX();
                final int nextY = y + direction.getStepY();
                final int nextZ = z + direction.getStepZ();
                final BlockState state = state(level, chunk, nextX, nextY, nextZ);
                states[i] = state;
                final Block block = state.getBlock();
                if (block == Blocks.AIR || block == wire) {
                    continue; // give no signal here, and do not conduct any
                }
                flags |= flags(state);
                final BlockPos next = new BlockPos(nextX, nextY, nextZ);
                int signal = state.getSignal(level, next, direction);
                if (state.isRedstoneConductor(level, next)) {
                    conductors |= 1 << i;
                    // the strongest signal into that block
                    for (int j = 0, direct = 0; j < DIRECTIONS.length && direct < 15; ++j) {
                        final Direction from = DIRECTIONS[j];
                        final int fromX = nextX + from.getStepX();
                        final int fromY = nextY + from.getStepY();
                        final int fromZ = nextZ + from.getStepZ();
                        final BlockState source = state(level, chunk, fromX, fromY, fromZ);
                        final Block sourceBlock = source.getBlock();
                        if (sourceBlock == Blocks.AIR || sourceBlock == wire) {
                            continue;
                        }
                        flags |= flags(source);
                        direct = Math.max(direct, source.getDirectSignal(level, new BlockPos(fromX, fromY, fromZ), from));
                        signal = Math.max(signal, direct);
                    }
                }
                if (signal >= 15) {
                    return 15 | flags;
                }
                best = Math.max(best, signal);
            }
        } finally {
            context.wireShouldSignal = true;
        }

        int power = 0;
        for (int i = UP + 1; i < DIRECTIONS.length; ++i) {
            power = Math.max(power, power(states[i], wire));
            final boolean conductor = (conductors & 1 << i) != 0;
            if (!conductor || (conductors & 1 << UP) == 0) { // up a block, unless there is one above the wire, or down
                final Direction direction = DIRECTIONS[i];
                power = Math.max(power, power(state(level, chunk, x + direction.getStepX(), conductor ? y + 1 : y - 1, z + direction.getStepZ()), wire));
            }
        }
        return Math.max(best, power - 1) | flags;
    }

    private static int power(final BlockState state, final Block wire) {
        return state.is(wire) ? state.getValue(RedstoneWireBlock.POWER) : 0;
    }

    /** What a block entity or the code of a plugin says can change at any time. */
    private static int flags(final BlockState state) {
        return state.hasBlockEntity() || state.isSignalSource() && PluginCode.isForeign(state.getBlock()) ? NOT_REMEMBERED : 0;
    }

    private static BlockState state(final Level level, final @Nullable LevelChunk chunk, final int x, final int y, final int z) {
        return chunk != null && x >> 4 == chunk.locX && z >> 4 == chunk.locZ && level.isInsideBuildHeight(y)
            ? chunk.getBlockStateFinal(x, y, z)
            : level.getBlockState(new BlockPos(x, y, z));
    }
}
