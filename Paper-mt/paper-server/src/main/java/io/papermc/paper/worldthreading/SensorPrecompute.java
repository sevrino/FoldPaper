package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * Searches and sorts the surroundings of mobs on several threads before the entities of a world are
 * ticked, while nothing in the world changes. This also helps if all mobs are in one place.
 *
 * <p>The result is a list of candidates. When the mob is ticked they are filtered and sorted again by
 * where they are at that time, which is cheap as they are almost sorted. Only something which appears
 * nearby, or moves further than {@link #MARGIN}, earlier in the same tick is noticed by the next scan.
 */
public final class SensorPrecompute {

    public static final boolean ENABLED = WorldTickCoordinator.ENABLED && WorldTickCoordinator.THREADS > 1 && Boolean.parseBoolean(System.getProperty("paper.compute-threading", "true"));
    /** Compares every result with a search done at that time, for testing. */
    private static final boolean VERIFY = Boolean.getBoolean("paper.compute-threading.verify");
    private static final java.util.concurrent.atomic.LongAdder MISMATCHES = new java.util.concurrent.atomic.LongAdder();
    private static final int MIN_SCANS = 16;
    private static final double MARGIN = 2.0;

    private static volatile long scans;
    private static final java.util.concurrent.atomic.LongAdder USED = new java.util.concurrent.atomic.LongAdder();

    private SensorPrecompute() {}

    public static final class Scan {
        private final LivingEntity body;
        private final NearestLivingEntitySensor<?> sensor;
        private final AABB box;
        private final int tick = MinecraftServer.currentTick;
        private @Nullable List<LivingEntity> candidates;

        private Scan(final LivingEntity body, final NearestLivingEntitySensor<?> sensor) {
            this.body = body;
            this.sensor = sensor;
            // attributes are computed lazily, so this must not be left to the workers
            this.box = body.getBoundingBox().inflate(body.getAttributeValue(Attributes.FOLLOW_RANGE) + MARGIN);
        }

        private void verify(final ServerLevel level, final AABB currentBox, final List<LivingEntity> actual) {
            final List<LivingEntity> expected = level.getEntitiesOfClass(LivingEntity.class, currentBox, mob -> mob != this.body && mob.isAlive());
            expected.sort(Comparator.comparingDouble(this.body::distanceToSqr));
            boolean same = expected.size() == actual.size() && new java.util.HashSet<>(expected).equals(new java.util.HashSet<>(actual));
            for (int i = 0; same && i < expected.size(); ++i) { // equally distant ones may be swapped
                same = this.body.distanceToSqr(expected.get(i)) == this.body.distanceToSqr(actual.get(i));
            }
            if (!same) {
                MISMATCHES.increment();
            }
        }

        private void compute() {
            final List<Entity> found = new ArrayList<>();
            // the lookup by class is not read-only, it creates missing collections
            this.body.level().moonrise$getEntityLookup().getEntities(this.body, this.box, found, entity -> entity instanceof LivingEntity && entity.isAlive());
            final List<LivingEntity> ret = new ArrayList<>(found.size());
            for (final Entity entity : found) {
                ret.add((LivingEntity)entity);
            }
            ret.sort(Comparator.comparingDouble(this.body::distanceToSqr));
            this.candidates = ret;
        }

        /** @return what a search done now finds, or null if this is outdated */
        public @Nullable List<LivingEntity> finish(final ServerLevel level, final AABB currentBox) {
            if (this.tick != MinecraftServer.currentTick || this.candidates == null || this.body.level() != level || !contains(this.box, currentBox)) {
                return null;
            }
            final List<LivingEntity> ret = new ArrayList<>(this.candidates.size());
            for (final LivingEntity candidate : this.candidates) {
                if (candidate.isAlive() && candidate.level() == level && candidate.getBoundingBox().intersects(currentBox)) {
                    ret.add(candidate);
                }
            }
            ret.sort(Comparator.comparingDouble(this.body::distanceToSqr));
            USED.increment();
            if (VERIFY) {
                this.verify(level, currentBox, ret);
            }
            return ret;
        }
    }

    public static long getMismatches() {
        return MISMATCHES.sum();
    }

    private static boolean contains(final AABB outer, final AABB inner) {
        return outer.minX <= inner.minX && outer.minY <= inner.minY && outer.minZ <= inner.minZ
            && outer.maxX >= inner.maxX && outer.maxY >= inner.maxY && outer.maxZ >= inner.maxZ;
    }

    public static long getScans() {
        return scans;
    }

    public static long getUsed() {
        return USED.sum();
    }

    public static void clear(final List<Scan> scans) {
        // mobs which were not ticked would keep everything around them from being collected
        for (final Scan scan : scans) {
            scan.sensor.precomputed = null;
        }
    }

    private static @Nullable NearestLivingEntitySensor<?> dueSensor(final Entity entity) {
        if (!(entity instanceof final LivingEntity body) || body.isRemoved()
            || !(body.defaultActivationState || body.activatedTick >= MinecraftServer.currentTick)) {
            return null;
        }
        final NearestLivingEntitySensor<?> sensor = body.getBrain().nearestLivingEntitySensor();
        return sensor != null && sensor.isDue() ? sensor : null;
    }

    private static void addDue(final Entity entity, final List<Scan> pending) {
        final NearestLivingEntitySensor<?> sensor = dueSensor(entity);
        if (sensor != null) {
            final Scan scan = new Scan((LivingEntity)entity, sensor);
            sensor.precomputed = scan;
            pending.add(scan);
        }
    }

    /** Must be called by the thread ticking the world, right before ticking {@code entities}. @return what must be given to {@link #clear} after it */
    public static List<Scan> run(final List<Entity> entities) {
        final int count = entities.size();
        final List<Scan> pending = new ArrayList<>();
        if (WorldTickCoordinator.canShareReads(count)) {
            // nearly all are not due, but finding out means loading each of them from memory
            final boolean[] due = new boolean[count];
            WorldTickCoordinator.share(count, i -> {
                final Entity entity = entities.get(i);
                due[i] = PluginCode.isForeign(entity) || dueSensor(entity) != null;
            });
            for (int i = 0; i < count; ++i) {
                if (due[i]) {
                    addDue(entities.get(i), pending);
                }
            }
        } else {
            for (int i = 0; i < count; ++i) {
                addDue(entities.get(i), pending);
            }
        }
        if (pending.size() < MIN_SCANS) {
            return pending; // scans which were not computed are ignored
        }
        scans += pending.size();
        final AtomicInteger next = new AtomicInteger();
        // The calling thread does not park, so no other world can get exclusive access before this is done
        WorldTickCoordinator.runReadOnly(pending.size(), next, index -> pending.get(index).compute());
        return pending;
    }
}
