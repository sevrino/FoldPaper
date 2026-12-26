package io.papermc.paper.worldthreading;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.schedule.Activity;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: behaviors walked in arrays run exactly like the ones walked in the maps, and plugins can still change the maps. */
@AllFeatures
class BrainBehaviorOrderTest {

    private static final Activity[] ACTIVITIES = {Activity.CORE, Activity.IDLE, Activity.WORK, Activity.PLAY, Activity.REST, Activity.MEET, Activity.PANIC};
    private final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());

    /** Starts, stops, and changes the activity in the middle of a tick, depending only on its own random numbers. */
    private static final class Recorded implements BehaviorControl<LivingEntity> {
        private final int id;
        private final Brain<LivingEntity> brain;
        private final Random random;
        private final List<String> calls;
        private Behavior.Status status = Behavior.Status.STOPPED;

        private Recorded(final int id, final long seed, final Brain<LivingEntity> brain, final List<String> calls) {
            this.id = id;
            this.brain = brain;
            this.random = new Random(seed);
            this.calls = calls;
        }

        @Override
        public Behavior.Status getStatus() {
            return this.status;
        }

        @Override
        public Set<MemoryModuleType<?>> getRequiredMemories() {
            return Set.of();
        }

        @Override
        public boolean tryStart(final ServerLevel level, final LivingEntity body, final long timestamp) {
            this.calls.add("try " + this.id);
            if (this.random.nextInt(8) == 0) {
                this.brain.setActiveActivityIfPossible(ACTIVITIES[this.random.nextInt(ACTIVITIES.length)]);
            }
            if (this.random.nextInt(3) != 0) {
                return false;
            }
            this.status = Behavior.Status.RUNNING;
            return true;
        }

        @Override
        public void tickOrStop(final ServerLevel level, final LivingEntity body, final long timestamp) {
            this.calls.add("tick " + this.id);
            if (this.random.nextInt(3) == 0) {
                this.doStop(level, body, timestamp);
            }
        }

        @Override
        public void doStop(final ServerLevel level, final LivingEntity body, final long timestamp) {
            this.calls.add("stop " + this.id);
            this.status = Behavior.Status.STOPPED;
        }

        @Override
        public String debugString() {
            return "recorded " + this.id;
        }
    }

    private static void addRandom(final Brain<LivingEntity> brain, final Random random, final int firstId, final List<String> calls) {
        int id = firstId;
        for (final Activity activity : ACTIVITIES) {
            final ImmutableList.Builder<Pair<Integer, BehaviorControl<LivingEntity>>> behaviors = ImmutableList.builder();
            for (int i = random.nextInt(5); i > 0; --i) {
                behaviors.add(Pair.of(random.nextInt(6), new Recorded(id++, random.nextLong(), brain, calls)));
            }
            brain.addActivity(activity, behaviors.build(), Set.of(), Set.of());
        }
    }

    /** What a plugin does which gets the behaviors of a mob by reflection. */
    @SuppressWarnings("unchecked")
    private static Map<Integer, Map<Activity, Set<BehaviorControl<? super LivingEntity>>>> maps(final Brain<LivingEntity> brain) throws ReflectiveOperationException {
        final Field field = Brain.class.getDeclaredField("availableBehaviorsByPriority");
        field.setAccessible(true);
        return (Map<Integer, Map<Activity, Set<BehaviorControl<? super LivingEntity>>>>) field.get(brain);
    }

    @Test
    void runsInTheOrderOfTheMaps() throws ReflectiveOperationException {
        int called = 0;
        for (int seed = 0; seed < 300; ++seed) {
            final List<String> arrayCalls = new ArrayList<>();
            final List<String> mapCalls = new ArrayList<>();
            final Brain<LivingEntity> arrays = new Brain<>();
            final Brain<LivingEntity> viaMaps = new Brain<>();
            addRandom(arrays, new Random(seed), 0, arrayCalls);
            addRandom(viaMaps, new Random(seed), 0, mapCalls);
            maps(viaMaps).size(); // from now on this one walks the maps as before
            for (int tick = 0; tick < 40; ++tick) {
                if (tick == 15) { // behaviors added later have to be found as well
                    addRandom(arrays, new Random(seed + 1000), 100, arrayCalls);
                    addRandom(viaMaps, new Random(seed + 1000), 100, mapCalls);
                }
                if (tick == 30) {
                    arrays.removeAllBehaviors();
                    viaMaps.removeAllBehaviors();
                    addRandom(arrays, new Random(seed + 2000), 200, arrayCalls);
                    addRandom(viaMaps, new Random(seed + 2000), 200, mapCalls);
                }
                arrays.tick(this.level, null);
                viaMaps.tick(this.level, null);
                assertEquals(names(viaMaps), names(arrays));
            }
            assertEquals(mapCalls, arrayCalls, "seed " + seed);
            called += arrayCalls.size();
        }
        assertTrue(called > 10_000, "only " + called);
    }

    private static List<String> names(final Brain<LivingEntity> brain) {
        return brain.getRunningBehaviors().stream().map(BehaviorControl::debugString).toList();
    }

    @Test
    void seesChangesMadeByPluginsAtAnyTime() throws ReflectiveOperationException {
        final List<String> calls = new ArrayList<>();
        final Brain<LivingEntity> brain = new Brain<>();
        brain.addActivity(Activity.CORE, ImmutableList.of(Pair.of(0, new Recorded(1, 1, brain, calls)), Pair.of(0, new Recorded(2, 2, brain, calls))), Set.of(), Set.of());
        brain.setActiveActivityIfPossible(Activity.CORE);
        brain.tick(this.level, null);
        assertTrue(calls.contains("try 1") && calls.contains("try 2"));

        // kept from here on, and changed between ticks without asking the brain again
        final Set<BehaviorControl<? super LivingEntity>> core = maps(brain).get(0).get(Activity.CORE);
        brain.tick(this.level, null);
        core.clear();
        calls.clear();
        brain.tick(this.level, null);
        assertEquals(List.of(), calls);
        core.add(new Recorded(3, 3, brain, calls)); // as many as another one had before
        brain.tick(this.level, null);
        assertTrue(calls.contains("try 3"), calls.toString());
    }

    @Test
    void seesMapsReplacedByPlugins() throws ReflectiveOperationException {
        final List<String> calls = new ArrayList<>();
        final Brain<LivingEntity> brain = new Brain<>();
        brain.addActivity(Activity.CORE, ImmutableList.of(Pair.of(0, new Recorded(1, 1, brain, calls))), Set.of(), Set.of());
        brain.setActiveActivityIfPossible(Activity.CORE);
        brain.tick(this.level, null);
        final Field field = Brain.class.getDeclaredField("availableBehaviorsByPriority");
        field.setAccessible(true);
        field.set(brain, new java.util.TreeMap<>());
        calls.clear();
        brain.tick(this.level, null);
        assertEquals(List.of(), calls);
        brain.addActivity(Activity.CORE, ImmutableList.of(Pair.of(0, new Recorded(2, 2, brain, calls))), Set.of(), Set.of());
        brain.tick(this.level, null);
        assertTrue(calls.contains("try 2"), calls.toString());
    }

    @Test
    void stopsAllRunningBehaviors() {
        final List<String> calls = new ArrayList<>();
        final Brain<LivingEntity> brain = new Brain<>();
        addRandom(brain, new Random(5), 0, calls);
        final LivingEntity body = mock(LivingEntity.class, withSettings().stubOnly());
        when(body.level()).thenReturn(this.level);
        for (int i = 0; i < 20; ++i) {
            brain.tick(this.level, body);
        }
        final int running = brain.getRunningBehaviors().size();
        assertTrue(running > 0);
        calls.clear();
        brain.stopAll(this.level, body);
        assertEquals(running, calls.size());
        assertTrue(brain.getRunningBehaviors().isEmpty());
    }
}
