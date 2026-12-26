package io.papermc.paper.worldthreading;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: the search for the way down of water and lava finds the same with the blocks remembered in arrays. */
@AllFeatures
class FluidSearchTest {

    private static final int Y = 64;

    /** the parts of the search, which only fluids can reach */
    private record Search(FlowingFluid fluid, Object context) {
        private static final Class<?> CONTEXT = java.util.Arrays.stream(FlowingFluid.class.getDeclaredClasses()).filter(type -> type.getSimpleName().equals("SpreadContext")).findFirst().orElseThrow();

        static Search at(final FlowingFluid fluid, final BlockGetter level, final BlockPos origin) throws ReflectiveOperationException {
            final Constructor<?> constructor = CONTEXT.getDeclaredConstructor(FlowingFluid.class, BlockGetter.class, BlockPos.class);
            constructor.setAccessible(true);
            return new Search(fluid, constructor.newInstance(fluid, level, origin));
        }

        int slopeDistance(final LevelReader level, final BlockPos pos, final int pass, final Direction from, final BlockState state) throws ReflectiveOperationException {
            final Method method = FlowingFluid.class.getDeclaredMethod("getSlopeDistance", LevelReader.class, BlockPos.class, int.class, Direction.class, BlockState.class, CONTEXT);
            method.setAccessible(true);
            return (int) method.invoke(this.fluid, level, pos, pass, from, state, this.context);
        }

        private Object call(final String name, final BlockPos pos) throws ReflectiveOperationException {
            final Method method = CONTEXT.getDeclaredMethod(name, BlockPos.class);
            method.setAccessible(true);
            return method.invoke(this.context, pos);
        }

        boolean isHole(final BlockPos pos) throws ReflectiveOperationException {
            return (boolean) this.call("isHole", pos);
        }

        BlockState getBlockState(final BlockPos pos) throws ReflectiveOperationException {
            return (BlockState) this.call("getBlockState", pos);
        }

        BlockState getBlockStateIfLoaded(final BlockPos pos) throws ReflectiveOperationException {
            return (BlockState) this.call("getBlockStateIfLoaded", pos);
        }
    }

    private static LevelReader level(final Map<BlockPos, BlockState> blocks) {
        final LevelReader level = mock(LevelReader.class, withSettings().stubOnly());
        when(level.getBlockState(any())).thenAnswer(call -> blocks.getOrDefault(((BlockPos) call.getArgument(0)).immutable(), Blocks.STONE.defaultBlockState()));
        when(level.getBlockStateIfLoaded(any())).thenAnswer(call -> blocks.get(((BlockPos) call.getArgument(0)).immutable())); // everything else is not loaded
        final net.minecraft.world.attribute.EnvironmentAttributeReader attributes = mock(net.minecraft.world.attribute.EnvironmentAttributeReader.class, withSettings().stubOnly());
        when(attributes.getDimensionValue(any())).thenReturn(false); // lava is slow, so it only searches 2 blocks far
        when(level.environmentAttributes()).thenReturn(attributes);
        return level;
    }

    private static boolean open(final BlockState state) {
        return state != null && !state.is(Blocks.STONE);
    }

    /** the same search without remembering anything, for the few blocks used here */
    private static int reference(final Map<BlockPos, BlockState> blocks, final BlockPos pos, final int pass, final Direction from, final int max, final net.minecraft.world.level.block.Block source) {
        int lowest = 1000;
        for (final Direction direction : Direction.Plane.HORIZONTAL) {
            final BlockPos next = pos.relative(direction);
            if (direction == from || !open(blocks.get(next)) || blocks.get(next).is(source)) {
                continue;
            }
            if (open(blocks.get(next.below()))) {
                return pass;
            }
            if (pass < max) {
                lowest = Math.min(lowest, reference(blocks, next, pass + 1, direction.getOpposite(), max, source));
            }
        }
        return lowest;
    }

    @Test
    void findsTheSameDistance() throws ReflectiveOperationException {
        final int[] found = new int[6];
        for (int seed = 0; seed < 400; ++seed) {
            final Random random = new Random(seed);
            // far from zero and on both sides of it, as the position is turned into an index
            final BlockPos origin = new BlockPos(random.nextInt(2000) - 1000, Y, random.nextInt(2000) - 1000);
            final Map<BlockPos, BlockState> blocks = new HashMap<>();
            final int holes = 5 + random.nextInt(60);
            for (int x = -7; x <= 7; ++x) {
                for (int z = -7; z <= 7; ++z) {
                    if (random.nextInt(40) == 0) {
                        continue; // not loaded
                    }
                    final BlockPos pos = origin.offset(x, 0, z);
                    final int kind = random.nextInt(10);
                    blocks.put(pos, (kind < 2 ? Blocks.STONE : kind == 2 ? ((seed & 1) == 0 ? Blocks.WATER : Blocks.LAVA) : Blocks.AIR).defaultBlockState());
                    blocks.put(pos.below(), (random.nextInt(holes) == 0 ? Blocks.AIR : Blocks.STONE).defaultBlockState());
                }
            }
            final LevelReader level = level(blocks);
            final FlowingFluid fluid = (seed & 1) == 0 ? Fluids.WATER : Fluids.LAVA;
            final Search search = Search.at(fluid, level, origin); // shared by all directions, as in the game
            final net.minecraft.world.level.block.Block source = (seed & 1) == 0 ? Blocks.WATER : Blocks.LAVA;
            final int max = (seed & 1) == 0 ? 4 : 2;
            for (final Direction direction : Direction.Plane.HORIZONTAL) {
                final BlockPos start = origin.relative(direction);
                final BlockState state = blocks.get(start);
                if (!open(state)) {
                    continue;
                }
                final int distance = search.slopeDistance(level, start, 1, direction.getOpposite(), state);
                assertEquals(reference(blocks, start, 1, direction.getOpposite(), max, source), distance, "seed " + seed + " " + direction);
                assertEquals(open(blocks.get(start.below())), search.isHole(start));
                ++found[distance == 1000 ? 0 : distance];
            }
        }
        for (int distance = 0; distance <= 4; ++distance) {
            assertTrue(found[distance] > 10, "distance " + distance + " only found " + found[distance] + " times");
        }
    }

    @Test
    void remembersBlocksOnlyNearTheOriginAndNeverMixesThemUp() throws ReflectiveOperationException {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        final Random random = new Random(1);
        for (int x = -20; x <= 20; ++x) {
            for (int z = -20; z <= 20; ++z) {
                blocks.put(new BlockPos(x, Y, z), (random.nextBoolean() ? Blocks.STONE : Blocks.AIR).defaultBlockState());
                blocks.put(new BlockPos(x, Y - 1, z), (random.nextBoolean() ? Blocks.STONE : Blocks.AIR).defaultBlockState());
            }
        }
        final Search context = Search.at(Fluids.WATER, level(blocks), new BlockPos(0, Y, 0));
        for (int round = 0; round < 2; ++round) { // the second one gets them from memory
            for (int x = -20; x <= 20; ++x) {
                for (int z = -20; z <= 20; ++z) {
                    final BlockPos pos = new BlockPos(x, Y, z);
                    assertSame(blocks.get(pos), context.getBlockStateIfLoaded(pos));
                    assertSame(blocks.get(pos), context.getBlockState(pos));
                    assertEquals(open(blocks.get(pos)) && open(blocks.get(pos.below())), context.isHole(pos));
                }
            }
        }
        assertNull(context.getBlockStateIfLoaded(new BlockPos(30, Y, 0)));
    }

    /** The search of the game, which follows every path. */
    private static int followAllPaths(final Search search, final Method canPassThrough, final LevelReader level, final BlockPos pos, final int pass, final int max, final Direction from, final BlockState state) throws ReflectiveOperationException {
        int lowest = 1000;
        for (final Direction direction : Direction.Plane.HORIZONTAL) {
            if (direction == from) {
                continue;
            }
            final BlockPos next = pos.relative(direction);
            final BlockState nextState = search.getBlockStateIfLoaded(next);
            if (nextState == null || !(boolean) canPassThrough.invoke(search.fluid, level, search.fluid.getFlowing(), pos, state, direction, next, nextState, nextState.getFluidState())) {
                continue;
            }
            if (search.isHole(next)) {
                return pass;
            }
            if (pass < max) {
                lowest = Math.min(lowest, followAllPaths(search, canPassThrough, level, next, pass + 1, max, direction.getOpposite(), nextState));
            }
        }
        return lowest;
    }

    @Test
    void findsTheSameDistanceAsFollowingEveryPath() throws ReflectiveOperationException {
        final Method canPassThrough = java.util.Arrays.stream(FlowingFluid.class.getDeclaredMethods()).filter(method -> method.getName().equals("canPassThrough")).findFirst().orElseThrow();
        canPassThrough.setAccessible(true);
        // some only let a fluid through on some sides, hold water themselves, or only take one of the fluids
        final net.minecraft.world.level.block.Block[] kinds = {Blocks.STONE, Blocks.OAK_STAIRS, Blocks.OAK_SLAB, Blocks.OAK_FENCE, Blocks.IRON_BARS, Blocks.OAK_TRAPDOOR, Blocks.WATER, Blocks.LAVA,
            Blocks.TORCH, Blocks.KELP, Blocks.OAK_SIGN, Blocks.SNOW, Blocks.MOSS_CARPET, Blocks.LADDER, Blocks.BARRIER, Blocks.SHORT_GRASS};
        final int[] found = new int[5];
        int walls = 0;
        for (int seed = 0; seed < 1500; ++seed) {
            final Random random = new Random(seed);
            final BlockPos origin = new BlockPos(random.nextInt(2000) - 1000, Y, random.nextInt(2000) - 1000);
            final Map<BlockPos, BlockState> blocks = new HashMap<>();
            final int holes = 3 + random.nextInt(60);
            final int filled = 1 + random.nextInt(8);
            for (int x = -7; x <= 7; ++x) {
                for (int z = -7; z <= 7; ++z) {
                    if (random.nextInt(50) == 0) {
                        continue; // not loaded
                    }
                    final java.util.List<BlockState> states = kinds[random.nextInt(kinds.length)].getStateDefinition().getPossibleStates();
                    blocks.put(origin.offset(x, 0, z), random.nextInt(10) < filled ? states.get(random.nextInt(states.size())) : Blocks.AIR.defaultBlockState());
                    blocks.put(origin.offset(x, -1, z), (random.nextInt(holes) == 0 ? Blocks.AIR : Blocks.STONE).defaultBlockState());
                }
            }
            final LevelReader level = level(blocks);
            final FlowingFluid fluid = random.nextBoolean() ? Fluids.WATER : Fluids.LAVA;
            final int max = fluid == Fluids.WATER ? 4 : 2;
            final Search search = Search.at(fluid, level, origin); // shared by all directions, as in the game
            for (final Direction direction : Direction.Plane.HORIZONTAL) {
                final BlockPos start = origin.relative(direction);
                final BlockState state = blocks.get(start);
                if (state == null) {
                    continue;
                }
                final int expected = followAllPaths(Search.at(fluid, level, origin), canPassThrough, level, start, 1, max, direction.getOpposite(), state);
                assertEquals(expected, search.slopeDistance(level, start, 1, direction.getOpposite(), state), "seed " + seed + " " + direction);
                ++found[expected == 1000 ? 0 : expected];
                walls += state.isAir() ? 0 : 1;
            }
        }
        for (int distance = 0; distance <= 4; ++distance) {
            assertTrue(found[distance] > 20, "distance " + distance + " only found " + found[distance] + " times");
        }
        assertTrue(walls > 500);
    }
}
