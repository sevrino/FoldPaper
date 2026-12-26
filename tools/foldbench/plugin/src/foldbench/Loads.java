package foldbench;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Farmland;
import org.bukkit.block.data.type.Repeater;
import org.bukkit.entity.Bat;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Spider;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.ItemStack;

/** Builds what is measured. Blocks go into 4 distant areas, mobs into many places as if players were spread over the world. */
final class Loads {

    /** @param deterministic whether every server must end up with the same blocks */
    record Load(String id, String label, boolean deterministic) {}

    static final List<Load> ALL = List.of(
        new Load("hoppers", "호퍼 16,384개", true),
        new Load("redstone", "레드스톤 회로 2,304개", true),
        new Load("pistons", "피스톤 2,304개", true),
        new Load("water", "물 흐름 256곳", true),
        new Load("crops", "작물 성장", false),
        new Load("villagers", "주민 1,200마리, 4곳에 분산", false),
        new Load("mobs", "여러 몹 2,000마리, 20곳에 분산", false),
        new Load("crowd", "여러 몹 600마리, 한곳에 밀집", false)
    );

    private static final int AREAS = 4;
    private static final int AREA_GAP = 1024;
    private static final int AREA_SIZE = 96;
    private static final int PLACE_GAP = 384;
    private static final int PLACES_Z = 8192; // away from the areas
    private static final int CROWD_Z = -4096;

    private record Kind(Class<? extends Mob> type, int count) {}

    /** What the default spawn limits allow around one player, without what lives in water. */
    private static final List<Kind> MOBS = List.of(new Kind(Zombie.class, 25), new Kind(Skeleton.class, 20), new Kind(Creeper.class, 15), new Kind(Spider.class, 10),
        new Kind(Sheep.class, 5), new Kind(Cow.class, 5), new Kind(Pig.class, 5), new Kind(Chicken.class, 5), new Kind(Bat.class, 10));

    private final FoldBench plugin;
    private final World world;
    private final int ground;
    private int generation; // so that a load which was cleared stops

    Loads(final FoldBench plugin, final World world) {
        this.plugin = plugin;
        this.world = world;
        this.keepAreas();
        this.ground = world.getHighestBlockYAt(0, 0) + 1;
    }

    private void keepAreas() {
        for (int area = 0; area < AREAS; ++area) {
            for (int x = -1; x < 7; ++x) {
                for (int z = -1; z < 7; ++z) {
                    this.world.addPluginChunkTicket((area * AREA_GAP >> 4) + x, z, this.plugin);
                }
            }
        }
    }

    static List<Load> find(final List<String> ids) {
        if (ids.isEmpty() || ids.contains("all")) {
            return ALL;
        }
        final List<Load> ret = new ArrayList<>();
        for (final String id : ids) {
            ret.add(ALL.stream().filter(load -> load.id().equalsIgnoreCase(id)).findFirst().orElseThrow(() -> new IllegalArgumentException(
                "모르는 항목입니다: " + id + " (가능: " + ALL.stream().map(Load::id).collect(Collectors.joining(", ")) + ")")));
        }
        return ret;
    }

    /** @return ticks until everything is there */
    int build(final Load load) {
        final boolean night = load.id().equals("mobs") || load.id().equals("crowd");
        this.world.setTime(night ? 18000 : 2000); // zombies burn during the day
        switch (load.id()) {
            case "mobs" -> {
                return this.mobs(0, 20, 1);
            }
            case "crowd" -> {
                for (int i = 0; i < 6; ++i) {
                    this.place(0, CROWD_Z, 32, i);
                }
                return 0;
            }
            case "crops" -> this.world.setGameRule(GameRules.RANDOM_TICK_SPEED, 400);
            default -> {}
        }
        for (int area = 0; area < AREAS; ++area) {
            switch (load.id()) {
                case "hoppers" -> this.hoppers(area);
                case "redstone" -> this.redstone(area);
                case "pistons" -> this.pistons(area);
                case "water" -> this.water(area, 0, this.generation);
                case "crops" -> this.crops(area);
                case "villagers" -> this.villagers(area);
                default -> throw new IllegalStateException(load.id());
            }
        }
        return 0;
    }

    void clear() {
        ++this.generation;
        this.world.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        this.world.getEntities().stream().filter(entity -> !(entity instanceof Player)).forEach(Entity::remove);
        for (int area = 0; area < AREAS; ++area) {
            for (int x = -4; x < AREA_SIZE + 4; ++x) {
                for (int z = -4; z < AREA_SIZE + 4; ++z) {
                    for (int y = 0; y < 8; ++y) {
                        final Block block = this.at(area, x, y, z);
                        if (block.getType().isAir()) {
                            continue;
                        }
                        if (block.getState(false) instanceof final Container container) {
                            container.getInventory().clear();
                        }
                        block.setType(Material.AIR, false);
                    }
                }
            }
        }
        this.world.getEntities().stream().filter(entity -> !(entity instanceof Player)).forEach(Entity::remove);
        this.world.removePluginChunkTickets(this.plugin); // the chunks of the mobs would make the next load slower
        this.keepAreas();
    }

    /** All block states and items of the areas in one number. */
    String blockHash() {
        long ret = 1;
        for (int area = 0; area < AREAS; ++area) {
            for (int x = -2; x < AREA_SIZE + 2; ++x) {
                for (int z = -2; z < AREA_SIZE + 2; ++z) {
                    for (int y = 0; y < 3; ++y) {
                        final Block block = this.at(area, x, y, z);
                        if (block.getType().isAir()) {
                            continue;
                        }
                        ret = ret * 31 + block.getBlockData().getAsString().hashCode() + 7L * (x * 1000 + z);
                        if (block.getState(false) instanceof final Container container) {
                            for (final ItemStack item : container.getInventory()) {
                                ret = ret * 31 + (item == null ? 0 : item.getAmount() * 7 + item.getType().name().hashCode());
                            }
                        }
                    }
                }
            }
        }
        return Long.toHexString(ret);
    }

    private Block at(final int area, final int x, final int y, final int z) {
        return this.world.getBlockAt(area * AREA_GAP + x, this.ground + y, z);
    }

    private static <T extends Directional> T facing(final Material type, final BlockFace face, final Class<T> kind) {
        final T ret = kind.cast(type.createBlockData());
        ret.setFacing(face);
        return ret;
    }

    // ---- blocks

    /** Loops of 4 hoppers passing items around. */
    private void hoppers(final int area) {
        final BlockFace[] faces = {BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH};
        final int[][] offsets = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
        for (int i = 0; i < 32; ++i) {
            for (int k = 0; k < 32; ++k) {
                for (int corner = 0; corner < 4; ++corner) {
                    final Block block = this.at(area, i * 3 + offsets[corner][0], 0, k * 3 + offsets[corner][1]);
                    block.setBlockData(facing(Material.HOPPER, faces[corner], Directional.class), false);
                    ((Container) block.getState(false)).getInventory().addItem(new ItemStack(corner % 2 == 0 ? Material.STONE : Material.DIRT, 5 + corner));
                }
            }
        }
    }

    /** Loops of 2 repeaters and wire, each started by one pulse. */
    private void redstone(final int area) {
        for (int i = 0; i < 24; ++i) {
            for (int k = 0; k < 24; ++k) {
                final int x = i * 4;
                final int z = k * 4;
                for (final int[] wire : new int[][] {{0, 0}, {2, 0}, {2, 1}, {0, 1}}) {
                    this.at(area, x + wire[0], 0, z + wire[1]).setType(Material.REDSTONE_WIRE, false);
                }
                final Repeater there = facing(Material.REPEATER, BlockFace.WEST, Repeater.class);
                there.setDelay(1 + (i + k) % 2);
                this.at(area, x + 1, 0, z).setBlockData(there, false);
                this.at(area, x + 1, 0, z + 1).setBlockData(facing(Material.REPEATER, BlockFace.EAST, Repeater.class), false);
            }
        }
        for (int i = 0; i < 24; ++i) {
            for (int k = 0; k < 24; ++k) {
                this.at(area, i * 4, 0, k * 4).getState().update(true, true); // connects the wire
                final Block source = this.at(area, i * 4 - 1, 0, k * 4);
                source.setType(Material.REDSTONE_BLOCK, true);
                source.setType(Material.AIR, true);
            }
        }
    }

    /** Two observers looking at each other keep a sticky piston moving. */
    private void pistons(final int area) {
        for (int i = 0; i < 24; ++i) {
            for (int k = 0; k < 24; ++k) {
                final int x = i * 4;
                final int z = k * 4;
                this.at(area, x, 0, z).setBlockData(facing(Material.STICKY_PISTON, BlockFace.SOUTH, Directional.class), false);
                this.at(area, x, 0, z + 1).setType(Material.STONE, false);
                this.at(area, x + 1, 0, z).setBlockData(facing(Material.OBSERVER, BlockFace.EAST, Directional.class), false);
                this.at(area, x + 2, 0, z).setBlockData(facing(Material.OBSERVER, BlockFace.WEST, Directional.class), true);
            }
        }
    }

    /** Sources which appear and disappear, so that water always spreads or dries up. */
    private void water(final int area, final int round, final int started) {
        if (started != this.generation) {
            return;
        }
        for (int i = 0; i < 8; ++i) {
            for (int k = 0; k < 8; ++k) {
                this.at(area, i * 12 + 5, 1, k * 12 + 5).setType(round % 2 == 0 ? Material.WATER : Material.AIR, true);
            }
        }
        this.plugin.later(50, () -> this.water(area, round + 1, started));
    }

    private void crops(final int area) {
        final Farmland farmland = (Farmland) Material.FARMLAND.createBlockData();
        farmland.setMoisture(farmland.getMaximumMoisture());
        for (int x = 0; x < AREA_SIZE; ++x) {
            for (int z = 0; z < AREA_SIZE; ++z) {
                if (x % 8 == 0) {
                    this.at(area, x, 0, z).setType(Material.WATER, false);
                    continue;
                }
                this.at(area, x, 0, z).setBlockData(farmland, false);
                this.at(area, x, 1, z).setType(Material.WHEAT, false);
            }
        }
    }

    // ---- mobs

    private void villagers(final int area) {
        final Random random = new Random(area);
        for (int i = 0; i < 300; ++i) {
            this.spawn(Villager.class, area * AREA_GAP + random.nextInt(80) + 8, random.nextInt(80) + 8);
        }
    }

    /**
     * One place each tick, because their chunks have to be generated.
     * @param players whose mobs are in each place
     */
    int mobs(final int from, final int to, final int players) {
        final int started = this.generation;
        for (int i = from; i < to; ++i) {
            final int place = i;
            this.plugin.later(i - from + 1, () -> {
                if (started == this.generation) {
                    for (int player = 0; player < players; ++player) {
                        this.place(place % 16 * PLACE_GAP, PLACES_Z + place / 16 * PLACE_GAP, 80, place + player * 10_000);
                    }
                }
            });
        }
        return to - from + 1;
    }

    /** The mobs around one player. */
    private void place(final int centerX, final int centerZ, final int size, final int seed) {
        final Random random = new Random(seed);
        for (int x = -4; x < 4; ++x) {
            for (int z = -4; z < 4; ++z) {
                this.world.addPluginChunkTicket((centerX >> 4) + x, (centerZ >> 4) + z, this.plugin);
            }
        }
        for (final Kind kind : MOBS) {
            for (int i = 0; i < kind.count(); ++i) {
                this.spawn(kind.type(), centerX + random.nextInt(size) - size / 2, centerZ + random.nextInt(size) - size / 2);
            }
        }
    }

    private void spawn(final Class<? extends Mob> type, final int x, final int z) {
        final Mob mob = this.world.spawn(new Location(this.world, x + 0.5, this.ground, z + 0.5), type);
        mob.setPersistent(true);
        mob.setRemoveWhenFarAway(false);
        mob.setInvulnerable(true);
    }

    int countMobs() {
        return this.world.getEntitiesByClass(Mob.class).size();
    }
}
