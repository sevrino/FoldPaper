package bench;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Farmland;
import org.bukkit.block.data.type.Observer;
import org.bukkit.block.data.type.Piston;
import org.bukkit.block.data.type.Repeater;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** The same jar for Paper, Foldpaper and Folia: all work is done through the region scheduler, driven by a thread of its own. */
public final class CompareBench extends JavaPlugin implements Listener {
    static final int GAP = Integer.getInteger("bench.gap", 1024), STEP = Integer.getInteger("bench.step", 40), MAX = Integer.getInteger("bench.max", 480), TOGETHER = 2;
    static final boolean FOLIA = has("io.papermc.paper.threadedregions.RegionizedServer");
    static boolean has(String c) { try { Class.forName(c); return true; } catch (ClassNotFoundException e) { return false; } }
    World w; final StringBuilder out = new StringBuilder(); final List<Area> areas = new ArrayList<>();
    final List<Double> samples = new ArrayList<>(); volatile boolean sampling, watering;
    record Report(Object region, double avg, double p95) {}
    void log(String s) { out.append(s).append('\n'); getLogger().info("RESULT " + s); }
    @EventHandler public void end(ServerTickEndEvent e) { if (sampling) synchronized (samples) { samples.add(e.getTickDuration()); } }

    final class Area {
        final int cx, cz, lo, hi; int g; final AtomicInteger ticks = new AtomicInteger();
        Area(int cx, int cz, int lo, int hi) { this.cx = cx; this.cz = cz; this.lo = lo; this.hi = hi; }
        <T> CompletableFuture<T> call(Callable<T> c) { CompletableFuture<T> f = new CompletableFuture<>(); Bukkit.getRegionScheduler().execute(CompareBench.this, w, cx >> 4, cz >> 4, () -> { try { f.complete(c.call()); } catch (Throwable t) { f.completeExceptionally(t); } }); return f; }
        CompletableFuture<?> run(Consumer<Area> c) { return call(() -> { c.accept(this); return null; }); }
        void later(int t, Runnable r) { Bukkit.getRegionScheduler().runDelayed(CompareBench.this, w, cx >> 4, cz >> 4, x -> r.run(), t); }
        CompletableFuture<?> load() {
            List<CompletableFuture<?>> all = new ArrayList<>();
            for (int x = lo; x < hi; x++) for (int z = lo; z < hi; z++) { int fx = (cx >> 4) + x, fz = (cz >> 4) + z; all.add(w.getChunkAtAsync(fx, fz).thenAccept(c -> w.addPluginChunkTicket(fx, fz, CompareBench.this))); }
            return CompletableFuture.allOf(all.toArray(new CompletableFuture[0])).thenCompose(v -> run(a -> {
                g = w.getHighestBlockYAt(cx, cz) + 1;
                Bukkit.getRegionScheduler().runAtFixedRate(CompareBench.this, w, cx >> 4, cz >> 4, t -> ticks.incrementAndGet(), 1, 1); }));
        }
        Block at(int x, int y, int z) { return w.getBlockAt(cx + x, g + y, cz + z); }
        List<Entity> entities() { List<Entity> l = new ArrayList<>(); for (int x = lo; x < hi; x++) for (int z = lo; z < hi; z++) l.addAll(Arrays.asList(w.getChunkAt((cx >> 4) + x, (cz >> 4) + z).getEntities())); return l; }
        void clear() {
            entities().forEach(Entity::remove);
            for (int x = -64; x < 100; x++) for (int z = -64; z < 100; z++) for (int y = 0; y < 3; y++) { Block b = at(x, y, z); if (!b.getType().isAir()) { if (b.getState(false) instanceof org.bukkit.block.Container c) c.getInventory().clear(); b.setType(Material.AIR, false); } }
            entities().forEach(Entity::remove);
        }
        Location random(Random r) { return new Location(w, cx + r.nextInt(112) - 56 + .5, g, cz + r.nextInt(112) - 56 + .5); }
        void villagers(int seed, int n) { Random r = new Random(7 + seed); for (int i = 0; i < n; i++) keep(w.spawn(random(r), Villager.class)); }
        /** @return tick times of the region this area is in, over the last seconds */
        Report report(boolean longer) throws Exception {
            Object region = Class.forName("io.papermc.paper.threadedregions.TickRegionScheduler").getMethod("getCurrentRegion").invoke(null);
            Object data = region.getClass().getMethod("getData").invoke(region), handle = data.getClass().getMethod("getRegionSchedulingHandle").invoke(data);
            Object r = find(handle.getClass(), longer ? "getTickReport15s" : "getTickReport5s").invoke(handle, System.nanoTime());
            Object per = r.getClass().getMethod("timePerTickData").invoke(r), all = per.getClass().getMethod("segmentAll").invoke(per), best = per.getClass().getMethod("segment95PercentBest").invoke(per);
            return new Report(region, (double) all.getClass().getMethod("average").invoke(all) / 1e6, (double) best.getClass().getMethod("greatest").invoke(best) / 1e6);
        }
    }
    static java.lang.reflect.Method find(Class<?> c, String name) throws Exception { for (; c != null; c = c.getSuperclass()) for (var m : c.getDeclaredMethods()) if (m.getName().equals(name)) { m.setAccessible(true); return m; } throw new NoSuchMethodException(name); }

    static void keep(Mob m) { m.setPersistent(true); m.setRemoveWhenFarAway(false); if (!(m instanceof Zombie) && !(m instanceof IronGolem)) m.setInvulnerable(true); }
    static void join(Collection<? extends CompletableFuture<?>> l) { CompletableFuture.allOf(l.toArray(new CompletableFuture[0])).orTimeout(90, TimeUnit.SECONDS).join(); }
    void all(Consumer<Area> c) { join(areas.stream().map(a -> a.run(c)).toList()); }
    void global(Runnable r) { CompletableFuture<Void> f = new CompletableFuture<>(); Bukkit.getGlobalRegionScheduler().execute(this, () -> { try { r.run(); f.complete(null); } catch (Throwable t) { f.completeExceptionally(t); } }); f.join(); }
    static long gc() { return java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream().filter(b -> !b.getName().contains("Concurrent")).mapToLong(b -> b.getCollectionTime()).sum(); }
    static long cpu() { return ((com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime(); }

    /** @return the average ticks per second of all areas */
    double measure(String name, int seconds) throws Exception {
        areas.forEach(a -> a.ticks.set(0)); synchronized (samples) { samples.clear(); } sampling = true; long gc0 = gc(), t0 = System.nanoTime(), c0 = cpu();
        Thread.sleep(seconds * 1000L);
        double wall = (System.nanoTime() - t0) / 1e9, cores = (cpu() - c0) / 1e9 / wall; sampling = false; long gc = gc() - gc0;
        double tps = areas.stream().mapToDouble(a -> Math.min(20, a.ticks.get() / wall)).average().orElse(0), min = areas.stream().mapToDouble(a -> Math.min(20, a.ticks.get() / wall)).min().orElse(0);
        String mspt; int regions = 1;
        if (FOLIA) {
            Map<Object, Report> m = new IdentityHashMap<>(); for (Area a : areas) { Report r = a.call(() -> a.report(seconds > 10)).join(); m.put(r.region, r); }
            regions = m.size(); mspt = String.format(Locale.ROOT, "mspt avg=%.2f p95=%.2f slowest region=%.2f sum=%.2f", m.values().stream().mapToDouble(Report::avg).average().orElse(0), m.values().stream().mapToDouble(Report::p95).average().orElse(0), m.values().stream().mapToDouble(Report::avg).max().orElse(0), m.values().stream().mapToDouble(Report::avg).sum());
        } else synchronized (samples) { Collections.sort(samples); mspt = String.format(Locale.ROOT, "mspt avg=%.2f p95=%.2f", samples.stream().mapToDouble(d -> d).average().orElse(0), samples.get((int) (samples.size() * .95))); }
        log(String.format(Locale.ROOT, "%s: tps=%.2f lowest=%.2f %s cores=%.2f regions=%d gc=%dms", name, tps, min, mspt, cores, regions, gc));
        return tps;
    }

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this); w = Bukkit.getWorlds().get(0); boolean capacity = "capacity".equals(System.getProperty("bench.mode"));
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000);
                global(() -> { w.setTime(capacity ? 18000 : 2000); w.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false); w.setGameRule(GameRule.DO_WEATHER_CYCLE, false); if (!capacity) w.setGameRule(GameRule.RANDOM_TICK_SPEED, 0); });
                if (capacity) capacity(); else areas();
            } catch (Throwable x) { x.printStackTrace(); log("FAILED " + x); }
            try { Files.writeString(Path.of("result.txt"), out); } catch (Exception e) { e.printStackTrace(); }
            Runtime.getRuntime().halt(0); // saving the many chunks of a world nobody needs takes minutes
        }, "bench driver"); t.setDaemon(true); t.start();
    }

    static final Object[][] MOBS = {{Zombie.class, 25}, {Skeleton.class, 20}, {Creeper.class, 15}, {Spider.class, 10}, {Sheep.class, 5}, {Cow.class, 5}, {Pig.class, 5}, {Chicken.class, 5}, {Bat.class, 10}};
    @SuppressWarnings("unchecked") void capacity() throws Exception {
        for (int players = 0; ; ) {
            List<Area> added = new ArrayList<>(); for (int i = 0; i < STEP / TOGETHER; i++, players += TOGETHER) { int n = players / TOGETHER; added.add(new Area(n % 16 * GAP, n / 16 * GAP, -3, 3)); }
            join(added.stream().map(Area::load).toList());
            for (Area a : added) a.run(x -> { Random r = new Random(x.cx * 31L + x.cz); for (Object[] m : MOBS) for (int i = 0; i < (int) m[1] * TOGETHER; i++) {
                Mob mob = w.spawn(new Location(w, x.cx + r.nextInt(80) - 40 + .5, x.g, x.cz + r.nextInt(80) - 40 + .5), (Class<? extends Mob>) m[0]); mob.setPersistent(true); mob.setRemoveWhenFarAway(false); mob.setInvulnerable(true); } }).join();
            areas.addAll(added); Thread.sleep(5000);
            double tps = measure("players=" + players, 10);
            int mobs = 0; for (Area a : areas) mobs += a.call(() -> (int) a.entities().stream().filter(e -> e instanceof Mob).count()).join();
            Runtime r = Runtime.getRuntime(); log("  mobs=" + mobs + " heap=" + (r.totalMemory() - r.freeMemory() >> 20) + "MB");
            if (tps < 18.5) { log(String.format(Locale.ROOT, "limit=%.0f", players * tps / 20)); return; }
            if (players >= MAX) { log("limit=over " + players); return; }
        }
    }

    void areas() throws Exception {
        for (int a = 0; a < 4; a++) areas.add(new Area(a * GAP, 0, -6, 7));
        join(areas.stream().map(Area::load).toList());
        work("villagers spread", 8, a -> a.villagers(a.cx / GAP, 500));
        work("villagers dense", 8, a -> { if (a.cx == 0) for (int i = 0; i < 4; i++) a.villagers(i, 500); });
        work("mixed", 4, this::mixed);
        work("hoppers", 1, this::hoppers); work("redstone", 1, this::clocks); work("pistons", 1, this::pistons);
        watering = true; work("water", 0, a -> flood(a, 0)); watering = false; Thread.sleep(3000);
        global(() -> w.setGameRule(GameRule.RANDOM_TICK_SPEED, 400)); work("crops", 1, this::crops);
    }
    static final String ONLY = System.getProperty("bench.only", ""); // comma separated names, empty: all
    void work(String name, int settle, Consumer<Area> build) throws Exception {
        if (!ONLY.isEmpty() && !Arrays.asList(ONLY.split(",")).contains(name)) return;
        all(Area::clear); all(build); Thread.sleep(settle * 1000L); measure(name, 15);
        List<String> s = new ArrayList<>(); for (Area a : areas) s.add(a.call(() -> {
            int blocks = 0, items = 0; for (int x = -2; x < 98; x++) for (int z = -2; z < 98; z++) for (int y = 0; y < 3; y++) { Block b = a.at(x, y, z); if (b.getType().isAir()) continue; blocks++; if (b.getState(false) instanceof org.bukkit.block.Container c) for (ItemStack i : c.getInventory()) if (i != null) items += i.getAmount(); }
            return "mobs=" + a.entities().stream().filter(e -> e instanceof Mob).count() + " blocks=" + blocks + " items=" + items; }).join());
        log("  " + s);
    }
    void mixed(Area a) {
        Random r = new Random(a.cx / GAP);
        for (int i = 0; i < 40; i++) {
            int x = -40 + (i % 10) * 8, z = -30 + (i / 10) * 12;
            for (int p = 0; p < 2; p++) { Bed d = (Bed) Material.RED_BED.createBlockData(); d.setFacing(BlockFace.SOUTH); d.setPart(p == 1 ? Bed.Part.HEAD : Bed.Part.FOOT); a.at(x, 0, z + p).setBlockData(d, false); }
            a.at(x + 3, 0, z).setType(i % 2 == 0 ? Material.COMPOSTER : Material.LECTERN);
        }
        a.villagers(a.cx / GAP, 100);
        for (int i = 0; i < 40; i++) { keep(w.spawn(a.random(r), Sheep.class)); keep(w.spawn(a.random(r), Chicken.class)); if (i < 10) { keep(w.spawn(a.random(r), Zombie.class)); keep(w.spawn(a.random(r), IronGolem.class)); } }
    }
    void hoppers(Area a) {
        BlockFace[] f = {BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH}; int[][] o = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        for (int i = 0; i < 32; i++) for (int k = 0; k < 32; k++) for (int c = 0; c < 4; c++) {
            Block b = a.at(i * 3 + o[c][0], 0, k * 3 + o[c][1]); var d = (org.bukkit.block.data.type.Hopper) Material.HOPPER.createBlockData(); d.setFacing(f[c]); b.setBlockData(d, false);
            ((org.bukkit.block.Hopper) b.getState(false)).getInventory().addItem(new ItemStack(c % 2 == 0 ? Material.STONE : Material.DIRT, 5 + c)); }
    }
    void repeater(Block b, BlockFace face, int delay) { b.getRelative(BlockFace.DOWN).setType(Material.STONE, false); Repeater r = (Repeater) Material.REPEATER.createBlockData(); r.setFacing(face); r.setDelay(delay); b.setBlockData(r, false); }
    void clocks(Area a) {
        for (int i = 0; i < 24; i++) for (int k = 0; k < 24; k++) {
            int x = i * 4, z = k * 4; for (int[] p : new int[][]{{0, 0}, {2, 0}, {2, 1}, {0, 1}}) a.at(x + p[0], 0, z + p[1]).setType(Material.REDSTONE_WIRE, false);
            repeater(a.at(x + 1, 0, z), BlockFace.WEST, 1 + (i + k) % 2); repeater(a.at(x + 1, 0, z + 1), BlockFace.EAST, 1); }
        for (int i = 0; i < 24; i++) for (int k = 0; k < 24; k++) { a.at(i * 4, 0, k * 4).getState().update(true, true); Block s = a.at(i * 4 - 1, 0, k * 4); s.setType(Material.REDSTONE_BLOCK, true); s.setType(Material.AIR, true); }
    }
    void pistons(Area a) {
        for (int i = 0; i < 24; i++) for (int k = 0; k < 24; k++) {
            int x = i * 4, z = k * 4; Piston p = (Piston) Material.STICKY_PISTON.createBlockData(); p.setFacing(BlockFace.SOUTH); a.at(x, 0, z).setBlockData(p, false); a.at(x, 0, z + 1).setType(Material.STONE, false);
            Observer o = (Observer) Material.OBSERVER.createBlockData(); o.setFacing(BlockFace.EAST); a.at(x + 1, 0, z).setBlockData(o, false); o = (Observer) Material.OBSERVER.createBlockData(); o.setFacing(BlockFace.WEST); a.at(x + 2, 0, z).setBlockData(o, true); }
    }
    void flood(Area a, int step) { int n = watering ? step : 1; for (int i = 0; i < 8; i++) for (int k = 0; k < 8; k++) a.at(i * 12 + 5, 1, k * 12 + 5).setType(n % 2 == 0 ? Material.WATER : Material.AIR, true); if (watering) a.later(50, () -> flood(a, n + 1)); }
    void crops(Area a) { for (int x = 0; x < 96; x++) for (int z = 0; z < 96; z++) { Farmland d = (Farmland) Material.FARMLAND.createBlockData(); d.setMoisture(7); a.at(x, 0, z).setBlockData(x % 8 == 0 ? Material.WATER.createBlockData() : d, false); if (x % 8 != 0) a.at(x, 1, z).setType(Material.WHEAT, false); } }
}
