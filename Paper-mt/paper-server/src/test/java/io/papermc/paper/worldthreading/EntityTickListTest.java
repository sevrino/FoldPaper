package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: the entities given to the regions are those of the world in the same order. */
@AllFeatures
class EntityTickListTest {

    @Test
    void copyEqualsGoingThroughAll() {
        final Random random = new Random(3L);
        final List<Entity> entities = IntStream.range(0, 60).mapToObj(i -> mock(Entity.class, withSettings().stubOnly())).toList();
        final EntityTickList list = new EntityTickList();
        assertEquals(List.of(), list.copy());
        for (int step = 0; step < 5000; ++step) {
            final Entity entity = entities.get(random.nextInt(entities.size()));
            if (random.nextInt(100) < (step / 500 % 2 == 0 ? 70 : 30)) { // grows and shrinks in turn
                list.add(entity);
            } else {
                list.remove(entity);
            }
            final List<Entity> copy = list.copy();
            final List<Entity> expected = new ArrayList<>();
            list.forEach(expected::add);
            assertEquals(expected, copy);
        }
    }
}
