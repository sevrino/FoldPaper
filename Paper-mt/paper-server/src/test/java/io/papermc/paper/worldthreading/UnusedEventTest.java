package io.papermc.paper.worldthreading;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.NeighborUpdater;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.SimplePluginManager;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: events which are called for every block update are not created if nobody listens, and work as before otherwise. */
@Normal
class UnusedEventTest {

    private final Listener listener = new Listener() {};
    private final ServerLevel level = mock(ServerLevel.class);
    private final SimplePluginManager plugins = mock(SimplePluginManager.class);
    private final BlockState state = mock(BlockState.class);

    @BeforeEach
    void setUp() {
        final CraftServer server = mock(CraftServer.class);
        when(this.level.getCraftServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(this.plugins);
        when(this.state.asBlockData()).thenReturn(Blocks.STONE.defaultBlockState().asBlockData());
        doAnswer(call -> {
            ((Cancellable)call.getArgument(0)).setCancelled(true);
            return null;
        }).when(this.plugins).callEvent(any());
    }

    @AfterEach
    void tearDown() {
        BlockPhysicsEvent.getHandlerList().unregister(this.listener);
        BlockGrowEvent.getHandlerList().unregister(this.listener);
    }

    private RegisteredListener registration() {
        return new RegisteredListener(this.listener, (listener, event) -> {}, EventPriority.NORMAL, mock(Plugin.class), false);
    }

    private void update() {
        NeighborUpdater.executeUpdate(this.level, this.state, BlockPos.ZERO, Blocks.STONE, null, false);
    }

    @Test
    void physicsEventIsOnlyCreatedForListeners() {
        this.update();
        verify(this.plugins, never()).callEvent(any());
        verify(this.state, never()).asBlockData();
        verify(this.state).handleNeighborChanged(any(), any(), any(), any(), anyBoolean());

        BlockPhysicsEvent.getHandlerList().register(this.registration());
        this.update();
        verify(this.plugins).callEvent(any(BlockPhysicsEvent.class));
        verify(this.state, times(1)).handleNeighborChanged(any(), any(), any(), any(), anyBoolean()); // cancelled
    }

    @Test
    void blocksGrowWithoutListeners() {
        final BlockState grown = Blocks.WHEAT.defaultBlockState();
        CraftEventFactory.handleBlockGrowEvent(this.level, BlockPos.ZERO, grown, 2);
        verify(this.level).setBlock(BlockPos.ZERO, grown, 2);
        verify(this.level, never()).getBlockState(any());
    }
}
