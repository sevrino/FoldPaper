package io.papermc.paper.worldthreading;

import java.util.List;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import org.bukkit.Material;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.entity.CraftHumanEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Feature: plugins which use the inventory of a player in another world stop that world, like for anything else of the player. */
@AllFeatures
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class InventoryAccessTest {

    private final ServerLevel[] levels = new ServerLevel[2];
    private CraftHumanEntity player;

    @BeforeEach
    void setup() {
        final MinecraftServer server = mock(MinecraftServer.class, withSettings().stubOnly());
        for (int i = 0; i < this.levels.length; ++i) {
            this.levels[i] = mock(ServerLevel.class, withSettings().stubOnly());
            final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
            when(this.levels[i].getServer()).thenReturn(server);
            when(this.levels[i].getChunkSource()).thenReturn(chunks);
        }
        when(server.getAllLevels()).thenReturn(List.of(this.levels));
        final ServerPlayer handle = mock(ServerPlayer.class, withSettings().stubOnly());
        final Inventory items = new Inventory(handle, new net.minecraft.world.entity.player.PlayerEquipment(handle));
        final PlayerEnderChestContainer enderChest = new PlayerEnderChestContainer(handle);
        doReturn(net.minecraft.world.entity.EntityTypes.PLAYER).when(handle).getType();
        when(handle.getUUID()).thenReturn(new java.util.UUID(0L, 1L));
        when(handle.level()).thenReturn(this.levels[1]);
        when(handle.getInventory()).thenReturn(items);
        when(handle.getEnderChestInventory()).thenReturn(enderChest);
        this.player = new CraftHumanEntity(mock(CraftServer.class, withSettings().stubOnly()), handle);
    }

    /** @return how often everything was stopped for {@code use}, called by an event of the world with the index {@code world} */
    private long stops(final int world, final Consumer<CraftHumanEntity> use) {
        final long before = WorldTickCoordinator.getExclusiveSections();
        WorldTickCoordinator.tickWorlds(List.of(this.levels), level -> {
            if (level == this.levels[world]) {
                WorldTickCoordinator.runSerial(() -> use.accept(this.player));
            }
        });
        return WorldTickCoordinator.getExclusiveSections() - before;
    }

    private void check(final Consumer<CraftHumanEntity> use) {
        assertEquals(1, this.stops(0, use));
        assertEquals(0, this.stops(1, use)); // its own world
        final long before = WorldTickCoordinator.getExclusiveSections();
        use.accept(this.player); // no world is ticked
        assertEquals(before, WorldTickCoordinator.getExclusiveSections());
    }

    @Test
    void inventoryOfPlayer() {
        this.check(player -> player.getInventory().setItem(3, new ItemStack(Material.STONE)));
        this.check(player -> assertEquals(Material.STONE, player.getInventory().getItem(3).getType()));
        this.check(player -> player.getInventory().addItem(new ItemStack(Material.DIRT)));
        this.check(player -> assertTrue(player.getInventory().contains(Material.DIRT)));
        this.check(player -> assertFalse(player.getInventory().isEmpty()));
        this.check(player -> player.getEquipment().getItemInOffHand());
        this.check(player -> player.getInventory().getArmorContents());
    }

    @Test
    void inventoryWhichThePluginKept() {
        final PlayerInventory kept = this.player.getInventory();
        this.check(player -> kept.setItem(0, new ItemStack(Material.STONE)));
    }

    @Test
    void enderChest() {
        final org.bukkit.inventory.Inventory kept = this.player.getEnderChest();
        this.check(player -> player.getEnderChest().setItem(0, new ItemStack(Material.STONE)));
        this.check(player -> assertFalse(kept.isEmpty()));
    }
}
