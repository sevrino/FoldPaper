package io.papermc.paper.worldthreading;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;

/**
 * The mobs of a world, and which of them may have a path. Every block with another shape has to be compared with
 * all paths of the world, which took most of the time of the main thread with many mobs, although few are on their way.
 *
 * <p>Regions modify this while others iterate. What a thread finds out about mobs of other regions is not used.
 */
public final class PathingMobs {

    private final Set<Mob> all = ConcurrentHashMap.newKeySet();
    /** Contains at least the mobs in {@link #all} of which the own navigation has a path. */
    private final Set<Mob> pathing = ConcurrentHashMap.newKeySet();
    /** Whether a plugin brought its own kind of mob or navigation, which may decide in any way. */
    private volatile boolean checkAll;

    public void add(final Mob mob) {
        if (PluginCode.isForeign(mob)) {
            this.checkAll = true;
        }
        this.all.add(mob);
        if (mob.getOwnNavigation().getPath() != null) {
            this.pathing.add(mob);
        }
    }

    public void remove(final Mob mob) {
        this.all.remove(mob);
        this.pathing.remove(mob);
    }

    /** Must be called for each new navigation. */
    public void created(final PathNavigation navigation) {
        if (PluginCode.isForeign(navigation)) {
            this.checkAll = true;
        }
    }

    /** Must be called after {@code navigation} of {@code mob} got a path or lost it. */
    public void pathChanged(final Mob mob, final PathNavigation navigation) {
        if (navigation.getPath() == null) {
            if (mob.getOwnNavigation() == navigation) { // some mobs replace theirs
                this.pathing.remove(mob);
            }
        } else if (this.all.contains(mob)) {
            this.pathing.add(mob);
        }
    }

    /** @return the navigations of all mobs the current thread may access which have to look for a new path after a change at {@code pos} */
    public List<PathNavigation> findAffected(final BlockPos pos) {
        final List<PathNavigation> ret = new ObjectArrayList<>();
        if (this.checkAll) {
            for (final Mob mob : this.all) {
                check(mob, pos, ret);
            }
            return ret;
        }
        for (final Mob mob : this.pathing) {
            if (check(mob, pos, ret) && mob.isVehicle()) {
                this.checkRiders(mob, pos, ret);
            }
        }
        return ret;
    }

    /** Mobs use the navigation of what they ride, and count in addition to it. */
    private void checkRiders(final Mob vehicle, final BlockPos pos, final List<PathNavigation> ret) {
        for (final Entity passenger : vehicle.getPassengers()) {
            if (passenger instanceof final Mob rider && this.all.contains(rider) && !this.pathing.contains(rider)) {
                check(rider, pos, ret);
                this.checkRiders(rider, pos, ret);
            }
        }
    }

    /** @return false if the mob is too far away to be affected */
    private static boolean check(final Mob mob, final BlockPos pos, final List<PathNavigation> ret) {
        if (!WorldTickCoordinator.ownsEntity(mob)) {
            return false;
        }
        final PathNavigation navigation = mob.getNavigation();
        if (navigation.shouldRecomputePath(pos)) {
            ret.add(navigation);
        }
        return true;
    }
}
