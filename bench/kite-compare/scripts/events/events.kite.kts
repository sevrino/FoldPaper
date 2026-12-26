import dev.echonine.kite.api.*
import java.util.concurrent.atomic.LongAdder
import org.bukkit.event.block.*
import org.bukkit.event.inventory.InventoryMoveItemEvent

// the same for Paper, Foldpaper and Folia: counters are thread-safe, as Folia calls events from several threads
val counts = java.util.concurrent.ConcurrentHashMap<String, LongAdder>()
fun count(name: String) { counts.computeIfAbsent(name) { LongAdder() }.increment() }
on<BlockRedstoneEvent> { count("redstone") }
on<BlockPhysicsEvent> { count("physics") }
on<BlockPistonExtendEvent> { count("extend") }
on<BlockPistonRetractEvent> { count("retract") }
on<BlockFromToEvent> { count("flow") }
on<InventoryMoveItemEvent> { count("hopper") }
on<BlockGrowEvent> { count("grow") }
onLoad { println("KT ready events"); server.globalRegionScheduler.runAtFixedRate(200, 200) { println("KT counts=${counts.toSortedMap()}") } }
