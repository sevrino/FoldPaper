package io.papermc.paper.worldthreading;

import java.util.Arrays;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * Where the entities of a chunk section are, next to each other in memory. Looking for the few entities which touch a box
 * otherwise has to load each entity of the section and its bounding box.
 * <p>
 * They are written by whoever moves the entity or changes the section, and thus need the same access as these.
 */
public final class EntityBounds {

    private static final double[] EMPTY = new double[0];

    private double[] values = EMPTY; // minX, maxX, minZ and maxZ of each entity, in the order of the section

    public void added(final Entity entity, final int index) {
        if (this.values.length < (index + 1) * 4) {
            this.values = Arrays.copyOf(this.values, Math.max(16, this.values.length * 2));
        }
        entity.sectionBounds = this;
        entity.sectionBoundsIndex = index;
        this.set(index, entity.getBoundingBox());
    }

    /** @param entities the entities of the section, from which the removed one is already gone */
    public void removed(final Entity entity, final int index, final Entity[] entities, final int size) {
        if (entity.sectionBounds == this) {
            entity.sectionBounds = null;
        }
        System.arraycopy(this.values, (index + 1) * 4, this.values, index * 4, (size - index) * 4);
        for (int i = index; i < size; ++i) {
            if (entities[i].sectionBounds == this) {
                entities[i].sectionBoundsIndex = i;
            }
        }
    }

    public void set(final int index, final AABB box) {
        final double[] values = this.values;
        values[index * 4] = box.minX;
        values[index * 4 + 1] = box.maxX;
        values[index * 4 + 2] = box.minZ;
        values[index * 4 + 3] = box.maxZ;
    }

    /** @return these bounds for {@link #mayTouch}, they stay the same if the section grows meanwhile */
    public double[] values() {
        return this.values;
    }

    /** @return false if the entity does not touch the box, height is not considered */
    public static boolean mayTouch(final double[] values, final int index, final AABB box) {
        final int at = index * 4;
        // not &&, as which of these fails is random and would be guessed wrong most of the time
        return values[at] < box.maxX & values[at + 1] > box.minX & values[at + 2] < box.maxZ & values[at + 3] > box.minZ;
    }
}
