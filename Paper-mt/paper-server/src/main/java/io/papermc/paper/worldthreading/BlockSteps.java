package io.papermc.paper.worldthreading;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Visits the blocks which a moving box touches in the order of {@link BlockPos#betweenClosed(AABB)} and
 * {@link BlockPos#betweenCornersInDirection(AABB, Vec3)}, without iterators. The blocks at the start of the movement are
 * remembered as a box, so that a set is only needed for movements which reach other blocks on their way.
 */
public final class BlockSteps {

    private final int minX, minY, minZ, maxX, maxY, maxZ;
    private @Nullable LongOpenHashSet others;

    /** @param box where the movement ends */
    public BlockSteps(final AABB box, final Vec3 travel) {
        final double x = travel.x * -1.0, y = travel.y * -1.0, z = travel.z * -1.0;
        this.minX = Mth.floor(box.minX + x);
        this.minY = Mth.floor(box.minY + y);
        this.minZ = Mth.floor(box.minZ + z);
        this.maxX = Mth.floor(box.maxX + x);
        this.maxY = Mth.floor(box.maxY + y);
        this.maxZ = Mth.floor(box.maxZ + z);
    }

    private boolean isAtStart(final int x, final int y, final int z) {
        return x >= this.minX && x <= this.maxX && y >= this.minY && y <= this.maxY && z >= this.minZ && z <= this.maxZ;
    }

    /** The blocks of a box which does not move. */
    public static boolean visitResting(final AABB box, final BlockGetter.BlockStepVisitor visitor) {
        final int minX = Mth.floor(box.minX), minY = Mth.floor(box.minY), minZ = Mth.floor(box.minZ);
        final int maxX = Mth.floor(box.maxX), maxY = Mth.floor(box.maxY), maxZ = Mth.floor(box.maxZ);
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = minZ; z <= maxZ; ++z) {
            for (int y = minY; y <= maxY; ++y) {
                for (int x = minX; x <= maxX; ++x) {
                    if (!visitor.visit(pos.set(x, y, z), 0)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    public boolean visitStart(final Vec3 travel, final BlockGetter.BlockStepVisitor visitor) {
        return this.visit(this.minX, this.minY, this.minZ, this.maxX, this.maxY, this.maxZ, travel, visitor, 0, true, false);
    }

    /**
     * The blocks between two corners which were not visited yet.
     *
     * @param last whether nothing is visited afterwards, so that these need not be remembered
     */
    public boolean visitNew(final int x1, final int y1, final int z1, final int x2, final int y2, final int z2,
                            final Vec3 travel, final BlockGetter.BlockStepVisitor visitor, final int iteration, final boolean last) {
        if (this.isAtStart(x1, y1, z1) && this.isAtStart(x2, y2, z2)) {
            return true;
        }
        return this.visit(x1, y1, z1, x2, y2, z2, travel, visitor, iteration, false, last);
    }

    private boolean visit(final int x1, final int y1, final int z1, final int x2, final int y2, final int z2,
                          final Vec3 travel, final BlockGetter.BlockStepVisitor visitor, final int iteration, final boolean start, final boolean last) {
        final int stepX = travel.x >= 0.0 ? 1 : -1, stepY = travel.y >= 0.0 ? 1 : -1, stepZ = travel.z >= 0.0 ? 1 : -1;
        final int startX = stepX > 0 ? Math.min(x1, x2) : Math.max(x1, x2);
        final int startY = stepY > 0 ? Math.min(y1, y2) : Math.max(y1, y2);
        final int startZ = stepZ > 0 ? Math.min(z1, z2) : Math.max(z1, z2);
        final int lastX = Math.abs(x2 - x1), lastY = Math.abs(y2 - y1), lastZ = Math.abs(z2 - z1);
        final boolean zFirst = Math.abs(travel.x) < Math.abs(travel.z); // Direction.axisStepOrder
        final int lastSecond = zFirst ? lastZ : lastX, lastThird = zFirst ? lastX : lastZ;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int first = 0; first <= lastY; ++first) {
            final int y = startY + stepY * first;
            for (int second = 0; second <= lastSecond; ++second) {
                for (int third = 0; third <= lastThird; ++third) {
                    final int x = startX + stepX * (zFirst ? third : second);
                    final int z = startZ + stepZ * (zFirst ? second : third);
                    if ((start || this.isNew(x, y, z, last)) && !visitor.visit(pos.set(x, y, z), iteration)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean isNew(final int x, final int y, final int z, final boolean last) {
        if (this.isAtStart(x, y, z)) {
            return false;
        }
        if (last) {
            return this.others == null || !this.others.contains(BlockPos.asLong(x, y, z));
        }
        if (this.others == null) {
            this.others = new LongOpenHashSet();
        }
        return this.others.add(BlockPos.asLong(x, y, z));
    }
}
