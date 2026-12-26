import dev.echonine.kite.api.*
import org.bukkit.*
import org.bukkit.entity.*
import org.bukkit.event.HandlerList
import org.bukkit.event.entity.*
import org.bukkit.scoreboard.Criteria

val names = listOf("world", "kt_1", "kt_2", "kt_3")
val perWorld = sortedMapOf<String, Int>()
var total = 0; var deaths = 0; var teleports = 0; var cycles = 0; var failed = 0; var overlaps = 0; var offPrimary = 0
var commands = 0; var sent = 0; var reloads = 0
var inside = false; var running = false
var internalReads = 0; var changedMeanwhile = 0
val watched = HashMap<String, List<Any>>()   // internal entity objects of every world
val score by lazy { server.scoreboardManager.mainScoreboard.run { getObjective("kt") ?: registerNewObjective("kt", Criteria.DUMMY, net.kyori.adventure.text.Component.text("kt")) }.getScore("total") }
fun check(ok: Boolean, what: String) { if (!ok) { failed++; println("KT FAILED $what") } }
val tickCount by lazy { watched.values.first().first().javaClass.getField("tickCount") }

/** reads internals of the other worlds by reflection, which no API call can notice, and looks whether they go on ticking meanwhile */
fun internals(own: String) {
    fun sum() = watched.entries.filter { it.key != own }.sumOf { e -> e.value.sumOf { tickCount.getInt(it) } }
    val before = sum(); val end = System.nanoTime() + 300_000
    while (System.nanoTime() < end) Thread.onSpinWait()
    internalReads++; if (sum() != before) changedMeanwhile++
}
on<EntityDamageEvent> { e ->
    if (running) {
        if (inside) overlaps++
        inside = true
        if (!server.isPrimaryThread) offPrimary++
        total++; perWorld.merge(e.entity.world.name, 1, Int::plus)
        val b = server.getWorld("kt_2")!!.getBlockAt(0, 100, 0)
        b.type = Material.STONE; check(b.type == Material.STONE, "block in another world"); b.type = Material.AIR
        if (total % 3 == 0) internals(e.entity.world.name)
        inside = false
    }
}
on<EntityDeathEvent> { e ->
    if (running && e.entity is Zombie) {
        deaths++; score.score += 1
        val pig = server.getWorld("kt_3")!!.let { it.spawn(Location(it, 5.5, 101.0, 5.5), Pig::class.java) }
        val target = Location(server.getWorld("kt_1"), 5.5, 101.0, 5.5)
        if (pig.teleport(target) && pig.world.name == "kt_1" && pig in target.chunk.entities) teleports++ else check(false, "teleport")
        pig.remove()
    }
}
command("ktcount") { execute { _, args -> commands += args[0].toInt() } }

fun fill(w: World) { val y = w.getHighestBlockYAt(0, 30) + 1.0; while (w.getEntitiesByClass(Zombie::class.java).size < 60) w.spawn(Location(w, (-14..14).random() + .5, y, (-14..14).random() + .5), Zombie::class.java).apply { isPersistent = true; removeWhenFarAway = false } }
fun setup() {
    for (n in names) {
        val w = server.getWorld(n) ?: WorldCreator(n).type(WorldType.FLAT).generateStructures(false).createWorld()!!
        w.time = 18000; w.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false)
        for (x in -3..3) for (z in -3..3) w.addPluginChunkTicket(x, z, plugin)
        val g = w.getHighestBlockYAt(0, 30) + 1
        for (i in -16..16) for (y in g..g + 3) for ((x, z) in listOf(i to -16, i to 16, -16 to i, 16 to i)) w.getBlockAt(x, y, z).type = Material.GLASS
        repeat(12) { w.spawn(Location(w, (-14..14).random() + .5, g.toDouble(), (-14..14).random() + .5), IronGolem::class.java) }
        fill(w)
        watched[n] = w.getEntitiesByClass(IronGolem::class.java).map { it.javaClass.getMethod("getHandle").invoke(it) }
    }
    score.score = 0; running = true
}
fun cycle() {
    val w = WorldCreator("kt_tmp").type(WorldType.FLAT).generateStructures(false).createWorld()
    check(w != null && server.getWorld("kt_tmp") === w, "world not loaded at once")
    w!!.getBlockAt(0, 100, 0).type = Material.GOLD_BLOCK; check(w.getBlockAt(0, 100, 0).type == Material.GOLD_BLOCK, "block in new world")
    val ok = server.unloadWorld(w, false) && server.getWorld("kt_tmp") == null
    check(ok, "world not unloaded at once"); if (ok) cycles++
}
fun finish() {
    running = false
    server.dispatchCommand(server.consoleSender, "kthelper")
    println("KT total=$total sum=${perWorld.values.sum()} $perWorld overlaps=$overlaps offPrimary=$offPrimary failed=$failed")
    println("KT deaths=$deaths teleports=$teleports score=${score.score} cycles=$cycles commands=$commands/$sent")
    println("KT internal reads=$internalReads other worlds ticked meanwhile=$changedMeanwhile")
    System.gc(); System.gc()
    val alive = (System.getProperties()["kt.refs"] as List<*>).count { (it as java.lang.ref.WeakReference<*>).get() != null }
    println("KT reloads=$reloads helper loads=${System.getProperty("kt.loads")} calls=${System.getProperty("kt.calls")} damage listeners=${EntityDamageEvent.getHandlerList().registeredListeners.count { it.plugin.name == "Kite" }} class loaders alive=$alive")
    server.shutdown()
}
onLoad {
    server.scheduler.runTask(40) {
        setup(); var t = 0
        server.scheduler.runTaskTimer(1) { task ->
            t++
            if (t % 2 == 0) { sent += 2; server.dispatchCommand(server.consoleSender, "ktcount 2") }
            if (t % 10 == 0) names.forEach { fill(server.getWorld(it)!!) }
            if (t % 40 == 0 && cycles < 8) cycle()
            if (t % 100 == 0 && reloads < 5) { reloads++; server.dispatchCommand(server.consoleSender, "kite reload helper") }
            if (t == 640) { task.cancel(); finish() }
        }
    }
}
