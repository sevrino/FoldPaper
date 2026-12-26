package io.papermc.paper.worldthreading;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Feature: block entities tick in the same cases as before when the ticker does not go through all of its objects. */
@AllFeatures
class BlockEntityTickerTest {

    private static void set(final Object of, final Class<?> in, final String name, final Object value) throws ReflectiveOperationException {
        final Field field = in.getDeclaredField(name);
        field.setAccessible(true);
        field.set(of, value);
    }

    private static TickingBlockEntity wrap(final TickingBlockEntity ticker) throws ReflectiveOperationException {
        final Constructor<?> constructor = Class.forName(LevelChunk.class.getName() + "$RebindableTickingBlockEntityWrapper").getDeclaredConstructor(TickingBlockEntity.class);
        constructor.setAccessible(true);
        return (TickingBlockEntity) constructor.newInstance(ticker);
    }

    private static void rebind(final TickingBlockEntity wrapper, final TickingBlockEntity ticker) throws ReflectiveOperationException {
        final Method method = wrapper.getClass().getDeclaredMethod("rebind", TickingBlockEntity.class);
        method.setAccessible(true);
        method.invoke(wrapper, ticker);
    }

    /** One chunk with one hopper, of which everything that decides about ticking can be changed. */
    private static final class Setup {
        final List<String> calls = new ArrayList<>();
        final BlockPos pos = new BlockPos(-37, 70, 90);
        final HopperBlockEntity hopper = new HopperBlockEntity(this.pos, Blocks.HOPPER.defaultBlockState());
        final LevelChunk chunk = mock(LevelChunk.class, withSettings().stubOnly().defaultAnswer(CALLS_REAL_METHODS));
        final ServerLevel level = mock(ServerLevel.class, withSettings().stubOnly());
        final WorldBorder border = new WorldBorder();
        BlockState state = Blocks.HOPPER.defaultBlockState();
        FullChunkStatus status = FullChunkStatus.ENTITY_TICKING;
        boolean loaded = true;
        boolean fails;
        final TickingBlockEntity bound;

        Setup() throws ReflectiveOperationException {
            set(this.chunk, LevelChunk.class, "level", this.level);
            set(this.chunk, LevelChunk.class, "fullStatus", (Supplier<FullChunkStatus>) () -> this.status);
            doReturn(net.minecraft.world.level.Level.OVERWORLD).when(this.level).dimension();
            doReturn(this.border).when(this.level).getWorldBorder();
            doAnswer(call -> this.loaded && call.<Long>getArgument(0) == ChunkPos.pack(this.pos)).when(this.level).areEntitiesLoaded(anyLong());
            final org.bukkit.craftbukkit.CraftServer server = mock(org.bukkit.craftbukkit.CraftServer.class, withSettings().stubOnly());
            final org.bukkit.plugin.PluginManager manager = mock(org.bukkit.plugin.PluginManager.class, withSettings().stubOnly());
            doReturn(server).when(this.level).getCraftServer();
            doReturn(manager).when(server).getPluginManager();
            doAnswer(call -> this.calls.add("event " + call.getArgument(0).getClass().getSimpleName())).when(manager).callEvent(any());
            doAnswer(call -> this.state).when(this.chunk).getBlockStateFinal(this.pos.getX(), this.pos.getY(), this.pos.getZ());
            doAnswer(call -> {
                this.calls.add("remove " + call.getArgument(0));
                return null;
            }).when(this.chunk).removeBlockEntity(any());
            final Method create = LevelChunk.class.getDeclaredMethod("createTicker", BlockEntity.class, BlockEntityTicker.class);
            create.setAccessible(true);
            final BlockEntityTicker<HopperBlockEntity> ticker = (level, pos, state, entity) -> {
                assertSame(this.level, level);
                assertSame(this.hopper, entity);
                this.calls.add("tick " + pos + state);
                if (this.fails) {
                    throw new IllegalStateException("on purpose");
                }
            };
            this.bound = (TickingBlockEntity) create.invoke(this.chunk, this.hopper, ticker);
        }

        void change(final Random random) throws ReflectiveOperationException {
            this.hopper.setLevel(null);
            set(this.hopper, BlockEntity.class, "level", random.nextInt(8) == 0 ? null : this.level);
            set(this.hopper, BlockEntity.class, "remove", random.nextInt(8) == 0);
            this.state = random.nextInt(4) == 0 ? Blocks.STONE.defaultBlockState() : Blocks.HOPPER.defaultBlockState();
            this.status = random.nextInt(6) == 0 ? FullChunkStatus.FULL : FullChunkStatus.BLOCK_TICKING;
            this.loaded = random.nextInt(6) != 0;
            this.fails = random.nextInt(6) == 0;
            this.border.setSize(random.nextInt(6) == 0 ? 100 : 200);
        }
    }

    @Test
    void ticksInTheSameCases() throws ReflectiveOperationException {
        final java.util.Map<String, Integer> found = new java.util.HashMap<>();
        for (int seed = 0; seed < 60; ++seed) {
            final Setup before = new Setup();
            final Setup after = new Setup();
            final TickingBlockEntity wrapper = wrap(after.bound);
            for (int i = 0; i < 20; ++i) {
                before.change(new Random(seed * 100L + i));
                after.change(new Random(seed * 100L + i));
                assertEquals(before.bound.isRemoved(), wrapper.isRemoved());
                assertEquals(ChunkPos.pack(before.bound.getPos()), wrapper.chunkKey());
                before.bound.tick();
                wrapper.tick();
                assertEquals(before.calls, after.calls, "seed " + seed);
            }
            before.calls.forEach(call -> found.merge(call.split(" ")[0], 1, Integer::sum));
        }
        assertTrue(found.get("tick") > 100 && found.get("remove") > 50 && found.get("event") > 20, found.toString());
    }

    @Test
    void followsRebindingAndForeignTickers() throws ReflectiveOperationException {
        final Setup first = new Setup();
        final Setup second = new Setup();
        first.change(new Random(1));
        for (final Setup setup : List.of(first, second)) {
            set(setup.hopper, BlockEntity.class, "level", setup.level);
            set(setup.hopper, BlockEntity.class, "remove", false);
            setup.state = Blocks.HOPPER.defaultBlockState();
            setup.status = FullChunkStatus.ENTITY_TICKING;
            setup.loaded = true;
            setup.fails = false;
            setup.border.setSize(1000);
        }
        final TickingBlockEntity wrapper = wrap(first.bound);
        wrapper.tick();
        assertEquals(1, first.calls.size());
        rebind(wrapper, second.bound);
        wrapper.tick();
        assertEquals(1, first.calls.size());
        assertEquals(1, second.calls.size());

        final List<String> calls = new ArrayList<>();
        final TickingBlockEntity other = new TickingBlockEntity() { // knows nothing but the methods there were before
            @Override
            public void tick() {
                calls.add("tick");
            }

            @Override
            public boolean isRemoved() {
                return calls.size() > 1;
            }

            @Override
            public BlockPos getPos() {
                return new BlockPos(1000, 0, 2000);
            }

            @Override
            public String getType() {
                return "other";
            }
        };
        set(wrapper, wrapper.getClass(), "ticker", other); // like a plugin
        assertEquals(ChunkPos.pack(1000 >> 4, 2000 >> 4), wrapper.chunkKey());
        assertFalse(wrapper.isRemoved());
        wrapper.tick();
        wrapper.tick();
        assertTrue(wrapper.isRemoved());
        assertEquals(List.of("tick", "tick"), calls);
        assertEquals(1, second.calls.size());

        final Field none = LevelChunk.class.getDeclaredField("NULL_TICKER");
        none.setAccessible(true);
        rebind(wrapper, (TickingBlockEntity) none.get(null));
        assertTrue(wrapper.isRemoved());
        wrapper.tick();
        assertEquals(1, second.calls.size());
    }
}
