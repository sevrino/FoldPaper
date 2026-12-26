package bench;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.nio.file.*;
import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Adds the mobs of more and more players, 100 each and all in different places of one world, until a tick takes longer than 50 ms. */
public final class CapacityBench extends JavaPlugin implements Listener {
    static final double LIMIT = 50; static final int GAP = 384, STEP = Integer.getInteger("bench.step", 20), MAX = Integer.getInteger("bench.max", 240);
    World w; int ground, players; List<Double> samples; double lastPlayers, lastTime; final StringBuilder out = new StringBuilder();
    void log(String s) { out.append(s).append('\n'); getLogger().info("RESULT " + s); }
    void later(int t, Runnable r) { Bukkit.getScheduler().runTaskLater(this, () -> { try { r.run(); } catch (Throwable x) { x.printStackTrace(); log("FAILED " + x); finish(); } }, t); }
    @EventHandler public void end(ServerTickEndEvent e) { if (samples != null) samples.add(e.getTickDuration()); }
    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); later(20, this::setup); }
    void setup() {
        w = new WorldCreator("bench_capacity").type(WorldType.FLAT).seed(42).generateStructures(false).createWorld();
        w.setSpawnFlags(false, false); w.setTime(18000); w.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false); w.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        ground = w.getHighestBlockYAt(0, 0); step();
    }
    long heap() { System.gc(); Runtime r = Runtime.getRuntime(); return r.totalMemory() - r.freeMemory() >> 20; }
    void step() {
        for (int i = 0; i < STEP; i++) player(players++);
        later(80, () -> { samples = new ArrayList<>(); later(100, () -> {
            List<Double> s = samples; samples = null; Collections.sort(s); double avg = s.stream().mapToDouble(d -> d).average().orElse(0);
            int alive = w.getEntitiesByClass(Mob.class).size();
            log(String.format(Locale.ROOT, "players=%d mobs=%d: mspt avg=%.2f median=%.2f p95=%.2f over50=%d/%d heap=%dMB chunks=%d", players, alive, avg, s.get(s.size() / 2), s.get((int) (s.size() * .95)), s.stream().filter(d -> d > LIMIT).count(), s.size(), heap(), w.getLoadedChunks().length));
            if (avg > LIMIT) { log(String.format(Locale.ROOT, "limit=%.0f", lastPlayers + (players - lastPlayers) * (LIMIT - lastTime) / (avg - lastTime))); finish(); }
            else if (players >= MAX) { log("limit=over " + players); finish(); }
            else { lastPlayers = players; lastTime = avg; step(); }
        }); });
    }
    /** what the default spawn limits allow around one player, except for what lives in water */
    static final Object[][] MOBS = {{Zombie.class, 25}, {Skeleton.class, 20}, {Creeper.class, 15}, {Spider.class, 10}, {Sheep.class, 5}, {Cow.class, 5}, {Pig.class, 5}, {Chicken.class, 5}, {Bat.class, 10}};
    @SuppressWarnings("unchecked") void player(int n) {
        int cx = n % 16 * GAP, cz = n / 16 * GAP; Random r = new Random(n);
        for (int x = -4; x < 4; x++) for (int z = -4; z < 4; z++) w.addPluginChunkTicket(cx / 16 + x, cz / 16 + z, this);
        for (Object[] m : MOBS) for (int i = 0; i < (int) m[1]; i++) {
            Mob mob = w.spawn(new Location(w, cx + r.nextInt(80) - 40 + .5, ground + 1, cz + r.nextInt(80) - 40 + .5), (Class<? extends Mob>) m[0]);
            mob.setPersistent(true); mob.setRemoveWhenFarAway(false); mob.setInvulnerable(true);
        }
    }
    void finish() { try { Files.writeString(Path.of("result.txt"), out); } catch (Exception e) { e.printStackTrace(); } Bukkit.shutdown(); }
}
