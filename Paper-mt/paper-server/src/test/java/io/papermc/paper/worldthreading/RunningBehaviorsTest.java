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
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.GateBehavior;
import net.minecraft.world.entity.ai.behavior.OneShot;
import net.minecraft.world.entity.schedule.Activity;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: the behaviors of the server report when they start, and the brain finds the same running ones as by looking at all. */
@AllFeatures
class RunningBehaviorsTest {

    private final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());

    private static OneShot<LivingEntity> oneShot(final String name, final Random random, final List<String> calls) {
        return new OneShot<>() {
            @Override
            public boolean trigger(final ServerLevel level, final LivingEntity body, final long timestamp) {
                calls.add("try " + name);
                return random.nextInt(4) == 0;
            }

            @Override
            public Set<net.minecraft.world.entity.ai.memory.MemoryModuleType<?>> getRequiredMemories() {
                return Set.of();
            }

            @Override
            public String debugString() {
                return name;
            }
        };
    }

    private static BehaviorControl<LivingEntity> gate(final Random random, final List<String> calls, final String name) {
        return new GateBehavior<>(Map.of(), Set.of(), GateBehavior.OrderPolicy.ORDERED, GateBehavior.RunningPolicy.TRY_ALL,
            List.of(Pair.of(oneShot(name + "a", random, calls), 1), Pair.of(oneShot(name + "b", random, calls), 1))) {
            @Override
            public String debugString() {
                return name;
            }
        };
    }

    private static Brain<LivingEntity> brain(final List<BehaviorControl<LivingEntity>> behaviors) {
        final Brain<LivingEntity> brain = new Brain<>();
        final ImmutableList.Builder<Pair<Integer, BehaviorControl<LivingEntity>>> list = ImmutableList.builder();
        for (int i = 0; i < behaviors.size(); ++i) {
            list.add(Pair.of(i % 7, behaviors.get(i)));
        }
        brain.addActivity(Activity.CORE, list.build(), Set.of(), Set.of());
        return brain;
    }

    private static List<String> names(final Brain<LivingEntity> brain) {
        return brain.getRunningBehaviors().stream().map(BehaviorControl::debugString).toList();
    }

    private static RunningBehaviors running(final Brain<LivingEntity> brain) throws ReflectiveOperationException {
        final Field field = Brain.class.getDeclaredField("runningBehaviors");
        field.setAccessible(true);
        return (RunningBehaviors) field.get(brain);
    }

    private static void walkMaps(final Brain<LivingEntity> brain) throws ReflectiveOperationException {
        final Field field = Brain.class.getDeclaredField("availableBehaviorsByPriority");
        field.setAccessible(true);
        ((Map<?, ?>) field.get(brain)).size();
    }

    @Test
    void findsTheSameRunningBehaviors() throws ReflectiveOperationException {
        int found = 0;
        for (int seed = 0; seed < 100; ++seed) {
            final List<List<String>> calls = List.of(new ArrayList<>(), new ArrayList<>());
            final List<Brain<LivingEntity>> brains = new ArrayList<>();
            final List<List<BehaviorControl<LivingEntity>>> all = new ArrayList<>();
            for (int which = 0; which < 2; ++which) {
                final Random random = new Random(seed);
                final List<BehaviorControl<LivingEntity>> behaviors = new ArrayList<>();
                for (int i = 0; i < 150; ++i) { // more than fit into two longs
                    behaviors.add(i % 5 == 0 ? gate(random, calls.get(which), "g" + i) : oneShot("o" + i, random, calls.get(which)));
                }
                all.add(behaviors);
                brains.add(brain(behaviors));
            }
            walkMaps(brains.get(1)); // the one to compare with
            final Random outside = new Random(seed);
            for (int tick = 0; tick < 20; ++tick) {
                brains.forEach(brain -> brain.tick(this.level, null));
                final int[] started = outside.ints(8, 0, 150).toArray(); // by someone else than the brain
                final int stopped = started[3];
                all.forEach(behaviors -> {
                    for (final int i : started) {
                        behaviors.get(i).tryStart(this.level, null, 0L);
                    }
                    behaviors.get(stopped).doStop(this.level, null, 0L);
                });
                assertEquals(names(brains.get(1)), names(brains.get(0)), "seed " + seed + " tick " + tick);
                found += names(brains.get(0)).size();
            }
            assertEquals(calls.get(1), calls.get(0));
            assertTrue(running(brains.get(0)).complete());
        }
        assertTrue(found > 1000, "only " + found);
    }

    @Test
    void looksAtAllWhenABehaviorIsShared() throws ReflectiveOperationException {
        final List<String> calls = new ArrayList<>();
        final Random always = new Random() {
            @Override
            public int nextInt(final int bound) {
                return 0;
            }
        };
        final OneShot<LivingEntity> shared = oneShot("shared", always, calls); // like the ones of armadillos and wardens
        final Brain<LivingEntity> first = brain(List.of(shared));
        assertEquals(List.of(), names(first));
        assertTrue(running(first).complete());
        final Brain<LivingEntity> second = brain(List.of(shared));
        assertEquals(List.of(), names(second));
        shared.tryStart(this.level, null, 0L);
        assertEquals(List.of("shared"), names(first));
        assertEquals(List.of("shared"), names(second));

        final OneShot<LivingEntity> twice = oneShot("twice", always, calls);
        final Brain<LivingEntity> brain = brain(List.of(twice, twice)); // of different priority
        assertEquals(List.of(), names(brain));
        twice.tryStart(this.level, null, 0L);
        assertEquals(List.of("twice", "twice"), names(brain));

        brain.addActivity(Activity.IDLE, ImmutableList.of(), Set.of(), Set.of());
        final Brain<LivingEntity> alone = brain(List.of(oneShot("alone", always, calls)));
        names(alone);
        alone.addActivity(Activity.IDLE, ImmutableList.of(Pair.of(0, oneShot("later", always, calls))), Set.of(), Set.of());
        names(alone);
        assertTrue(running(alone).complete(), "collecting the behaviors again is no sharing");
    }

    @Test
    void sharedBehaviorsDoNotKeepAnEntity() throws ReflectiveOperationException {
        for (final Class<?> type : new Class<?>[]{RunningBehaviors.class, RunningBehaviors.Slot.class}) {
            for (final Field field : type.getDeclaredFields()) {
                assertNotEquals(Brain.class, field.getType());
            }
        }
        final Brain<LivingEntity> brain = brain(List.of(oneShot("one", new Random(1), new ArrayList<>())));
        names(brain);
        final Field entity = RunningBehaviors.class.getDeclaredField("entity");
        entity.setAccessible(true);
        assertSame(Object.class, entity.get(running(brain)).getClass());
    }
}
