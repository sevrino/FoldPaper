package io.papermc.paper.worldthreading;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.Holder;
import net.minecraft.util.KeyframeTrack;
import net.minecraft.world.attribute.LerpFunction;
import net.minecraft.world.attribute.modifier.AttributeModifier;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.timeline.AttributeTrackSampler;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: time based attributes, like villager schedules, never have the value of the previous tick. */
@AllFeatures
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AttributeTrackSamplerTest {

    @SuppressWarnings("unchecked")
    @Test
    void parallelReadersGetTheValueOfTheirTick() {
        final AtomicInteger time = new AtomicInteger();
        final ClockInstance clock = mock(ClockInstance.class, withSettings().stubOnly());
        when(clock.totalTicks()).thenAnswer(call -> (long)time.get());
        final ClockManager clocks = mock(ClockManager.class, withSettings().stubOnly());
        when(clocks.getInstance(any())).thenReturn(clock);
        final AttributeModifier<Float, Float> replace = mock(AttributeModifier.class, withSettings().stubOnly());
        when(replace.apply(any(), any())).thenAnswer(call -> call.getArgument(1));
        final int ticks = 1000;
        final KeyframeTrack<Float> track = new KeyframeTrack.Builder<Float>().addKeyframe(0, 0.0F).addKeyframe(ticks, (float)ticks).build();
        final AttributeTrackSampler<Float, Float> sampler = new AttributeTrackSampler<>(
            Holder.direct(mock(WorldClock.class)), Optional.empty(), replace, track, LerpFunction.ofFloat(), clocks
        );
        final java.util.concurrent.CyclicBarrier nextTick = new java.util.concurrent.CyclicBarrier(4, time::incrementAndGet);
        Threads.run(4, thread -> {
            for (int tick = 0; tick < ticks; ++tick) {
                assertEquals(tick, sampler.applyTimeBased(-1.0F, tick), 0.01F);
                assertEquals(tick, sampler.applyTimeBased(-1.0F, tick), 0.01F);
                try {
                    nextTick.await();
                } catch (final Exception ex) {
                    throw new RuntimeException(ex);
                }
            }
        });
    }
}
