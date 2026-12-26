package io.papermc.paper.worldthreading;

import com.google.common.collect.ImmutableMap;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.declarative.BehaviorBuilder;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemorySlot;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: brains find the same memories by index as in the map, which plugins can still use. */
@AllFeatures
class MemoryLookupTest {

    private static final List<MemoryModuleType<?>> TYPES = List.copyOf(BuiltInRegistries.MEMORY_MODULE_TYPE.stream().toList());

    private static final LivingEntity RANDOM_BODY = mock(LivingEntity.class, withSettings().stubOnly());
    static {
        doReturn(net.minecraft.util.RandomSource.create(1L)).when(RANDOM_BODY).getRandom();
    }

    @SuppressWarnings("unchecked")
    private static Map<MemoryModuleType<?>, MemorySlot<?>> map(final Brain<?> brain) throws ReflectiveOperationException {
        final Field field = Brain.class.getDeclaredField("memories");
        field.setAccessible(true);
        return (Map<MemoryModuleType<?>, MemorySlot<?>>) field.get(brain);
    }

    private static Brain<LivingEntity> brain(final List<MemoryModuleType<?>> types) {
        final Brain.Provider<LivingEntity> provider = Brain.provider(types, List.of(), body -> List.of());
        return provider.makeBrain(RANDOM_BODY, Brain.Packed.EMPTY);
    }

    private static String describe(final Brain<?> brain) {
        final StringBuilder ret = new StringBuilder();
        for (final MemoryModuleType<?> type : TYPES) {
            for (final MemoryStatus status : MemoryStatus.values()) {
                ret.append(brain.checkMemory(type, status) ? '1' : '0');
            }
            final Optional<?> value = brain.getMemoryInternal(type);
            ret.append(value == null ? "-" : value.toString()).append(' ');
        }
        return ret.toString();
    }

    @Test
    void typesHaveTheirOwnIndex() {
        assertEquals(TYPES.size(), TYPES.stream().mapToInt(type -> type.memoryIndex).distinct().count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void findsTheSameAsTheMap() throws ReflectiveOperationException {
        for (int seed = 0; seed < 300; ++seed) {
            final Random random = new Random(seed);
            final List<MemoryModuleType<?>> types = new ArrayList<>(TYPES);
            java.util.Collections.shuffle(types, random);
            final List<MemoryModuleType<?>> registered = types.subList(0, random.nextInt(types.size()));
            final Brain<LivingEntity> indexed = brain(registered);
            final Brain<LivingEntity> mapped = brain(registered);
            map(mapped).size(); // as if by a plugin, looks into the map from now on
            for (int i = 0; i < 60; ++i) {
                final MemoryModuleType<Object> type = (MemoryModuleType<Object>) TYPES.get(random.nextInt(TYPES.size()));
                final int kind = random.nextInt(5);
                final long time = random.nextInt(4);
                final Object value = random.nextInt(4) == 0 ? List.of() : "v" + i;
                for (final Brain<LivingEntity> brain : List.of(indexed, mapped)) {
                    switch (kind) {
                        case 0, 1 -> brain.setMemory(type, value);
                        case 2 -> brain.setMemoryWithExpiry(type, value, time);
                        case 3 -> brain.eraseMemory(type);
                        default -> brain.tick(mock(ServerLevel.class, withSettings().stubOnly()), null);
                    }
                }
                assertEquals(describe(mapped), describe(indexed), "seed " + seed);
            }
            assertEquals(new ArrayList<>(map(mapped).keySet()), new ArrayList<>(map(indexed).keySet()), "same order");
        }
    }

    @Test
    void seesWhatPluginsChangeInTheMap() throws ReflectiveOperationException {
        final Brain<LivingEntity> brain = brain(List.of(MemoryModuleType.PATH));
        final MemorySlot<Boolean> slot = MemorySlot.create();
        slot.set(true);
        map(brain).put(MemoryModuleType.ATTACK_COOLING_DOWN, slot);
        assertEquals(Optional.of(true), brain.getMemoryInternal(MemoryModuleType.ATTACK_COOLING_DOWN));
        map(brain).remove(MemoryModuleType.PATH);
        assertNull(brain.getMemoryInternal(MemoryModuleType.PATH));

        final Brain<LivingEntity> replaced = brain(List.of(MemoryModuleType.PATH));
        final Field field = Brain.class.getDeclaredField("memories");
        field.setAccessible(true);
        field.set(replaced, new HashMap<>(Map.of(MemoryModuleType.ATTACK_COOLING_DOWN, slot)));
        assertEquals(Optional.of(true), replaced.getMemoryInternal(MemoryModuleType.ATTACK_COOLING_DOWN));
        assertNull(replaced.getMemoryInternal(MemoryModuleType.PATH));
    }

    @Test
    void typesOfPluginsWorkWhateverTheirNumber() {
        for (int i = 0; i < 1500; ++i) {
            final MemoryModuleType<String> type = new MemoryModuleType<>(Optional.empty());
            final Brain<LivingEntity> brain = brain(List.of(type));
            assertFalse(brain.hasMemoryValue(type));
            brain.setMemory(type, "value");
            assertEquals(Optional.of("value"), brain.getMemory(type));
            assertFalse(brain.checkMemory(new MemoryModuleType<>(Optional.empty()), MemoryStatus.REGISTERED));
        }
    }

    @Test
    void conditionsAreMetLikeInTheMap() {
        assertNull(MemoryConditions.of(new HashMap<>())); // can change later
        assertNull(MemoryConditions.of(null));
        int met = 0;
        for (int seed = 0; seed < 3000; ++seed) {
            final Random random = new Random(seed);
            final List<MemoryModuleType<?>> some = TYPES.subList(0, 4);
            final Brain<LivingEntity> brain = brain(some.subList(0, 3));
            final Map<MemoryModuleType<?>, MemoryStatus> conditions = new HashMap<>();
            for (final MemoryModuleType<?> type : some) {
                if (random.nextBoolean()) {
                    setAny(brain, type);
                }
                if (random.nextInt(3) == 0) {
                    conditions.put(type, MemoryStatus.values()[random.nextInt(3)]);
                }
            }
            final LivingEntity body = mock(LivingEntity.class, withSettings().stubOnly());
            doReturn(brain).when(body).getBrain();
            final boolean expected = conditions.entrySet().stream().allMatch(entry -> brain.checkMemory(entry.getKey(), entry.getValue()));
            assertEquals(expected, MemoryConditions.of(Map.copyOf(conditions)).areMet(body));
            assertEquals(expected, MemoryConditions.of(ImmutableMap.copyOf(conditions)).areMet(body));
            met += expected ? 1 : 0;
        }
        assertTrue(met > 300 && met < 2700, "met " + met);
    }

    @SuppressWarnings("unchecked")
    private static void setAny(final Brain<?> brain, final MemoryModuleType<?> type) {
        brain.setMemory((MemoryModuleType<Object>) type, "value");
    }

    @Test
    void declaredBehaviorsStartOnTheSameMemories() {
        final MemoryModuleType<Boolean> type = MemoryModuleType.ATTACK_COOLING_DOWN;
        for (int state = 0; state < 3; ++state) { // not registered, empty, set
            final Brain<LivingEntity> brain = brain(state == 0 ? List.of() : List.of(type));
            if (state == 2) {
                brain.setMemory(type, true);
            }
            final LivingEntity body = mock(LivingEntity.class, withSettings().stubOnly());
            doReturn(brain).when(body).getBrain();
            final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
            final BehaviorControl<LivingEntity> present = BehaviorBuilder.create(i -> i.group(i.present(type)).apply(i, value -> (l, b, t) -> i.get(value)));
            final BehaviorControl<LivingEntity> absent = BehaviorBuilder.create(i -> i.group(i.absent(type)).apply(i, value -> (l, b, t) -> true));
            final BehaviorControl<LivingEntity> known = BehaviorBuilder.create(i -> i.group(i.registered(type)).apply(i, value -> (l, b, t) -> true));
            assertEquals(state == 2, present.tryStart(level, body, 0L));
            assertEquals(state == 1, absent.tryStart(level, body, 0L));
            assertEquals(state != 0, known.tryStart(level, body, 0L));
        }
    }
}
