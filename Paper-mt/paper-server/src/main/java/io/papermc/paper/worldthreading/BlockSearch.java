package io.papermc.paper.worldthreading;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** Tells ahead of a search block by block that it cannot find anything, by looking at the palettes. */
public final class BlockSearch {

    private BlockSearch() {}

    /**
     * @return false only if no loaded chunk has the block between the two corners. True does not mean that there is one, as palettes
     *         keep blocks which were removed, and sections reach further than the corners.
     */
    public static boolean mayContain(final Level level, final Block block, final int minX, final int minY, final int minZ,
                                     final int maxX, final int maxY, final int maxZ) {
        if (block.defaultBlockState().isAir()) {
            return true; // also found where there are no sections
        }
        for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; ++chunkZ) {
            for (int chunkX = minX >> 4; chunkX <= maxX >> 4; ++chunkX) {
                final ChunkAccess chunk = level.getChunkIfLoadedImmediately(chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }
                final LevelChunkSection[] sections = chunk.getSections();
                final int first = Math.max(0, chunk.getSectionIndex(minY));
                final int last = Math.min(sections.length - 1, chunk.getSectionIndex(maxY));
                for (int i = first; i <= last; ++i) {
                    if (!sections[i].hasOnlyAir() && sections[i].getStates().maybeHas(state -> state.is(block))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
