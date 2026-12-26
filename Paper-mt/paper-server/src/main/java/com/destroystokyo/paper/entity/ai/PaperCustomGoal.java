package com.destroystokyo.paper.entity.ai;

import org.bukkit.entity.Mob;

/**
 * Wraps api in vanilla
 */
public class PaperCustomGoal<T extends Mob> extends net.minecraft.world.entity.ai.goal.Goal {

    private final Goal<T> handle;

    public PaperCustomGoal(Goal<T> handle) {
        this.handle = handle;

        this.setFlags(MobGoalHelper.paperToVanilla(handle.getTypes()));
    }

    @Override
    public boolean canUse() {
        return io.papermc.paper.worldthreading.WorldTickCoordinator.testPluginCode(handle, handle::shouldActivate); // Paper - world threading
    }

    @Override
    public boolean canContinueToUse() {
        return io.papermc.paper.worldthreading.WorldTickCoordinator.testPluginCode(handle, handle::shouldStayActive); // Paper - world threading
    }

    @Override
    public void start() {
        io.papermc.paper.worldthreading.WorldTickCoordinator.runPluginCode(handle, handle::start); // Paper - world threading
    }

    @Override
    public void stop() {
        io.papermc.paper.worldthreading.WorldTickCoordinator.runPluginCode(handle, handle::stop); // Paper - world threading
    }

    @Override
    public void tick() {
        io.papermc.paper.worldthreading.WorldTickCoordinator.runPluginCode(handle, handle::tick); // Paper - world threading
    }

    public Goal<T> getHandle() {
        return handle;
    }

    public GoalKey<T> getKey() {
        return handle.getKey();
    }
}
