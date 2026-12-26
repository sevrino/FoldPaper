package bench;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import io.papermc.paper.event.entity.EntityMoveEvent;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.type.Bed;
import org.bukkit.entity.*;
import org.bukkit.entity.memory.MemoryKey;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.*;

/** An ordinary, thread-unaware plugin. Everything happens in one world. */
public final class SingleBench extends JavaPlugin implements Listener {
    static final int AREAS = 4, GAP = 1024, PER = Integer.getInteger("bench.mobs", 500), R = 4;
    static final boolean QUICK = Boolean.getBoolean("bench.quick"); static final int ROUNDS = Integer.getInteger("bench.rounds", 3);
    World w; int ground;
    final StringBuilder out = new StringBuilder();
    List<Double> samples;
    int plain, blocks, tpTried, tpOk, scoreExpected, eggs, bites;
    final AtomicInteger reference = new AtomicInteger(), inside = new AtomicInteger(), overlaps = new AtomicInteger(), offPrimary = new AtomicInteger(), errors = new AtomicInteger();
    final Map<UUID, Location> placed = new HashMap<>();
    Score score;

    void log(String s) { out.append(s).append('\n'); getLogger().info("RESULT " + s); }
    void later(int t, Runnable r) { Bukkit.getScheduler().runTaskLater(this, r, t); }

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(new Listener() {
            @EventHandler public void end(ServerTickEndEvent e) { if (samples != null) samples.add(e.getTickDuration()); }
        }, this);
        later(20, this::setup);
    }

    void setup() {
        w = new WorldCreator("bench_single").type(WorldType.FLAT).seed(42).generateStructures(false).createWorld();
        w.setSpawnFlags(false, false); w.setTime(2000); w.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false); w.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        for (int a = 0; a < AREAS; a++) for (int x = -R - 2; x < R + 2; x++) for (int z = -R - 2; z < R + 2; z++) w.addPluginChunkTicket(a * GAP / 16 + x, z, this);
        ground = w.getHighestBlockYAt(0, 0);
        for (int a = 0; a < AREAS; a++) villagers(a, a, PER);
        if (QUICK) { Bukkit.getWorlds().forEach(x -> x.setAutoSave(false)); Bukkit.getServerTickManager().requestGameToSprint(10_000_000); later(400, () -> quick(0)); return; }
        later(400, () -> measure("spread (4 distant areas of 1 world)", 300, () -> {
            w.getEntitiesByClass(Villager.class).forEach(Entity::remove);
            for (int a = 0; a < AREAS; a++) villagers(0, a, PER);
            later(120, () -> measure("dense (same mobs in 1 area)", 200, this::correctness));
        }));
    }

    /** for bench/quick.py: both placements by turns, without the pause between ticks */
    void quick(int round) {
        if (round == ROUNDS) { try { Files.writeString(Path.of("result.txt"), out); } catch (Exception e) { e.printStackTrace(); } Runtime.getRuntime().halt(0); }
        quickMobs(false);
        later(200, () -> measure("spread", 600, () -> { quickMobs(true); later(200, () -> measure("dense", 400, () -> quick(round + 1))); }));
    }
    void quickMobs(boolean dense) { w.getEntitiesByClass(Villager.class).forEach(Entity::remove); for (int a = 0; a < AREAS; a++) villagers(dense ? 0 : a, a, PER); }

    Location random(int area, Random r) {
        int x = area * GAP + r.nextInt(R * 32 - 16) - R * 16 + 8, z = r.nextInt(R * 32 - 16) - R * 16 + 8;
        return new Location(w, x + .5, ground + 1, z + .5);
    }
    void villagers(int area, int seed, int n) {
        Random r = new Random(7 + seed);
        for (int i = 0; i < n; i++) keep(w.spawn(random(area, r), Villager.class));
    }
    void keep(Mob m) { m.setPersistent(true); m.setRemoveWhenFarAway(false); if (!(m instanceof Zombie) && !(m instanceof IronGolem)) m.setInvulnerable(true); }

    void measure(String name, int ticks, Runnable next) {
        samples = new ArrayList<>();
        later(ticks, () -> {
            List<Double> s = samples; samples = null; Collections.sort(s);
            log(String.format(Locale.ROOT, "%s: mspt avg=%.2f median=%.2f p95=%.2f ticks=%d", name, s.stream().mapToDouble(d -> d).average().orElse(0), s.get(s.size() / 2), s.get((int) (s.size() * .95)), s.size()));
            next.run();
        });
    }

    /** villages with beds, workstations and doors, plus mobs which change the world on their own */
    void correctness() {
        w.getEntitiesByClass(Villager.class).forEach(Entity::remove);
        for (int a = 0; a < AREAS; a++) {
            Random r = new Random(a);
            for (int i = 0; i < 40; i++) {
                int x = a * GAP - 40 + (i % 10) * 8, z = -30 + (i / 10) * 12;
                Block foot = w.getBlockAt(x, ground + 1, z), head = w.getBlockAt(x, ground + 1, z + 1);
                for (Block b : new Block[]{foot, head}) { Bed d = (Bed) Material.RED_BED.createBlockData(); d.setFacing(BlockFace.SOUTH); d.setPart(b == head ? Bed.Part.HEAD : Bed.Part.FOOT); b.setBlockData(d, false); }
                w.getBlockAt(x + 3, ground + 1, z).setType(i % 2 == 0 ? Material.COMPOSTER : Material.LECTERN);
            }
            villagers(a, a, 100);
            for (int i = 0; i < 40; i++) {
                keep(w.spawn(random(a, r), Sheep.class)); Chicken c = w.spawn(random(a, r), Chicken.class); keep(c);
                c.setEggLayTime(20 + r.nextInt(280));
                if (i < 10) { keep(w.spawn(random(a, r), Zombie.class)); keep(w.spawn(random(a, r), IronGolem.class)); }
            }
        }
        for (int a = 0; a < AREAS; a++) w.dropItem(new Location(w, a * GAP + .5, ground + 1, .5), new org.bukkit.inventory.ItemStack(Material.DIAMOND)).setUnlimitedLifetime(true);
        Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
        Objective o = board.getObjective("bench"); if (o != null) o.unregister();
        score = board.registerNewObjective("bench", Criteria.DUMMY, net.kyori.adventure.text.Component.text("bench")).getScore("total"); score.setScore(0);
        measure("mixed mobs without plugin events", 300, () -> {
            check("after mixed phase");
            Bukkit.getPluginManager().registerEvents(this, this);
            measure("mixed mobs with events and cross-region API calls", 300, () -> {
                HandlerList.unregisterAll((Listener) this);
                later(5, () -> {
                    check("after event phase");
                    log("event calls=" + reference.get() + " unsynchronised counter=" + plain + " overlapping=" + overlaps + " not on primary thread=" + offPrimary + " exceptions=" + errors);
                    log("scoreboard expected=" + scoreExpected + " actual=" + score.getScore());
                    log("sync cross-region teleport in event: tried=" + tpTried + " ok=" + tpOk + "; far block edits=" + blocks + " eggs=" + eggs + " damage events=" + bites);
                    threading();
                    try { Files.writeString(Path.of("result.txt"), out); } catch (Exception e) { e.printStackTrace(); }
                    Bukkit.shutdown();
                });
            });
        });
    }

    void check(String when) {
        Set<UUID> ids = new HashSet<>(); int n = 0, wrongChunk = 0;
        for (Entity e : w.getEntities()) { n++; ids.add(e.getUniqueId()); }
        int perChunk = 0; for (Chunk c : w.getLoadedChunks()) for (Entity e : c.getEntities()) { perChunk++; Location l = e.getLocation(); if (l.getBlockX() >> 4 != c.getX() || l.getBlockZ() >> 4 != c.getZ()) wrongChunk++; }
        int homes = 0, jobs = 0; Set<Location> uniqueHomes = new HashSet<>(), uniqueJobs = new HashSet<>();
        for (Villager v : w.getEntitiesByClass(Villager.class)) {
            Location h = v.getMemory(MemoryKey.HOME), j = v.getMemory(MemoryKey.JOB_SITE);
            if (h != null) { homes++; uniqueHomes.add(h); } if (j != null) { jobs++; uniqueJobs.add(j); }
        }
        log(when + ": entities=" + n + " unique=" + ids.size() + " listed by chunks=" + perChunk + " in wrong chunk=" + wrongChunk + " villagers=" + w.getEntitiesByClass(Villager.class).size() + " sheep=" + w.getEntitiesByClass(Sheep.class).size());
        log(when + ": homes=" + homes + " distinct=" + uniqueHomes.size() + " jobs=" + jobs + " distinct=" + uniqueJobs.size());
    }

    void threading() {
        try {
            Class<?> c = Class.forName("io.papermc.paper.worldthreading.WorldTickCoordinator");
            String s = ""; for (String m : List.of("ParallelPhases", "ExclusiveSections", "RegionPhases", "RegionsTicked", "ScopedExclusiveSections")) s += m + "=" + c.getMethod("get" + m).invoke(null) + " ";
            Class<?> p = Class.forName("io.papermc.paper.worldthreading.SensorPrecompute");
            for (String m : List.of("Scans", "Used", "Mismatches")) s += "Sensor" + m + "=" + p.getMethod("get" + m).invoke(null) + " ";
            log(s);
        } catch (ClassNotFoundException e) { log("unmodified server"); } catch (Exception e) { log(e.toString()); }
    }

    @EventHandler public void drop(EntityDropItemEvent e) { guarded(() -> eggs++); }
    @EventHandler public void damage(EntityDamageEvent e) { guarded(() -> bites++); }
    @EventHandler public void move(EntityMoveEvent e) {
        guarded(() -> {
            int n = ++plain; reference.incrementAndGet();
            if (n % 10 == 0) { score.setScore(score.getScore() + 1); scoreExpected++; }
            int area = Math.floorDiv(e.getEntity().getLocation().getBlockX() + GAP / 2, GAP), next = (area + 1) % AREAS;
            if (n % 500 == 0) {
                Location target = new Location(w, next * GAP + .5, ground + 1, 20.5);
                for (Entity s : w.getNearbyEntities(new Location(w, area * GAP, ground, 0), 60, 20, 60)) if (s instanceof Sheep && s != e.getEntity()) {
                    tpTried++; if (s.teleport(target) && s.getLocation().distanceSquared(target) < 1 && Arrays.asList(target.getChunk().getEntities()).contains(s)) tpOk++; break;
                }
            }
            if (n % 100 == 0) { Block b = w.getBlockAt(next * GAP + n / 100 % 16, ground + 6, 0); b.setType(Material.STONE); if (b.getType() == Material.STONE) blocks++; b.setType(Material.AIR); }
        });
    }
    void guarded(Runnable r) {
        if (inside.getAndIncrement() != 0) overlaps.incrementAndGet();
        try { if (!Bukkit.isPrimaryThread()) offPrimary.incrementAndGet(); r.run(); }
        catch (Throwable t) { if (errors.getAndIncrement() < 3) t.printStackTrace(); }
        finally { inside.decrementAndGet(); }
    }
}
