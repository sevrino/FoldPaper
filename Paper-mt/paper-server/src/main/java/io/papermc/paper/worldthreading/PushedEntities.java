package io.papermc.paper.worldthreading;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;

/** Finds the entities which a living entity pushes, without checking those which make no difference. */
public final class PushedEntities {

    private static final Predicate<Entity> ALL = entity -> true;

    private PushedEntities() {
    }

    /**
     * Same as {@link net.minecraft.world.level.Level#getPushableEntities}, but may leave out entities at the end of the list,
     * if neither pushing nor cramming depends on them: only the first {@code maxCollisions} are pushed, and cramming needs
     * at least {@code maxCramming} entities.
     *
     * @param pusher     has to be pushable itself
     * @param collisions how often it was part of a push since its last tick
     */
    public static List<Entity> find(final LivingEntity pusher, final int collisions, final int maxCramming, final int maxCollisions) {
        final List<Entity> touching = pusher.level().getEntities(pusher, pusher.getBoundingBox(), ALL);
        if (touching.isEmpty()) {
            return touching;
        }
        final boolean all = maxCramming > 0 && touching.size() >= maxCramming;
        // at least one, as the collisions of the last tick are only forgotten if there is any
        final int needed = Math.max(1, maxCollisions - Math.max(0, collisions - maxCollisions));
        final Predicate<Entity> pushable = EntitySelector.pushableByPushable(pusher);
        final List<Entity> found = new ArrayList<>(Math.min(touching.size(), all ? Integer.MAX_VALUE : needed));
        for (int i = 0, size = touching.size(); i < size && (all || found.size() < needed); ++i) {
            final Entity entity = touching.get(i);
            if (pushable.test(entity)) {
                found.add(entity);
            }
        }
        return found;
    }
}
