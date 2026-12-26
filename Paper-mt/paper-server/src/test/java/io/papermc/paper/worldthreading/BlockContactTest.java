package io.papermc.paper.worldthreading;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.InsideBlockEffectType;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: entities are affected by the same blocks in the same order, with fewer temporary objects. */
@AllFeatures
class BlockContactTest {

    private record Visit(BlockPos pos, int iteration) {}

    private interface Walk {
        boolean run(Vec3 from, Vec3 to, AABB box, BlockGetter.BlockStepVisitor visitor);
    }

    private static List<Visit> visits(final Walk walk, final Vec3 from, final Vec3 to, final AABB box, final int stopAt, final boolean[] result) {
        final List<Visit> ret = new ArrayList<>();
        result[0] = walk.run(from, to, box, (pos, iteration) -> {
            ret.add(new Visit(pos.immutable(), iteration));
            return ret.size() != stopAt;
        });
        return ret;
    }

    @Test
    void movingBoxesTouchTheSameBlocksInTheSameOrder() {
        final double[] speeds = {0.0, 1.0E-6, 0.08, 0.4, 1.0, 6.0, 40.0};
        final double[] sizes = {0.25, 0.6, 0.9, 1.0, 1.95, 4.0};
        int resting = 0, same = 0, further = 0, stopped = 0;
        for (int seed = 0; seed < 60_000; ++seed) {
            final Random random = new Random(seed);
            final double scale = random.nextInt(8) == 0 ? 1.0E6 : 40.0;
            final Vec3 from = new Vec3(coordinate(random, scale), coordinate(random, 40.0), coordinate(random, scale));
            final double speed = speeds[random.nextInt(speeds.length)];
            final Vec3 to = from.add(delta(random, speed), delta(random, speed), delta(random, speed));
            final double width = sizes[random.nextInt(sizes.length)], height = sizes[random.nextInt(sizes.length)];
            final AABB box = new AABB(to.x - width / 2, to.y, to.z - width / 2, to.x + width / 2, to.y + height, to.z + width / 2).deflate(1.0E-5F);
            final boolean[] expectedResult = new boolean[1], result = new boolean[1];
            final List<Visit> all = visits(BlockContactTest::forEachBlockIntersectedBetween, from, to, box, -1, expectedResult);
            assertEquals(all, visits(BlockGetter::forEachBlockIntersectedBetween, from, to, box, -1, result), "seed " + seed);
            assertEquals(expectedResult[0], result[0], "seed " + seed);
            final int stopAt = 1 + random.nextInt(all.size());
            assertEquals(visits(BlockContactTest::forEachBlockIntersectedBetween, from, to, box, stopAt, expectedResult),
                visits(BlockGetter::forEachBlockIntersectedBetween, from, to, box, stopAt, result), "stopped, seed " + seed);
            assertEquals(expectedResult[0], result[0], "stopped, seed " + seed);
            stopped += result[0] ? 0 : 1;
            if (to.subtract(from).lengthSqr() < Mth.square(1.0E-5F)) {
                ++resting;
            } else if (all.getLast().iteration() == 0) {
                ++same;
            } else {
                ++further;
            }
        }
        assertTrue(resting > 5_000 && same > 5_000 && further > 5_000 && stopped > 5_000, resting + " " + same + " " + further + " " + stopped);
    }

    /** Often exactly at the edge of a block. */
    private static double coordinate(final Random random, final double scale) {
        final double ret = (random.nextDouble() - 0.5) * scale;
        return random.nextInt(3) == 0 ? Math.floor(ret) : random.nextInt(5) == 0 ? Math.floor(ret) + 0.5 : ret;
    }

    private static double delta(final Random random, final double speed) {
        return random.nextInt(3) == 0 ? 0.0 : random.nextInt(6) == 0 ? Math.rint((random.nextDouble() - 0.5) * 2.0 * speed) : (random.nextDouble() - 0.5) * 2.0 * speed;
    }

    /** The collector of Paper. */
    private static final class Reference implements InsideBlockEffectApplier {
        private static final InsideBlockEffectType[] APPLY_ORDER = InsideBlockEffectType.values();
        private final Map<InsideBlockEffectType, Consumer<Entity>> effectsInStep = new java.util.EnumMap<>(InsideBlockEffectType.class);
        private final Map<InsideBlockEffectType, List<Consumer<Entity>>> beforeEffectsInStep = Util.makeEnumMap(InsideBlockEffectType.class, type -> new ArrayList<>());
        private final Map<InsideBlockEffectType, List<Consumer<Entity>>> afterEffectsInStep = Util.makeEnumMap(InsideBlockEffectType.class, type -> new ArrayList<>());
        private final List<Consumer<Entity>> finalEffects = new ArrayList<>();
        private int lastStep = -1;
        private final List<Object> log;
        private BlockPos pos;

        private Reference(final List<Object> log) {
            this.log = log;
        }

        private void advanceStep(final int step, final BlockPos pos) {
            this.pos = pos;
            if (this.lastStep != step) {
                this.lastStep = step;
                this.flushStep();
            }
        }

        private void applyAndClear(final Entity entity) {
            this.flushStep();
            for (final Consumer<Entity> effect : this.finalEffects) {
                if (!entity.isAlive()) {
                    break;
                }
                effect.accept(entity);
            }
            this.finalEffects.clear();
            this.lastStep = -1;
        }

        private void flushStep() {
            for (InsideBlockEffectType type : APPLY_ORDER) {
                List<Consumer<Entity>> beforeEffects = this.beforeEffectsInStep.get(type);
                this.finalEffects.addAll(beforeEffects);
                beforeEffects.clear();
                if (this.effectsInStep.remove(type) instanceof final Consumer<Entity> recordedEffect) { // Paper - track position inside effect was triggered on - better than null check to avoid diff.
                    this.finalEffects.add(recordedEffect); // Paper - track position inside effect was triggered on
                }

                List<Consumer<Entity>> afterEffects = this.afterEffectsInStep.get(type);
                this.finalEffects.addAll(afterEffects);
                afterEffects.clear();
            }
        }


        @Override
        public void apply(final InsideBlockEffectType type) {
            final BlockPos at = this.pos;
            this.effectsInStep.put(type, entity -> this.log.add(List.of(type, at)));
        }

        @Override
        public void runBefore(final InsideBlockEffectType type, final Consumer<Entity> effect) {
            this.beforeEffectsInStep.get(type).add(effect);
        }

        @Override
        public void runAfter(final InsideBlockEffectType type, final Consumer<Entity> effect) {
            this.afterEffectsInStep.get(type).add(effect);
        }
    }

    @Test
    void effectsAreAppliedInTheSameOrder() throws ReflectiveOperationException {
        final InsideBlockEffectType[] types = InsideBlockEffectType.values();
        final Entity entity = mock(Entity.class, withSettings().stubOnly());
        when(entity.isAlive()).thenReturn(true);
        final var pending = InsideBlockEffectApplier.StepBasedCollector.class.getDeclaredField("finalEffects");
        pending.setAccessible(true);
        final List<Object> expected = new ArrayList<>(), actual = new ArrayList<>();
        final Reference reference = new Reference(expected);
        final InsideBlockEffectApplier.StepBasedCollector collector = new InsideBlockEffectApplier.StepBasedCollector(); // kept by the entity between ticks
        int effects = 0, without = 0;
        for (int seed = 0; seed < 20_000; ++seed) {
            final Random random = new Random(seed);
            for (int i = 0, steps = random.nextInt(6), step = 0; i < steps; ++i) {
                step += random.nextInt(2);
                final BlockPos pos = new BlockPos(seed, step, i);
                reference.advanceStep(step, pos);
                collector.advanceStep(step, pos);
                for (int count = random.nextInt(8) - 4; count > 0; --count) {
                    final InsideBlockEffectType type = types[random.nextInt(types.length)];
                    final String name = seed + "/" + i + "/" + count;
                    switch (random.nextInt(3)) {
                        case 0 -> {
                            reference.apply(type);
                            collector.apply(type);
                        }
                        case 1 -> {
                            reference.runBefore(type, ignored -> expected.add(name));
                            collector.runBefore(type, ignored -> actual.add(name));
                        }
                        default -> {
                            reference.runAfter(type, ignored -> expected.add(name));
                            collector.runAfter(type, ignored -> actual.add(name));
                        }
                    }
                }
            }
            collector.advanceStep(100, BlockPos.ZERO);
            reference.advanceStep(100, BlockPos.ZERO);
            // the effects of types would act on the entity, so only compare which they are and where
            final List<Consumer<Entity>> list = (List<Consumer<Entity>>) pending.get(collector);
            list.replaceAll(effect -> effect instanceof final Record recorded ? ignored -> actual.add(describe(recorded, types)) : effect);
            reference.applyAndClear(entity);
            collector.applyAndClear(entity);
            assertEquals(expected, actual, "seed " + seed);
            effects += expected.size();
            without += expected.isEmpty() ? 1 : 0;
            expected.clear();
            actual.clear();
        }
        assertTrue(effects > 10_000 && without > 2_000, effects + " " + without);
    }

    private static Object describe(final Record effect, final InsideBlockEffectType[] types) {
        try {
            final var components = effect.getClass().getRecordComponents();
            final Object[] values = new Object[2];
            for (int i = 0; i < 2; ++i) {
                components[i].getAccessor().setAccessible(true);
                values[i] = components[i].getAccessor().invoke(effect);
            }
            for (final InsideBlockEffectType type : types) {
                if (type.effect() == values[1]) {
                    return List.of(type, values[0]);
                }
            }
            throw new AssertionError("unknown effect");
        } catch (final ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    // The search of Paper
    private static boolean forEachBlockIntersectedBetween(final Vec3 from, final Vec3 to, final AABB aabbAtTarget, final BlockGetter.BlockStepVisitor visitor) {
        Vec3 travel = to.subtract(from);
        if (travel.lengthSqr() < Mth.square(1.0E-5F)) {
            for (BlockPos blockPos : BlockPos.betweenClosed(aabbAtTarget)) {
                if (!visitor.visit(blockPos, 0)) {
                    return false;
                }
            }

            return true;
        } else {
            LongSet visitedBlocks = new LongOpenHashSet();

            for (BlockPos blockPos : BlockPos.betweenCornersInDirection(aabbAtTarget.move(travel.scale(-1.0)), travel)) {
                if (!visitor.visit(blockPos, 0)) {
                    return false;
                }

                visitedBlocks.add(blockPos.asLong());
            }

            int iterations = addCollisionsAlongTravel(visitedBlocks, travel, aabbAtTarget, visitor);
            if (iterations < 0) {
                return false;
            }

            for (BlockPos blockPos : BlockPos.betweenCornersInDirection(aabbAtTarget, travel)) {
                if (visitedBlocks.add(blockPos.asLong()) && !visitor.visit(blockPos, iterations + 1)) {
                    return false;
                }
            }

            return true;
        }
    }

    private static int addCollisionsAlongTravel(
        final LongSet visitedBlocks, final Vec3 deltaMove, final AABB aabbAtTarget, final BlockGetter.BlockStepVisitor visitor
    ) {
        double boxSizeX = aabbAtTarget.getXsize();
        double boxSizeY = aabbAtTarget.getYsize();
        double boxSizeZ = aabbAtTarget.getZsize();
        Vec3i cornerDir = getFurthestCorner(deltaMove);
        Vec3 toCenter = aabbAtTarget.getCenter();
        Vec3 toCorner = new Vec3(
            toCenter.x() + boxSizeX * 0.5 * cornerDir.getX(),
            toCenter.y() + boxSizeY * 0.5 * cornerDir.getY(),
            toCenter.z() + boxSizeZ * 0.5 * cornerDir.getZ()
        );
        Vec3 fromCorner = toCorner.subtract(deltaMove);
        int cornerVisitedBlockX = Mth.floor(fromCorner.x);
        int cornerVisitedBlockY = Mth.floor(fromCorner.y);
        int cornerVisitedBlockZ = Mth.floor(fromCorner.z);
        int signX = Mth.sign(deltaMove.x);
        int signY = Mth.sign(deltaMove.y);
        int signZ = Mth.sign(deltaMove.z);
        double tDeltaX = signX == 0 ? Double.MAX_VALUE : signX / deltaMove.x;
        double tDeltaY = signY == 0 ? Double.MAX_VALUE : signY / deltaMove.y;
        double tDeltaZ = signZ == 0 ? Double.MAX_VALUE : signZ / deltaMove.z;
        double tX = tDeltaX * (signX > 0 ? 1.0 - Mth.frac(fromCorner.x) : Mth.frac(fromCorner.x));
        double tY = tDeltaY * (signY > 0 ? 1.0 - Mth.frac(fromCorner.y) : Mth.frac(fromCorner.y));
        double tZ = tDeltaZ * (signZ > 0 ? 1.0 - Mth.frac(fromCorner.z) : Mth.frac(fromCorner.z));
        int iterations = 0;

        while (tX <= 1.0 || tY <= 1.0 || tZ <= 1.0) {
            if (tX < tY) {
                if (tX < tZ) {
                    cornerVisitedBlockX += signX;
                    tX += tDeltaX;
                } else {
                    cornerVisitedBlockZ += signZ;
                    tZ += tDeltaZ;
                }
            } else if (tY < tZ) {
                cornerVisitedBlockY += signY;
                tY += tDeltaY;
            } else {
                cornerVisitedBlockZ += signZ;
                tZ += tDeltaZ;
            }

            Optional<Vec3> hitPointOpt = AABB.clip(
                cornerVisitedBlockX,
                cornerVisitedBlockY,
                cornerVisitedBlockZ,
                cornerVisitedBlockX + 1,
                cornerVisitedBlockY + 1,
                cornerVisitedBlockZ + 1,
                fromCorner,
                toCorner
            );
            if (!hitPointOpt.isEmpty()) {
                iterations++;
                Vec3 hitPoint = hitPointOpt.get();
                double cornerHitX = Math.clamp(hitPoint.x, cornerVisitedBlockX + 1.0E-5F, cornerVisitedBlockX + 1.0 - 1.0E-5F);
                double cornerHitY = Math.clamp(hitPoint.y, cornerVisitedBlockY + 1.0E-5F, cornerVisitedBlockY + 1.0 - 1.0E-5F);
                double cornerHitZ = Math.clamp(hitPoint.z, cornerVisitedBlockZ + 1.0E-5F, cornerVisitedBlockZ + 1.0 - 1.0E-5F);
                int oppositeCornerX = Mth.floor(cornerHitX - boxSizeX * cornerDir.getX());
                int oppositeCornerY = Mth.floor(cornerHitY - boxSizeY * cornerDir.getY());
                int oppositeCornerZ = Mth.floor(cornerHitZ - boxSizeZ * cornerDir.getZ());
                int currentIteration = iterations;

                for (BlockPos pos : BlockPos.betweenCornersInDirection(
                    cornerVisitedBlockX, cornerVisitedBlockY, cornerVisitedBlockZ, oppositeCornerX, oppositeCornerY, oppositeCornerZ, deltaMove
                )) {
                    if (visitedBlocks.add(pos.asLong()) && !visitor.visit(pos, currentIteration)) {
                        return -1;
                    }
                }
            }
        }

        return iterations;
    }

    private static Vec3i getFurthestCorner(final Vec3 direction) {
        double xDot = Math.abs(Vec3.X_AXIS.dot(direction));
        double yDot = Math.abs(Vec3.Y_AXIS.dot(direction));
        double zDot = Math.abs(Vec3.Z_AXIS.dot(direction));
        int xSign = direction.x >= 0.0 ? 1 : -1;
        int ySign = direction.y >= 0.0 ? 1 : -1;
        int zSign = direction.z >= 0.0 ? 1 : -1;
        if (xDot <= yDot && xDot <= zDot) {
            return new Vec3i(-xSign, -zSign, ySign);
        } else {
            return yDot <= zDot ? new Vec3i(zSign, -ySign, -xSign) : new Vec3i(-ySign, xSign, -zSign);
        }
    }
}
