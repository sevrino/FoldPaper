import dev.echonine.kite.api.*
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.entity.Zombie
import org.bukkit.event.entity.*
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.ItemStack

val kills = java.util.concurrent.atomic.AtomicInteger()   // same script, but allowed on Folia
var uptime = 0
command("hello") { execute { sender, _ -> sender.sendPlainMessage("hi") } }
on<PlayerJoinEvent> { it.player.sendPlainMessage("Welcome ${it.player.name}") }
on<EntityDeathEvent> { if (it.entity is Zombie) { kills.incrementAndGet(); if (Math.random() < 0.1) it.drops.add(ItemStack(Material.DIAMOND)) } }
on<EntityDamageEvent> { if (it.entity is Player) println("${it.entity.name} hurt") }
onLoad { server.globalRegionScheduler.runAtFixedRate(20, 20) { uptime++; server.onlinePlayers.forEach { p -> p.sendPlainMessage("Online: ${server.onlinePlayers.size}") } } }
onLoad { println("KT ready typical") }
