package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: a burning or falling mob does not stop the other regions, everything which may change more than the mob does. */
@Normal
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class DamageAccessTest {

    private static final int DISTANCE = 100; // chunks between regions

    private final ServerLevel level = EventThreadingTest.levels(1).getFirst();

    private <T extends LivingEntity> T entity(final Class<T> type, final int region) {
        final T ret = mock(type, withSettings().stubOnly());
        when(ret.level()).thenReturn(this.level);
        when(ret.getBlockX()).thenReturn(region * DISTANCE << 4);
        return ret;
    }

    private static DamageSource source(final Entity causing, final Entity direct, final Entity event) {
        final DamageSource ret = mock(DamageSource.class, withSettings().stubOnly());
        when(ret.getEntity()).thenReturn(causing);
        when(ret.getDirectEntity()).thenReturn(direct);
        when(ret.eventEntityDamager()).thenReturn(event);
        return ret;
    }

    @Test
    void onlyDamageWhichStaysWithTheMobRunsBesideOtherRegions() {
        final DamageSource fire = source(null, null, null);
        final Zombie attacker = this.entity(Zombie.class, 0);
        final List<Zombie> own = List.of(this.entity(Zombie.class, 0), this.entity(Zombie.class, 1));
        final List<Zombie> sleeping = List.of(this.entity(Zombie.class, 0), this.entity(Zombie.class, 1));
        sleeping.forEach(mob -> when(mob.isSleeping()).thenReturn(true));
        final List<ServerPlayer> players = List.of(this.entity(ServerPlayer.class, 0), this.entity(ServerPlayer.class, 1));
        final List<DamageSource> attacks = List.of(source(attacker, null, null), source(null, attacker, null), source(null, null, attacker));
        final AtomicInteger checked = new AtomicInteger();
        final long before = WorldTickCoordinator.getScopedExclusiveSections();
        Threads.run(1, thread -> assertTrue(WorldTickCoordinator.runRegions(this.level, TickRegion.split(List.of(0, DISTANCE), x -> x, x -> 0), x -> {
            final int region = x / DISTANCE;
            assertStops(false, own.get(region), fire);
            assertStops(true, own.get(1 - region), fire); // of the other region
            assertStops(true, sleeping.get(region), fire);
            assertStops(true, players.get(region), fire);
            attacks.forEach(attack -> assertStops(true, own.get(region), attack));
            checked.incrementAndGet();
        })));
        assertEquals(2, checked.get());
        assertEquals(2 * 6, WorldTickCoordinator.getScopedExclusiveSections() - before);
    }

    private static void assertStops(final boolean expected, final LivingEntity entity, final DamageSource source) {
        final boolean entered = WorldTickCoordinator.enterDamage(entity, source);
        if (entered) {
            WorldTickCoordinator.exitScopedExclusive();
        }
        assertEquals(expected, entered);
    }

    /** Burning mobs of all regions, some of which die or are attacked in between. */
    @Test
    void sharedStateIsStillOnlyChangedWhileOthersAreStopped() {
        final DamageSource fire = source(null, null, null);
        final DamageSource attack = source(this.entity(Zombie.class, 0), null, null);
        final List<Zombie> mobs = new ArrayList<>();
        final List<Integer> chunks = new ArrayList<>();
        for (int i = 0; i < 4; ++i) {
            mobs.add(this.entity(Zombie.class, i));
        }
        for (int i = 0; i < 4 * 5_000; ++i) {
            chunks.add(i % 4 * DISTANCE);
        }
        final int[] health = new int[4 * 64], shared = new int[1];
        final AtomicInteger burning = new AtomicInteger(), overlapping = new AtomicInteger();
        Threads.run(1, thread -> assertTrue(WorldTickCoordinator.runRegions(this.level, TickRegion.split(chunks, x -> x, x -> 0), x -> {
            final int region = x / DISTANCE;
            final boolean attacked = java.util.concurrent.ThreadLocalRandom.current().nextInt(8) == 0;
            final boolean entered = WorldTickCoordinator.enterDamage(mobs.get(region), attacked ? attack : fire);
            try {
                if (attacked) {
                    ++shared[0];
                    if (burning.get() != 0) {
                        overlapping.incrementAndGet();
                    }
                } else {
                    burning.incrementAndGet();
                    ++health[region * 64];
                    burning.decrementAndGet();
                    WorldTickCoordinator.runScopedExclusive(() -> ++shared[0]); // dies
                }
            } finally {
                if (entered) {
                    WorldTickCoordinator.exitScopedExclusive();
                }
            }
        })));
        assertEquals(0, overlapping.get());
        assertEquals(chunks.size(), shared[0]);
    }
}
