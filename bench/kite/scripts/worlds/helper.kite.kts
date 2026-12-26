import org.bukkit.event.entity.EntityDamageEvent

System.setProperty("kt.loads", (Integer.getInteger("kt.loads", 0) + 1).toString())
@Suppress("UNCHECKED_CAST")
(System.getProperties().getOrPut("kt.refs") { java.util.concurrent.CopyOnWriteArrayList<Any>() } as MutableList<Any>).add(java.lang.ref.WeakReference(this.javaClass.classLoader))
var seen = 0
on<EntityDamageEvent> { seen++ }
command("kthelper") { execute { _, _ -> System.setProperty("kt.calls", (Integer.getInteger("kt.calls", 0) + 1).toString()) } }
