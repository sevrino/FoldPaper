package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: leaving out entities changes neither who is pushed nor who suffocates. */
@AllFeatures
class PushedEntitiesTest {

    @Test
    void samePushesAndCramming() {
        final Random random = new Random(9L);
        final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        final LivingEntity pusher = mock(LivingEntity.class, withSettings().stubOnly());
        doReturn(level).when(pusher).level();
        doReturn(true).when(pusher).isPushable();
        doReturn(true).when(pusher).canCollideWithBukkit(any());
        doReturn(true).when(pusher).canPushableCollideWith(any());
        final List<Entity> touching = new ArrayList<>();
        doAnswer(call -> {
            final List<Entity> found = new ArrayList<>(touching);
            found.removeIf(call.<Predicate<Entity>>getArgument(2).negate());
            return found;
        }).when(level).getEntities(any(Entity.class), any(), any(Predicate.class));
        doCallRealMethod().when(level).getPushableEntities(any(), any());

        final List<Entity> pool = new ArrayList<>();
        for (int i = 0; i < 60; ++i) {
            final Entity entity = mock(Entity.class, withSettings().stubOnly());
            final boolean pushable = i % 4 != 0;
            doReturn(pushable).when(entity).isPushable();
            doReturn(pushable && i % 7 != 0).when(entity).canCollideWithBukkit(any());
            doReturn(i % 7 != 0).when(entity).canPushableCollideWith(any());
            doReturn(i % 11 == 0).when(entity).isSpectator();
            pool.add(entity);
        }
        doReturn(new net.minecraft.world.phys.AABB(0, 0, 0, 1, 1, 1)).when(pusher).getBoundingBox();

        int crammed = 0;
        int shorter = 0;
        for (int step = 0; step < 20000; ++step) {
            touching.clear();
            final int count = random.nextInt(50);
            for (int i = 0; i < count; ++i) {
                touching.add(pool.get(random.nextInt(pool.size())));
            }
            final int maxCramming = new int[]{24, 24, 8, 1, 0, -1}[random.nextInt(6)];
            final int maxCollisions = new int[]{8, 8, 2, 0, Integer.MAX_VALUE}[random.nextInt(5)];
            final int collisions = random.nextInt(20);

            final List<Entity> expected = level.getPushableEntities(pusher, pusher.getBoundingBox());
            final List<Entity> actual = PushedEntities.find(pusher, collisions, maxCramming, maxCollisions);
            assertEquals(expected.isEmpty(), actual.isEmpty());
            assertEquals(pushed(expected, collisions, maxCollisions), pushed(actual, collisions, maxCollisions));
            final boolean cramming = maxCramming > 0 && expected.size() > maxCramming - 1;
            assertEquals(cramming, maxCramming > 0 && actual.size() > maxCramming - 1);
            if (cramming) {
                assertEquals(expected, actual); // passengers are counted afterwards
                ++crammed;
            }
            if (actual.size() < expected.size()) {
                ++shorter;
            }
        }
        assertTrue(crammed > 1000 && shorter > 1000, crammed + " " + shorter);
    }

    /** As in {@code LivingEntity.pushEntities}. */
    private static List<Entity> pushed(final List<Entity> found, final int collisions, final int maxCollisions) {
        final List<Entity> pushed = new ArrayList<>();
        int count = Math.max(0, collisions - maxCollisions);
        for (final Entity entity : found) {
            if (count >= maxCollisions) {
                break;
            }
            ++count;
            pushed.add(entity);
        }
        return pushed;
    }
}
