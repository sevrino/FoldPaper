package io.papermc.paper.worldthreading;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.Vec3;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: a changed block makes exactly those mobs look for a new path which are found by looking at all mobs of the world. */
@AllFeatures
class PathingMobsTest {

    private final Random random = new Random(5L);
    private final List<TestMob> mobs = new ArrayList<>();
    private ServerLevel level;

    private final class TestMob {
        final Mob entity = mock(Mob.class, withSettings().stubOnly());
        double x, z;
        boolean added;
        TestMob vehicle;
        Navigation navigation;

        TestMob() {
            when(this.entity.getX()).thenAnswer(call -> this.x);
            when(this.entity.getZ()).thenAnswer(call -> this.z);
            when(this.entity.getOwnNavigation()).thenAnswer(call -> this.navigation);
            when(this.entity.getNavigation()).thenAnswer(call -> this.usedNavigation());
            when(this.entity.isVehicle()).thenAnswer(call -> !this.riders().isEmpty());
            when(this.entity.getPassengers()).thenAnswer(call -> this.riders());
            this.navigation = new Navigation(this.entity);
        }

        PathNavigation usedNavigation() {
            return this.vehicle == null ? this.navigation : this.vehicle.usedNavigation();
        }

        List<Entity> riders() {
            return PathingMobsTest.this.mobs.stream().filter(mob -> mob.vehicle == this).<Entity>map(mob -> mob.entity).toList();
        }

        boolean rides(final TestMob other) {
            return this == other || this.vehicle != null && this.vehicle.rides(other);
        }
    }

    private final class Navigation extends PathNavigation {
        Navigation(final Mob mob) {
            super(mob, PathingMobsTest.this.level);
        }

        @Override
        protected PathFinder createPathFinder(final int maxVisitedNodes) {
            return new PathFinder(new WalkNodeEvaluator(), 1);
        }

        @Override
        public Path createPath(final BlockPos pos, final int reachRange) {
            return PathingMobsTest.this.random.nextBoolean() ? PathingMobsTest.this.path() : null;
        }

        @Override
        protected Vec3 getTempMobPos() {
            return Vec3.ZERO;
        }

        @Override
        protected boolean canUpdatePath() {
            return true;
        }

        @Override
        public boolean canNavigateGround() {
            return true;
        }
    }

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        this.level = mock(ServerLevel.class, withSettings().stubOnly());
        final MinecraftServer server = mock(MinecraftServer.class, withSettings().stubOnly());
        when(this.level.getServer()).thenReturn(server);
        when(this.level.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());
        final long[] time = {0L};
        when(this.level.getGameTime()).thenAnswer(call -> time[0] += 7L); // so that some are too early to look again
        final Field field = ServerLevel.class.getDeclaredField("navigatingMobs");
        field.setAccessible(true);
        field.set(this.level, new PathingMobs());
        for (int i = 0; i < 30; ++i) {
            this.mobs.add(new TestMob());
        }
    }

    private Path path() {
        final int x = this.random.nextInt(40);
        final int z = this.random.nextInt(40);
        return new Path(new ArrayList<>(IntStream.range(0, this.random.nextInt(12)).mapToObj(i -> new Node(x + i, 0, z)).toList()), BlockPos.ZERO, true);
    }

    private static Map<PathNavigation, Integer> count(final List<PathNavigation> navigations) {
        final Map<PathNavigation, Integer> ret = new IdentityHashMap<>();
        navigations.forEach(navigation -> ret.merge(navigation, 1, Integer::sum));
        return ret;
    }

    @Test
    void sameAsLookingAtEveryMob() throws ReflectiveOperationException {
        final Field target = PathNavigation.class.getDeclaredField("targetPos");
        target.setAccessible(true);
        int found = 0;
        int ridden = 0;
        for (int step = 0; step < 40_000; ++step) {
            final TestMob mob = this.mobs.get(this.random.nextInt(this.mobs.size()));
            switch (this.random.nextInt(10)) {
                case 0, 1 -> mob.navigation.moveTo(this.random.nextInt(8) == 0 ? null : this.path(), 1.0);
                case 2 -> mob.navigation.stop();
                case 3 -> {
                    target.set(mob.navigation, BlockPos.ZERO);
                    mob.navigation.recomputePath();
                }
                case 4 -> {
                    final Path path = mob.navigation.getPath();
                    if (path != null) {
                        path.advance();
                    }
                }
                case 5, 6 -> {
                    mob.x = this.random.nextDouble() * 40.0;
                    mob.z = this.random.nextDouble() * 40.0;
                }
                case 7 -> {
                    final TestMob vehicle = this.mobs.get(this.random.nextInt(this.mobs.size()));
                    mob.vehicle = this.random.nextBoolean() || vehicle.rides(mob) ? null : vehicle;
                }
                case 8 -> {
                    if (mob.added) {
                        this.level.navigatingMobs.remove(mob.entity);
                    } else {
                        this.level.navigatingMobs.add(mob.entity);
                    }
                    mob.added = !mob.added;
                }
                case 9 -> {
                    if (this.random.nextInt(10) == 0) {
                        mob.navigation = new Navigation(mob.entity);
                    }
                }
            }
            final BlockPos pos = new BlockPos(this.random.nextInt(40), 0, this.random.nextInt(40));
            final List<PathNavigation> expected = new ArrayList<>();
            for (final TestMob other : this.mobs) {
                if (other.added && (other.vehicle == null || other.vehicle.added) && other.usedNavigation().shouldRecomputePath(pos)) {
                    expected.add(other.usedNavigation());
                    ridden += other.vehicle == null ? 0 : 1;
                }
            }
            // what is ridden is always in the same world
            if (this.mobs.stream().anyMatch(other -> other.added && other.vehicle != null && !other.vehicle.added)) {
                this.mobs.stream().filter(other -> other.vehicle != null && !other.vehicle.added).forEach(other -> other.vehicle = null);
                continue;
            }
            assertEquals(count(expected), count(this.level.navigatingMobs.findAffected(pos)), "step " + step);
            found += expected.size();
        }
        assertTrue(found > 5000 && ridden > 500, found + " found, " + ridden + " of them riding");
    }

    @Test
    void onlyLooksAtMobsWithAPath() {
        this.mobs.forEach(mob -> this.level.navigatingMobs.add(mob.entity));
        final int[] asked = {0};
        this.mobs.forEach(mob -> when(mob.entity.getNavigation()).thenAnswer(call -> {
            ++asked[0];
            return mob.navigation;
        }));
        this.level.navigatingMobs.findAffected(BlockPos.ZERO);
        assertEquals(0, asked[0]);
        this.mobs.getFirst().navigation.moveTo(new Path(new ArrayList<>(List.of(new Node(0, 0, 0))), BlockPos.ZERO, true), 1.0);
        assertEquals(1, this.level.navigatingMobs.findAffected(BlockPos.ZERO).size());
        assertEquals(1, asked[0]);
    }

    /** Stands for the navigation of a plugin, which needs no path to be affected. */
    public static final class Always extends PathNavigation {
        public Always(final Mob mob, final Level level) {
            super(mob, level);
        }

        @Override
        protected PathFinder createPathFinder(final int maxVisitedNodes) {
            return new PathFinder(new WalkNodeEvaluator(), 1);
        }

        @Override
        public boolean shouldRecomputePath(final BlockPos pos) {
            return true;
        }

        @Override
        protected Vec3 getTempMobPos() {
            return Vec3.ZERO;
        }

        @Override
        protected boolean canUpdatePath() {
            return true;
        }

        @Override
        public boolean canNavigateGround() {
            return true;
        }
    }

    @Test
    void navigationOfAPluginIsAlwaysAsked() throws Exception {
        final class Loader extends ClassLoader {
            Class<?> define(final byte[] bytes) {
                return this.defineClass(null, bytes, 0, bytes.length);
            }

            Loader() {
                super(PathingMobsTest.class.getClassLoader());
            }
        }
        final byte[] bytes;
        try (final InputStream in = PathingMobsTest.class.getResourceAsStream("PathingMobsTest$Always.class")) {
            bytes = in.readAllBytes();
        }
        final Mob mob = this.mobs.getFirst().entity;
        this.level.navigatingMobs.add(mob);
        assertEquals(List.of(), this.level.navigatingMobs.findAffected(BlockPos.ZERO));
        final PathNavigation foreign = (PathNavigation) new Loader().define(bytes).getConstructor(Mob.class, Level.class).newInstance(mob, this.level);
        when(mob.getNavigation()).thenReturn(foreign);
        assertEquals(List.of(foreign), this.level.navigatingMobs.findAffected(BlockPos.ZERO));
    }
}
