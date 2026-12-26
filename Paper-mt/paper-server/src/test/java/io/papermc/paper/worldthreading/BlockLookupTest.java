package io.papermc.paper.worldthreading;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Registry;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.SpreadingSnowyBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Feature: farmland, grass and the world border find the same as before with fewer lookups. */
@AllFeatures
class BlockLookupTest {

    private static void set(final Object chunk, final String field, final int value) throws ReflectiveOperationException {
        final java.lang.reflect.Field f = net.minecraft.world.level.chunk.ChunkAccess.class.getField(field);
        f.setAccessible(true);
        f.setInt(chunk, value);
    }

    @Test
    void farmlandFindsTheSameWater() throws ReflectiveOperationException {
        final Method isNearWater = FarmlandBlock.class.getDeclaredMethod("isNearWater", LevelReader.class, BlockPos.class);
        isNearWater.setAccessible(true);
        final Map<BlockPos, BlockState> blocks = new HashMap<>();
        final Map<Long, LevelChunk> chunks = new HashMap<>();
        final LevelReader level = mock(LevelReader.class, withSettings().stubOnly());
        when(level.getChunk(anyInt(), anyInt())).thenAnswer(call -> {
            final int chunkX = call.getArgument(0);
            final int chunkZ = call.getArgument(1);
            LevelChunk chunk = chunks.get(net.minecraft.world.level.ChunkPos.pack(chunkX, chunkZ));
            if (chunk == null) {
                chunk = mock(LevelChunk.class, withSettings().stubOnly());
                set(chunk, "locX", chunkX);
                set(chunk, "locZ", chunkZ);
                when(chunk.getBlockStateFinal(anyInt(), anyInt(), anyInt())).thenAnswer(read -> {
                    final int x = read.getArgument(0);
                    final int z = read.getArgument(2);
                    assertTrue(x >> 4 == chunkX && z >> 4 == chunkZ, "read from the wrong chunk");
                    return blocks.getOrDefault(new BlockPos(x, read.getArgument(1), z), Blocks.AIR.defaultBlockState());
                });
                chunks.put(net.minecraft.world.level.ChunkPos.pack(chunkX, chunkZ), chunk);
            }
            return chunk;
        });
        final BlockState[] kinds = {Blocks.WATER.defaultBlockState(), Blocks.LAVA.defaultBlockState(), Blocks.LAVA.defaultBlockState(), Blocks.STONE.defaultBlockState(), Blocks.KELP.defaultBlockState(),
            Blocks.OAK_SLAB.defaultBlockState().setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true), Blocks.WATER.defaultBlockState().setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 3)};
        final int[] found = new int[2];
        for (int seed = 0; seed < 2000; ++seed) {
            final Random random = new Random(seed);
            final BlockPos farmland = new BlockPos(random.nextInt(64) - 32, 64, random.nextInt(64) - 32);
            blocks.clear();
            for (int i = random.nextInt(4); i >= 0; --i) { // also just out of reach
                blocks.put(farmland.offset(random.nextInt(13) - 6, random.nextInt(4) - 1, random.nextInt(13) - 6), kinds[random.nextInt(kinds.length)]);
            }
            boolean expected = false;
            for (final BlockPos pos : BlockPos.betweenClosed(farmland.offset(-4, 0, -4), farmland.offset(4, 1, 4))) {
                expected |= blocks.getOrDefault(pos.immutable(), Blocks.AIR.defaultBlockState()).getFluidState().is(FluidTags.WATER);
            }
            assertEquals(expected, isNearWater.invoke(null, level, farmland), "seed " + seed);
            ++found[expected ? 1 : 0];
        }
        assertTrue(found[0] > 200 && found[1] > 200);
    }

    @Test
    @SuppressWarnings("unchecked")
    void grassRemembersItsBlockForTheSameRegistryOnly() throws ReflectiveOperationException {
        final Method method = SpreadingSnowyBlock.class.getDeclaredMethod("baseBlockIn", Registry.class);
        method.setAccessible(true);
        final Registry<Block> other = mock(Registry.class);
        when(other.getOptional(any(net.minecraft.resources.ResourceKey.class))).thenReturn(Optional.of(Blocks.STONE));
        final Registry<Block> without = mock(Registry.class);
        when(without.getOptional(any(net.minecraft.resources.ResourceKey.class))).thenReturn(Optional.empty(), Optional.of(Blocks.SAND));
        for (final Block block : new Block[]{Blocks.GRASS_BLOCK, Blocks.MYCELIUM}) {
            for (int i = 0; i < 2; ++i) {
                assertEquals(Optional.of(Blocks.DIRT), method.invoke(block, BuiltInRegistries.BLOCK));
                assertEquals(Optional.of(Blocks.DIRT), method.invoke(block, BuiltInRegistries.BLOCK));
                assertEquals(Optional.of(Blocks.STONE), method.invoke(block, other));
            }
        }
        assertEquals(Optional.empty(), method.invoke(Blocks.GRASS_BLOCK, without));
        assertEquals(Optional.of(Blocks.SAND), method.invoke(Blocks.GRASS_BLOCK, without), "a missing block is not remembered");
        assertEquals(Optional.of(Blocks.DIRT), method.invoke(Blocks.GRASS_BLOCK, BuiltInRegistries.BLOCK));
    }

    @Test
    void noticesAReplacedWorldBorder() throws ReflectiveOperationException {
        final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        final SavedDataStorage storage = new SavedDataStorage(java.nio.file.Path.of("does-not-exist"), net.minecraft.util.datafix.DataFixers.getDataFixer(), org.bukkit.support.RegistryHelper.registryAccess());
        final java.lang.reflect.Field serverData = net.minecraft.world.level.Level.class.getDeclaredField("levelData");
        serverData.setAccessible(true);
        serverData.set(level, mock(serverData.getType(), withSettings().stubOnly()));
        when(level.getDataStorage()).thenReturn(storage);
        when(level.getWorldBorder()).thenCallRealMethod();

        final WorldBorder first = level.getWorldBorder();
        assertSame(first, storage.computeIfAbsent(WorldBorder.TYPE));
        assertSame(first, level.getWorldBorder());
        first.setSize(100.0);
        assertEquals(100.0, level.getWorldBorder().getSize());

        final WorldBorder second = new WorldBorder();
        storage.set(WorldBorder.TYPE, second); // what a plugin using server internals can do
        assertSame(second, level.getWorldBorder());
        assertSame(second, level.getWorldBorder());
    }
}
