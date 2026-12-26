package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.support.environment.VanillaFeature;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: threads which do not tick worlds are stopped before they change a block with physics, not after. */
@VanillaFeature
class AsyncBlockChangeTest {

    private static final int NO_PHYSICS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;

    private static Throwable change(final boolean tickThread, final BlockState from, final BlockState to, final int flags) throws InterruptedException {
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Runnable run = () -> {
            try {
                WorldTickCoordinator.checkBlockChange(from, to, flags);
            } catch (final Throwable throwable) {
                thrown.set(throwable);
            }
        };
        final Thread thread = tickThread ? new TickThread(run, "ticks") : new Thread(run, "plugin");
        thread.start();
        thread.join();
        return thrown.get();
    }

    @Test
    void changeWithPhysicsIsRefusedForEveryBlock() throws InterruptedException {
        final BlockState air = Blocks.AIR.defaultBlockState();
        // sand does not reach the check in BlockBehaviour#onPlace
        for (final Block block : new Block[]{Blocks.EMERALD_BLOCK, Blocks.SAND, Blocks.REDSTONE_WIRE}) {
            assertInstanceOf(IllegalStateException.class, change(false, air, block.defaultBlockState(), Block.UPDATE_ALL));
            assertInstanceOf(IllegalStateException.class, change(false, block.defaultBlockState(), air, Block.UPDATE_ALL));
        }
    }

    @Test
    void whatWorksOnPaperIsNotRefused() throws InterruptedException {
        final BlockState air = Blocks.AIR.defaultBlockState();
        final BlockState stone = Blocks.STONE.defaultBlockState();
        assertNull(change(false, air, stone, NO_PHYSICS));
        assertNull(change(false, stone, stone, Block.UPDATE_ALL));
        assertNull(change(true, air, stone, Block.UPDATE_ALL));
    }
}
