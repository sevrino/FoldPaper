package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.poi_lookup.PoiAccess;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.LevelHeightAccessor;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@AllFeatures
class PoiAccessEquivalenceTest {

    @Test
    void findsTheSameRecordsInTheSameOrder() throws Exception {
        final List<Holder<PoiType>> types = new ArrayList<>();
        BuiltInRegistries.POINT_OF_INTEREST_TYPE.listElements().forEach(types::add);
        final Random random = new Random(1234L);
        int found = 0;
        for (int round = 0; round < 400; ++round) {
            final Map<Long, PoiSection> sections = new HashMap<>();
            final PoiManager manager = mock(PoiManager.class, withSettings().stubOnly());
            final Field height = net.minecraft.world.level.chunk.storage.SectionStorage.class.getDeclaredField("levelHeightAccessor");
            height.setAccessible(true);
            height.set(manager, LevelHeightAccessor.create(-64, 384));
            when(manager.getOrLoad(anyLong())).thenAnswer(call -> Optional.ofNullable(sections.get(call.<Long>getArgument(0))));
            when(manager.getOrLoad(anyLong(), anyInt(), anyInt(), anyInt(), anyInt())).thenAnswer(call -> Optional.ofNullable(sections.get(call.<Long>getArgument(0))));
            when(manager.get(anyLong())).thenAnswer(call -> Optional.ofNullable(sections.get(call.<Long>getArgument(0))));
            for (int i = random.nextInt(60); i > 0; --i) {
                final BlockPos pos = new BlockPos(random.nextInt(160) - 80, random.nextInt(384) - 64, random.nextInt(160) - 80);
                sections.computeIfAbsent(CoordinateUtils.getChunkSectionKey(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4), key -> new PoiSection(() -> {}))
                    .add(pos, types.get(random.nextInt(3)));
            }
            final BlockPos source = new BlockPos(random.nextInt(100) - 50, random.nextInt(500) - 120, random.nextInt(100) - 50);
            final int range = 1 + random.nextInt(64);
            final int max = 1 + random.nextInt(6);
            final boolean load = random.nextBoolean();
            final Predicate<Holder<PoiType>> type = holder -> holder != types.get(0);
            final Predicate<BlockPos> position = pos -> (pos.getX() & 7) != 0;
            final List<PoiRecord> expected = new ArrayList<>();
            final List<PoiRecord> actual = new ArrayList<>();
            ReferencePoiAccess.findNearestPoiRecords(manager, type, position, source, range, (double)range * range, PoiManager.Occupancy.ANY, load, max, expected);
            PoiAccess.findNearestPoiRecords(manager, type, position, source, range, (double)range * range, PoiManager.Occupancy.ANY, load, max, actual);
            assertEquals(expected, actual);
            found += actual.size();
        }
        assertTrue(found > 100, "searches must find something for this test to mean anything, found " + found);
    }
}
