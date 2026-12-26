package stab;

import io.papermc.paper.event.entity.EntityMoveEvent;
import java.lang.management.*;
import java.lang.ref.WeakReference;
import java.nio.file.*;
import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** An ordinary plugin: mutual unloads from events, then a long run which keeps loading and unloading worlds. */
public final class Stability extends JavaPlugin implements Listener {
    static final int ROUNDS = 40, CYCLES = Integer.getInteger("stab.cycles", 150), CYCLE_TICKS = 200;
    final StringBuilder out = new StringBuilder();
    final List<WeakReference<World>> unloaded = new ArrayList<>();
    final Map<String, Integer> outcomes = new TreeMap<>();
    int mode, round, cycle, loads, unloads, failedUnloads; boolean nested; String a, b, resA, resB, fromEvent;
    void log(String s) { out.append(s).append('\n'); getLogger().info("RESULT " + s); }
    void later(int t, Runnable r) { Bukkit.getScheduler().runTaskLater(this, () -> { try { r.run(); } catch (Throwable x) { x.printStackTrace(); log("FAILED " + x); finish(); } }, t); }
    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); later(20, this::start); }

    World load(String name, int mobs) {
        World w = new WorldCreator(name).type(WorldType.FLAT).generateStructures(false).createWorld(); loads++;
        w.setSpawnFlags(false, false);
        for (int x = -2; x < 2; x++) for (int z = -2; z < 2; z++) w.addPluginChunkTicket(x, z, this);
        int y = w.getHighestBlockYAt(0, 0) + 1; Random r = new Random(1);
        Class<?>[] types = {Villager.class, Sheep.class, Zombie.class, Chicken.class};
        for (int i = 0; i < mobs; i++) { Mob m = (Mob) w.spawn(new Location(w, r.nextInt(48) - 24.5, y, r.nextInt(48) - 24.5), (Class) types[i % 4]); m.setRemoveWhenFarAway(false); m.setInvulnerable(true); }
        w.spawn(new Location(w, .5, 250, .5), Cow.class).setInvulnerable(true); // moves in every tick
        return w;
    }
    void start() {
        for (int i = 0; i < 4; i++) load("stab_" + i, 60);
        later(40, () -> { System.setProperty("nms.active", "true"); later(200, () -> {
            System.setProperty("nms.active", "false");
            log("nms: " + System.getProperty("nms.result"));
            round();
        }); });
    }
    void round() {
        if (round++ == ROUNDS) { log("mutual unload (first result/second result)=" + outcomes + " worlds left=" + Bukkit.getWorlds().stream().filter(w -> w.getName().startsWith("mut_")).count()); soak(); return; }
        nested = round % 2 == 0; load("mut_a", 20); load("mut_b", 20); resA = resB = null;
        later(3, () -> { a = "mut_a"; b = "mut_b"; mode = 1; later(8, () -> {
            mode = 0; String k = (nested ? "nested " : "plain ") + resA + "/" + resB + " left=" + (Bukkit.getWorld("mut_a") != null ? "a" : "") + (Bukkit.getWorld("mut_b") != null ? "b" : "");
            outcomes.merge(k, 1, Integer::sum);
            for (String n : List.of("mut_a", "mut_b")) { World w = Bukkit.getWorld(n); if (w != null) Bukkit.unloadWorld(w, false); }
            round();
        }); });
    }
    int alreadyGone;
    boolean unload(World w) { if (w == null) { alreadyGone++; return false; } unloaded.add(new WeakReference<>(w)); boolean ok = Bukkit.unloadWorld(w, false); if (ok) unloads++; else failedUnloads++; return ok; }
    @EventHandler public void move(EntityMoveEvent e) {
        String n = e.getEntity().getWorld().getName();
        if (mode == 1 && n.equals("mut_a") && resA == null) { resA = "?"; World o = Bukkit.getWorld("mut_b"); resA = o == null ? "gone" : "" + unload(o); }
        else if (mode == 1 && !nested && n.equals("mut_b") && resB == null) { resB = "?"; World o = Bukkit.getWorld("mut_a"); resB = o == null ? "gone" : "" + unload(o); }
        else if (mode == 2 && n.equals("stab_1") && fromEvent != null) { World o = Bukkit.getWorld(fromEvent); fromEvent = null; if (o != null) unload(o); }
    }
    @EventHandler public void onUnload(WorldUnloadEvent e) {
        if (mode == 1 && nested && e.getWorld().getName().equals("mut_b") && resB == null) { resB = "?"; World o = Bukkit.getWorld("mut_a"); resB = o == null ? "gone" : "" + unload(o); }
    }
    long heap() { for (int i = 0; i < 3; i++) System.gc(); return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() >> 20; }
    void soak() {
        mode = 2; int ticks = CYCLES * CYCLE_TICKS + 400; Bukkit.getServerTickManager().requestGameToSprint(ticks);
        log("soak: " + CYCLES + " world load/unload cycles over " + ticks + " ticks"); cycle();
    }
    void cycle() {
        if (cycle % 25 == 0) log("cycle " + cycle + ": heap after gc=" + heap() + "MB threads=" + ManagementFactory.getThreadMXBean().getThreadCount() + " classes=" + ManagementFactory.getClassLoadingMXBean().getLoadedClassCount());
        if (cycle++ == CYCLES) { later(100, () -> { heap(); long alive = unloaded.stream().filter(r -> r.get() != null).count(); log("unloaded worlds still in memory=" + alive + " of " + unloaded.size() + "; loads=" + loads + " unloads=" + unloads + " failed=" + failedUnloads + " already gone=" + alreadyGone); finish(); }); return; }
        String n = "cycle"; load(n, 60);
        later(CYCLE_TICKS - 20, () -> { if (cycle % 2 == 0) fromEvent = n; else unload(Bukkit.getWorld(n)); later(20, this::cycle); });
    }
    void finish() { try { Files.writeString(Path.of("result.txt"), out); } catch (Exception x) { x.printStackTrace(); } Bukkit.shutdown(); }
}
