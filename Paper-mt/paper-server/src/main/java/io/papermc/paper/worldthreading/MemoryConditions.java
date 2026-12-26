package io.papermc.paper.worldthreading;

import com.google.common.collect.ImmutableMap;
import java.util.Map;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import org.jspecify.annotations.Nullable;

/** The memories a behavior needs to start, in arrays, as every entity asks for those of most of its behaviors each tick. */
public final class MemoryConditions {

    private final MemoryModuleType<?>[] types;
    private final MemoryStatus[] statuses;

    private MemoryConditions(final Map<MemoryModuleType<?>, MemoryStatus> conditions) {
        this.types = conditions.keySet().toArray(new MemoryModuleType<?>[0]);
        this.statuses = new MemoryStatus[this.types.length];
        for (int i = 0; i < this.types.length; ++i) {
            this.statuses[i] = conditions.get(this.types[i]);
        }
    }

    /** @return null if the conditions can still change, as those of a plugin may, so that the map has to be asked each time */
    public static @Nullable MemoryConditions of(final @Nullable Map<MemoryModuleType<?>, MemoryStatus> conditions) {
        if (conditions == null) {
            return null;
        }
        if (!(conditions instanceof ImmutableMap)) {
            try {
                if (Map.copyOf(conditions) != conditions) { // only returns the same map if nobody can modify it
                    return null;
                }
            } catch (final NullPointerException containsNull) {
                return null;
            }
        }
        return new MemoryConditions(conditions);
    }

    public boolean areMet(final LivingEntity body) {
        final MemoryModuleType<?>[] types = this.types;
        for (int i = 0; i < types.length; ++i) {
            if (!body.getBrain().checkMemory(types[i], this.statuses[i])) {
                return false;
            }
        }
        return true;
    }
}
