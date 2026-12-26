package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Feature: wires get the strength they always got, and hoppers find the same comparators, with fewer blocks looked at. */
@AllFeatures
class WireStrengthsTest {

    private static final RedstoneWireBlock WIRE = (RedstoneWireBlock) Blocks.REDSTONE_WIRE;
    private static final int Y = 64;
    private final Map<BlockPos, BlockState> blocks = new HashMap<>();
    private final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());

    WireStrengthsTest() {
        final LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly()); // the one at 0, 0, everything else is read from the world
        when(chunk.getBlockStateFinal(anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            final int x = call.getArgument(0);
            final int z = call.getArgument(2);
            assertTrue(x >> 4 == 0 && z >> 4 == 0, "read outside of the chunk");
            return this.at(new BlockPos(x, call.getArgument(1), z));
        });
        when(this.level.getChunk(0, 0)).thenReturn(chunk);
        when(this.level.getChunkIfLoaded(0, 0)).thenReturn(chunk);
        when(this.level.hasChunkAt(any(BlockPos.class))).thenReturn(true);
        when(this.level.isInValidBounds(any())).thenReturn(true);
        when(this.level.isInsideBuildHeight(anyInt())).thenReturn(true);
        when(this.level.getBlockState(any())).thenAnswer(call -> this.at(call.getArgument(0)));
    }

    private BlockState at(final BlockPos pos) {
        return this.blocks.getOrDefault(pos.immutable(), Blocks.AIR.defaultBlockState());
    }

    private static BlockState randomState(final Random random) {
        final Block[] kinds = {Blocks.AIR, Blocks.STONE, Blocks.STONE, Blocks.REDSTONE_WIRE, Blocks.REDSTONE_WIRE, Blocks.REDSTONE_WIRE, Blocks.GLASS, Blocks.REDSTONE_BLOCK,
            Blocks.REPEATER, Blocks.REDSTONE_TORCH, Blocks.REDSTONE_WALL_TORCH, Blocks.LEVER, Blocks.OBSERVER, Blocks.STONE_BUTTON, Blocks.COMPARATOR, Blocks.PISTON, Blocks.HOPPER, Blocks.STONE_SLAB};
        final Block block = kinds[random.nextInt(random.nextInt(3) == 0 ? kinds.length : 7)];
        final List<BlockState> states = block.getStateDefinition().getPossibleStates();
        return states.get(random.nextInt(states.size()));
    }

    /** Fills the space around a random wire near the border of the chunk or inside of it. */
    private BlockPos randomCircuit(final Random random) {
        this.blocks.clear();
        final BlockPos wire = new BlockPos(random.nextInt(16), Y, random.nextInt(16));
        for (final BlockPos pos : BlockPos.betweenClosed(wire.offset(-3, -3, -3), wire.offset(3, 3, 3))) {
            this.blocks.put(pos.immutable(), randomState(random));
        }
        this.blocks.put(wire, WIRE.defaultBlockState());
        return wire;
    }

    /** The calculation of Paper. */
    private int reference(final BlockPos pos) {
        final WorldTickContext context = WorldTickContext.get();
        int best = 0;
        context.wireShouldSignal = false;
        for (final Direction direction : Direction.values()) {
            final BlockPos next = pos.relative(direction);
            final BlockState state = this.at(next);
            int signal = state.getSignal(this.level, next, direction);
            if (state.isRedstoneConductor(this.level, next)) {
                for (final Direction from : Direction.values()) {
                    signal = Math.max(signal, this.at(next.relative(from)).getDirectSignal(this.level, next.relative(from), from));
                }
            }
            best = Math.max(best, signal);
        }
        context.wireShouldSignal = true;
        if (best == 15) {
            return best;
        }
        int power = 0;
        for (final Direction direction : Direction.Plane.HORIZONTAL) {
            final BlockPos next = pos.relative(direction);
            final BlockState state = this.at(next);
            power = Math.max(power, power(state));
            if (state.isRedstoneConductor(this.level, next) && !this.at(pos.above()).isRedstoneConductor(this.level, pos.above())) {
                power = Math.max(power, power(this.at(next.above())));
            } else if (!state.isRedstoneConductor(this.level, next)) {
                power = Math.max(power, power(this.at(next.below())));
            }
        }
        return Math.max(best, Math.max(0, power - 1));
    }

    private static int power(final BlockState state) {
        return state.is(WIRE) ? state.getValue(RedstoneWireBlock.POWER) : 0;
    }

    @Test
    void calculatesTheSameStrength() {
        final int[] found = new int[16];
        for (int seed = 0; seed < 6000; ++seed) {
            final BlockPos wire = this.randomCircuit(new Random(seed));
            final int expected = this.reference(wire);
            assertEquals(expected, WireStrengths.get(this.level, wire, WIRE), "seed " + seed);
            assertTrue(WorldTickContext.get().wireShouldSignal);
            ++found[expected];
        }
        for (int strength = 0; strength < 16; ++strength) {
            assertTrue(found[strength] > 5, "strength " + strength + " only found " + found[strength] + " times");
        }
    }

    @Test
    void remembersOnlyWhatCannotHaveChanged() {
        final WireStrengths strengths = WorldTickContext.get().wireStrengths;
        final BlockPos wire = new BlockPos(8, Y, 8);
        final BlockState on = Blocks.REDSTONE_BLOCK.defaultBlockState();
        this.blocks.put(wire, WIRE.defaultBlockState());

        // not within a chain of updates
        assertEquals(0, WireStrengths.get(this.level, wire, WIRE));
        this.blocks.put(wire.east(), on);
        assertEquals(15, WireStrengths.get(this.level, wire, WIRE));

        strengths.enterChain();
        try {
            assertEquals(15, WireStrengths.get(this.level, wire, WIRE));
            this.blocks.remove(wire.east()); // not told about it, so this shows that it is remembered
            assertEquals(15, WireStrengths.get(this.level, wire, WIRE));
            assertEquals(0, WireStrengths.get(this.level, wire.above(5), WIRE), "another position");
            strengths.forget(); // what every change of a block does
            assertEquals(0, WireStrengths.get(this.level, wire, WIRE));

            // plugin code can change blocks in any way
            this.blocks.put(wire.east(), on);
            final int suspended = strengths.suspend();
            assertEquals(15, WireStrengths.get(this.level, wire, WIRE));
            this.blocks.remove(wire.east());
            assertEquals(0, WireStrengths.get(this.level, wire, WIRE));
            this.blocks.put(wire.east(), on);
            strengths.resume(suspended);
            assertEquals(15, WireStrengths.get(this.level, wire, WIRE));

            // a chain in another world in between
            strengths.enterChain();
            this.blocks.remove(wire.east());
            assertEquals(0, WireStrengths.get(this.level, wire, WIRE));
            this.blocks.put(wire.east(), on);
            strengths.exitChain();
            assertEquals(15, WireStrengths.get(this.level, wire, WIRE));
        } finally {
            strengths.exitChain();
        }
        this.blocks.remove(wire.east());
        assertEquals(0, WireStrengths.get(this.level, wire, WIRE));
    }

    @Test
    void neverRemembersNextToBlockEntities() {
        final BlockPos wire = new BlockPos(8, Y, 8);
        // directly, and through a block
        for (final Block block : new Block[]{Blocks.COMPARATOR, Blocks.TRAPPED_CHEST, Blocks.SHULKER_BOX, Blocks.SCULK_SENSOR, Blocks.LECTERN}) {
            for (int distance = 1; distance <= 2; ++distance) {
                this.blocks.clear();
                this.blocks.put(wire, WIRE.defaultBlockState());
                this.blocks.put(wire.east(), Blocks.STONE.defaultBlockState());
                this.blocks.put(wire.east(distance), block.defaultBlockState());
                assertTrue(WireStrengths.calculate(this.level, wire, WIRE, WorldTickContext.get()) >= 16, block + " at " + distance);
            }
        }
        this.blocks.put(wire.east(), Blocks.STONE.defaultBlockState());
        this.blocks.put(wire.east(2), Blocks.REPEATER.defaultBlockState());
        assertTrue(WireStrengths.calculate(this.level, wire, WIRE, WorldTickContext.get()) < 16);
    }

    @Test
    void findsTheSameComparators() {
        final List<BlockPos> updated = new ArrayList<>();
        doCallRealMethod().when(this.level).updateNeighbourForOutputSignal(any(), any());
        doAnswer(call -> updated.add(((BlockPos) call.getArgument(1)).immutable())).when(this.level).neighborChanged(any(BlockState.class), any(), any(), any(), anyBoolean());
        final Block[] kinds = {Blocks.AIR, Blocks.STONE, Blocks.HOPPER, Blocks.COMPARATOR, Blocks.GLASS};
        int found = 0;
        for (int seed = 0; seed < 3000; ++seed) {
            final Random random = new Random(seed);
            final BlockPos hopper = new BlockPos(random.nextInt(16), Y, random.nextInt(16));
            this.blocks.clear();
            final List<BlockPos> expected = new ArrayList<>();
            for (final Direction direction : Direction.Plane.HORIZONTAL) {
                final BlockState next = kinds[random.nextInt(kinds.length)].defaultBlockState();
                final BlockState behind = kinds[random.nextInt(kinds.length)].defaultBlockState();
                this.blocks.put(hopper.relative(direction), next);
                this.blocks.put(hopper.relative(direction, 2), behind);
                if (next.is(Blocks.COMPARATOR)) {
                    expected.add(hopper.relative(direction));
                } else if (next.is(Blocks.STONE) && behind.is(Blocks.COMPARATOR)) {
                    expected.add(hopper.relative(direction, 2));
                }
            }
            updated.clear();
            this.level.updateNeighbourForOutputSignal(hopper, Blocks.HOPPER);
            assertEquals(expected, updated, "seed " + seed);
            found += expected.size();
        }
        assertTrue(found > 1000);
    }
}
