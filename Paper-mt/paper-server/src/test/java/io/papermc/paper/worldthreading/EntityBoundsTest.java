package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: skipping entities by their bounds finds the same entities in the same order as looking at each of them. */
@AllFeatures
class EntityBoundsTest {

    private final Random random = new Random(5L);

    private AABB box(final double corner, final double size) {
        // some touch exactly, which does not count
        final boolean grid = this.random.nextInt(4) == 0;
        final double x = corner + (grid ? this.random.nextInt(17) : this.random.nextDouble() * 16.0);
        final double y = this.random.nextDouble() * 30.0;
        final double z = -corner + (grid ? this.random.nextInt(17) : this.random.nextDouble() * 16.0);
        return new AABB(x, y, z, x + size, y + size, z + size);
    }

    @Test
    void sameEntitiesWhileTheyMoveAppearAndDisappear() {
        for (final double corner : new double[]{0.0, 51200.0, 29999968.0}) {
            this.check(corner);
        }
    }

    private void check(final double corner) {
        final ChunkEntitySlices slices = new ChunkEntitySlices(mock(ServerLevel.class, withSettings().stubOnly()), 0, 0, FullChunkStatus.ENTITY_TICKING, null, 0, 1);
        final List<Entity> entities = IntStream.range(0, 50).mapToObj(i -> {
            final Entity entity = mock(Entity.class, withSettings().stubOnly());
            doReturn(i + 1).when(entity).getId();
            doCallRealMethod().when(entity).setBoundingBox(any());
            doCallRealMethod().when(entity).getBoundingBox();
            entity.setBoundingBox(this.box(corner, 1.0));
            return entity;
        }).toList();
        final List<List<Entity>> sections = List.of(new ArrayList<>(), new ArrayList<>());
        int found = 0;
        for (int step = 0; step < 30000; ++step) {
            final Entity entity = entities.get(this.random.nextInt(entities.size()));
            final int section = sections.get(0).contains(entity) ? 0 : sections.get(1).contains(entity) ? 1 : -1;
            switch (this.random.nextInt(6)) {
                case 0 -> {
                    if (section >= 0) {
                        slices.removeEntity(entity, section);
                        sections.get(section).remove(entity);
                    } else {
                        final int to = this.random.nextInt(2);
                        slices.addEntity(entity, to);
                        sections.get(to).add(entity);
                    }
                }
                case 1, 2, 3 -> entity.setBoundingBox(this.box(corner, this.random.nextDouble() * 2.0)); // also while not in the chunk
                default -> {
                    final AABB box = this.box(corner, this.random.nextDouble() * 6.0);
                    final Predicate<Entity> predicate = e -> entities.indexOf(e) % 5 != 0;
                    final List<Entity> expected = new ArrayList<>();
                    for (int i = Math.clamp((int) Math.floor(box.minY - 4.0) >> 4, 0, 1); i <= Math.clamp((int) Math.floor(box.maxY) >> 4, 0, 1); ++i) {
                        for (final Entity other : sections.get(i)) {
                            if (other != entity && other.getBoundingBox().intersects(box) && predicate.test(other)) {
                                expected.add(other);
                            }
                        }
                    }
                    final List<Entity> actual = new ArrayList<>();
                    slices.getEntities(entity, box, actual, predicate);
                    assertEquals(expected, actual);
                    final List<Entity> limited = new ArrayList<>();
                    slices.getEntities(entity, box, limited, predicate, 2);
                    assertEquals(expected.subList(0, Math.min(2, expected.size())), limited);
                    found += expected.size();
                }
            }
        }
        assertTrue(found > 1000, "found " + found);
    }
}
