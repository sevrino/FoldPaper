import dev.echonine.kite.api.*
import org.bukkit.event.Event
import org.bukkit.event.block.*
import org.bukkit.event.inventory.InventoryMoveItemEvent

val counts = sortedMapOf<String, Int>()   // knows nothing about threads
var inside = false
var overlaps = 0
var offPrimary = 0
fun count(name: String) {
    if (inside) overlaps++
    inside = true
    if (!server.isPrimaryThread) offPrimary++
    counts.merge(name, 1, Int::plus)
    inside = false
}
on<BlockRedstoneEvent> { count("redstone") }
on<BlockPhysicsEvent> { count("physics") }
on<BlockPistonExtendEvent> { count("extend") }
on<BlockPistonRetractEvent> { count("retract") }
on<BlockFromToEvent> { count("flow") }
on<InventoryMoveItemEvent> { count("hopper") }
on<BlockGrowEvent> { count("grow") }
onLoad { println("KT ready original"); server.globalRegionScheduler.runAtFixedRate(200, 200) { println("KT counts=$counts overlaps=$overlaps offPrimary=$offPrimary") } }
