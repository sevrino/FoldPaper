package io.papermc.paper.worldthreading;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.MoveToBlockGoal;
import net.minecraft.world.entity.ai.goal.RemoveBlockGoal;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Feature: zombies find the same turtle eggs, but do not look at each block if there are none. */
@AllFeatures
class BlockSearchTest {

    private static final int MIN_Y = -16, SECTIONS = 4;

    /** Looks up each block, as Paper does. */
    private static BlockPos reference(final Map<Long, LevelChunkSection[]> chunks, final Block block, final BlockPos center, final int horizontal, final int vertical, final BlockPos home, final int homeRadius) {
        for (int y = 0; y <= vertical; y = y > 0 ? -y : 1 - y) {
            for (int r = 0; r < horizontal; r++) {
                for (int x = 0; x <= r; x = x > 0 ? -x : 1 - x) {
                    for (int z = x < r && x > -r ? r : 0; z <= r; z = z > 0 ? -z : 1 - z) {
                        final BlockPos pos = center.offset(x, y - 1, z);
                        final LevelChunkSection[] chunk = chunks.get(key(pos.getX() >> 4, pos.getZ() >> 4));
                        if ((homeRadius == -1 || home.distSqr(pos) < homeRadius * homeRadius) && chunk != null && state(chunk, pos).is(block)
                            && state(chunk, pos.above()).isAir() && state(chunk, pos.above(2)).isAir()) {
                            return pos;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static long key(final int x, final int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    private static BlockState state(final LevelChunkSection[] sections, final BlockPos pos) {
        final int index = (pos.getY() - MIN_Y) >> 4;
        return index < 0 || index >= SECTIONS || sections[index].hasOnlyAir() ? Blocks.AIR.defaultBlockState()
            : sections[index].getBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
    }

    private static LevelChunk chunk(final LevelChunkSection[] sections) {
        final LevelChunk ret = mock(LevelChunk.class, withSettings().stubOnly());
        when(ret.getSections()).thenReturn(sections);
        when(ret.getSectionIndex(anyInt())).thenAnswer(call -> ((int) call.getArgument(0) - MIN_Y) >> 4);
        when(ret.getBlockState(any(BlockPos.class))).thenAnswer(call -> state(sections, call.getArgument(0)));
        return ret;
    }

    @Test
    void findsTheSameBlocks() throws ReflectiveOperationException {
        final PalettedContainer<Holder<Biome>> biomes = mock(PalettedContainer.class);
        final Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        final var target = MoveToBlockGoal.class.getDeclaredField("blockPos");
        target.setAccessible(true);
        final var search = RemoveBlockGoal.class.getDeclaredMethod("findNearestBlock");
        search.setAccessible(true);
        int found = 0, missing = 0, skipped = 0;
        for (int seed = 0; seed < 200; ++seed) {
            final Random random = new Random(seed);
            final Map<Long, LevelChunk> chunks = new HashMap<>();
            final BlockPos center = new BlockPos(random.nextInt(48) - 24, MIN_Y - 6 + random.nextInt(SECTIONS * 16 + 12), random.nextInt(48) - 24);
            final Map<Long, LevelChunkSection[]> content = new HashMap<>();
            for (int x = -4; x <= 3; ++x) {
                for (int z = -4; z <= 3; ++z) {
                    if (random.nextInt(10) == 0) {
                        continue; // not loaded
                    }
                    final LevelChunkSection[] sections = new LevelChunkSection[SECTIONS];
                    for (int i = 0; i < SECTIONS; ++i) {
                        sections[i] = new LevelChunkSection(new PalettedContainer<>(Blocks.AIR.defaultBlockState(), strategy, null), biomes);
                    }
                    sections[random.nextInt(SECTIONS)].setBlockState(random.nextInt(16), random.nextInt(16), random.nextInt(16), Blocks.STONE.defaultBlockState());
                    content.put(key(x, z), sections);
                    chunks.put(key(x, z), chunk(sections));
                }
            }
            // some at the edges of what is searched, some removed again, some which are covered
            final int radius = 24, vertical = 1 + random.nextInt(4);
            for (int i = random.nextInt(4); i > 0; --i) {
                final int[] offset = {edge(random, radius - 1), edge(random, vertical), edge(random, radius - 1)};
                final BlockPos pos = center.offset(offset[0], offset[1] - 1, offset[2]);
                final LevelChunkSection[] sections = content.get(key(pos.getX() >> 4, pos.getZ() >> 4));
                final int index = (pos.getY() - MIN_Y) >> 4;
                if (sections == null || index < 0 || index >= SECTIONS) {
                    continue;
                }
                final var states = Blocks.TURTLE_EGG.getStateDefinition().getPossibleStates();
                sections[index].setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, states.get(random.nextInt(states.size())));
                if (random.nextInt(5) == 0) {
                    sections[index].setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, Blocks.AIR.defaultBlockState());
                }
                if (random.nextInt(5) == 0 && (pos.getY() & 15) < 15) {
                    sections[index].setBlockState(pos.getX() & 15, (pos.getY() & 15) + 1, pos.getZ() & 15, Blocks.STONE.defaultBlockState());
                }
            }
            final AtomicInteger lookups = new AtomicInteger();
            final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
            when(level.getChunkIfLoadedImmediately(anyInt(), anyInt())).thenAnswer(call -> {
                lookups.incrementAndGet();
                return chunks.get(key(call.getArgument(0), call.getArgument(1)));
            });
            final int homeRadius = random.nextInt(4) == 0 ? 12 : -1;
            final BlockPos home = center.offset(5, 0, 5);
            final PathfinderMob mob = mock(PathfinderMob.class, withSettings().stubOnly());
            when(mob.level()).thenReturn(level);
            when(mob.blockPosition()).thenReturn(center);
            when(mob.isWithinHome(any(BlockPos.class))).thenAnswer(call -> homeRadius == -1 || home.distSqr(call.getArgument(0)) < homeRadius * homeRadius);
            assertFalse(PluginCode.isForeign(mob));

            final Block block = random.nextInt(25) == 0 ? Blocks.AIR : Blocks.TURTLE_EGG;
            final RemoveBlockGoal goal = new RemoveBlockGoal(block, mob, 1.0, vertical);
            final BlockPos before = (BlockPos) target.get(goal);
            final BlockPos expected = reference(content, block, center, radius, vertical, home, homeRadius);
            assertEquals(expected != null, search.invoke(goal), "seed " + seed);
            assertEquals(expected != null ? expected : before, target.get(goal), "seed " + seed);
            if (expected != null) {
                ++found;
            } else {
                ++missing;
                skipped += lookups.get() <= 16 ? 1 : 0;
            }
        }
        assertTrue(found > 40 && missing > 40 && skipped > 40, found + " " + missing + " " + skipped);
    }

    private static int edge(final Random random, final int limit) {
        return random.nextInt(3) == 0 ? (random.nextBoolean() ? limit : -limit) : random.nextInt(2 * limit + 1) - limit;
    }
}
