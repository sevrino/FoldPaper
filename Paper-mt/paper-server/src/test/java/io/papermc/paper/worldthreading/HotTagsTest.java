package io.papermc.paper.worldthreading;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluid;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: the bits of a block or fluid say the same as its tags, also after they are reloaded. */
@AllFeatures
class HotTagsTest {

    private static final Map<TagKey<Block>, Integer> BLOCKS = new LinkedHashMap<>(Map.of(BlockTags.FENCES, HotTags.FENCES, BlockTags.WALLS, HotTags.WALLS,
        BlockTags.CLIMBABLE, HotTags.CLIMBABLE, BlockTags.WASHED_AWAY_BY_FLUIDS, HotTags.WASHED_AWAY_BY_FLUIDS, BlockTags.GROWS_CROPS, HotTags.GROWS_CROPS));
    private static final Map<TagKey<Fluid>, Integer> FLUIDS = Map.of(FluidTags.WATER, HotTags.WATER, FluidTags.LAVA, HotTags.LAVA);

    @Test
    void sameForEveryBlock() {
        BLOCKS.forEach((tag, bit) -> {
            int found = 0;
            for (final Block block : BuiltInRegistries.BLOCK) {
                assertEquals(block.defaultBlockState().is(tag), block.defaultBlockState().isAnyOf(bit), block + " " + tag);
                found += block.defaultBlockState().is(tag) ? 1 : 0;
            }
            assertTrue(found > 0, tag + " is empty");
        });
        for (final Block block : BuiltInRegistries.BLOCK) {
            assertEquals(block.defaultBlockState().is(BlockTags.FENCES) || block.defaultBlockState().is(BlockTags.WALLS), block.defaultBlockState().isAnyOf(HotTags.FENCES | HotTags.WALLS));
        }
    }

    @Test
    void sameForEveryFluid() {
        FLUIDS.forEach((tag, bit) -> {
            int found = 0;
            for (final Fluid fluid : BuiltInRegistries.FLUID) {
                assertEquals(fluid.defaultFluidState().is(tag), fluid.defaultFluidState().isAnyOf(bit), fluid + " " + tag);
                found += fluid.defaultFluidState().is(tag) ? 1 : 0;
            }
            assertTrue(found > 0, tag + " is empty");
        });
    }

    @Test
    void followsReloads() throws ReflectiveOperationException {
        final Method bind = Holder.Reference.class.getDeclaredMethod("bindTags", Collection.class);
        bind.setAccessible(true);
        final Holder.Reference<Block> stone = Blocks.STONE.builtInRegistryHolder();
        final List<TagKey<Block>> before = stone.tags().collect(Collectors.toList());
        assertFalse(Blocks.STONE.defaultBlockState().isAnyOf(HotTags.CLIMBABLE));
        try {
            bind.invoke(stone, List.of(BlockTags.CLIMBABLE, BlockTags.WALLS, BlockTags.LOGS)); // by a data pack
            BLOCKS.forEach((tag, bit) -> assertEquals(tag == BlockTags.CLIMBABLE || tag == BlockTags.WALLS, Blocks.STONE.defaultBlockState().isAnyOf(bit), tag.toString()));
            bind.invoke(stone, List.of());
            assertFalse(Blocks.STONE.defaultBlockState().isAnyOf(-1 >>> 1));
        } finally {
            bind.invoke(stone, before);
        }
        assertFalse(Blocks.STONE.defaultBlockState().isAnyOf(HotTags.CLIMBABLE));
    }

    @Test
    void failsWithoutTagsLikeBefore() {
        final Holder.Reference<Block> unbound = Holder.Reference.createStandAlone(BuiltInRegistries.BLOCK, Blocks.STONE.builtInRegistryHolder().key());
        final String expected = assertThrows(IllegalStateException.class, () -> unbound.is(BlockTags.FENCES)).getMessage();
        assertEquals(expected, assertThrows(IllegalStateException.class, () -> unbound.isAnyOf(HotTags.FENCES)).getMessage());
    }
}
