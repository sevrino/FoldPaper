package foldbench;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Measures the time per tick, either of the server as it is ("watch") or under loads which it builds in a world of its own.
 * When started by foldbench.py, ticks follow each other without the pause up to 50 ms. Otherwise a processor which rests between
 * them runs slower, and the same load takes several times as long depending on what else the computer does.
 * That world is created for each run and deleted afterwards. Nothing in other worlds is changed.
 */
public final class FoldBench extends JavaPlugin implements Listener {

    private static final String WORLD_PREFIX = "foldbench_";
    private static final int SETTLE = 60;
    private static final int CAPACITY_STEP = 20;
    private static final int CAPACITY_MAX = 400;
    private static final int CAPACITY_PLAYERS = 2; // in each place, most memory is needed for chunks
    private static final double TICK_LIMIT = 50.0;

    private World world;
    private Loads loads;
    private CommandSender viewer;
    private boolean running;
    private boolean auto;
    private int ticks;
    private Path output;
    private JsonArray results;
    private JsonObject capacity;

    private List<Double> samples; // null while not measuring
    private long measureStart;
    private long gcStart;

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
        final String phases = System.getProperty("foldbench.auto");
        if (phases == null) {
            return;
        }
        this.auto = true;
        this.later(40, () -> this.start(Bukkit.getConsoleSender(), Loads.find(Arrays.asList(phases.split(","))),
            Integer.getInteger("foldbench.ticks", 400), Boolean.getBoolean("foldbench.capacity"), true, Path.of(System.getProperty("foldbench.out"))));
    }

    @Override
    public void onDisable() {
        this.samples = null;
        this.removeWorld();
    }

    @EventHandler
    public void onTickEnd(final ServerTickEndEvent event) {
        if (this.samples != null) {
            this.samples.add(event.getTickDuration());
        }
    }

    // ---- commands

    @Override
    public boolean onCommand(final CommandSender sender, final Command command, final String label, final String[] args) {
        final String action = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        final List<String> rest = new ArrayList<>(Arrays.asList(args).subList(Math.min(1, args.length), args.length));
        switch (action) {
            case "start", "capacity" -> {
                if (this.isBusy(sender)) {
                    return true;
                }
                final boolean confirmed = rest.remove("confirm");
                if (!confirmed && Bukkit.getOnlinePlayers().stream().anyMatch(player -> player != sender)) {
                    sender.sendMessage("접속 중인 다른 플레이어가 렉을 겪게 됩니다. 그래도 하려면 명령 끝에 confirm을 붙이세요.");
                    return true;
                }
                final boolean onlyCapacity = action.equals("capacity");
                final List<Loads.Load> chosen;
                try {
                    chosen = onlyCapacity ? List.of() : Loads.find(rest);
                } catch (final IllegalArgumentException ex) {
                    sender.sendMessage(ex.getMessage());
                    return true;
                }
                this.start(sender, chosen, 200, onlyCapacity, false, this.resultFile());
            }
            case "watch" -> {
                if (this.isBusy(sender)) {
                    return true;
                }
                int time = 60;
                if (!rest.isEmpty()) {
                    try {
                        time = Math.clamp(Integer.parseInt(rest.getFirst()), 5, 3600);
                    } catch (final NumberFormatException ex) {
                        sender.sendMessage("시간은 초 단위 숫자로 적으세요. 예: /foldbench watch 60");
                        return true;
                    }
                }
                this.watch(sender, time);
            }
            case "stop" -> {
                if (!this.running) {
                    sender.sendMessage("측정 중이 아닙니다.");
                    return true;
                }
                this.tell("측정을 멈췄습니다. 결과는 저장하지 않습니다.");
                this.end();
            }
            case "list" -> Loads.ALL.forEach(load -> sender.sendMessage(load.id() + " - " + load.label()));
            default -> {
                sender.sendMessage("/foldbench watch [초] - 지금 서버를 그대로 측정 (부하를 주지 않음)");
                sender.sendMessage("/foldbench start [항목...] - 임시 월드에 부하를 만들어 측정 (렉이 생김)");
                sender.sendMessage("/foldbench capacity - 틱당 50ms를 넘을 때까지 몹을 늘림 (렉이 생김)");
                sender.sendMessage("/foldbench list - 항목 보기, /foldbench stop - 중단");
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(final CommandSender sender, final Command command, final String alias, final String[] args) {
        final Stream<String> options = args.length == 1 ? Stream.of("watch", "start", "capacity", "list", "stop")
            : args[0].equalsIgnoreCase("start") ? Loads.ALL.stream().map(Loads.Load::id) : Stream.empty();
        return options.filter(option -> option.startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))).toList();
    }

    private boolean isBusy(final CommandSender sender) {
        if (this.running) {
            sender.sendMessage("이미 측정 중입니다. 멈추려면 /foldbench stop");
        }
        return this.running;
    }

    // ---- runs

    private void begin(final CommandSender sender, final int ticks, final Path file) {
        this.running = true;
        this.viewer = sender;
        this.ticks = ticks;
        this.output = file;
        this.results = new JsonArray();
        this.capacity = null;
        Bukkit.getServer().allowPausing(this, false); // an empty server would stop ticking
    }

    private void start(final CommandSender sender, final List<Loads.Load> chosen, final int ticks, final boolean withCapacity, final boolean warmUp, final Path file) {
        this.begin(sender, ticks, file);
        this.world = new WorldCreator(WORLD_PREFIX + Long.toHexString(System.currentTimeMillis())).type(WorldType.FLAT).seed(42).generateStructures(false).createWorld();
        this.world.setAutoSave(false);
        this.world.setGameRule(GameRules.SPAWN_MOBS, false);
        this.world.setGameRule(GameRules.ADVANCE_TIME, false);
        this.world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        this.world.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        this.loads = new Loads(this, this.world);
        if (this.auto) {
            Bukkit.getServerTickManager().requestGameToSprint(Integer.MAX_VALUE);
        } else {
            this.tell("측정을 시작합니다. 약 " + (chosen.size() * (ticks + SETTLE + 40) / 20 + (withCapacity ? 120 : 0)) + "초 걸립니다.");
        }
        Runnable next = this::finish;
        if (withCapacity) {
            final Runnable then = next;
            next = () -> this.capacity(0, 0, 0.0, new JsonArray(), then);
        }
        for (final Loads.Load load : chosen.reversed()) {
            final Runnable then = next;
            next = () -> this.measure(load, ticks, true, then);
        }
        if (warmUp) { // the JVM compiles the code while it runs, which makes everything slower at first
            for (final Loads.Load load : chosen.reversed()) {
                final Runnable then = next;
                next = () -> this.measure(load, 200, false, then);
            }
        }
        next.run();
    }

    private void measure(final Loads.Load load, final int ticks, final boolean keep, final Runnable next) {
        final int ready = this.loads.build(load);
        this.later(ready + SETTLE, () -> {
            this.startSamples();
            this.later(ticks, () -> {
                final JsonObject result = this.stopSamples();
                result.addProperty("id", load.id());
                result.addProperty("label", load.label());
                if (load.deterministic()) {
                    result.addProperty("blocks", this.loads.blockHash());
                }
                if (keep) {
                    this.results.add(result);
                    this.tell(load.label() + ": " + summary(result));
                }
                this.loads.clear();
                this.later(10, next);
            });
        });
    }

    private void capacity(final int places, final int before, final double timeBefore, final JsonArray steps, final Runnable next) {
        final int now = places + CAPACITY_STEP;
        final int ready = this.loads.mobs(places, now, CAPACITY_PLAYERS);
        this.later(ready + SETTLE, () -> {
            this.startSamples();
            this.later(100, () -> {
                final JsonObject step = this.stopSamples();
                final int mobs = this.loads.countMobs();
                final double time = step.get("avg").getAsDouble();
                step.addProperty("mobs", mobs);
                steps.add(step);
                this.tell(String.format(Locale.ROOT, "몹 %,d마리: %s", mobs, summary(step)));
                // collecting garbage all the time says nothing about the speed of the server
                final boolean memory = step.get("gcMs").getAsLong() > 0.2 * time * step.get("ticks").getAsInt();
                if (!memory && time <= TICK_LIMIT && now < CAPACITY_MAX) {
                    this.capacity(now, mobs, time, steps, next);
                    return;
                }
                final boolean reached = !memory && time > TICK_LIMIT;
                this.capacity = new JsonObject();
                this.capacity.addProperty("reached", reached);
                this.capacity.addProperty("mobs", reached ? Math.round(before + (mobs - before) * (TICK_LIMIT - timeBefore) / (time - timeBefore)) : memory ? before : mobs);
                this.capacity.addProperty("memory", memory);
                this.capacity.add("steps", steps);
                this.tell(String.format(Locale.ROOT, reached ? "렉 없이 버티는 몹 수: 약 %,d마리" : memory ? "몹 %,d마리까지는 렉이 없고, 그 뒤로는 메모리가 부족해 멈춥니다." : "몹 %,d마리까지 렉이 없어 여기서 멈춥니다.", this.capacity.get("mobs").getAsLong()));
                this.loads.clear();
                this.later(10, next);
            });
        });
    }

    private void watch(final CommandSender sender, final int time) {
        this.begin(sender, time * 20, this.resultFile());
        this.tell(time + "초 동안 지금 서버를 측정합니다.");
        this.startSamples();
        this.later(time * 20, () -> {
            final JsonObject result = this.stopSamples();
            result.addProperty("id", "watch");
            result.addProperty("label", "현재 서버");
            this.results.add(result);
            this.tell(summary(result));
            final JsonArray worlds = new JsonArray();
            for (final World each : Bukkit.getWorlds()) {
                final JsonObject one = new JsonObject();
                int blockEntities = 0;
                final Chunk[] chunks = each.getLoadedChunks();
                for (final Chunk chunk : chunks) {
                    blockEntities += chunk.getTileEntities(false).length;
                }
                one.addProperty("name", each.getName());
                one.addProperty("players", each.getPlayers().size());
                one.addProperty("chunks", chunks.length);
                one.addProperty("entities", each.getEntities().size());
                one.addProperty("blockEntities", blockEntities);
                worlds.add(one);
                this.tell(String.format(Locale.ROOT, "%s: 플레이어 %d명, 청크 %,d개, 엔티티 %,d개, 블록 엔티티 %,d개", each.getName(), each.getPlayers().size(), chunks.length, each.getEntities().size(), blockEntities));
            }
            result.add("worlds", worlds);
            this.finish();
        });
    }

    private void finish() {
        final JsonObject all = new JsonObject();
        final JsonObject server = new JsonObject();
        server.addProperty("name", Bukkit.getName());
        server.addProperty("version", Bukkit.getVersion());
        server.addProperty("minecraft", Bukkit.getMinecraftVersion());
        server.addProperty("java", Runtime.version().toString());
        server.addProperty("cpus", Runtime.getRuntime().availableProcessors());
        server.addProperty("heapMb", Runtime.getRuntime().maxMemory() >> 20);
        server.addProperty("os", System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        server.addProperty("plugins", Bukkit.getPluginManager().getPlugins().length);
        all.add("server", server);
        all.addProperty("ticks", this.ticks);
        all.addProperty("withoutPause", this.auto);
        all.add("results", this.results);
        if (this.capacity != null) {
            all.add("capacity", this.capacity);
        }
        try {
            Files.createDirectories(this.output.toAbsolutePath().getParent());
            Files.writeString(this.output, new GsonBuilder().setPrettyPrinting().create().toJson(all));
            this.tell("결과 파일: " + this.output);
        } catch (final IOException ex) {
            this.getSLF4JLogger().error("Could not write {}", this.output, ex);
            this.tell("결과 파일을 쓰지 못했습니다: " + ex.getMessage());
        }
        this.end();
    }

    private void end() {
        this.samples = null;
        Bukkit.getScheduler().cancelTasks(this);
        this.removeWorld();
        Bukkit.getServer().allowPausing(this, true);
        this.running = false;
        if (this.auto) {
            Bukkit.shutdown();
        }
    }

    // ---- measuring

    private void startSamples() {
        this.gcStart = gcPauses();
        this.measureStart = System.nanoTime();
        this.samples = new ArrayList<>();
    }

    private JsonObject stopSamples() {
        final List<Double> times = this.samples;
        this.samples = null;
        final double elapsed = (System.nanoTime() - this.measureStart) / 1.0e9;
        Collections.sort(times);
        final int count = times.size();
        final JsonObject ret = new JsonObject();
        ret.addProperty("avg", round(times.stream().mapToDouble(Double::doubleValue).average().orElse(0.0)));
        ret.addProperty("median", round(times.get(count / 2)));
        ret.addProperty("p95", round(times.get((int) (count * 0.95))));
        ret.addProperty("max", round(times.getLast()));
        ret.addProperty("tps", round(Math.min(20.0, this.auto ? 1000.0 / Math.max(1.0, ret.get("avg").getAsDouble()) : count / elapsed)));
        ret.addProperty("ticks", count);
        ret.addProperty("gcMs", gcPauses() - this.gcStart);
        return ret;
    }

    /** Milliseconds for which collections stopped the server. Collectors also list the time they work next to it, which is left out. */
    private static long gcPauses() {
        long ret = 0;
        for (final GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (!bean.getName().contains("Cycles") && !bean.getName().contains("Concurrent")) {
                ret += Math.max(0, bean.getCollectionTime());
            }
        }
        return ret;
    }

    private static double round(final double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String summary(final JsonObject result) {
        return String.format(Locale.ROOT, "틱당 평균 %.1fms, 중앙값 %.1fms, 느린 5%% %.1fms, 최대 %.1fms, TPS %.1f", result.get("avg").getAsDouble(), result.get("median").getAsDouble(),
            result.get("p95").getAsDouble(), result.get("max").getAsDouble(), result.get("tps").getAsDouble());
    }

    // ---- helpers

    void later(final int ticks, final Runnable task) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                task.run();
            } catch (final RuntimeException ex) {
                this.getSLF4JLogger().error("Measuring failed", ex);
                this.tell("측정에 실패했습니다: " + ex);
                this.end();
            }
        }, ticks);
    }

    private void tell(final String message) {
        this.getSLF4JLogger().info(message);
        if (this.viewer instanceof final Player player && player.isOnline()) {
            player.sendMessage("[FoldBench] " + message);
        }
    }

    private Path resultFile() {
        return this.getDataFolder().toPath().resolve("results").resolve(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(LocalDateTime.now()) + ".json");
    }

    /** Only ever deletes the folder of the world which this run created. */
    private void removeWorld() {
        final World old = this.world;
        if (old == null) {
            return;
        }
        this.world = null;
        this.loads = null;
        final Path folder = old.getWorldPath();
        for (final Player player : old.getPlayers()) {
            player.teleport(Bukkit.getWorlds().getFirst().getSpawnLocation());
        }
        old.getEntities().stream().filter(entity -> !(entity instanceof Player)).forEach(Entity::remove);
        old.removePluginChunkTickets(this);
        if (!Bukkit.unloadWorld(old, false)) {
            this.getSLF4JLogger().warn("Could not unload {}, delete {} after stopping the server", old.getName(), folder);
            return;
        }
        if (!folder.getFileName().toString().startsWith(WORLD_PREFIX) || !Files.isDirectory(folder)) {
            return;
        }
        try (final Stream<Path> files = Files.walk(folder)) {
            for (final Path file : files.sorted(Collections.reverseOrder()).toList()) {
                Files.delete(file);
            }
        } catch (final IOException ex) {
            this.getSLF4JLogger().warn("Could not delete {}, it is no longer needed", folder, ex);
        }
    }
}
