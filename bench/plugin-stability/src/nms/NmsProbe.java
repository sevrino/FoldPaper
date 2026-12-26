package nms;

import io.papermc.paper.event.entity.EntityMoveEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Uses server internals of other worlds directly, without knowing about threads. */
public final class NmsProbe extends JavaPlugin implements Listener {
        public static int calls, edits, badEdits, movedMeanwhile, errors;
    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); }
    static long progress(ServerLevel except) {
        long sum = 0;
        for (ServerLevel l : ((org.bukkit.craftbukkit.CraftServer) Bukkit.getServer()).getServer().getAllLevels())
            if (l != except) for (net.minecraft.world.entity.Entity e : l.getEntities().getAll()) sum += e.tickCount;
        return sum;
    }
    @EventHandler public void move(EntityMoveEvent e) {
        if (!Boolean.getBoolean("nms.active")) return;
        try {
            int n = ++calls; if (n % 20 != 0) return;
            ServerLevel own = ((CraftWorld) e.getEntity().getWorld()).getHandle();
            long before = progress(own);
            for (World w : Bukkit.getWorlds()) if (w.getName().startsWith("stab_") && w != e.getEntity().getWorld()) {
                ServerLevel l = ((CraftWorld) w).getHandle(); BlockPos p = new BlockPos(n / 20 % 16, 100, 3);
                l.setBlock(p, Blocks.STONE.defaultBlockState(), 3); if (l.getBlockState(p).is(Blocks.STONE)) edits++; else badEdits++;
                l.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
            }
            long until = System.nanoTime() + 200_000; while (System.nanoTime() < until) Thread.onSpinWait();
            if (progress(own) != before) movedMeanwhile++;
            System.setProperty("nms.result", "calls=" + calls + " edits=" + edits + " bad=" + badEdits + " other worlds ticked during a handler=" + movedMeanwhile + " errors=" + errors);
        } catch (Throwable t) { if (errors++ < 3) t.printStackTrace(); }
    }
}
