package bench;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Hopper;
import org.bukkit.block.data.*;
import org.bukkit.block.data.type.Farmland;
import org.bukkit.block.data.type.Observer;
import org.bukkit.block.data.type.Piston;
import org.bukkit.block.data.type.Repeater;
import org.bukkit.event.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Work done by blocks in 4 distant areas of one world. Everything but the random ticks is deterministic, so all block states must equal those of the original server. */
public final class BlockBench extends JavaPlugin implements Listener {
    static final int AREAS = 4, GAP = 1024, N = 24, TICKS = 300;
    /** Quick mode: ticks follow each other without a pause, the chosen phases are repeated in one server, and nothing is saved. */
    static final boolean QUICK = Boolean.getBoolean("bench.quick"); static final int ROUNDS = QUICK ? Integer.getInteger("bench.rounds", 4) : 1;
    static final List<String> ONLY = Arrays.stream(System.getProperty("bench.only", "").split(",")).filter(s -> !s.isBlank()).toList();
    World w; int g; List<Double> samples; final StringBuilder out = new StringBuilder();
    void log(String s) { out.append(s).append('\n'); getLogger().info("RESULT " + s); }
    void later(int t, Runnable r) { Bukkit.getScheduler().runTaskLater(this, () -> { try { r.run(); } catch (Throwable x) { x.printStackTrace(); log("FAILED " + x); finish(); } }, t); }
    @EventHandler public void end(ServerTickEndEvent e) { if (skip) skip = false; else if (samples != null) samples.add(e.getTickDuration()); }
    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); if (Boolean.getBoolean("bench.events")) Bukkit.getPluginManager().registerEvents(new Counter(), this); later(20, this::setup); }
    int plain, overlaps, offPrimary; boolean inside; final Map<String, Integer> events = new TreeMap<>();
    /** knows nothing about threads */
    public final class Counter implements Listener {
        void on(Event e) { if (inside) overlaps++; inside = true; if (!Bukkit.isPrimaryThread()) offPrimary++; plain++; events.merge(e.getEventName(), 1, Integer::sum); inside = false; }
        @EventHandler public void a(org.bukkit.event.block.BlockRedstoneEvent e) { on(e); }
        @EventHandler public void b(org.bukkit.event.block.BlockPhysicsEvent e) { on(e); }
        @EventHandler public void c(org.bukkit.event.block.BlockPistonExtendEvent e) { on(e); }
        @EventHandler public void d(org.bukkit.event.block.BlockPistonRetractEvent e) { on(e); }
        @EventHandler public void e(org.bukkit.event.block.BlockFromToEvent e) { on(e); }
        @EventHandler public void f(org.bukkit.event.inventory.InventoryMoveItemEvent e) { on(e); }
        @EventHandler public void g(org.bukkit.event.block.BlockGrowEvent e) { on(e); }
    }
    void setup() {
        w = new WorldCreator("bench_blocks").type(WorldType.FLAT).seed(42).generateStructures(false).createWorld();
        w.setSpawnFlags(false, false); w.setTime(2000); w.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false); w.setGameRule(GameRule.DO_WEATHER_CYCLE, false); w.setGameRule(GameRule.RANDOM_TICK_SPEED, 0);
        for (int a = 0; a < AREAS; a++) for (int x = -1; x < 7; x++) for (int z = -1; z < 7; z++) w.addPluginChunkTicket(a * GAP / 16 + x, z, this);
        g = w.getHighestBlockYAt(0, 0) + 1;
        if (QUICK) { Bukkit.getWorlds().forEach(x -> x.setAutoSave(false)); Bukkit.getServerTickManager().requestGameToSprint(10_000_000); }
        Map<String, java.util.function.IntConsumer> all = new LinkedHashMap<>(); all.put("hoppers", this::hoppers); all.put("redstone clocks", this::clocks); all.put("pistons", this::pistons); all.put("water", this::water); all.put("random ticks (crops, grass, ice)", this::crops);
        Runnable next = this::finish; List<String> names = new ArrayList<>(all.keySet()); names.removeIf(n -> !ONLY.isEmpty() && ONLY.stream().noneMatch(n::startsWith)); Collections.reverse(names);
        for (int r = 0; r < ROUNDS; r++) for (String n : names) { Runnable then = next; next = () -> run(n, all.get(n), then); }
        next.run();
    }
    void clear() { for (int a = 0; a < AREAS; a++) for (int x = -4; x < 100; x++) for (int z = -4; z < 100; z++) for (int y = g; y < g + 8; y++) { Block b = w.getBlockAt(a * GAP + x, y, z); if (!b.getType().isAir()) { if (b.getState(false) instanceof org.bukkit.block.Container c) c.getInventory().clear(); b.setType(Material.AIR, false); } } w.getEntities().forEach(org.bukkit.entity.Entity::remove); }
    void run(String name, java.util.function.IntConsumer build, Runnable next) {
        clear(); for (int a = 0; a < AREAS; a++) build.accept(a);
        later(20, () -> { long[] h = new long[1]; samples = new ArrayList<>(); hash(h, TICKS / 20); later(TICKS, () -> {
            List<Double> s = samples; samples = null; Collections.sort(s);
            log(String.format(Locale.ROOT, "%s: mspt avg=%.2f median=%.2f p95=%.2f ticks=%d", name, s.stream().mapToDouble(d -> d).average().orElse(0), s.get(s.size() / 2), s.get((int) (s.size() * .95)), s.size()));
            log(name + ": " + state() + (name.startsWith("random") ? "" : " history=" + Long.toHexString(h[0])));
            if (plain > 0) { log(name + ": events=" + events + " overlapping=" + overlaps + " off primary=" + offPrimary + " exact=" + (events.values().stream().mapToInt(i -> i).sum() == plain)); events.clear(); plain = 0; }
            w.setGameRule(GameRule.RANDOM_TICK_SPEED, 0); later(5, next); }); });
    }
    /** states over time, not only at the end */
    boolean skip; // ticks which compute it are not measured
    void hash(long[] h, int left) { skip = true; long v = h[0]; for (int a = 0; a < AREAS; a++) v = v * 31 + hashArea(a, 40); h[0] = v; if (left > 1) later(19, () -> hash(h, left - 1)); }
    long hashArea(int a, int size) {
        long v = 1; for (int x = -2; x < size; x++) for (int z = -2; z < size; z++) for (int y = g; y < g + 3; y++) {
            Block b = w.getBlockAt(a * GAP + x, y, z); v = v * 31 + b.getBlockData().getAsString().hashCode();
            if (b.getType() == Material.HOPPER) for (ItemStack i : ((Hopper) b.getState(false)).getInventory()) v = v * 31 + (i == null ? 0 : i.getAmount() * 7 + i.getType().name().hashCode()); }
        return v;
    }
    String state() {
        int items = 0; Map<Material, Integer> types = new TreeMap<>(); Set<Long> hashes = new LinkedHashSet<>();
        for (int a = 0; a < AREAS; a++) { hashes.add(hashArea(a, 98)); for (int x = -2; x < 98; x++) for (int z = -2; z < 98; z++) for (int y = g; y < g + 3; y++) {
            Block b = w.getBlockAt(a * GAP + x, y, z); if (b.getType().isAir()) continue; types.merge(b.getType(), 1, Integer::sum);
            if (b.getState(false) instanceof org.bukkit.block.Container c) for (ItemStack i : c.getInventory()) if (i != null) items += i.getAmount(); } }
        return "items=" + items + " areas equal=" + (hashes.size() == 1) + " hash=" + Long.toHexString(hashes.iterator().next()) + " blocks=" + types.values().stream().mapToInt(i -> i).sum() + " drops=" + w.getEntitiesByClass(org.bukkit.entity.Item.class).size();
    }
    Block at(int a, int x, int y, int z) { return w.getBlockAt(a * GAP + x, g + y, z); }
    /** loops of 4 hoppers passing items around */
    void hoppers(int a) {
        BlockFace[] f = {BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH}; int[][] o = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        for (int i = 0; i < 32; i++) for (int k = 0; k < 32; k++) for (int c = 0; c < 4; c++) {
            Block b = at(a, i * 3 + o[c][0], 0, k * 3 + o[c][1]); org.bukkit.block.data.type.Hopper d = (org.bukkit.block.data.type.Hopper) Material.HOPPER.createBlockData(); d.setFacing(f[c]); b.setBlockData(d, false);
            ((Hopper) b.getState(false)).getInventory().addItem(new ItemStack(c % 2 == 0 ? Material.STONE : Material.DIRT, 5 + c)); }
    }
    void repeater(Block b, BlockFace face, int delay) { b.getRelative(BlockFace.DOWN).setType(Material.STONE, false); Repeater r = (Repeater) Material.REPEATER.createBlockData(); r.setFacing(face); r.setDelay(delay); b.setBlockData(r, false); }
    /** repeater loops with wire, started by one pulse */
    void clocks(int a) {
        for (int i = 0; i < N; i++) for (int k = 0; k < N; k++) {
            int x = i * 4, z = k * 4;
            for (int[] p : new int[][]{{0, 0}, {2, 0}, {2, 1}, {0, 1}}) at(a, x + p[0], 0, z + p[1]).setType(Material.REDSTONE_WIRE, false);
            repeater(at(a, x + 1, 0, z), BlockFace.WEST, 1 + (i + k) % 2); repeater(at(a, x + 1, 0, z + 1), BlockFace.EAST, 1);
        }
        for (int i = 0; i < N; i++) for (int k = 0; k < N; k++) { Block b = at(a, i * 4, 1, k * 4); b.getRelative(BlockFace.DOWN).getState().update(true, true); Block s = at(a, i * 4 - 1, 0, k * 4); s.setType(Material.REDSTONE_BLOCK, true); s.setType(Material.AIR, true); }
    }
    /** pairs of observers looking at each other keep a sticky piston moving */
    void pistons(int a) {
        for (int i = 0; i < 24; i++) for (int k = 0; k < 24; k++) {
            int x = i * 4, z = k * 4;
            Piston p = (Piston) Material.STICKY_PISTON.createBlockData(); p.setFacing(BlockFace.SOUTH); at(a, x, 0, z).setBlockData(p, false);
            at(a, x, 0, z + 1).setType(Material.STONE, false);
            Observer o = (Observer) Material.OBSERVER.createBlockData(); o.setFacing(BlockFace.EAST); at(a, x + 1, 0, z).setBlockData(o, false);
            o = (Observer) Material.OBSERVER.createBlockData(); o.setFacing(BlockFace.WEST); at(a, x + 2, 0, z).setBlockData(o, true);
        }
    }
    void water(int a) { floods(a, 0); }
    void floods(int a, int n) { if (n > 6) return; for (int i = 0; i < 8; i++) for (int k = 0; k < 8; k++) at(a, i * 12 + 5, 1, k * 12 + 5).setType(n % 2 == 0 ? Material.WATER : Material.AIR, true); later(50, () -> floods(a, n + 1)); }
    void crops(int a) {
        w.setGameRule(GameRule.RANDOM_TICK_SPEED, 400);
        for (int x = 0; x < 96; x++) for (int z = 0; z < 96; z++) { Farmland d = (Farmland) Material.FARMLAND.createBlockData(); d.setMoisture(7); at(a, x, 0, z).setBlockData(x % 8 == 0 ? Material.WATER.createBlockData() : d, false); if (x % 8 != 0) at(a, x, 1, z).setType(Material.WHEAT, false); }
    }
    void finish() {
        try { Class<?> c = Class.forName("io.papermc.paper.worldthreading.WorldTickCoordinator"); String s = ""; for (String m : List.of("RegionPhases", "RegionsTicked", "ExclusiveSections", "ScopedExclusiveSections")) s += m + "=" + c.getMethod("get" + m).invoke(null) + " "; log(s); } catch (Exception e) { log("unmodified server"); }
        try { Files.writeString(Path.of("result.txt"), out); } catch (Exception e) { e.printStackTrace(); } if (QUICK) Runtime.getRuntime().halt(0); Bukkit.shutdown();
    }
}
