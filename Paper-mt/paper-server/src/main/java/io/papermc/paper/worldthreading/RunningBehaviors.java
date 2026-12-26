package io.papermc.paper.worldthreading;

import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;

/**
 * Remembers which behaviors of an entity may be running, as looking at all of them every tick to find the few which
 * are takes longer than running those. The behaviors report when they start, no matter who starts them. Whether one
 * stopped is found out when it is looked at.
 *
 * <p>Behaviors which do not report, such as ones of plugins, or which are used more than once make this
 * {@link #complete() incomplete}, and all of them have to be looked at.
 */
public final class RunningBehaviors {

    /** What a behavior reports to. */
    public static final class Slot {
        private final RunningBehaviors owner;
        private final int index;

        private Slot(final RunningBehaviors owner, final int index) {
            this.owner = owner;
            this.index = index;
        }

        public void started() {
            this.owner.started[this.index >> 6] |= 1L << this.index;
        }

        /** Another entity or place in the same entity wants the reports from now on. */
        public void replaced(final Slot by) {
            if (by.owner.entity != this.owner.entity || by.owner == this.owner) { // otherwise the behaviors of the entity were only collected again
                this.owner.incomplete = true;
                by.owner.incomplete = true;
            }
        }
    }

    private final Object entity; // only tells entities apart. Some behaviors are shared by all entities of a type, and must not keep one of them
    private final long[] started;
    private volatile boolean incomplete; // the other user of a shared behavior can belong to another region

    public RunningBehaviors(final Object entity, final BehaviorControl<?>[] behaviors) {
        this.entity = entity;
        this.started = new long[behaviors.length + 63 >> 6];
        for (int i = 0; i < behaviors.length; ++i) {
            final Slot slot = new Slot(this, i);
            if (!behaviors[i].reportStartsTo(slot)) {
                this.incomplete = true;
            }
            if (behaviors[i].getStatus() == Behavior.Status.RUNNING) {
                slot.started();
            }
        }
    }

    public boolean complete() {
        return !this.incomplete;
    }

    /** @return the next one from {@code index} on which runs, or -1 */
    public int next(final BehaviorControl<?>[] behaviors, final int index) {
        int word = index >> 6;
        if (word >= this.started.length) {
            return -1;
        }
        long left = this.started[word] & -1L << index;
        while (true) {
            while (left != 0L) {
                final long bit = Long.lowestOneBit(left);
                final int found = (word << 6) + Long.numberOfTrailingZeros(left);
                if (behaviors[found].getStatus() == Behavior.Status.RUNNING) {
                    return found;
                }
                this.started[word] &= ~bit;
                left ^= bit;
            }
            if (++word == this.started.length) {
                return -1;
            }
            left = this.started[word];
        }
    }
}
