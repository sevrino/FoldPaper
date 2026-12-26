package bench;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import io.papermc.paper.event.entity.EntityMoveEvent;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.type.Hopper;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.*;

/** An ordinary, thread-unaware plugin. */
public final class WorldBench extends JavaPlugin implements Listener {
    static final int WORLDS = 4, PER_WORLD = Integer.getInteger("bench.mobs", 500), R = 4;
    final List<World> worlds = new ArrayList<>();
    final StringBuilder out = new StringBuilder();
    List<Double> samples;
    // correctness phase, deliberately not thread safe except for the reference counters
    int plain, tpTried, tpOk, tpWorldOk, load, loadOk, unloadOk;
    final AtomicInteger reference = new AtomicInteger(), inside = new AtomicInteger(), overlaps = new AtomicInteger(), offPrimary = new AtomicInteger(), errors = new AtomicInteger();
    final List<Double> tpMs = new ArrayList<>(), loadMs = new ArrayList<>(), unloadMs = new ArrayList<>();
    static String stats(List<Double> l) { Collections.sort(l); return l.isEmpty() ? "none" : String.format(Locale.ROOT, "median=%.3fms max=%.3fms n=%d", l.get(l.size() / 2), l.get(l.size() - 1), l.size()); }
    Score score; int scoreExpected; World temp; int tempCount;

    void log(String s) { out.append(s).append('\n'); getLogger().info("RESULT " + s); }
    void later(int ticks, Runnable r) { Bukkit.getScheduler().runTaskLater(this, r, ticks); }

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(new Listener() {
            @EventHandler public void end(ServerTickEndEvent e) { if (samples != null) samples.add(e.getTickDuration()); }
        }, this);
        later(20, this::setup);
    }

    void setup() {
        for (int i = 0; i < WORLDS; i++) {
            World w = new WorldCreator("bench_" + i).type(WorldType.FLAT).seed(42).generateStructures(false).createWorld();
            w.setSpawnFlags(false, false);
            for (int x = -R; x < R; x++) for (int z = -R; z < R; z++) w.addPluginChunkTicket(x, z, this);
            worlds.add(w);
            // closed hopper loop holding 64 items
            int y = w.getHighestBlockYAt(0, 0) + 1;
            BlockFace[] f = {BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH};
            int[][] p = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
            for (int k = 0; k < 4; k++) {
                Block b = w.getBlockAt(p[k][0], y, p[k][1]); b.setType(Material.HOPPER, false);
                Hopper h = (Hopper) b.getBlockData(); h.setFacing(f[k]); b.setBlockData(h, false);
            }
            ((org.bukkit.block.Hopper) w.getBlockAt(0, y, 0).getState(false)).getInventory().addItem(new ItemStack(Material.DIAMOND, 64));
        }
        for (World w : worlds) spawn(w, PER_WORLD);
        later(400, () -> measure("spread (mobs in 4 worlds)", 300, () -> {
            // keep one world's worth where it is and move the rest there
            for (int i = 1; i < WORLDS; i++) { clear(worlds.get(i)); spawn(worlds.get(0), PER_WORLD); }
            later(120, () -> measure("dense (same mobs in 1 world)", 200, this::correctness));
        }));
    }

    void spawn(World w, int n) {
        Random r = new Random(7);
        for (int i = 0; i < n; i++) {
            Villager v = w.spawn(random(w, r), Villager.class);
            v.setPersistent(true); v.setRemoveWhenFarAway(false); v.setInvulnerable(true);
        }
    }
    Location random(World w, Random r) {
        int x = r.nextInt(R * 32 - 16) - R * 16 + 8, z = r.nextInt(R * 32 - 16) - R * 16 + 8;
        return new Location(w, x + .5, w.getHighestBlockYAt(x, z) + 1, z + .5);
    }
    void clear(World w) { w.getEntitiesByClass(Villager.class).forEach(Entity::remove); }
    int count() { Set<UUID> s = new HashSet<>(); int n = 0; for (World w : worlds) for (Villager v : w.getEntitiesByClass(Villager.class)) { s.add(v.getUniqueId()); n++; } return n == s.size() ? n : -n; }

    void measure(String name, int ticks, Runnable next) {
        samples = new ArrayList<>();
        later(ticks, () -> {
            List<Double> s = samples; samples = null; Collections.sort(s);
            log(String.format(Locale.ROOT, "%s: mspt avg=%.2f median=%.2f p95=%.2f ticks=%d", name, s.stream().mapToDouble(d -> d).average().orElse(0), s.get(s.size() / 2), s.get((int) (s.size() * .95)), s.size()));
            next.run();
        });
    }

    void correctness() {
        clear(worlds.get(0));
        for (World w : worlds) spawn(w, PER_WORLD / 2);
        Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
        Objective o = board.getObjective("bench"); if (o != null) o.unregister();
        score = board.registerNewObjective("bench", Criteria.DUMMY, net.kyori.adventure.text.Component.text("bench")).getScore("total");
        score.setScore(0);
        int before = count();
        later(40, () -> {
            Bukkit.getPluginManager().registerEvents(this, this);
            measure("events + cross-world API calls", 300, () -> {
                HandlerList.unregisterAll((Listener) this);
                later(5, () -> {
                    log("villagers before=" + before + " after=" + count());
                    log("event calls=" + reference.get() + " unsynchronised counter=" + plain + " overlapping=" + overlaps + " not on primary thread=" + offPrimary + " exceptions=" + errors);
                    log("scoreboard expected=" + scoreExpected + " actual=" + score.getScore());
                    log("sync cross-world teleport in event: tried=" + tpTried + " returned true=" + tpOk + " world correct right after=" + tpWorldOk);
                    log("world load in event: tried=" + load + " ok=" + loadOk + " unloaded ok=" + unloadOk);
                    int bad = 0; for (World w : worlds) { int n = 0; for (int x = 0; x < 2; x++) for (int z = 0; z < 2; z++) { BlockState st = w.getHighestBlockAt(x, z).getState(); if (st instanceof org.bukkit.block.Hopper h) for (ItemStack i : h.getInventory().getContents()) if (i != null) n += i.getAmount(); } if (n != 64) { bad++; log("hopper items in " + w.getName() + "=" + n); } }
                    log("hopper loops with wrong item count=" + bad);
                    log("teleport call time: " + stats(tpMs)); log("createWorld call time: " + stats(loadMs)); log("unloadWorld call time: " + stats(unloadMs));
                    threading();
                    try { Files.writeString(Path.of("result.txt"), out); } catch (Exception e) { e.printStackTrace(); }
                    Bukkit.shutdown();
                });
            });
        });
    }

    void threading() {
        try {
            Class<?> c = Class.forName("io.papermc.paper.worldthreading.WorldTickCoordinator");
            log("parallel phases=" + c.getMethod("getParallelPhases").invoke(null) + " exclusive sections=" + c.getMethod("getExclusiveSections").invoke(null));
        } catch (ClassNotFoundException e) { log("unmodified server"); } catch (Exception e) { log(e.toString()); }
    }

    @EventHandler public void move(EntityMoveEvent e) {
        if (inside.getAndIncrement() != 0) overlaps.incrementAndGet();
        try {
            if (!Bukkit.isPrimaryThread()) offPrimary.incrementAndGet();
            int n = ++plain; reference.incrementAndGet();
            if (n % 10 == 0) { score.setScore(score.getScore() + 1); scoreExpected++; }
            if (n % 500 == 0) {
                Entity en = e.getEntity(); World to = worlds.get((worlds.indexOf(en.getWorld()) + 1) % WORLDS);
                tpTried++;
                // run after the handler's own bookkeeping, on another mob of this world, as moving the ticking one is a separate edge case
                Villager other = null; for (Villager v : en.getWorld().getEntitiesByClass(Villager.class)) if (v != en) { other = v; break; }
                if (other != null) { Location target = new Location(to, 0.5, -50, 0.5); long t0 = System.nanoTime(); boolean ok = other.teleport(target); tpMs.add((System.nanoTime() - t0) / 1e6); if (ok) tpOk++; if (other.getWorld() == to) tpWorldOk++; }
            }
            if (n % 5000 == 0) {
                if (temp == null) { load++; long t0 = System.nanoTime(); temp = new WorldCreator("temp_" + tempCount++).type(WorldType.FLAT).generateStructures(false).createWorld(); loadMs.add((System.nanoTime() - t0) / 1e6); if (temp != null && Bukkit.getWorld(temp.getUID()) == temp) loadOk++; }
                else { World t = temp; temp = null; long t0 = System.nanoTime(); boolean ok = Bukkit.unloadWorld(t, false); unloadMs.add((System.nanoTime() - t0) / 1e6); if (ok && Bukkit.getWorld(t.getUID()) == null) unloadOk++; }
            }
        } catch (Throwable t) { if (errors.getAndIncrement() < 3) t.printStackTrace(); }
        finally { inside.decrementAndGet(); }
    }
}
