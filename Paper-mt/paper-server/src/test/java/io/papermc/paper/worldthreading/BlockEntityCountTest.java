package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: the block entities of a world are counted without going through chunks which do not tick. */
@Normal
class BlockEntityCountTest {

    private static LevelChunk chunk(final int blockEntities) throws ReflectiveOperationException {
        final LevelChunk ret = mock(LevelChunk.class, withSettings().stubOnly());
        final Map<BlockPos, BlockEntity> map = new HashMap<>();
        for (int i = 0; i < blockEntities; ++i) {
            map.put(new BlockPos(i, 0, 0), mock(BlockEntity.class, withSettings().stubOnly()));
        }
        final var field = ChunkAccess.class.getField("blockEntities");
        field.setAccessible(true);
        field.set(ret, map);
        return ret;
    }

    @Test
    void countsWhatIsInTickingChunks() throws ReflectiveOperationException {
        final ReferenceList<LevelChunk> ticking = new ReferenceList<>(new LevelChunk[0]);
        final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        when(level.moonrise$getTickingChunks()).thenReturn(ticking);
        final CraftWorld world = mock(CraftWorld.class, withSettings().stubOnly());
        when(world.getHandle()).thenReturn(level);
        when(world.getTileEntityCount()).thenCallRealMethod();
        assertEquals(0, world.getTileEntityCount());
        final LevelChunk[] chunks = {chunk(3), chunk(0), chunk(5), chunk(1), chunk(2)};
        int expected = 0;
        for (final LevelChunk chunk : chunks) {
            ticking.add(chunk);
            expected += chunk.blockEntities.size();
            assertEquals(expected, world.getTileEntityCount());
        }
        for (final LevelChunk chunk : chunks) {
            ticking.remove(chunk);
            expected -= chunk.blockEntities.size();
            assertEquals(expected, world.getTileEntityCount());
        }
    }
}
