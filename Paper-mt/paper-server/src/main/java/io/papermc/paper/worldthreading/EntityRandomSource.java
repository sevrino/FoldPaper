package io.papermc.paper.worldthreading;

import com.mojang.logging.LogUtils;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.BitRandomSource;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import org.slf4j.Logger;

/**
 * The random shared by all entities. They are ticked by several threads, so each thread has its own state.
 * Like before the values are never reproducible, and the seed cannot be set.
 */
public final class EntityRandomSource implements BitRandomSource {

    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public void setSeed(final long seed) {
        LOGGER.error("Ignoring setSeed on Entity.SHARED_RANDOM", new Throwable());
    }

    @Override
    public int next(final int bits) {
        return WorldTickContext.entityRandom().next(bits);
    }

    @Override
    public int nextInt() {
        return WorldTickContext.entityRandom().nextInt();
    }

    @Override
    public int nextInt(final int bound) {
        return WorldTickContext.entityRandom().nextInt(bound);
    }

    @Override
    public long nextLong() {
        return WorldTickContext.entityRandom().nextLong();
    }

    @Override
    public double nextDouble() {
        return WorldTickContext.entityRandom().nextDouble();
    }

    @Override
    public double nextGaussian() {
        return WorldTickContext.entityRandom().nextGaussian();
    }

    @Override
    public RandomSource fork() {
        return WorldTickContext.entityRandom().fork();
    }

    @Override
    public PositionalRandomFactory forkPositional() {
        return WorldTickContext.entityRandom().forkPositional();
    }
}
