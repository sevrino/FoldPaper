package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.function.Predicate;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.phys.AABB;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: surroundings which were searched before the tick equal a search done when they are used. */
@AllFeatures
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SensorPrecomputeTest {

    private static final double RANGE = 16.0;

    private static final class Mob {
        double x, z;
        boolean alive = true;
        LivingEntity entity;
        NearestLivingEntitySensor<LivingEntity> sensor;

        AABB box() {
            return new AABB(this.x - 0.3, 0.0, this.z - 0.3, this.x + 0.3, 1.9, this.z + 0.3);
        }
    }

    private final List<Mob> mobs = new ArrayList<>();
    private final Random random = new Random(11L);
    private ServerLevel level;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setup() {
        this.level = mock(ServerLevel.class, withSettings().stubOnly());
        final EntityLookup lookup = mock(EntityLookup.class, withSettings().stubOnly());
        when(this.level.moonrise$getEntityLookup()).thenReturn(lookup);
        doAnswer(call -> {
            final Entity except = call.getArgument(0);
            final AABB box = call.getArgument(1);
            final List<Entity> into = call.getArgument(2);
            final Predicate<Entity> predicate = call.getArgument(3);
            for (final Mob mob : this.mobs) {
                if (mob.entity != except && mob.box().intersects(box) && predicate.test(mob.entity)) {
                    into.add(mob.entity);
                }
            }
            return null;
        }).when(lookup).getEntities(any(Entity.class), any(AABB.class), any(List.class), any(Predicate.class));

        for (int i = 0; i < 60; ++i) {
            final Mob mob = new Mob();
            mob.x = this.random.nextDouble() * 60.0;
            mob.z = this.random.nextDouble() * 60.0;
            mob.sensor = new NearestLivingEntitySensor<>();
            final Brain<LivingEntity> brain = mock(Brain.class, withSettings().stubOnly());
            doReturn(mob.sensor).when(brain).nearestLivingEntitySensor();
            final LivingEntity entity = mock(LivingEntity.class, withSettings().stubOnly());
            doReturn(brain).when(entity).getBrain();
            when(entity.level()).thenReturn(this.level);
            when(entity.isAlive()).thenAnswer(call -> mob.alive);
            when(entity.getBoundingBox()).thenAnswer(call -> mob.box());
            when(entity.getAttributeValue(Attributes.FOLLOW_RANGE)).thenReturn(RANGE);
            entity.activatedTick = Integer.MAX_VALUE;
            mob.entity = entity;
            this.mobs.add(mob);
        }
        for (final Mob mob : this.mobs) {
            when(mob.entity.distanceToSqr(any(Entity.class))).thenAnswer(call -> this.distance(mob, call.getArgument(0)));
        }
    }

    private double distance(final Mob from, final Entity to) {
        for (final Mob mob : this.mobs) {
            if (mob.entity == to) {
                return (mob.x - from.x) * (mob.x - from.x) + (mob.z - from.z) * (mob.z - from.z);
            }
        }
        throw new AssertionError();
    }

    private void precompute() {
        SensorPrecompute.run(this.mobs.stream().map(mob -> (Entity)mob.entity).toList());
    }

    private List<LivingEntity> search(final Mob body) {
        final AABB box = body.box().inflate(RANGE);
        return this.mobs.stream()
            .filter(mob -> mob != body && mob.alive && mob.box().intersects(box))
            .sorted(Comparator.comparingDouble(mob -> this.distance(body, mob.entity)))
            .map(mob -> mob.entity).toList();
    }

    @Test
    void equalsASearchAfterMobsMovedAndDied() {
        int found = 0;
        for (int round = 0; round < 10; ++round) {
            this.precompute();
            for (final Mob mob : this.mobs) {
                final double angle = this.random.nextDouble() * Math.PI * 2.0;
                mob.x += Math.cos(angle) * 0.9; // two mobs moving apart stay within the margin
                mob.z += Math.sin(angle) * 0.9;
                mob.alive &= this.random.nextInt(60) != 0;
            }
            for (final Mob mob : this.mobs) {
                final List<LivingEntity> actual = mob.sensor.precomputed.finish(this.level, mob.box().inflate(RANGE));
                assertEquals(this.search(mob), actual);
                found += actual.size();
            }
        }
        assertTrue(found > 1000);
    }

    @Test
    void sameMobsInTheSameOrderAmongMany() {
        final Entity other = mock(Entity.class, withSettings().stubOnly());
        final List<Entity> all = new ArrayList<>();
        for (final Mob mob : this.mobs) { // enough for all threads to look for those which are due
            all.addAll(java.util.Collections.nCopies(50 + this.random.nextInt(100), other));
            all.add(mob.entity);
        }
        this.mobs.get(7).entity.activatedTick = -1;
        final List<SensorPrecompute.Scan> scans = SensorPrecompute.run(all);
        assertNull(this.mobs.get(7).sensor.precomputed);
        assertTrue(all.size() > 4096);
        assertEquals(this.mobs.stream().filter(mob -> mob != this.mobs.get(7)).map(mob -> mob.sensor.precomputed).toList(), scans);
    }

    @Test
    void outdatedResultsAreNotUsed() {
        this.precompute();
        final Mob mob = this.mobs.getFirst();
        final AABB box = mob.box().inflate(RANGE);
        assertNotNull(mob.sensor.precomputed.finish(this.level, box));
        assertNull(mob.sensor.precomputed.finish(this.level, box.move(50.0, 0.0, 0.0)), "teleported");
        assertNull(mob.sensor.precomputed.finish(mock(ServerLevel.class, withSettings().stubOnly()), box), "other world");
        ++MinecraftServer.currentTick;
        try {
            assertNull(mob.sensor.precomputed.finish(this.level, box), "previous tick");
        } finally {
            --MinecraftServer.currentTick;
        }
    }

    @Test
    void nothingIsKeptAfterTheTick() {
        final List<SensorPrecompute.Scan> scans = SensorPrecompute.run(this.mobs.stream().map(mob -> (Entity)mob.entity).toList());
        assertTrue(this.mobs.stream().anyMatch(mob -> mob.sensor.precomputed != null));
        SensorPrecompute.clear(scans);
        this.mobs.forEach(mob -> assertNull(mob.sensor.precomputed));
    }

    @Test
    void fewScansAreLeftToTheMobs() {
        this.mobs.subList(5, this.mobs.size()).clear();
        this.precompute();
        for (final Mob mob : this.mobs) {
            assertNull(mob.sensor.precomputed.finish(this.level, mob.box().inflate(RANGE)));
        }
    }
}
