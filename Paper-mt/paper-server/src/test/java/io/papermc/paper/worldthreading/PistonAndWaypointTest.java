package io.papermc.paper.worldthreading;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.SignalGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.waypoints.Waypoint;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Feature: pistons are powered by the same blocks, and the same entities show up on the locator bar, with fewer lookups. */
@AllFeatures
class PistonAndWaypointTest {

    /** The search of Paper. */
    private static boolean reference(final SignalGetter level, final BlockPos pos, final Direction push) {
        for (final Direction direction : Direction.values()) {
            if (direction != push && level.hasSignal(pos.relative(direction), direction)) {
                return true;
            }
        }
        if (level.hasSignal(pos, Direction.DOWN)) {
            return true;
        }
        for (final Direction direction : Direction.values()) {
            if (direction != Direction.DOWN && level.hasSignal(pos.above().relative(direction), direction)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void pistonsArePoweredByTheSameBlocks() throws ReflectiveOperationException {
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        final LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly()); // the one at 0, 0
        when(chunk.getBlockStateFinal(anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            final int x = call.getArgument(0);
            final int z = call.getArgument(2);
            assertTrue(x >> 4 == 0 && z >> 4 == 0, "read outside of the chunk");
            return blocks.getOrDefault(new BlockPos(x, call.getArgument(1), z), Blocks.AIR.defaultBlockState());
        });
        when(level.getChunkIfLoaded(0, 0)).thenReturn(chunk);
        when(level.isInValidBounds(any())).thenReturn(true);
        when(level.getBlockState(any())).thenAnswer(call -> blocks.getOrDefault(((BlockPos) call.getArgument(0)).immutable(), Blocks.AIR.defaultBlockState()));
        when(level.hasSignal(any(), any())).thenCallRealMethod();
        when(level.getSignal(any(), any())).thenCallRealMethod();
        when(level.getDirectSignal(any(), any())).thenCallRealMethod();
        when(level.getDirectSignalTo(any())).thenCallRealMethod();
        final Method method = PistonBaseBlock.class.getDeclaredMethod("getNeighborSignal", SignalGetter.class, BlockPos.class, Direction.class);
        method.setAccessible(true);
        final Block[] kinds = {Blocks.STONE, Blocks.STONE, Blocks.STONE, Blocks.GLASS, Blocks.REDSTONE_WIRE, Blocks.REDSTONE_BLOCK, Blocks.REPEATER, Blocks.REDSTONE_TORCH, Blocks.REDSTONE_WALL_TORCH, Blocks.LEVER,
            Blocks.OBSERVER, Blocks.STONE_BUTTON, Blocks.COMPARATOR, Blocks.PISTON, Blocks.STONE_PRESSURE_PLATE, Blocks.TARGET, Blocks.LECTERN, Blocks.TRIPWIRE_HOOK, Blocks.CAVE_AIR, Blocks.OAK_SLAB};
        final int[] found = new int[2];
        for (int seed = 0; seed < 6000; ++seed) {
            final Random random = new Random(seed);
            final BlockPos piston = new BlockPos(random.nextInt(16), 64, random.nextInt(16));
            blocks.clear();
            for (int i = random.nextInt(14); i >= 0; --i) {
                final List<BlockState> states = kinds[random.nextInt(kinds.length)].getStateDefinition().getPossibleStates();
                blocks.put(piston.offset(random.nextInt(5) - 2, random.nextInt(6) - 2, random.nextInt(5) - 2), states.get(random.nextInt(states.size())));
            }
            final Direction push = Direction.values()[random.nextInt(6)];
            blocks.put(piston, Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, push));
            final boolean expected = reference(level, piston, push);
            assertEquals(expected, method.invoke(Blocks.PISTON, level, piston, push), "seed " + seed);
            assertEquals(expected, PistonSignals.isPowered(level, null, piston, push), "without a chunk, seed " + seed);
            ++found[expected ? 1 : 0];
        }
        assertTrue(found[0] > 500 && found[1] > 500, found[0] + " " + found[1]);
    }

    private static final Holder<Attribute> RANGE = Attributes.WAYPOINT_TRANSMIT_RANGE;

    private static void check(final AttributeMap map, final boolean expected) {
        assertEquals(expected, map.getValue(RANGE) > 0.0);
        assertEquals(expected, map.transmitsWaypoint());
        assertEquals(expected, map.transmitsWaypoint());
    }

    @Test
    void noticesEveryChangeOfTheTransmitRange() {
        for (final double byDefault : new double[]{0.0, 100.0}) {
            final AttributeSupplier supplier = AttributeSupplier.builder().add(RANGE, byDefault).add(Attributes.MAX_HEALTH).add(Attributes.SCALE).build();
            final AttributeMap map = new AttributeMap(supplier);
            check(map, byDefault > 0.0);
            map.getInstance(Attributes.MAX_HEALTH).setBaseValue(5.0); // another one
            check(map, byDefault > 0.0);
            map.getInstance(RANGE);
            check(map, byDefault > 0.0);
            map.getInstance(RANGE).setBaseValue(50.0);
            check(map, true);
            map.getInstance(RANGE).addTransientModifier(Waypoint.WAYPOINT_TRANSMIT_RANGE_HIDE_MODIFIER);
            check(map, false);
            map.getInstance(RANGE).removeModifier(Waypoint.WAYPOINT_TRANSMIT_RANGE_HIDE_MODIFIER);
            check(map, true);
            map.getInstance(RANGE).setBaseValue(0.0);
            check(map, false);
            map.getInstance(Attributes.SCALE);
            check(map, false);

            final AttributeMap loaded = new AttributeMap(supplier); // as when an entity is loaded or copied
            check(loaded, byDefault > 0.0);
            loaded.apply(map.pack());
            check(loaded, false);
            map.getInstance(RANGE).setBaseValue(7.0);
            final AttributeMap copy = new AttributeMap(supplier);
            check(copy, byDefault > 0.0);
            copy.assignAllValues(map);
            check(copy, true);
            final AttributeMap registered = new AttributeMap(supplier);
            check(registered, byDefault > 0.0);
            registered.registerAttribute(RANGE); // by the API, starts with the default of the attribute itself
            check(registered, RANGE.value().getDefaultValue() > 0.0);
        }
    }
}
