package io.papermc.paper.worldthreading;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeCache;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import org.bukkit.Material;
import org.bukkit.craftbukkit.inventory.CraftRecipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Feature: worlds and regions look for recipes at the same time, which can load maps and call plugins. */
@AllFeatures
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RecipeThreadingTest {

    private final ServerLevel[] levels = new ServerLevel[2];
    private final RecipeManager recipes = mock(RecipeManager.class, withSettings().stubOnly());

    @BeforeEach
    void setup() {
        assertTrue(WorldTickCoordinator.ENABLED && WorldTickCoordinator.THREADS >= 2);
        final MinecraftServer server = mock(MinecraftServer.class, withSettings().stubOnly());
        for (int i = 0; i < this.levels.length; ++i) {
            this.levels[i] = mock(ServerLevel.class, withSettings().stubOnly());
            final ServerChunkCache chunks = mock(ServerChunkCache.class, withSettings().stubOnly());
            when(this.levels[i].getServer()).thenReturn(server);
            when(this.levels[i].getChunkSource()).thenReturn(chunks);
            when(this.levels[i].recipeAccess()).thenReturn(this.recipes);
        }
        when(server.getAllLevels()).thenReturn(List.of(this.levels));
    }

    /** Ticks both worlds on a thread of its own, as a deadlock would never end. */
    private void tick(final Consumer<ServerLevel> tick) throws Exception {
        final AtomicBoolean done = new AtomicBoolean();
        final Thread ticker = new ca.spottedleaf.moonrise.common.util.TickThread(() -> {
            WorldTickCoordinator.tickWorlds(List.of(this.levels), tick);
            done.set(true);
        }, "Test ticker");
        ticker.setDaemon(true);
        ticker.start();
        ticker.join(20_000L);
        assertFalse(ticker.isAlive(), "deadlock");
        assertTrue(done.get(), "failed");
    }

    private static CraftingInput input(final ItemStack item) {
        return CraftingInput.of(1, 1, List.of(item));
    }

    @Test
    void searchWaitsWithoutKeepingTheCache() throws Exception {
        final CountDownLatch searching = new CountDownLatch(1);
        when(this.recipes.getRecipeFor(any(), any(), any(ServerLevel.class))).thenAnswer(call -> {
            if (call.getArgument(2) == this.levels[0]) {
                searching.countDown();
                Thread.sleep(200L); // the other world asks for exclusive access now
                WorldTickCoordinator.runSerial(() -> {}); // like for a map which is not in memory
            }
            return Optional.empty();
        });
        final RecipeCache cache = new RecipeCache(10);
        this.tick(level -> {
            if (level != this.levels[0]) {
                try {
                    assertTrue(searching.await(10, TimeUnit.SECONDS));
                } catch (final InterruptedException ex) {
                    throw new RuntimeException(ex);
                }
                WorldTickCoordinator.enterExclusive();
            }
            cache.get(level, input(new ItemStack(Items.PAPER)));
        });
    }

    @SuppressWarnings("unchecked")
    @Test
    void resultsAreStillCached() {
        final RecipeHolder<CraftingRecipe> recipe = mock(RecipeHolder.class);
        final AtomicInteger searches = new AtomicInteger();
        when(this.recipes.getRecipeFor(any(), any(), any(ServerLevel.class))).thenAnswer(call -> {
            searches.incrementAndGet();
            return call.<CraftingInput>getArgument(1).getItem(0).is(Items.PAPER) ? Optional.of(recipe) : Optional.empty();
        });
        final RecipeCache cache = new RecipeCache(2);
        for (int i = 0; i < 3; ++i) {
            assertSame(recipe, cache.get(this.levels[0], input(new ItemStack(Items.PAPER, 3 + i))).orElseThrow());
            assertTrue(cache.get(this.levels[1], input(new ItemStack(Items.STONE))).isEmpty());
        }
        assertEquals(2, searches.get());
        cache.get(this.levels[0], input(new ItemStack(Items.DIRT))); // replaces paper, which was used before stone
        cache.get(this.levels[0], input(new ItemStack(Items.STONE)));
        assertEquals(3, searches.get());
        cache.get(this.levels[0], input(new ItemStack(Items.PAPER)));
        assertEquals(4, searches.get());

        final RecipeManager reloaded = mock(RecipeManager.class, withSettings().stubOnly());
        when(reloaded.getRecipeFor(any(), any(), any(ServerLevel.class))).thenReturn(Optional.empty());
        when(this.levels[0].recipeAccess()).thenReturn(reloaded);
        assertTrue(cache.get(this.levels[0], input(new ItemStack(Items.PAPER))).isEmpty());
    }

    @Test
    void resultIsNotKeptWhenItemsChangeDuringTheSearch() {
        final ItemStack item = new ItemStack(Items.PAPER);
        final AtomicInteger searches = new AtomicInteger();
        when(this.recipes.getRecipeFor(any(), any(), any(ServerLevel.class))).thenAnswer(call -> {
            if (searches.incrementAndGet() == 1) {
                item.setCount(0);
            }
            return Optional.empty();
        });
        final RecipeCache cache = new RecipeCache(2);
        cache.get(this.levels[0], input(item));
        cache.get(this.levels[0], input(new ItemStack(Items.PAPER)));
        assertEquals(2, searches.get());
    }

    private static Ingredient ingredient(final Predicate<org.bukkit.inventory.ItemStack> predicate) {
        // recipes keep a clone
        return CraftRecipe.toIngredient(RecipeChoice.predicateChoice(predicate, new org.bukkit.inventory.ItemStack(Material.PAPER)).clone(), true);
    }

    @Test
    void predicatesOfPluginsAreCalledOneAtATime() throws Exception {
        final int[] calls = new int[1];
        final AtomicBoolean inside = new AtomicBoolean();
        final Ingredient ingredient = ingredient(item -> {
            assertTrue(inside.compareAndSet(false, true), "two at once");
            ++calls[0];
            Thread.yield();
            inside.set(false);
            return item.getType() == Material.PAPER;
        });
        this.tick(level -> {
            for (int i = 0; i < 2000; ++i) {
                assertTrue(ingredient.test(new ItemStack(Items.PAPER)));
                assertFalse(ingredient.test(new ItemStack(Items.STONE)));
            }
        });
        assertEquals(8000, calls[0]);
    }

    /** Defines the predicate once more like a class of a plugin, of which the origin is unknown. */
    public static final class Foreign implements Predicate<org.bukkit.inventory.ItemStack> {
        @Override
        public boolean test(final org.bukkit.inventory.ItemStack item) {
            return true;
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void uncheckedPredicatesAreIsolated() throws Exception {
        final class Loader extends ClassLoader {
            Class<?> define() throws Exception {
                try (final java.io.InputStream in = Foreign.class.getResourceAsStream("RecipeThreadingTest$Foreign.class")) {
                    final byte[] bytes = in.readAllBytes();
                    return this.defineClass(null, bytes, 0, bytes.length);
                }
            }

            Loader() {
                super(Foreign.class.getClassLoader());
            }
        }
        final Ingredient foreign = ingredient((Predicate<org.bukkit.inventory.ItemStack>) new Loader().define().getConstructor().newInstance());
        final Ingredient own = ingredient(new Foreign());
        final long before = WorldTickCoordinator.getScopedExclusiveSections();
        this.tick(level -> assertTrue(own.test(new ItemStack(Items.PAPER))));
        assertEquals(before, WorldTickCoordinator.getScopedExclusiveSections());
        this.tick(level -> assertTrue(foreign.test(new ItemStack(Items.PAPER))));
        assertEquals(before + 2, WorldTickCoordinator.getScopedExclusiveSections());
    }
}
