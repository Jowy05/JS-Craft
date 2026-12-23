package dev.jowy05.jscraft.live

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.core.DeviceTuning
import dev.jowy05.jscraft.core.ExternalBackups
import dev.jowy05.jscraft.core.ModsRuntime
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.model.Waypoint
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Pruebas en vivo con el motor Soulshale REAL dentro del proceso de la app.
 * Se lanza con: am instrument -w -e scenario <nombre> dev.jowy05.jscraft.test/dev.jowy05.jscraft.live.EngineLiveRunner
 * Las líneas "HOST ..." las atiende el guion del PC (bots reales de Minecraft).
 */
class EngineLiveRunner : Instrumentation() {
    private lateinit var args: Bundle
    private val app get() = JsCraftApp.instance
    private val sm get() = app.serverManager
    private val repo get() = app.repository
    private var pass = 0
    private var fail = 0

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle()
        start()
    }

    private fun log(s: String) { Log.i(TAG, s) }

    private fun check(name: String, ok: Boolean, detail: String = "") {
        if (ok) pass++ else fail++
        log("${if (ok) "PASS" else "FAIL"} | $name | ${detail.replace('\n', ' ').take(300)}")
    }

    private fun waitFor(ms: Long, step: Long = 100, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (try { cond() } catch (_: Exception) { false }) return true
            Thread.sleep(step)
        }
        return false
    }

    private fun cmd(id: String, line: String, timeoutS: Long = 20): List<String> {
        val l = CountDownLatch(1)
        var out: List<String> = emptyList()
        sm.runCommand(id, line) { out = it; l.countDown() }
        l.await(timeoutS, TimeUnit.SECONDS)
        return out
    }

    private fun <T> await(timeoutS: Long, def: T, block: ((T) -> Unit) -> Unit): T {
        val l = CountDownLatch(1)
        var r = def
        block { r = it; l.countDown() }
        l.await(timeoutS, TimeUnit.SECONDS)
        return r
    }

    private fun mk(id: String, port: Int = 25565, edit: (ServerConfig) -> ServerConfig = { it }): ServerConfig {
        val dir = repo.serverDir(id)
        if (dir.exists() && !args.containsKey("keep")) {
            File(dir, "cache").let { if (it.exists()) it.delete() }
            dir.deleteRecursively()
        }
        val c = edit(
            ServerConfig(
                id = id, name = "Live $id", onlineMode = false, tunnelEnabled = false,
                javaPort = port, seed = "12345", viewDistance = 4, simulationDistance = 3,
                pauseWhenEmptySec = 0, welcomeGreetingEveryJoin = true
            )
        )
        repo.saveServer(c)
        return c
    }

    private fun startAndWait(id: String, ms: Long = 420_000): Boolean {
        val t0 = System.currentTimeMillis()
        sm.startServer(id)
        waitFor(ms) { sm.getState(id).status.let { it == ServerStatus.ONLINE || it == ServerStatus.ERROR } }
        val ok = sm.getState(id).status == ServerStatus.ONLINE
        log("arranque $id online=$ok en ${System.currentTimeMillis() - t0} ms")
        if (!ok) sm.getState(id).consoleLines.takeLast(12).forEach { log("  consola: ${it.text}") }
        return ok
    }

    private fun stopAndWait(id: String): Boolean {
        val l = CountDownLatch(1)
        sm.stopServer(id) { l.countDown() }
        l.await(40, TimeUnit.SECONDS)
        return waitFor(8000) { !sm.activeServerIds().contains(id) }
    }

    /** Con [settle] espera además a que estén todos en el mundo: antes, lo que se les mande se pierde. */
    private fun bots(id: String, n: Int, port: Int, settle: Boolean = true): Boolean {
        log("HOST bots $n $port")
        return waitFor(45_000) { sm.getState(id).onlinePlayers.size >= n } && (!settle || waitFor(45_000, 500) { sm.queryPlayerPositionsSync(id).size >= n })
    }

    /** Guarda otra forma de entrar y la aplica, como Conexión. Devuelve por qué no se ha podido, o `null`. */
    private fun go(id: String, way: OutsideAccess): String? { repo.edit(id) { it.withOutside(way) }; return await<String?>(30, "no contesta") { cb -> sm.applyOutside(id, cb) } }

    /** Sale en la lista antes de estar en el mundo; en un emulador lento, segundos antes. Lo que se le haga mientras tanto se pierde. */
    private fun inWorld(id: String) = waitFor(45_000, 500) { sm.queryPlayerPositionsSync(id).isNotEmpty() }

    override fun onStart() {
        super.onStart()
        waitForIdleSync()
        val sc = args.getString("scenario") ?: "core"
        log("BEGIN $sc")
        try {
            // Ajustes de fábrica: un Monkey anterior pudo tocar cualquier interruptor.
            app.getSharedPreferences("jscraft_prefs", 0).edit().clear().commit()
            app.prefs.eulaAccepted = true
            // Si la prueba anterior se cortó a mitad, la app reanuda sola aquel servidor en cuanto ve el Wi-Fi, y ocupa el puerto.
            Thread.sleep(1500)
            for (left in sm.activeServerIds()) { log("quedaba encendido «$left»: ${if (stopAndWait(left)) "parado" else "no se para"}") }
            app.prefs.autoResumeOnPowerOrWifi = false
            app.prefs.kioskAutoLock = false
            when (sc) {
                "warmup" -> { mk("warm"); check("primer arranque con descarga Vanilla", startAndWait("warm", 540_000)); stopAndWait("warm") }
                "core" -> core()
                "spoof" -> spoof()
                "panic" -> panic()
                "backups" -> backups()
                "exports" -> exports()
                "watchdog" -> watchdog()
                "world" -> worldThings()
                "delete" -> deleteKeepsCache()
                "badconfig" -> badConfig()
                "panic2" -> panicModes()
                "busy" -> busyLocks()
                "queue" -> slowCommands()
                "heat" -> heat()
                "battery" -> battery()
                "restart" -> restarts()
                "crowd" -> crowd()
                "webserve" -> webServe()
                "review" -> review()
                "joinorder" -> joinOrder()
                "night" -> night()
                "medir" -> medir()
                "hung" -> hung()
                "stall" -> stall()
                "idlepregen" -> idlePregen()
                "datapacks" -> datapacks()
                "mods" -> mods()
                "movidas" -> modsMoved()
                "direccion" -> address()
                "directa" -> direct()
                "identidad" -> identities()
                "guarda" -> keepsPlayers()
                "antes" -> beforeUpdate()
                "despues" -> afterUpdate()
                "packs" -> packs()
                "external" -> external()
                "tuning" -> tuning()
                "back" -> back()
                "fabric" -> fabric()
                else -> check("escenario desconocido", false, sc)
            }
        } catch (t: Throwable) {
            check("excepción en $sc", false, Log.getStackTraceString(t))
        }
        for (id in sm.activeServerIds()) stopAndWait(id)
        log("END $sc pass=$pass fail=$fail")
        finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\n$sc pass=$pass fail=$fail\n") })
    }

    // --- Jugador real, saludo, bossbar, comandos, posiciones
    private fun core() {
        val id = "core"; mk(id)
        check("arranca", startAndWait(id)) ; if (sm.getState(id).status != ServerStatus.ONLINE) return
        check("bot entra y se detecta", bots(id, 1, 25565), sm.getState(id).onlinePlayers.toString())
        log("HOST expect saludo-chat|confiar en JS-Servers")
        log("HOST expect saludo-titulo|\"title\"")
        Thread.sleep(3500)

        // Bossbar con "/" (URL, 24/7)
        val bb = await(15, false to "") { cb -> sm.showAnnouncementBossBar(id, "Abierto 24/7", "red", "progress", 80) { o, m -> cb(o to m) } }
        val list = cmd(id, "bossbar list").joinToString(" ")
        check("bossbar con «/» existe de verdad", list.contains("24/7"), "app dijo $bb | motor: $list")

        // op / deop: texto traducido
        val op = cmd(id, "op bot00000"); val opT = ServerManager.translateCommandFeedback("op bot00000", op)
        check("op traducido", opT.second.contains("ahora es operador"), "$op -> $opT")
        val dop = cmd(id, "deop bot00000"); val dopT = ServerManager.translateCommandFeedback("deop bot00000", dop)
        check("deop traducido", dopT.second.contains("ya no es operador"), "$dop -> $dopT")

        // Comando largo: no debe ejecutarse dos veces
        val before = sm.getState(id).consoleLines.size
        val lag = cmd(id, "soulshale lag 15", 25)
        Thread.sleep(1500)
        val after = sm.getState(id).consoleLines.drop(0).joinToString(" ¦ ") { it.text }
        check("comando de >5 s no se ejecuta dos veces", !after.contains("already running", true), "fb=$lag previo=$before")
        waitFor(16_000) { sm.getState(id).consoleLines.any { it.text.contains("MSPT", true) && it.text.contains("chunk", true) } }

        // TP a jugador inexistente no puede anunciarse como éxito
        val wp = Waypoint("w1", "Casa", 100, 80, -45, "overworld")
        val tpBad = await(15, true to "") { cb -> sm.teleportToWaypoint(id, "NoExiste", wp) { o, m -> cb(o to m) } }
        check("TP a jugador ausente da error", !tpBad.first, tpBad.toString())
        val tpOk = await(15, false to "") { cb -> sm.teleportToWaypoint(id, "bot00000", wp) { o, m -> cb(o to m) } }
        check("TP a waypoint", tpOk.first, tpOk.toString())
        cmd(id, "tp bot00000 12.7 90 -7.3")
        val cap = await(15, null as Waypoint?) { cb -> sm.capturePlayerWaypoint(id, "bot00000", "Aquí") { _, _, w -> cb(w) } }
        check("waypoint captura el bloque que pisa (12, -8)", cap?.x == 12 && cap.z == -8, "$cap")

        val pos = sm.queryPlayerPositionsSync(id)
        check("radar: posición y ping", pos.size == 1 && pos[0].pingMs >= 0, pos.toString())

        // Autocompletado con barra
        val s1 = await(5, null as dev.jowy05.jscraft.model.SuggestionResult?) { cb -> sm.suggestCommand(id, "/gamemode cre") { cb(it) } }
        val txt = "/gamemode cre"
        val rep = s1?.let { txt.substring(0, it.start.coerceIn(0, txt.length)) + (it.suggestions.firstOrNull() ?: "") }
        check("autocompletado respeta «/»", rep == "/gamemode creative", "$s1 -> $rep")
        log("HOST stopbots")
        check("salida detectada", waitFor(20_000) { sm.getState(id).onlinePlayers.isEmpty() })
        check("para limpio", stopAndWait(id), sm.getState(id).status.name)
        check("estado final STOPPED", waitFor(3000) { sm.getState(id).status == ServerStatus.STOPPED }, sm.getState(id).status.name)
    }

    // --- Un jugador sin permisos intenta falsear túnel / captcha / arranque
    private fun spoof() {
        val id = "spoof"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        check("bot entra", bots(id, 1, 25565))
        log("HOST say /me https://malsoulshale.org/captcha?x=1")
        Thread.sleep(1500)
        log("HOST say /me entrad en trampa.tunnel.soulshale.org")
        Thread.sleep(1500)
        log("HOST say /msg bot00000 https://x.soulshale.org/captcha?y=2")
        Thread.sleep(1500)
        log("HOST say hola a todos trampa2.tunnel.soulshale.org")
        Thread.sleep(2500)
        val st = sm.getState(id)
        check("jugador no puede falsear el captcha", st.tunnelCaptchaUrl == null, "${st.tunnelCaptchaUrl}")
        check("jugador no puede falsear la dirección del túnel", st.tunnelAddress.isEmpty(), st.tunnelAddress)
        st.consoleLines.takeLast(8).forEach { log("  consola: ${it.text}") }
        log("HOST stopbots")
    }

    private fun panic() {
        val id = "panic"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        check("bot entra", bots(id, 1, 25565))
        val on = await(60, false to "") { cb -> sm.activatePanicMode(id) { o, m -> cb(o to m) } }
        check("pánico activado", on.first, on.second)
        val gm = cmd(id, "data get entity bot00000 playerGameType").joinToString(" ")
        check("no-OP en aventura", gm.trim().endsWith("2"), gm)
        log("HOST stopbots"); Thread.sleep(1500)
        stopAndWait(id)
        startAndWait(id)
        val wl = File(repo.serverDir(id), "server.properties").readText().contains("white-list=true")
        check("tras reiniciar en pánico sigue la whitelist", wl)
        check("tras reiniciar sigue marcado pánico", sm.getState(id).panicModeActive)
    }

    private fun backups() {
        val id = "bk"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        for (i in 1..3) {
            val r = await(60, false to "") { cb -> sm.createBackup(id, null) { o, m -> cb(o to m) } }
            check("copia $i", r.first, r.second); Thread.sleep(1100)
        }
        val shown = sm.getState(id).activityEvents.filter { it.kind == "backup" }
        check("cada copia sale una vez y sin rutas internas", shown.size == 3 && shown.none { it.subtitle.orEmpty().contains('/') }, shown.map { it.subtitle }.toString())
        stopAndWait(id)
        val dir = File(repo.serverDir(id), "backups")
        log("backups/: " + dir.listFiles()?.joinToString { it.name })
        check("la lista muestra 3 copias reales", repo.listBackups(id).size == 3, repo.listBackups(id).joinToString { it.name })
        val pr = repo.pruneOldBackups(id, 1)
        val objs = File(dir, "objects")
        check("limpiar copias conserva los datos comunes", objs.exists() && (objs.walkTopDown().count { it.isFile } > 0), "podadas=$pr")
        val left = repo.listBackups(id)
        check("queda 1 copia", left.count { it.name != "objects" } == 1, left.joinToString { it.name })
        val name = left.firstOrNull { it.name != "objects" }?.name ?: "nada"
        val rs = await(90, false to "") { cb -> sm.restoreBackupOffline(id, name) { o, m -> cb(o to m) } }
        check("la copia que queda se puede restaurar", rs.first, rs.second)
        check("arranca tras restaurar", startAndWait(id))
        stopAndWait(id)
    }

    private fun zipNames(f: File): List<String> = try { ZipFile(f).use { z -> z.entries().toList().map { it.name } } } catch (e: Exception) { listOf("!no-zip ${e.message}") }

    private fun exports() {
        val id = "ex"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        cmd(id, "op bot00000"); cmd(id, "save-all")
        val outDir = File(app.getExternalFilesDir(null) ?: app.filesDir, "exports").apply { mkdirs() }
        val on = File(outDir, "on-${System.currentTimeMillis()}.zip")
        val r1 = await(100, false to "") { cb -> sm.exportWorldZip(id, on) { o, m -> cb(o to m) } }
        val n1 = if (on.isFile) zipNames(on) else listOf("dir=${on.isDirectory}")
        check("exportar encendido: Vanilla válido o rechazo claro", (r1.first && n1.any { it.endsWith(".mca") }) || (!r1.first && r1.second.contains("etén")), "$r1 ${n1.take(6)}")
        stopAndWait(id)
        val off = File(outDir, "off-${System.currentTimeMillis()}.zip")
        val r2 = await(150, false to "") { cb -> sm.exportWorldZip(id, off) { o, m -> cb(o to m) } }
        val n2 = if (off.isFile) zipNames(off) else listOf("es carpeta=${off.isDirectory}")
        check("exportar apagado: ZIP Anvil con level.dat", r2.first && off.isFile && n2.any { it.endsWith(".mca") } && n2.any { it.endsWith("level.dat") }, "$r2 ${n2.take(6)}")

        val b = File(outDir, "bundle.zip")
        val r3 = repo.exportFullServerBundle(id, b)
        val n3 = zipNames(b)
        check("paquete completo sin caché Vanilla", r3.first && n3.none { it.contains("shared_cache") || it.startsWith("data/data") }, "$r3 entradas=${n3.size}")
        check("paquete completo lleva el mundo", n3.any { it.startsWith("world/") })
        val imp = java.io.FileInputStream(b).use { repo.importFullServerBundleFromStream(it) }
        check("importar paquete completo", imp.first != null && imp.second.contains("bot00000"), imp.second)
        // El de otra persona entra sin lo que manda en él.
        val other = java.io.FileInputStream(b).use { repo.importFullServerBundleFromStream(it, mine = false) }
        check("el de otra persona entra cerrado y sin sus operadores", other.first?.let { c ->
            val files = repo.serverDir(c.id).list()!!.toSet()
            c.outside == OutsideAccess.HOME && c.onlineMode && repo.hasWorld(c.id) && "ops.json" !in files && "whitelist.json" !in files && repo.loadOfflineLists(c.id).none { it.isOp }
        } == true && other.second.contains("Operadores: ninguno"), other.second)
        other.first?.let { c -> check("y arranca", startAndWait(c.id)); stopAndWait(c.id); waitFor(5000) { !repo.isServerActive(c.id) }; repo.deleteServer(c.id) }
        imp.first?.let { c -> check("el importado arranca", startAndWait(c.id)); stopAndWait(c.id); log("importado=${c.id} ficheros=${repo.serverDir(c.id).list()?.joinToString()}") ; File(repo.serverDir(c.id), "cache").delete(); repo.serverDir(c.id).deleteRecursively() }
        outDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun watchdog() {
        val id = "wd"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        Thread.sleep(2500)
        val pid = File("/proc").listFiles()!!.firstOrNull { f -> try { File(f, "cmdline").readText().contains("libsoulshale") } catch (_: Exception) { false } }?.name?.toInt() ?: -1
        log("pid motor=$pid")
        // Muerte de golpe: es lo que hace Android cuando falta memoria
        android.os.Process.sendSignal(pid, 9)
        check("tras matarlo el sistema vuelve solo", waitFor(8000) { sm.getState(id).status == ServerStatus.STARTING } && waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE }, sm.getState(id).lastError ?: "")
        // Caída ordenada: el motor avisa «stopping» por el socket y sale con error
        Thread.sleep(3000)
        val f = sm.javaClass.getDeclaredField("running").apply { isAccessible = true }
        val inst = (f.get(sm) as java.util.concurrent.ConcurrentHashMap<*, *>)[id]!!
        sm.javaClass.declaredMethods.first { it.name == "handleSocketEvent" }.apply { isAccessible = true }.let { m ->
            val ev = JSONObject().put("event", "stopping")
            if (m.parameterTypes.size == 3) m.invoke(sm, id, inst, ev) else m.invoke(sm, id, ev)
        }
        android.os.Process.sendSignal(enginePid(), 9)
        check("tras una caída ordenada (avisa «stopping») también vuelve", waitFor(8000) { sm.getState(id).status == ServerStatus.STARTING } && waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE }, "${sm.getState(id).status} ${sm.getState(id).lastError ?: ""}")
        // SIGTERM ~ cierre ordenado desde fuera (el sistema lo mata): también debe volver o quedar explicado
        val stopRace = System.currentTimeMillis()
        sm.startServer(id); sm.startServer(id)
        Thread.sleep(3000)
        val n = File("/proc").listFiles()!!.count { f -> try { File(f, "cmdline").readText().contains("libsoulshale") } catch (_: Exception) { false } }
        check("doble inicio no duplica el motor", n == 1, "procesos=$n (${System.currentTimeMillis() - stopRace} ms)")
        stopAndWait(id)
        // Doble inicio en frío y simultáneo
        val ts = (1..6).map { Thread { sm.startServer(id) } }
        ts.forEach { it.start() }; ts.forEach { it.join() }
        Thread.sleep(3500)
        val n2 = File("/proc").listFiles()!!.count { f -> try { File(f, "cmdline").readText().contains("libsoulshale") } catch (_: Exception) { false } }
        check("6 inicios simultáneos: un solo motor", n2 == 1, "procesos=$n2")
        check("y queda en línea", waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE }, sm.getState(id).lastError ?: "")
        // /stop desde la consola = parada querida
        app.prefs.wasServerRunningServerId = id
        cmd(id, "stop", 5)
        check("/stop deja detenido", waitFor(25_000) { sm.getState(id).status == ServerStatus.STOPPED }, sm.getState(id).status.name)
        check("/stop cuenta como parada manual", app.prefs.wasServerRunningServerId == null, "${app.prefs.wasServerRunningServerId}")
    }

    private fun worldThings() {
        val id = "wl"; mk(id) { it.copy(motd = "Hola\\") }
        if (!startAndWait(id)) { check("arranca", false); return }
        val g = cmd(id, "gamerule players_sleeping_percentage 1")
        check("gamerule dormir", g.joinToString().contains("1"), g.toString())
        for (l in listOf("time set day", "weather clear", "worldborder get", "worldborder set 2000", "worldborder center 0 0", "soulshale pregen", "soulshale schedule list", "soulshale players", "soulshale status", "ban-ip 1.2.3.4 prueba", "pardon-ip 1.2.3.4", "effect give @a minecraft:saturation 5 10", "kill @e[type=minecraft:item]", "soulshale config set performance.distances.view-distance 4", "soulshale config reset performance.distances.view-distance", "whitelist on", "whitelist off", "difficulty hard", "reload", "soulshale tunnel")) {
            val fb = cmd(id, l); val (ok, m) = ServerManager.translateCommandFeedback(l, fb)
            val bad = fb.any { it.contains("Unknown", true) && it.contains("command", true) || it.contains("Incorrect argument", true) || it.contains("<--[HERE]") }
            check("orden «$l»", !bad, "ok=$ok ${m.take(140)}")
        }
        val rules = await(8, emptyMap<String, String>()) { cb -> sm.queryGamerules(id) { cb(it) } }
        val need = listOf("keep_inventory", "advance_time", "advance_weather", "spawn_mobs", "mob_griefing", "pvp", "command_blocks_work", "send_command_feedback", "immediate_respawn", "natural_health_regeneration", "tnt_explodes", "show_death_messages", "players_sleeping_percentage")
        check("todas las reglas de la pantalla existen", need.all { rules.containsKey(it) }, need.filterNot { rules.containsKey(it) }.toString())
        val props = File(repo.serverDir(id), "server.properties").readText()
        check("MOTD con «\\» no se come gamemode", java.util.Properties().apply { load(props.reader()) }.getProperty("gamemode") == "survival", java.util.Properties().apply { load(props.reader()) }.getProperty("motd") ?: "")
        // ajustes hechos por consola que sobreviven a un reinicio
        cmd(id, "soulshale config set commands.bukkit-commands true")
        stopAndWait(id); startAndWait(id)
        val toml = File(repo.serverDir(id), "soulshale.toml").readText()
        check("los ajustes hechos por consola sobreviven al reinicio", toml.contains("bukkit-commands"), toml.lines().filter { it.contains("bukkit") }.toString())
    }

    private fun deleteKeepsCache() {
        mk("d1"); mk("d2", 25570)
        if (!startAndWait("d1")) { check("arranca", false); return }
        stopAndWait("d1")
        val n0 = repo.sharedCacheDir.walkTopDown().count { it.isFile }
        repo.deleteServer("d1")
        val n1 = repo.sharedCacheDir.walkTopDown().count { it.isFile }
        check("eliminar un servidor respeta la caché común", n1 == n0 && n0 > 0, "antes=$n0 después=$n1")
        check("el servidor se ha borrado", !repo.serverDir("d1").exists())
    }

    private fun badConfig() {
        for ((label, edit) in listOf<Pair<String, (ServerConfig) -> ServerConfig>>(
            "prefijo Bedrock vacío" to { c -> c.copy(bedrockEnabled = true, bedrockPrefix = "") },
            "prefijo Bedrock «ab»" to { c -> c.copy(bedrockEnabled = true, bedrockPrefix = "ab") },
            "versiones «1.20-26.4»" to { c -> c.copy(multiversion = "1.20-26.4") },
            "subdominio «-a»" to { c -> c.copy(tunnelName = "-a") },
            "motd con emojis" to { c -> c.copy(motd = "§aHola 🎮 = : # ! ñ") }
        )) {
            mk("bad", edit = edit)
            sm.startServer("bad")
            val ok = waitFor(25_000) { sm.getState("bad").status in setOf(ServerStatus.ONLINE, ServerStatus.ERROR) } && sm.getState("bad").status == ServerStatus.ONLINE
            check("arranca con $label", ok, sm.getState("bad").consoleLines.takeLast(4).joinToString(" ¦ ") { it.text })
            stopAndWait("bad")
            waitFor(7000) { sm.activeServerIds().isEmpty() }
        }
    }

    private fun gameType(id: String, who: String) = ServerManager.parseGameType(cmd(id, "data get entity $who playerGameType"))

    // --- Pánico: cada uno recupera SU modo; quien entra durante el pánico también queda congelado
    private fun panicModes() {
        val id = "panic2"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        check("entran 2 bots", bots(id, 2, 25565))
        Thread.sleep(6000) // la app también congela a quien acaba de entrar: que eso ya haya pasado
        cmd(id, "gamemode creative bot00000"); cmd(id, "op bot00001")
        // Durante la copia vuelve a creativo, como si la orden no le hubiera llegado: el repaso final lo corrige.
        val undo = kotlin.concurrent.thread { waitFor(20_000, 20) { sm.getState(id).panicModeActive }; cmd(id, "gamemode creative bot00000") }
        val on = await(60, false to "") { cb -> sm.activatePanicMode(id) { o, m -> cb(o to m) } }
        undo.join()
        check("pánico activado", on.first, on.second)
        check("el creativo pasa a aventura", gameType(id, "bot00000") == "adventure", "${gameType(id, "bot00000")}")
        check("al OP no se le toca", gameType(id, "bot00001") == "survival", "${gameType(id, "bot00001")}")
        cmd(id, "whitelist add bot00000"); cmd(id, "whitelist add bot00002")
        log("HOST target 3")
        waitFor(20_000) { sm.getState(id).onlinePlayers.size >= 3 }
        check("quien entra en pleno pánico queda en aventura", waitFor(10_000, 500) { gameType(id, "bot00002") == "adventure" }, "${gameType(id, "bot00002")}")
        log("HOST stopbots"); waitFor(15_000) { sm.getState(id).onlinePlayers.isEmpty() }
        val off = await(30, false to "") { cb -> sm.deactivatePanicMode(id, true) { o, m -> cb(o to m) } }
        check("se levanta con todos fuera", off.first, off.second)
        check("la lista blanca se guarda en OFF", repo.loadServer(id)?.whitelist == false)
        check("entran 2 bots otra vez", bots(id, 2, 25565))
        check("el creativo recupera creativo al volver", waitFor(12_000, 500) { gameType(id, "bot00000") == "creative" }, "${gameType(id, "bot00000")}")
        log("HOST stopbots")
    }

    // --- Importar / restaurar / borrar y arrancar a la vez
    private fun busyLocks() {
        val id = "busy"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        val zip = File(app.cacheDir, "w.zip")
        val live = sm.exportLiveWorld(id, zip)
        check("ZIP del mundo en marcha hecho por el motor", live.first && zipNames(zip).any { it.endsWith("level.dat") }, "$live ${zipNames(zip).size}")
        val r1 = java.io.FileInputStream(zip).use { repo.importWorldZipFromStream(id, it) }
        check("no deja importar con el servidor en marcha", !r1.first, r1.second)
        check("no deja borrarlo en marcha", !repo.deleteServer(id) && repo.serverDir(id).exists())
        stopAndWait(id)
        // Un flujo lento: durante la importación se pulsa «Iniciar»
        val slow = object : java.io.FilterInputStream(java.io.FileInputStream(zip)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int { Thread.sleep(25); return super.read(b, off, minOf(len, 4096)) }
        }
        var res: Pair<Boolean, String>? = null
        val t = Thread { res = slow.use { repo.importWorldZipFromStream(id, it) } }.apply { start() }
        Thread.sleep(400)
        sm.startServer(id)
        Thread.sleep(300)
        check("«Iniciar» durante la importación espera", t.isAlive && sm.activeServerIds().isEmpty(), sm.getState(id).lastError ?: "")
        t.join(60_000)
        check("la importación termina bien", res?.first == true, "${res?.second}")
        check("y después arranca con el mundo importado", startAndWait(id))
        stopAndWait(id)
        check("el mundo anterior queda guardado y se puede borrar", repo.listPreviousWorlds(id).size == 1 && repo.deletePreviousWorlds(id) > 0 && repo.listPreviousWorlds(id).isEmpty())
        val bad = repo.importWorldZipFromStream(id, "no soy un zip".byteInputStream())
        check("un ZIP malo no toca el mundo", !bad.first && repo.hasWorld(id), bad.second)
        val cl = repo.cloneServer(id, "Clon", true)
        check("clonar con mundo", cl.first != null && repo.hasWorld(cl.first!!.id), cl.second)
        cl.first?.let { check("el clon arranca en su puerto", startAndWait(it.id) && it.javaPort != 25565); stopAndWait(it.id); check("borrar el clon", repo.deleteServer(it.id)) }
        zip.delete()
    }

    // --- Con una orden lenta en curso, lo demás se ejecuta una sola vez y el sondeo no se congela
    private fun slowCommands() {
        val id = "queue"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        check("bot entra", bots(id, 1, 25565))
        var lagFb: List<String>? = null
        sm.runCommand(id, "soulshale lag 15") { lagFb = it }
        Thread.sleep(200)
        sm.runCommand(id, "give bot00000 minecraft:diamond 5") {}
        val up0 = sm.getState(id).tpsHistory.size
        Thread.sleep(6500)
        val up1 = sm.getState(id).tpsHistory.size
        check("los TPS se siguen midiendo mientras tanto", up1 >= up0 + 2 || up1 == 40, "$up0 -> $up1")
        waitFor(12_000) { lagFb != null }
        val n = cmd(id, "clear bot00000 minecraft:diamond 0").joinToString()
        check("el «give» se ejecutó una vez", n.contains("5") && !n.contains("10"), n)
        check("el análisis no se lanzó dos veces", sm.getState(id).consoleLines.none { it.text.contains("already running", true) }, "$lagFb")
        log("HOST stopbots")
    }

    /** La visión rebajada por calor o de noche (`min-view-distance` es otro ajuste, y ese va siempre). */
    private fun lowView(id: String) = File(repo.serverDir(id), "soulshale.toml").readLines().any { it.trim() == "view-distance = 4" }

    // --- Temperatura: baja visión, pausa pregeneración, y todo vuelve
    private fun heat() {
        val id = "heat"; mk(id) { it.copy(viewDistance = 8, simulationDistance = 6) }
        // En un emulador justo de RAM el motor baja la visión él solo, y no se vería lo que hace el calor.
        File(repo.serverDir(id), "soulshale.toml").let { f -> f.writeText(f.readText().replace("memory-percent = 85", "memory-percent = \"disabled\"")) }
        log("HOST adb dumpsys battery set temp 300")
        if (!startAndWait(id)) { check("arranca", false); return }
        // Con un jugador dentro: lo que cuenta es el mundo cargado, no lo que diga el fichero.
        check("entra un jugador", bots(id, 1, 25565))
        fun loaded() = sm.getState(id).chunks
        // El motor carga de más al empezar y lo suelta: se compara cuando ya no cambia.
        var last = -1; var same = 0
        waitFor(90_000, 2500) { same = if (loaded() == last && last > 250) same + 1 else 0; last = loaded(); same >= 5 }
        val before = loaded()
        log("HOST adb dumpsys battery set temp 460")
        check("con calor se descarga mundo de verdad", waitFor(60_000, 1000) { loaded() < before * 0.6 }, "$before -> ${loaded()} trozos")
        log("HOST adb dumpsys battery set temp 300")
        check("y vuelve al enfriarse", waitFor(60_000, 1000) { loaded() > before * 0.85 }, "${loaded()} de $before trozos")
        log("HOST stopbots"); waitFor(15_000) { sm.getState(id).onlineCount == 0 }
        cmd(id, "soulshale pregen start minecraft:overworld spawn radius 3000 blocks shape circle")
        cmd(id, "soulshale pregen confirm")
        check("pregeneración en marcha", waitFor(8000, 500) { cmd(id, "soulshale pregen status").joinToString().contains("%") || cmd(id, "soulshale pregen status").joinToString().contains("chunks", true) }, cmd(id, "soulshale pregen status").joinToString(" · "))
        log("HOST adb dumpsys battery set temp 460")
        check("se activa la protección a 46 °C", waitFor(15_000) { sm.getState(id).thermalThrottled })
        Thread.sleep(2500)
        val toml = { File(repo.serverDir(id), "soulshale.toml").readText() }
        check("visión reducida a 4", lowView(id))
        check("pregeneración pausada", cmd(id, "soulshale pregen status").joinToString().contains("paused", true), cmd(id, "soulshale pregen status").joinToString(" · "))
        log("HOST adb dumpsys battery set temp 330")
        check("se restaura a 33 °C", waitFor(15_000) { !sm.getState(id).thermalThrottled })
        Thread.sleep(2500)
        check("visión restaurada", !lowView(id), toml().lines().filter { it.contains("distance") }.toString())
        check("pregeneración reanudada", !cmd(id, "soulshale pregen status").joinToString().contains("paused", true), cmd(id, "soulshale pregen status").joinToString(" · "))
        cmd(id, "soulshale pregen cancel")
        // Corte en plena protección: al volver no se puede quedar en 4 para siempre
        log("HOST adb dumpsys battery set temp 460")
        waitFor(15_000) { sm.getState(id).thermalThrottled }; Thread.sleep(2500)
        log("HOST adb dumpsys battery set temp 300")
        android.os.Process.sendSignal(enginePid(), 9)
        check("vuelve tras el corte", waitFor(30_000) { sm.getState(id).status == ServerStatus.STARTING } && waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE })
        check("sin la visión reducida pegada", !lowView(id), toml().lines().filter { it.contains("distance") }.toString())
        log("HOST adb dumpsys battery reset")
    }

    // --- Modo noche: se activa vacío, y el primero que entra lo quita sin perder su saludo
    private fun night() {
        val id = "night"; mk(id) { it.copy(viewDistance = 8, simulationDistance = 6) }
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        app.prefs.nightModeStartHour = h; app.prefs.nightModeEndHour = (h + 2) % 24; app.prefs.nightModeEnabled = true
        if (!startAndWait(id)) { check("arranca", false); return }
        val toml = { File(repo.serverDir(id), "soulshale.toml").readText() }
        check("vacío: entra en modo noche", waitFor(12_000) { sm.getState(id).nightModeActive } && waitFor(8000) { lowView(id) })
        check("entra un jugador", bots(id, 1, 25565, settle = false)); inWorld(id)
        log("HOST expect saludo-en-modo-noche|confiar en JS-Servers")
        check("vuelve a la normalidad", waitFor(12_000) { !sm.getState(id).nightModeActive } && waitFor(12_000) { !lowView(id) }, toml().lines().filter { it.contains("distance") }.toString())
        check("sigue conectado y consta su entrada", sm.getState(id).onlinePlayers == listOf("bot00000") && sm.getState(id).activityEvents.count { it.title.contains("se ha conectado") } == 1, sm.getState(id).activityEvents.map { it.title }.toString())
        Thread.sleep(4000) // El saludo llega unos segundos después de entrar: si el bot se va antes, no lo ve.
        log("HOST stopbots")
        check("se va: vuelve el modo noche", waitFor(20_000) { sm.getState(id).nightModeActive })
        app.prefs.nightModeEnabled = false
        check("al apagarlo se restaura", waitFor(12_000) { !sm.getState(id).nightModeActive } && waitFor(12_000) { !lowView(id) })
    }

    // --- Órdenes sobre un jugador justo después de entrar: ¿hacen efecto de verdad?
    private fun joinOrder() {
        for (round in 1..3) {
            val id = "jo"; mk(id)
            if (!startAndWait(id)) { check("arranca", false); return }
            check("ronda $round: bot entra", bots(id, 1, 25565, settle = false))
            // Antes de estar en el mundo el motor contesta que sí y no hace nada: la app espera, y aquí también.
            val t0 = System.currentTimeMillis(); check("ronda $round: está en el mundo", inWorld(id)); log("  en el mundo a los ${System.currentTimeMillis() - t0} ms")
            log("HOST expect saludo-ronda-$round|confiar en JS-Servers")
            for (mode in listOf("creative", "adventure", "survival", "creative")) {
                val fb = cmd(id, "gamemode $mode bot00000")
                val now = gameType(id, "bot00000")
                Thread.sleep(700)
                val later = gameType(id, "bot00000")
                check("ronda $round +${System.currentTimeMillis() - t0} ms: gamemode $mode", later == mode, "$fb · al momento=$now · después=$later")
            }
            log("  tellraw: ${cmd(id, "tellraw bot00000 {\"text\":\"hola-directo\"}")}")
            log("HOST expect tellraw-ronda-$round|hola-directo"); Thread.sleep(1500)
            check("ronda $round: consta una sola entrada, con su aviso", sm.getState(id).activityEvents.count { it.title.contains("se ha conectado") } == 1, sm.getState(id).activityEvents.map { it.title }.toString())
            sm.getState(id).consoleLines.filter { it.text.contains("bot00000") }.take(4).forEach { log("  ${it.text}") }
            log("HOST stopbots"); stopAndWait(id)
        }
    }

    // --- Lo que encontró la revisión del código
    private fun review() {
        val id = "rev"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        val base = repo.loadServer(id)!!
        repo.applyChanges(base, base.copy(whitelist = true))
        stopAndWait(id)
        check("lista blanca guardada en la app: parar no la deshace", repo.loadServer(id)?.whitelist == true)
        startAndWait(id)
        check("y el motor arranca con ella", cmd(id, "whitelist on").joinToString().contains("already", true))
        // Cambiada por un operador desde el juego: también se recuerda
        cmd(id, "execute run whitelist off"); stopAndWait(id)
        check("whitelist cambiada en el motor se recuerda", repo.loadServer(id)?.whitelist == false)
        // Quitarla mientras arranca vale al reiniciar, que es lo que dice la app.
        repo.edit(id) { it.copy(whitelist = true) }; sm.startServer(id); waitFor(20_000, 20) { sm.getState(id).status == ServerStatus.STARTING }
        repo.edit(id) { it.copy(whitelist = false) }; waitFor(120_000) { sm.getState(id).status == ServerStatus.ONLINE }
        val first = enginePid(); sm.restartServer(id)
        check("y quitada mientras arranca, sigue quitada al reiniciar", waitFor(120_000) { sm.getState(id).status == ServerStatus.ONLINE && enginePid() !in listOf(first, -1) } && repo.loadServer(id)?.whitelist == false && repo.engineWhitelist(id) == false)
        stopAndWait(id)
        startAndWait(id)
        val b2 = repo.loadServer(id)!!
        cmd(id, "difficulty hard")
        val merged = repo.applyChanges(b2, b2.copy(motd = "Nuevo"))
        check("guardar un formulario viejo no pisa otros cambios", merged.motd == "Nuevo" && merged.difficulty == "hard", "$merged".take(120))
        android.os.Process.sendSignal(enginePid(), 9)
        waitFor(8000) { sm.getState(id).status == ServerStatus.STARTING }
        check("durante «reiniciando en 5 s» nadie reserva sus ficheros", repo.acquireStopped(id, "x") != null)
        check("ni se puede borrar", !repo.deleteServer(id))
        sm.stopServer(id); Thread.sleep(1500)
        check("tras cancelar queda libre", !repo.isServerActive(id) && !sm.hasRunningServers())
        check("y ya se puede borrar", repo.deleteServer(id) && !repo.serverDir(id).exists())
        // Arranques que fallan al instante, seguidos: el servicio no debe tumbar la app
        mk("bad2")
        val taken = java.net.ServerSocket(25565)
        repeat(4) { sm.startServer("bad2"); waitFor(15_000) { sm.getState("bad2").status == ServerStatus.ERROR } }
        taken.close(); Thread.sleep(6000)
        check("4 arranques fallidos seguidos: la app sigue viva y sin servicio", !dev.jowy05.jscraft.core.ServerService.inForeground && !sm.hasRunningServers(), sm.getState("bad2").lastError ?: "")
    }

    private fun enginePid(): Int = File("/proc").listFiles()!!.firstOrNull { f -> try { File(f, "cmdline").readText().contains("libsoulshale") } catch (_: Exception) { false } }?.name?.toInt() ?: -1

    // --- Lo que hace el usuario: trae sus archivos, y solo entra lo que vale
    private fun datapacks() {
        val id = "mod"; mk(id)
        val root = repo.serverDir(id); val dp = File(root, "world/datapacks"); val from = File(app.cacheDir, "traidos").apply { deleteRecursively(); mkdirs() }
        check("un servidor nuevo no trae ningún datapack", repo.listDatapackFiles(root).isEmpty(), dp.list()?.joinToString() ?: "")
        val pack = TestPacks.ALL.first { it.slug == "structory" }
        val why = TestPacks.download(pack, from); check("baja el datapack de prueba", why == null, why ?: "")
        val good = File(from, pack.fileName)
        // Como lo da GitHub: todo metido en una carpeta. El motor no lo encontraba.
        fun inFolder(name: String, folder: String, space: String) = File(from, name).also { f ->
            java.util.zip.ZipOutputStream(f.outputStream(), Charsets.ISO_8859_1).use { z ->
                for ((n, s) in listOf(
                    "$folder/pack.mcmeta" to """{"pack":{"description":"de prueba","min_format":[107,0],"max_format":[200,0],"pack_format":107,"supported_formats":[1,200]}}""",
                    "$folder/data/$space/function/hola.mcfunction" to "say hola desde el pack"
                )) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            }
        }
        val nested = inFolder("carpeta.zip", "mi-pack-main", "prueba")
        // Como lo hace el Explorador de Windows: la ñ de «Montaña» es el byte A4 y sin decir en qué codificación. Hasta Android 14 no se podía ni abrir.
        val windows = inFolder("de-windows.zip", "Monta\u00A4a", "ventanas")
        val junk = File(from, "foto.zip").apply { writeBytes(ByteArray(2000)) }
        fun uri(f: File) = android.net.Uri.fromFile(f) to f.name
        val added = repo.addUserFiles(root, listOf(uri(good), uri(nested), uri(windows), uri(junk)), wantMods = false) {}
        check("entran los tres buenos", added.files.size == 3, added.files.joinToString { it.title } + " " + added.rejected)
        check("el que no vale se queda fuera, con su motivo", added.rejected.singleOrNull()?.first == "foto.zip", added.rejected.toString())
        check("no quedan restos", root.list()!!.none { it.startsWith(".import") }, root.list()!!.joinToString())
        check("arranca con ellos", startAndWait(id), sm.getState(id).lastError ?: "")
        val list = cmd(id, "datapack list enabled").joinToString(" ")
        check("el motor carga los tres", repo.listDatapackFiles(root).all { list.contains(it.file.name) }, list)
        for (f in listOf("prueba", "ventanas")) { val said = cmd(id, "function $f:hola").joinToString(" "); check("y funciona el de «$f», que venía en una carpeta", !said.contains("Unknown", true) && !said.startsWith("Error"), said) }

        // Los datapacks viven dentro del mundo: al cambiarlo por otro no se pueden perder.
        stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
        val mark = File(root, "world/marca").apply { writeText("el de antes") }
        val world = File(app.cacheDir, "otro-mundo.zip")
        java.util.zip.ZipOutputStream(world.outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("otro/level.dat")); z.write(File(root, "world/level.dat").readBytes()); z.closeEntry() }
        val im = java.io.FileInputStream(world).use { repo.importWorldZipFromStream(id, it) }; world.delete()
        check("se importa otro mundo y siguen los datapacks", im.first && !mark.exists() && repo.listDatapackFiles(root).size == 3, im.second)
        val again = repo.returnToWorld(id, repo.listPreviousWorlds(id).first())
        check("se puede volver al de antes", again.first && mark.exists(), again.second)
        check("y el otro queda guardado", repo.listPreviousWorlds(id).size == 1)
        check("arranca con el de antes", startAndWait(id)); stopAndWait(id)
        val copy = repo.cloneServer(id, "Clon con datapacks", includeWorld = false)
        check("un clon sin mundo lleva los datapacks", copy.first?.let { repo.listDatapackFiles(repo.serverDir(it.id)).size == 3 && !repo.hasWorld(it.id) } == true, copy.second)
        copy.first?.let { repo.deleteServer(it.id) }
    }

    private fun fetchMods(from: File) = TestPacks.MODS.map { p ->
        val why = TestPacks.download(p, from); check("baja ${p.slug}", why == null, why ?: "")
        android.net.Uri.fromFile(File(from, p.fileName)) to p.fileName
    }

    // --- Un servidor con mods entero: descarga, arranque, órdenes, jugadores, copias, errores y parada
    private fun mods() {
        val id = "conmods"; mk(id) { it.copy(kind = dev.jowy05.jscraft.model.ServerKind.MODS) }
        val root = repo.serverDir(id); val from = File(app.cacheDir, "traidos").apply { deleteRecursively(); mkdirs() }
        check("un servidor con mods empieza sin ninguno", repo.listMods(root).isEmpty())
        val uris = fetchMods(from)
        val added = repo.addUserFiles(root, uris.drop(1), wantMods = true) {}
        check("entran todos", added.files.size == uris.size - 1 && added.rejected.isEmpty(), added.rejected.toString())
        check("avisa de que falta Fabric API", dev.jowy05.jscraft.core.UserFiles.missing(repo.listMods(root)).keys == setOf("Fabric API"), dev.jowy05.jscraft.core.UserFiles.missing(repo.listMods(root)).toString())

        if (!sm.modsRuntime.isReady()) {
            sm.startServer(id)
            check("empieza la descarga", waitFor(60_000, 200) { sm.getState(id).startStep.contains("%") }, sm.getState(id).startStep)
            sm.stopServer(id)
            check("«Detener» la corta", waitFor(60_000) { sm.getState(id).status == ServerStatus.STOPPED && !repo.isServerActive(id) }, sm.getState(id).let { "${it.status} ${it.lastError}" })
            check("y sin dejar un error a la vista", sm.getState(id).lastError == null, sm.getState(id).lastError ?: "")
        }
        // Sin Fabric API no arranca: tiene que decir cuál falta, no «código 1».
        sm.startServer(id)
        check("sin Fabric API no arranca", waitFor(900_000) { sm.getState(id).status == ServerStatus.ERROR }, sm.getState(id).status.name)
        check("y dice qué falta", sm.getState(id).lastError.orEmpty().contains("Fabric API"), sm.getState(id).lastError ?: "")

        repo.addUserFiles(root, uris.take(1), wantMods = true) {}
        check("ya no falta nada", dev.jowy05.jscraft.core.UserFiles.missing(repo.listMods(root)).isEmpty())
        check("arranca con cinco mods", startAndWait(id, 600_000), sm.getState(id).lastError ?: "")
        if (sm.getState(id).status != ServerStatus.ONLINE) return
        check("el sondeo contesta", waitFor(20_000) { sm.getState(id).tps > 0 && sm.getState(id).serverRamMb > 100 }, "${sm.getState(id).tps} TPS ${sm.getState(id).serverRamMb} MB")
        // Con Java todavía frío, al primero le cuesta: si se cansa, que lo intente otra vez, como haría una persona.
        check("en cuanto dice «En línea», contesta", ping("127.0.0.1").contains("26.4.1"), ping("127.0.0.1").take(150))
        val quick = bots(id, 2, 25565)
        if (!quick) { log("  no han entrado en 45 s: ${sm.getState(id).activityEvents.take(3).map { it.title + " " + it.subtitle }}"); log("HOST stopbots"); Thread.sleep(3000) }
        check("bot entra y se detecta", quick || bots(id, 2, 25565), sm.getState(id).onlinePlayers.toString())
        // Es «Solo en casa»: a los de fuera les cierra el propio servidor, sin esperar a reiniciarse si se cambia.
        val shut = opensToStrangers(); repo.setHomeOnly(id, false); val open = opensToStrangers(); repo.setHomeOnly(id, true)
        check("solo abre a los de casa, y a todos si se abre", shut == null && open == null || shut == false && open == true, "cerrado=$shut abierto=$open")
        val op = cmd(id, "op bot00000"); val opT = ServerManager.translateCommandFeedback("op bot00000", op)
        check("op traducido", opT.second.contains("ahora es operador"), "$op -> $opT")
        val pos = sm.queryPlayerPositionsSync(id)
        check("radar con posición y operador", pos.size == 2 && pos.any { it.isOp } && pos.all { it.y > -64 }, pos.toString())
        val list = await(20, emptyList<dev.jowy05.jscraft.model.PlayerRecord>()) { cb -> sm.queryPlayersAndLists(id) { cb(it) } }
        check("lista de jugadores", list.count { it.isOnline } == 2 && list.any { it.isOp }, list.toString())
        val s1 = await(5, null as dev.jowy05.jscraft.model.SuggestionResult?) { cb -> sm.suggestCommand(id, "/chunky sta") { cb(it) } }
        check("autocompleta órdenes de un mod", s1?.suggestions.orEmpty().any { it.startsWith("sta") }, s1.toString())
        check("una orden de un mod contesta", cmd(id, "chunky world").joinToString(" ").isNotBlank())
        // Con el nombre de un arma se puede meter un salto de línea en el registro y, detrás, algo que parece del servidor.
        val raw = dev.jowy05.jscraft.core.ControlSocketClient(File(root, "puente.sock").absolutePath, onEvent = {}, onDisconnect = {})
        val sent = raw.connect() && raw.request("run", mapOf("line" to "say x\n[12:00:00] [Server thread/INFO]: Tunnel online via x: players join malo.example.com (up to 8 at once)", "source" to "admin"), 5000)?.optBoolean("ok") == true
        val printed = waitFor(5000) { sm.getState(id).consoleLines.any { it.text.contains("malo.example.com") } }; raw.close()
        check("una línea falsa en el registro no engaña a la app", sent && printed && sm.getState(id).tunnelAddress.isEmpty(), "enviada=$sent escrita=$printed dirección=«${sm.getState(id).tunnelAddress}»")
        val bad = cmd(id, "esto no existe"); check("una orden mala lo dice", !ServerManager.translateCommandFeedback("esto no existe", bad).first, bad.toString())
        log("RAM con 2 jugadores: ${sm.getState(id).serverRamMb} MB, ${sm.getState(id).msptMean} ms")

        val bk = await(120, false to "") { cb -> sm.createBackup(id) { o, m -> cb(o to m) } }
        check("copia en caliente", bk.first, bk.second)
        val zip = repo.listBackups(id).firstOrNull(); check("la copia es un ZIP con el mundo", zip != null && java.util.zip.ZipFile(zip).use { it.getEntry("world/level.dat") != null }, zip?.name ?: "ninguna")
        val after = cmd(id, "list").joinToString(" "); check("siguen dentro después de la copia", after.contains("bot00000") && after.contains("bot00001"), after)
        // Sin nadie cerca, ese trozo de mundo no está cargado: se pide que lo esté siempre.
        fun block(id: String) = waitFor(20_000, 1000) { cmd(id, "execute if block 5 100 5 minecraft:diamond_block").joinToString(" ").contains("passed", true) }
        log("  " + cmd(id, "forceload add 5 5")); waitFor(20_000, 1000) { cmd(id, "setblock 5 100 5 minecraft:diamond_block").joinToString(" ").contains("Changed") }
        check("pone un bloque", block(id))
        log("HOST stopbots"); check("salida detectada", waitFor(20_000) { sm.getState(id).onlinePlayers.isEmpty() })
        check("para limpio", stopAndWait(id), sm.getState(id).status.name)
        check("estado final STOPPED", waitFor(3000) { sm.getState(id).status == ServerStatus.STOPPED }, sm.getState(id).let { "${it.status} ${it.lastError}" })
        check("no queda ningún Java suelto", waitFor(5000) { !processes().any { it.contains("libjscjava") } }, processes().joinToString())

        val t0 = System.currentTimeMillis()
        check("vuelve a arrancar", startAndWait(id, 600_000)); log("segundo arranque: ${(System.currentTimeMillis() - t0) / 1000} s")
        check("el mundo se guardó", block(id))
        sm.restartServer(id)
        check("se reinicia desde la app", waitFor(20_000) { sm.getState(id).status != ServerStatus.ONLINE } && waitFor(600_000) { sm.getState(id).status == ServerStatus.ONLINE }, sm.getState(id).status.name)
        stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
        val back = await(120, false to "") { cb -> sm.restoreBackupOffline(id, zip?.name ?: "") { o, m -> cb(o to m) } }
        check("restaura la copia", back.first, back.second)
        check("arranca con el mundo restaurado", startAndWait(id, 600_000))
        cmd(id, "forceload add 5 5"); Thread.sleep(5000)
        val gone = cmd(id, "execute if block 5 100 5 minecraft:diamond_block").joinToString(" "); check("y es el de la copia", gone.contains("failed", true), gone)

        // Si Android mata el servidor, la app lo levanta; si se cierra la app, no puede quedarse Java encendido.
        app.prefs.watchdogAutoRestart = true
        val pid = File("/proc").listFiles()!!.first { f -> try { File(f, "cmdline").readText().contains("libjscjava") } catch (_: Exception) { false } }.name.toInt()
        android.os.Process.sendSignal(pid, android.os.Process.SIGNAL_KILL)
        check("tras matarlo se levanta solo", waitFor(30_000) { sm.getState(id).status != ServerStatus.ONLINE } && waitFor(600_000) { sm.getState(id).status == ServerStatus.ONLINE }, sm.getState(id).status.name)
        stopAndWait(id)
    }

    // --- Un servidor con mods que se clona, se exporta y se vuelve a meter, y archivos que llegan por el panel web
    private fun modsMoved() {
        val id = "movidas"; mk(id) { it.copy(kind = dev.jowy05.jscraft.model.ServerKind.MODS, directEnabled = true, directName = "jsc-prueba-movidas") }
        val root = repo.serverDir(id); val from = File(app.cacheDir, "traidos").apply { deleteRecursively(); mkdirs() }
        val uris = fetchMods(from)
        app.prefs.webPanelPin = "123456"; check("panel web", app.webPanel.start(8080))
        val tok = JSONObject(web("/api/login", "{\"pin\":\"123456\"}".toByteArray()).second).optString("token")
        fun up(name: String, bytes: ByteArray, token: String = tok) =
            web("/api/files/upload-datapack?serverId=$id&filename=" + java.net.URLEncoder.encode(name, "UTF-8"), bytes, token)
        check("sin entrar no se sube nada", up("x.jar", ByteArray(99), "").first == 401)
        for ((_, name) in uris) { val r = up(name, File(from, name).readBytes()); check("sube $name por el panel", r.first == 200, r.second) }
        check("están los cinco", repo.listMods(root).size == 5, repo.listMods(root).joinToString { it.title })
        val forge = java.io.ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { z -> z.putNextEntry(java.util.zip.ZipEntry("META-INF/mods.toml")); z.write("modLoader".toByteArray()); z.closeEntry() } }.toByteArray()
        val bad = up("../../../otro.jar", forge); check("uno de Forge se rechaza y dice por qué", bad.first == 400 && bad.second.contains("Forge"), bad.second)
        check("y no deja nada fuera de su sitio", repo.listMods(root).size == 5 && root.list()!!.none { it.startsWith(".") } && !File(app.filesDir, "otro.jar").exists(), root.list()!!.joinToString())
        app.webPanel.stop()

        File(root, "config/unmod").mkdirs(); File(root, "config/unmod/ajustes.json").writeText("{\"a\":1}")
        check("apaga un mod", repo.setModEnabled(repo.listMods(root).first { it.id == "chunky" }, false))
        check("arranca", startAndWait(id, 900_000), sm.getState(id).lastError ?: ""); cmd(id, "setworldspawn 7 100 7"); stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }

        fun same(what: String, c: ServerConfig?, world: Boolean) {
            val d = c?.let { repo.serverDir(it.id) } ?: return check(what, false)
            val mods = repo.listMods(d)
            check("$what: es de mods y los trae todos", c.kind == dev.jowy05.jscraft.model.ServerKind.MODS && mods.size == 5 && repo.countMods(d) == 4, mods.joinToString { it.file.name })
            check("$what: ajustes de los mods", File(d, "config/unmod/ajustes.json").isFile)
            check("$what: ${if (world) "con" else "sin"} mundo", File(d, "world/level.dat").isFile == world)
            check("$what: se entra igual que en el original", c.directEnabled && c.directName == "jsc-prueba-movidas" && !c.tunnelEnabled && c.javaPort != 25565, "${c.outside} ${c.directName} ${c.javaPort}")
        }
        val c1 = repo.cloneServer(id, "Movidas sin mundo", includeWorld = false); same("clon sin mundo", c1.first, false)
        val c2 = repo.cloneServer(id, "Movidas con mundo", includeWorld = true); same("clon con mundo", c2.first, true)
        val zip = File(app.cacheDir, "movidas.zip"); val ex = repo.exportFullServerBundle(id, zip); check("se exporta", ex.first, ex.second)
        val im = java.io.FileInputStream(zip).use { repo.importFullServerBundleFromStream(it) }; same("importado", im.first, true)
        im.first?.let { check("el importado arranca", startAndWait(it.id, 600_000), sm.getState(it.id).lastError ?: ""); check("y es el mismo mundo", cmd(it.id, "seed").joinToString().contains("12345")); stopAndWait(it.id); waitFor(5000) { !repo.isServerActive(it.id) } }

        // Como en otro móvil: sin el original delante.
        repo.deleteServer(id); for (c in listOf(c1, c2, im)) c.first?.let { repo.deleteServer(it.id) }
        val moved = java.io.FileInputStream(zip).use { repo.importFullServerBundleFromStream(it) }.first
        // Con el puerto cogido por otra cosa tiene que decirlo y no dejar nada encendido.
        if (moved != null) java.net.ServerSocket(moved.javaPort).use {
            check("con el puerto cogido no arranca y lo dice enseguida", !startAndWait(moved.id, 15_000) && sm.getState(moved.id).lastError.orEmpty().contains("puerto"), sm.getState(moved.id).lastError ?: "")
            check("y no queda ningún Java", waitFor(30_000) { processes().none { it.contains("libjscjava") } })
        }
        val taken = repo.listServers().firstOrNull { it.id != moved?.id && it.javaPort == 25565 }?.id // lo que haya quedado de otras pruebas
        check("sin el original, conserva su puerto", (moved?.javaPort == 25565) == (taken == null), "${moved?.javaPort}, y el 25565 lo tiene $taken")
        moved?.let { repo.deleteServer(it.id) }; zip.delete()
    }

    /** POST al panel web, a mano: código y cuerpo de la respuesta. */
    private fun web(path: String, body: ByteArray, token: String = ""): Pair<Int, String> = java.net.Socket("127.0.0.1", 8080).use { s ->
        s.soTimeout = 60_000
        s.getOutputStream().run { write("POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Session-Token: $token\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray()); write(body); flush() }
        val all = String(s.getInputStream().readBytes())
        (all.substringAfter(' ').take(3).toIntOrNull() ?: 0) to all.substringAfter("\r\n\r\n")
    }

    private fun processes(): List<String> = File("/proc").listFiles()!!.mapNotNull { f ->
        if (f.name.toIntOrNull() == null) null else try { File(f, "cmdline").readText().replace('\u0000', ' ').trim().takeIf { it.isNotEmpty() } } catch (_: Exception) { null }
    }

    /**
     * La dirección del túnel contra el servicio de verdad. Solo deja estrenar unos pocos nombres al día desde cada red, así que se usa uno ya
     * reservado: el guion del PC deja su clave en `files/tunnel_keys/<nombre>/tunnel.key` y pasa `uno`. Con `nuevo=1` estrena otro.
     */
    private fun address() {
        val keys = app.tunnelKeys; val one = args.getString("uno") ?: return check("falta la clave de prueba", false)
        val invented = "jsc-" + java.util.UUID.randomUUID().toString().take(12)
        check("ve que una de otro está cogida", args.getString("cogida")?.let { keys.look(it) == dev.jowy05.jscraft.core.TunnelKeys.State.TAKEN } ?: true)
        check("y que una inventada está libre", keys.look(invented) == dev.jowy05.jscraft.core.TunnelKeys.State.FREE)
        check("la guardada la puede usar", keys.look(one) == dev.jowy05.jscraft.core.TunnelKeys.State.KEPT)
        val id = "tunel"; mk(id) { it.copy(tunnelEnabled = true, tunnelConfirmOffline = true, tunnelName = one) }
        check("arranca", startAndWait(id))
        check("y sale a internet con ese nombre", waitFor(40_000) { sm.getState(id).tunnelAddress == "$one.tunnel.soulshale.org" }, sm.getState(id).let { it.tunnelAddress + " " + it.tunnelProblem })
        var answer = ""
        check("se entra desde internet", waitFor(60_000, 3000) { answer = ping("$one.tunnel.soulshale.org"); answer.contains("26.4.1") }, answer.take(150))
        check("«Solo en casa» lo cierra", go(id, OutsideAccess.HOME) == null && waitFor(20_000) { sm.getState(id).tunnelAddress.isEmpty() })
        check("y se vuelve a abrir", go(id, OutsideAccess.TUNNEL) == null && waitFor(40_000) { sm.getState(id).tunnelAddress == "$one.tunnel.soulshale.org" }, sm.getState(id).tunnelAddress)
        stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
        repo.deleteServer(id)
        check("al borrarlo, su dirección no se pierde", keys.look(one) == dev.jowy05.jscraft.core.TunnelKeys.State.KEPT)
        if (args.getString("nuevo") != "1") return
        // Estrenar una: o la da, o dice que hoy no quedan y sale con la que da el servicio.
        val other = "tunelnuevo"; mk(other) { it.copy(tunnelEnabled = true, tunnelConfirmOffline = true, tunnelName = invented) }
        check("arranca el otro", startAndWait(other))
        check("y sale con la suya o con una del servicio", waitFor(60_000) { sm.getState(other).tunnelAddress.endsWith(".tunnel.soulshale.org") }, sm.getState(other).tunnelAddress)
        val st = sm.getState(other); val own = st.tunnelAddress == "$invented.tunnel.soulshale.org"
        check("si no es la suya, lo explica", own || st.activityEvents.any { it.subtitle.orEmpty().contains("Hoy ya no se pueden estrenar") }, st.activityEvents.take(4).joinToString { it.title + ": " + it.subtitle })
        check("y no olvida cuál quería", repo.loadServer(other)?.tunnelName == invented)
        stopAndWait(other); waitFor(5000) { !repo.isServerActive(other) }; repo.deleteServer(other)
    }

    /** Una IP de internet puesta en el propio emulador, si deja: a quien llama por ella el servidor lo ve como alguien de fuera. */
    private fun strangerIp(): String? {
        log("HOST adb su 0 ip addr add 88.1.2.3/32 dev lo"); Thread.sleep(2000)
        return "88.1.2.3".takeIf { java.net.NetworkInterface.getNetworkInterfaces().asSequence().any { n -> n.inetAddresses.asSequence().any { a -> a.hostAddress == it } } }
    }

    /** Un paso intermedio: lo que llega a [port] sigue hacia el servidor saliendo desde [ip]. Así un bot entra como alguien de fuera. */
    private fun relayFrom(ip: String, port: Int) = java.net.ServerSocket(port).also { door ->
        kotlin.concurrent.thread(isDaemon = true) {
            try {
                while (true) {
                    val bot = door.accept().apply { tcpNoDelay = true }
                    val server = java.net.Socket().apply { tcpNoDelay = true; bind(java.net.InetSocketAddress(ip, 0)); connect(java.net.InetSocketAddress(ip, 25565)) }
                    for ((from, to) in listOf(bot to server, server to bot)) kotlin.concurrent.thread(isDaemon = true) {
                        try { from.getInputStream().copyTo(to.getOutputStream()) } catch (_: java.io.IOException) { }
                        bot.close(); server.close()
                    }
                }
            } catch (_: java.io.IOException) { }
        }
    }

    /** Con la entrada directa puesta y uno de fuera dentro, la cierra: a él se le echa y ya no vuelve, y a los de casa no les pasa nada. */
    private fun sendsOutsidersAway(id: String, what: String) {
        val ip = strangerIp() ?: return log("  aquí no se puede entrar desde fuera")
        fun inside() = sm.getState(id).onlinePlayers
        relayFrom(ip, 25610).use {
            log("HOST bots 1 25610")
            check("$what: entra uno de fuera", waitFor(45_000) { inside() == listOf("bot00000") } && inWorld(id), inside().toString())
            check("$what: «Solo en casa» lo echa", go(id, OutsideAccess.HOME) == null && waitFor(20_000) { inside().isEmpty() }, inside().toString())
            Thread.sleep(6000); check("$what: y no puede volver", inside().isEmpty(), inside().toString()); log("HOST stopbots")
        }
        check("$what: se abre otra vez", go(id, OutsideAccess.DIRECT) == null && waitFor(10_000) { sm.isDirectOpen(id) })
        log("HOST bots 1 25565"); check("$what: entra uno de casa", waitFor(45_000) { inside() == listOf("bot00000") } && inWorld(id), inside().toString())
        go(id, OutsideAccess.HOME); check("$what: a los de casa no se les echa", !waitFor(6000) { inside().isEmpty() }, inside().toString())
        log("HOST stopbots"); waitFor(15_000) { inside().isEmpty() }
    }

    /** ¿Le abre el servidor a alguien de fuera? `null` si aquí no se puede probar. */
    private fun opensToStrangers(): Boolean? = strangerIp()?.let { dev.jowy05.jscraft.core.McPing.status(it, 25565, 4000) != null }

    /** La entrada directa, con el servicio que mira desde fuera de verdad y con uno que dice lo que interesa. */
    private fun direct() {
        val id = "directa"; val real = sm.outsideWorld
        val home = sm.homeNetwork(); check("sabe su IP y la del router", home != null && home.phoneIp.count { it == '.' } == 3 && home.routerIp.isNotEmpty())
        check("averigua la IP de fuera", real.myIp() != null)
        // Cualquiera de ellos puede estar apagado o no querer que le miren.
        check("ve que a un servidor público se llega", listOf("play.cubecraft.net", "mc.hypixel.net").any { real.reaches(it, 25565) == true })
        check("y que a uno que no existe, no", real.reaches("192.0.2.1", 25565) == false)
        var ip = "88.12.34.56"; var reach = false
        sm.outsideWorld = object : dev.jowy05.jscraft.core.OutsideWorld() { override val keptAnswerMs = 0L; override fun myIp() = ip.ifEmpty { null }; override fun reaches(ip: String, port: Int) = reach }
        try {
            val cfg = mk(id) { it.copy(tunnelEnabled = false, directEnabled = true, directName = "lobo-azul", tunnelConfirmOffline = true, whitelist = true, guests = listOf("bot00000")) }
            check("arranca", startAndWait(id))
            check("si no se llega, dice qué abrir y no da la dirección", waitFor(10_000) { sm.getState(id).direct?.note.orEmpty().contains("puerto 25565") } && sm.getState(id).tunnelAddress.isEmpty(), sm.getState(id).direct.toString())
            check("el motor no abre el túnel", !File(repo.serverDir(id), "tunnel.key").exists() && sm.getState(id).consoleLines.none { it.text.startsWith("Tunnel online") })
            reach = true; sm.checkDirect(id)
            check("al abrirlo, da la dirección", waitFor(10_000) { sm.getState(id).tunnelAddress == "lobo-azul.88-12-34-56.sslip.io" }, sm.getState(id).tunnelAddress)
            check("la invitación la lleva", repo.buildServerInviteText(cfg, sm.getState(id), sm.readDeviceTelemetry()).contains("lobo-azul.88-12-34-56.sslip.io"))
            check("los invitados quedan en la lista blanca", waitFor(10_000) { cmd(id, "whitelist list").joinToString().contains("bot00000") } && repo.loadServer(id)!!.guests.isEmpty())
            log("HOST bots 2 25565"); Thread.sleep(12_000)
            check("entra el invitado y nadie más", sm.getState(id).onlinePlayers == listOf("bot00000"), sm.getState(id).onlinePlayers.toString())
            val seen = ping("127.0.0.1")
            check("a quien pregunta desde fuera no le dice quién hay dentro", seen.contains("26.4.1") && !seen.contains("bot00000"), seen.take(200)); log("HOST stopbots")
            ip = "88.99.1.2"; sm.checkDirect(id)
            check("si cambia la IP, cambia la dirección", waitFor(10_000) { sm.getState(id).tunnelAddress == "lobo-azul.88-99-1-2.sslip.io" }, sm.getState(id).tunnelAddress)
            check("con la entrada abierta, el servidor deja pasar a los de fuera", !repo.homeOnlyFile(id).exists() && app.prefs.mayBeOpen(25565) && opensToStrangers() != false)
            // Un corte: se queda sin red y vuelve con otra IP. En pantalla ya no está la de antes, y hay que avisar igual.
            ip = ""; sm.checkDirect(id); check("sin internet, lo dice", waitFor(10_000) { sm.getState(id).tunnelAddress.isEmpty() })
            ip = "88.44.5.6"; sm.checkDirect(id)
            check("tras un corte con otra IP, avisa de que ha cambiado", waitFor(10_000) { sm.getState(id).activityEvents.count { it.title == "Tu dirección ha cambiado" } == 2 }, sm.getState(id).activityEvents.take(4).joinToString { it.title })
            sendsOutsidersAway(id, "vanilla"); go(id, OutsideAccess.DIRECT); waitFor(10_000) { sm.getState(id).tunnelAddress.isNotEmpty() }
            check("«Solo en casa» la cierra", go(id, OutsideAccess.HOME) == null && waitFor(5000) { sm.getState(id).direct == null && sm.getState(id).tunnelAddress.isEmpty() } && repo.homeOnlyFile(id).exists())
            check("el servidor ya no abre a los de fuera, y sí a los de casa", opensToStrangers() != true && ping("127.0.0.1").contains("26.4.1"), "de fuera: ${opensToStrangers()}")
            check("y si aun así se llega, lo dice", waitFor(10_000) { sm.getState(id).leftOpen }, sm.getState(id).activityEvents.take(3).joinToString { it.title })
            reach = false; sm.checkDirect(id)
            check("deja de decirlo cuando ya no se llega, pero recuerda la regla del router", waitFor(10_000) { !sm.getState(id).leftOpen } && app.prefs.mayBeOpen(25565))
            // Cambiar de idea deprisa: manda lo último que se guarda, aunque lo de antes esté todavía a medias.
            val mixed = (1..10).filter { i ->
                val ways = if (i % 2 == 0) listOf(OutsideAccess.HOME, OutsideAccess.DIRECT, OutsideAccess.HOME) else listOf(OutsideAccess.DIRECT, OutsideAccess.HOME, OutsideAccess.DIRECT)
                val left = CountDownLatch(3)
                for (way in ways) { repo.edit(id) { it.withOutside(way) }; sm.applyOutside(id) { left.countDown() } }
                left.await(30, TimeUnit.SECONDS)
                val open = ways.last() == OutsideAccess.DIRECT
                repo.homeOnlyFile(id).exists() == open || sm.isDirectOpen(id) != open
            }
            check("manda lo último que se guarda, aunque se cambie deprisa", mixed.isEmpty(), "fallan las vueltas $mixed")
            app.prefs.notePort(25565, open = false); go(id, OutsideAccess.HOME); val home = repo.loadServer(id)!!
            stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
            check("apagado, se invita con la última dirección", repo.buildServerInviteText(cfg, sm.getState(id), sm.readDeviceTelemetry()).contains("lobo-azul.88-44-5-6.sslip.io"))
            // Lo que se cambia en Conexión mientras arranca vale en cuanto está en línea.
            reach = true; repo.applyChanges(home, home.withOutside(OutsideAccess.DIRECT))
            sm.startServer(id); waitFor(20_000, 20) { sm.getState(id).status == ServerStatus.STARTING }
            val late = repo.loadServer(id)!!; repo.applyChanges(late, late.withOutside(OutsideAccess.HOME))
            check("arranca otra vez", waitFor(120_000) { sm.getState(id).status == ServerStatus.ONLINE }); Thread.sleep(3000)
            check("y respeta lo que se cambió mientras tanto", sm.getState(id).direct == null && repo.homeOnlyFile(id).exists(), sm.getState(id).direct.toString())
            stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
            repo.edit(id) { it.copy(whitelist = false) }; sm.startServer(id); waitFor(20_000, 20) { sm.getState(id).status == ServerStatus.STARTING }
            repo.edit(id) { it.withOutside(OutsideAccess.DIRECT).copy(whitelist = true) }
            check("si mientras arranca se pone la lista blanca y se abre, se pone antes de abrir", waitFor(120_000) { sm.isDirectOpen(id) } && repo.engineWhitelist(id) == true && cmd(id, "whitelist on").joinToString().contains("already"), "${repo.engineWhitelist(id)}")
            stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
            // Sin comprobar cuentas y sin haberlo aceptado no se abre.
            repo.saveServer(repo.loadServer(id)!!.withOutside(OutsideAccess.DIRECT).copy(tunnelConfirmOffline = false))
            startAndWait(id); Thread.sleep(2000)
            check("sin cuentas y sin aceptarlo, no se abre y lo explica", sm.getState(id).direct == null && repo.homeOnlyFile(id).exists() && sm.getState(id).activityEvents.any { it.subtitle.orEmpty().contains("Modo Online apagado") }, sm.getState(id).activityEvents.take(3).joinToString { it.title + ": " + it.subtitle })
            stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
            // Minecraft apunta quién entra a su manera.
            if (sm.modsRuntime.isReady() && strangerIp() != null) {
                val mods = "directa-mods"
                mk(mods) { it.copy(kind = dev.jowy05.jscraft.model.ServerKind.MODS, tunnelEnabled = false, directEnabled = true, directName = "lobo-azul", tunnelConfirmOffline = true, whitelist = true, guests = listOf("bot00000")) }
                check("con mods: arranca abierto", startAndWait(mods, 600_000) && waitFor(10_000) { sm.isDirectOpen(mods) } && waitFor(20_000) { repo.loadServer(mods)!!.guests.isEmpty() }, sm.getState(mods).lastError ?: "")
                sendsOutsidersAway(mods, "con mods")
                // Sin cuentas, Minecraft deja llamarse así, y la app no podría ni enseñarlo.
                fun seen(text: String) = sm.getState(mods).consoleLines.any { it.text.startsWith(text) }
                cmd(mods, "whitelist off"); log("HOST bots 1 25565 4 still x[1")
                check("con mods: con un corchete en el nombre no se puede jugar", waitFor(40_000) { seen("x[100000[/") } && waitFor(20_000) { seen("x[100000 lost connection") }, sm.getState(mods).consoleLines.takeLast(4).joinToString { it.text })
                log("HOST stopbots")
                stopAndWait(mods); waitFor(5000) { !repo.isServerActive(mods) }; repo.deleteServer(mods)
            }
        } finally {
            sm.outsideWorld = real
        }
    }

    /**
     * Al apagar el Modo Online cada nombre pasa a ser otra persona: los de la lista blanca siguen entrando, los vetados siguen fuera y operador hay que
     * darlo otra vez. Con mods, si ya está descargado Java.
     */
    private fun identities() {
        val before = "11111111-173b-44d8-a58e-0d8fda788632"; val banned = "22222222-173b-44d8-a58e-0d8fda788632"; val after = "40696b26-173b-34d8-a58e-0d8fda788632"
        val nobody = "NoHayNadie_x9_z7"
        for (kind in listOf(dev.jowy05.jscraft.model.ServerKind.VANILLA, dev.jowy05.jscraft.model.ServerKind.MODS)) {
            if (kind == dev.jowy05.jscraft.model.ServerKind.MODS && !sm.modsRuntime.isReady()) { log("  sin Java descargado, solo Vanilla"); continue }
            val id = "identidad"; mk(id) { it.copy(kind = kind, onlineMode = true, whitelist = true) }; val dir = repo.serverDir(id); val what = kind.key
            fun text(file: String) = File(dir, file).takeIf { it.isFile }?.readText().orEmpty()
            File(dir, "usercache.json").writeText("""[{"uuid":"$before","name":"bot00000","expiresOn":"2027-06-01 10:00:00 +0000"},{"uuid":"$banned","name":"bot00001","expiresOn":"2027-06-01 10:00:00 +0000"}]""")
            File(dir, "whitelist.json").writeText("""[{"uuid":"$before","name":"bot00000"},{"uuid":"$banned","name":"bot00001"}]""")
            File(dir, "ops.json").writeText("""[{"uuid":"$before","name":"bot00000","level":4,"bypassesPlayerLimit":false}]""")
            File(dir, "banned-players.json").writeText("""[{"uuid":"$banned","name":"bot00001","created":"2026-12-01 10:00:00 +0000","source":"Server","expires":"forever","reason":"por pesado"}]""")
            repo.edit(id) { it.copy(onlineMode = false) }
            check("$what: las listas pasan al modo nuevo", text("whitelist.json").contains(after) && listOf("whitelist.json", "ops.json", "banned-players.json").none { text(it).contains(before) || text(it).contains(banned) }, text("whitelist.json").take(300))
            check("$what: arranca", startAndWait(id, 600_000), sm.getState(id).lastError ?: "")
            log("HOST bots 2 25565")
            check("$what: entra el de la lista blanca", waitFor(60_000) { sm.getState(id).onlinePlayers.contains("bot00000") } && inWorld(id)); Thread.sleep(4000)
            check("$what: el vetado sigue fuera", sm.getState(id).onlinePlayers == listOf("bot00000"), sm.getState(id).onlinePlayers.toString())
            val op = cmd(id, "op bot00000"); check("$what: ya no era operador, y se le puede dar", op.joinToString().contains("Made bot00000 a server operator") && text("ops.json").contains(after), "$op ${text("ops.json").take(200)}")
            cmd(id, "deop bot00000"); check("$what: y quitar", !text("ops.json").contains(after), text("ops.json").take(200))
            cmd(id, "whitelist remove bot00001"); cmd(id, "pardon bot00001")
            // Un veto y un sitio en la lista de quien no ha entrado nunca con su cuenta. El primero la tiene; el segundo, no.
            // El suyo, además, Mojang lo escribe con mayúscula, y sin cuentas eso es otra persona.
            cmd(id, "ban notch por pesado"); cmd(id, "whitelist add $nobody")
            log("HOST stopbots"); stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
            repo.edit(id) { it.copy(onlineMode = true) }
            check("$what: al volver a encenderlo, la suya de antes", text("whitelist.json").contains(before) && !text("whitelist.json").contains(after), text("whitelist.json").take(300))
            check("$what: y lo que se quitó mientras no vuelve", !text("whitelist.json").contains(banned) && !text("banned-players.json").contains(banned) && !text("ops.json").contains(before), text("banned-players.json").take(200))
            check("$what: arranca comprobando cuentas", startAndWait(id, 600_000), sm.getState(id).lastError ?: "")
            check("$what: el vetado sin cuenta conocida sigue vetado, con la suya", waitFor(40_000) { text("banned-players.json").contains("069a79f4-44e9-4726-a5be-fca90e38aaf5") } && text("banned-players.json").contains("por pesado"), text("banned-players.json").take(300))
            check("$what: y del que no la tiene, lo dice", waitFor(40_000) { sm.getState(id).activityEvents.any { it.title.contains(nobody) } }, sm.getState(id).activityEvents.take(4).joinToString { it.title })
            stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }; repo.edit(id) { it.copy(onlineMode = false) }
            fun off(name: String) = java.util.UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray()).toString()
            check("$what: al apagarlo otra vez no falta nadie", listOf("bot00000", nobody).all { text("whitelist.json").contains(off(it)) } && text("banned-players.json").contains(off("notch")), text("whitelist.json").take(300) + text("banned-players.json").take(300))
            repo.deleteServer(id)
        }
    }

    /** Lo que contesta un servidor a la lista de Minecraft. */
    private fun ping(host: String): String = dev.jowy05.jscraft.core.McPing.status(host, 25565, 8000) ?: "no contesta"

    /** Lo que lleva un jugador sigue ahí al volver. Muchas veces y con prisas: con y sin copia de por medio, y parando enseguida o esperando. */
    private fun keepsPlayers() {
        val id = "guarda"; val file = File(repo.serverDir(id), "world/players/data/40696b26-173b-34d8-a58e-0d8fda788632.dat")
        fun saved() = try { java.util.zip.GZIPInputStream(file.inputStream()).use { String(it.readBytes(), Charsets.ISO_8859_1) }.contains("minecraft:diamond") } catch (e: Exception) { false }
        repeat(args.getString("veces")?.toIntOrNull() ?: 6) { i ->
            mk(id); val wait = listOf(3000L, 0L, 800L)[i % 3]; val copy = i % 2 == 0
            if (!startAndWait(id)) return check("vuelta $i: arranca", false)
            check("vuelta $i: entra", bots(id, 1, 25565) && inWorld(id))
            for (line in listOf("op bot00000", "tp bot00000 100.5 150 -39.5", "setblock 100 149 -40 minecraft:diamond_block", "give bot00000 minecraft:diamond 7")) { cmd(id, line); Thread.sleep(700) }
            if (copy) await(60, false to "") { cb -> sm.createBackup(id, null) { o, m -> cb(o to m) } }
            log("HOST stopbots"); Thread.sleep(wait); stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
            val kept = saved(); val left = file.parentFile?.list().orEmpty().joinToString()
            if (!startAndWait(id)) return check("vuelta $i: vuelve a arrancar", false)
            val journal = sm.getState(id).consoleLines.firstOrNull { it.text.contains("journal", true) }?.text
            bots(id, 1, 25565); inWorld(id)
            val pos = sm.queryPlayerPositionsSync(id).firstOrNull(); val inv = cmd(id, "data get entity bot00000 Inventory").joinToString()
            check("vuelta $i (copia=$copy, espera=$wait): sigue donde estaba y con lo suyo", kept && inv.contains("diamond") && pos != null && pos.x in 99.0..102.0, "guardado=$kept pos=$pos inv=$inv diario=$journal ficheros=$left")
            log("HOST stopbots"); Thread.sleep(500); stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
        }
    }

    /**
     * Para probar una actualización: `antes` con la versión vieja, se instala la nueva encima sin borrar datos, y `despues` con la nueva.
     * Deja dos servidores como los dejaría una persona. Si el PC pone una clave en `files/antes/tunnel.key`, el primero sale por el túnel con ella.
     */
    private fun beforeUpdate() {
        for (s in repo.listServers()) repo.deleteServer(s.id)
        val notes = File(app.filesDir, "antes").apply { mkdirs() }; val key = File(notes, "tunnel.key").takeIf { it.isFile }
        repo.saveServer(ServerConfig(
            id = "casa", name = "Casa", motd = "La casa de todos", gamemode = "creative", difficulty = "hard", maxPlayers = 5, seed = "12345", onlineMode = false, whitelist = true,
            spawnProtection = 3, viewDistance = 5, simulationDistance = 4, tunnelEnabled = key != null, tunnelConfirmOffline = true, backupIntervalMin = 60, backupKeep = 3, welcomeGreetingText = "Hola de antes"
        ))
        key?.copyTo(File(repo.serverDir("casa"), "tunnel.key"), overwrite = true)
        check("arranca", startAndWait("casa"))
        if (key != null) check("sale por el túnel", waitFor(40_000) { sm.getState("casa").tunnelAddress.isNotEmpty() }, sm.getState("casa").tunnelAddress)
        log("  " + cmd("casa", "whitelist add bot00000") + cmd("casa", "ban bot00009 de prueba"))
        check("entra un jugador", bots("casa", 1, 25565) && inWorld("casa"))
        for (line in listOf("op bot00000", "tp bot00000 100.5 150 -39.5", "setblock 100 149 -40 minecraft:diamond_block", "give bot00000 minecraft:diamond 7")) { log("  $line: ${cmd("casa", line)}"); Thread.sleep(1500) }
        repo.saveWaypoint("casa", Waypoint("w1", "La mina", 100, 12, -45, "overworld"))
        val copy = await(60, false to "") { cb -> sm.createBackup("casa", null) { o, m -> cb(o to m) } }; check("hace una copia", copy.first, copy.second)
        log("HOST stopbots"); Thread.sleep(3000); stopAndWait("casa"); waitFor(5000) { !repo.isServerActive("casa") }

        repo.saveServer(ServerConfig(id = "conpacks", name = "Con datapacks", onlineMode = false, tunnelEnabled = false, javaPort = 25566, bedrockEnabled = true, seed = "777", viewDistance = 4, simulationDistance = 3))
        val dp = File(repo.serverDir("conpacks"), "world/datapacks").apply { mkdirs() }
        val why = TestPacks.download(TestPacks.ALL.first { it.slug == "structory" }, dp); check("baja el datapack", why == null, why ?: "")
        check("arranca el de datapacks", startAndWait("conpacks")); stopAndWait("conpacks"); waitFor(5000) { !repo.isServerActive("conpacks") }
        for (id in listOf("casa", "conpacks")) File(repo.serverDir(id), "jscraft.json").copyTo(File(notes, "$id.json"), overwrite = true)
    }

    /** Lo que dejó [beforeUpdate], visto por la versión nueva. */
    private fun afterUpdate() {
        val notes = File(app.filesDir, "antes"); val name = args.getString("uno")
        check("están los dos servidores", repo.listServers().map { it.id }.sorted() == listOf("casa", "conpacks"), repo.listServers().joinToString { it.id })
        for (id in listOf("casa", "conpacks")) {
            val old = JSONObject(File(notes, "$id.json").readText()); val cfg = repo.loadServer(id)!!; repo.saveServer(cfg)
            val now = JSONObject(File(repo.serverDir(id), "jscraft.json").readText())
            // La dirección que inventó el servicio no se apuntaba antes de la 0.7.0; ahora sí.
            val noted = old.optString("tunnelName").isEmpty() && now.optString("tunnelName") == name
            val changed = old.keys().asSequence().filter { old.get(it).toString() != now.opt(it)?.toString() && !(it == "tunnelName" && noted) }.toList()
            check("$id: sus ajustes siguen igual", changed.isEmpty() && old.length() > 30, "${old.length()} ajustes; cambian: " + changed.joinToString { "$it: ${old.get(it)} → ${now.opt(it)}" })
            check("$id: se entra como antes", cfg.tunnelEnabled == old.getBoolean("tunnelEnabled") && !cfg.directEnabled, cfg.outside.name)
        }
        check("arranca", startAndWait("casa"), sm.getState("casa").lastError ?: "")
        if (name != null) {
            var answer = ""
            check("sale con la misma dirección", waitFor(40_000) { sm.getState("casa").tunnelAddress == "$name.tunnel.soulshale.org" }, sm.getState("casa").tunnelAddress)
            check("se entra desde internet", waitFor(60_000, 3000) { answer = ping("$name.tunnel.soulshale.org"); answer.contains("26.4.1") }, answer.take(150))
            check("y queda apuntada", waitFor(5000) { repo.loadServer("casa")?.tunnelName == name }, repo.loadServer("casa")?.tunnelName ?: "")
        }
        check("la lista blanca", cmd("casa", "whitelist list").joinToString().contains("bot00000") && repo.loadServer("casa")!!.whitelist)
        check("los vetados", cmd("casa", "banlist").joinToString().contains("bot00009"), cmd("casa", "banlist").toString())
        check("entra el jugador", bots("casa", 1, 25565) && inWorld("casa"))
        val who = sm.queryPlayerPositionsSync("casa").firstOrNull()
        check("donde estaba y con sus permisos", who != null && who.isOp && who.x in 95.0..105.0 && who.z in -45.0..-35.0, who.toString())
        check("con lo que llevaba", cmd("casa", "data get entity bot00000 Inventory").joinToString().let { it.contains("diamond") && it.contains("7") }, cmd("casa", "data get entity bot00000 Inventory").toString())
        check("lo construido", waitFor(20_000, 1000) { cmd("casa", "execute if block 100 149 -40 minecraft:diamond_block").joinToString().contains("passed", true) })
        check("los sitios guardados", repo.listWaypoints("casa").singleOrNull()?.name == "La mina")
        log("HOST stopbots"); stopAndWait("casa"); waitFor(5000) { !repo.isServerActive("casa") }
        val copy = repo.listBackups("casa").firstOrNull(); check("la copia de seguridad", copy != null, copy?.name ?: "")
        val back = await(120, false to "") { cb -> sm.restoreBackupOffline("casa", copy?.name ?: "") { o, m -> cb(o to m) } }; check("y se puede volver a ella", back.first, back.second)
        check("arranca con ella", startAndWait("casa")); bots("casa", 1, 25565); inWorld("casa")
        check("y trae lo que llevaba el jugador", cmd("casa", "data get entity bot00000 Inventory").joinToString().contains("diamond"), cmd("casa", "data get entity bot00000 Inventory").toString())
        log("HOST stopbots"); stopAndWait("casa"); waitFor(5000) { !repo.isServerActive("casa") }
        check("el de datapacks arranca", startAndWait("conpacks"), sm.getState("conpacks").lastError ?: "")
        val packs = repo.listDatapackFiles(repo.serverDir("conpacks")); val on = cmd("conpacks", "datapack list enabled").joinToString()
        check("con su datapack", packs.size == 1 && packs.all { on.contains(it.file.name) }, on.take(200)); stopAndWait("conpacks"); waitFor(5000) { !repo.isServerActive("conpacks") }
        check("se borran los dos", repo.deleteServer("casa") && repo.deleteServer("conpacks"))
        if (name != null) check("y la dirección se puede volver a usar", app.tunnelKeys.isKept(name))
    }

    /** Diez datapacks a la vez, y los cinco que más edificios añaden. */
    private fun packs() {
        for ((id, list) in listOf(
            "packdef" to TestPacks.ALL.filter { it.heavy },
            "packall" to TestPacks.ALL
        )) {
            mk(id); val dp = File(repo.serverDir(id), "world/datapacks").apply { mkdirs() }
            for (p in list) { val why = TestPacks.download(p, dp); check("$id: baja ${p.slug}", why == null, why ?: "") }
            check("$id: arranca con ${list.size}", startAndWait(id), sm.getState(id).lastError ?: "")
            val on = cmd(id, "datapack list enabled").joinToString(" ")
            check("$id: están todos cargados", list.all { on.contains(it.fileName) }, on.take(200))
            check("$id: entra un jugador", bots(id, 1, 25565)); Thread.sleep(15_000)
            check("$id: sigue en pie", sm.getState(id).status == ServerStatus.ONLINE && sm.getState(id).onlineCount == 1)
            // Con el jugador ya fuera: buscar una estructura ocupa el motor, y con él la entrada de jugadores.
            log("$id: ${sm.getState(id).tps} TPS, ${sm.getState(id).msptMean} ms, ${sm.getState(id).serverRamMb} MB"); log("HOST stopbots")
            check("$id: genera aldeas", cmd(id, "locate structure #minecraft:village").joinToString(" ").also { log(it) }.contains("nearest", true))
            stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
        }
    }

    /** Copia externa con el selector de Android de verdad, en Documents/JSCraft-prueba: la crea y la borra al acabar. */
    private fun external() {
        val id = "ext"; mk(id)
        fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(c)).use { it.readBytes() }
        shell("mkdir -p $EXTERNAL_TEST_DIR")
        app.getSharedPreferences("jscraft_external_backups", 0).edit().clear().commit()
        check("arranca y crea mundo", startAndWait(id)); stopAndWait(id); waitFor(3000) { !repo.isServerActive(id) }
        val act = startActivitySync(android.content.Intent(app, dev.jowy05.jscraft.ui.ServerDetailActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(dev.jowy05.jscraft.ui.ServerDetailActivity.EXTRA_SERVER_ID, id)) as dev.jowy05.jscraft.ui.ServerDetailActivity
        val ext = ExternalBackups(app, repo)
        fun row(text: String): Boolean {
            var ok = false
            runOnMainSync {
                val out = ArrayList<android.view.View>()
                act.window.decorView.findViewsWithText(out, text, android.view.View.FIND_VIEWS_WITH_TEXT)
                var v: android.view.View? = out.firstOrNull()
                while (v != null && !v.hasOnClickListeners()) v = v.parent as? android.view.View
                ok = v?.performClick() == true
            }
            return ok
        }
        // Por identificador y no por texto: cambia con el idioma y entre Android 10 («Permitir acceso a…») y 11 («Usar esta carpeta»).
        uiAutomation.serviceInfo = uiAutomation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        fun tapSystem(dialog: Boolean): Boolean = waitFor(8000, 300) {
            val root = uiAutomation.rootInActiveWindow ?: return@waitFor false
            if (root.packageName == app.packageName) return@waitFor false
            if (root.findAccessibilityNodeInfosByViewId("android:id/button2").isNotEmpty() != dialog) return@waitFor false
            root.findAccessibilityNodeInfosByViewId("android:id/button1").firstOrNull { it.isClickable && it.isEnabled }
                ?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        runOnMainSync { act.openSubPage(dev.jowy05.jscraft.ui.ServerDetailActivity.SubPage.BACKUPS) }
        waitForIdleSync()
        // El selector se abre ya en la carpeta de prueba: no se recorre nada del dueño del móvil.
        val start = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/JSCraft-prueba")
        check("se ve el botón", row("Guardar copia fuera de la app").let { waitFor(5000) { uiAutomation.rootInActiveWindow?.packageName?.let { p -> p != app.packageName } == true } })
        // El selector recuerda la última carpeta: ahí «Atrás» sube un nivel, y solo se cierra al llegar arriba.
        check("«Atrás» cierra el selector", (1..6).any {
            uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            waitFor(1500) { uiAutomation.rootInActiveWindow?.packageName == app.packageName }
        })
        runOnMainSync { act.startActivityForResult(ext.pickFolderIntent().putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, start), 405) }
        check("selector: usar esta carpeta", tapSystem(dialog = false))
        check("selector: permitir", tapSystem(dialog = true))
        check("la app se queda con el permiso", waitFor(8000) { ext.hasFolderAccess() }, ext.folderUri?.lastPathSegment ?: "sin carpeta")
        // Si se queda abierto, el selector tapa la app y bloquea el escenario siguiente.
        if (!ext.hasFolderAccess()) { act.finishActivity(405); act.finish(); shell("rm -rf $EXTERNAL_TEST_DIR"); return }
        waitForIdleSync(); Thread.sleep(1000)
        check("botón: guarda la copia", row("Guardar copia fuera de la app") && waitFor(60_000, 300) { ext.listBackups(id)?.size == 1 }, "${ext.listBackups(id)?.map { it.file.name }}")
        ext.keep = 2
        repeat(2) { Thread.sleep(1100); val r = ext.backupNow(id); check("copia ${it + 2}", r.ok, r.message) }
        check("conserva solo 2", ext.listBackups(id)?.size == 2)
        val newest = ext.listBackups(id)!!.first()
        val (cfg, msg) = repo.importFullServerBundle(android.net.Uri.parse(newest.file.ref), mine = true)
        check("la copia se importa", cfg != null, msg)
        if (cfg != null) { check("y el servidor recuperado arranca", startAndWait(cfg.id)); stopAndWait(cfg.id); waitFor(3000) { !repo.isServerActive(cfg.id) }; if (cfg.id != id) repo.deleteServer(cfg.id) }
        check("con el servidor en marcha se niega", startAndWait(id) && !ext.backupNow(id).ok)
        ext.clearFolder(); ext.keep = ExternalBackups.DEFAULT_KEEP
        act.finish(); shell("rm -rf $EXTERNAL_TEST_DIR")
    }

    // --- Ajustes → Recursos → «Ajustar a este móvil»
    private fun tuning() {
        val id = "tune"; mk(id)
        val auto = DeviceTuning.forThisDevice(sm.readDeviceTelemetry().totalRamMb)
        check("sin kiosco en un móvil personal", !app.kioskManager.isDeviceOwner() && !dev.jowy05.jscraft.core.AppPrefs(app).let { app.getSharedPreferences("jscraft_prefs", 0).edit().remove("kiosk_auto_lock").commit(); it.kioskAutoLock || it.kioskSuspendApps })
        val act = startActivitySync(android.content.Intent(app, dev.jowy05.jscraft.ui.ServerDetailActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(dev.jowy05.jscraft.ui.ServerDetailActivity.EXTRA_SERVER_ID, id)) as dev.jowy05.jscraft.ui.ServerDetailActivity
        fun find(text: String): android.view.View? {
            val out = ArrayList<android.view.View>()
            act.window.decorView.findViewsWithText(out, text, android.view.View.FIND_VIEWS_WITH_TEXT)
            return out.firstOrNull()
        }
        fun tap(text: String): Boolean {
            var ok = false
            runOnMainSync {
                var v: android.view.View? = find(text)
                while (v != null && !v.hasOnClickListeners()) v = v.parent as? android.view.View
                ok = v?.performClick() == true
            }
            waitForIdleSync(); return ok
        }
        runOnMainSync { act.openSubPage(dev.jowy05.jscraft.ui.ServerDetailActivity.SubPage.RESOURCES) }
        waitForIdleSync()
        check("se ve el botón", tap("Ajustar a este móvil"))
        check("se guarda", tap("Guardar"))
        val c = repo.loadServer(id)!!
        check("quedan los valores del móvil", c.viewDistance == auto.viewDistance && c.simulationDistance == auto.simulationDistance && c.computeThreads == auto.computeThreads, "${c.viewDistance}/${c.simulationDistance}/${c.computeThreads}")
        act.finish()
        // El terreno se carga en círculo, salvo en el perfil Vanilla o si el dueño lo ha cambiado a mano.
        fun ring(profile: dev.jowy05.jscraft.model.ServerProfile, then: String? = null): String {
            repo.saveServer(repo.loadServer(id)!!.copy(profile = profile))
            if (!startAndWait(id)) return "no arranca"
            val shape = cmd(id, "soulshale config get performance.chunks.full-ring-shape").firstOrNull { it.startsWith("Value") } ?: "sin respuesta"
            then?.let { cmd(id, it) }
            stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
            return shape
        }
        val balanced = dev.jowy05.jscraft.model.ServerProfile.BALANCED; val vanilla = dev.jowy05.jscraft.model.ServerProfile.VANILLA
        ring(balanced).let { check("equilibrado: en círculo", "circle" in it, it) }
        ring(vanilla).let { check("Vanilla: como el original", "square" in it, it) }
        ring(balanced, "soulshale config set performance.chunks.full-ring-shape square").let { check("de vuelta, en círculo otra vez", "circle" in it, it) }
        ring(balanced).let { check("lo cambiado a mano se respeta", "square" in it, it) }
    }

    // --- «Atrás» con el servidor encendido y sin kiosco: vuelve a la lista y no apaga nada
    private fun back() {
        val id = "back"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        val act = startActivitySync(android.content.Intent(app, dev.jowy05.jscraft.ui.ServerDetailActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(dev.jowy05.jscraft.ui.ServerDetailActivity.EXTRA_SERVER_ID, id)) as dev.jowy05.jscraft.ui.ServerDetailActivity
        waitForIdleSync()
        runOnMainSync { act.openSubPage(dev.jowy05.jscraft.ui.ServerDetailActivity.SubPage.BACKUPS); act.onBackPressed() }
        check("desde una página interior solo retrocede una", !act.isFinishing)
        runOnMainSync { act.onBackPressed() }
        check("desde el servidor vuelve a la lista", act.isFinishing)
        Thread.sleep(1500)
        check("y el servidor sigue encendido", sm.getState(id).status == ServerStatus.ONLINE)
        stopAndWait(id)
    }

    // --- Motor vivo pero congelado: se detecta y se reinicia
    private fun hung() {
        val id = "hung"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        Thread.sleep(3000)
        val pid = enginePid(); val t0 = System.currentTimeMillis()
        // Lo que hacía antes la app para forzar el cierre: se comprueba que con el motor congelado no sirve.
        val probe = ProcessBuilder("sleep", "60").start()
        val probePid = probe.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(probe)
        android.os.Process.sendSignal(probePid, 19); Thread.sleep(300)
        probe.destroyForcibly()
        log("destroyForcibly con proceso congelado: muere=${probe.waitFor(3, TimeUnit.SECONDS)}")
        android.os.Process.sendSignal(probePid, 9)
        android.os.Process.sendSignal(pid, 19)
        check("detecta el cuelgue", waitFor(200_000, 500) { sm.getState(id).activityEvents.any { it.title.contains("dejó de responder") } }, "${(System.currentTimeMillis() - t0) / 1000} s")
        check("y vuelve solo", waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE } && enginePid() != pid, "${sm.getState(id).status}")
    }

    // --- Parones: mientras duran se ve que no contesta, y después queda apuntado cuánto fueron
    private fun stall() {
        val id = "stall"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        check("entra un jugador", bots(id, 1, 25565)); Thread.sleep(4000)
        fun compute() = File("/proc/${enginePid()}/task").listFiles().orEmpty().mapNotNull { t ->
            val stat = try { File(t, "stat").readText() } catch (_: Exception) { return@mapNotNull null }
            if (!stat.contains("(Compute #")) null else stat.substringAfterLast(") ").split(" ").getOrNull(16)?.toIntOrNull()
        }
        check("los hilos de cálculo ceden el paso al juego", compute().let { it.isNotEmpty() && it.all { n -> n == 10 } }, "prioridad ${compute()}")
        fun freeze(ms: Long): Boolean {
            val pid = enginePid(); android.os.Process.sendSignal(pid, 19)
            val seen = waitFor(ms, 200) { sm.getState(id).let { it.silentSinceMs > 0L && it.tps == 0.0 } }
            if (seen) Thread.sleep(300)
            log("  congelado: ${sm.getState(id).let { "${it.tps} TPS, sin respuesta=${it.silentSinceMs > 0}" }}")
            val left = ms - 300; if (left > 0 && seen) Thread.sleep(1500)
            android.os.Process.sendSignal(pid, 18)
            return seen
        }
        check("durante el parón no enseña TPS viejos", freeze(9000))
        check("se apunta el retraso", waitFor(12_000) { sm.getState(id).lag.count == 1 }, "${sm.getState(id).lag}")
        val first = sm.getState(id).lag
        check("con lo que duró", first.worstMs in 2_000..14_000, "${first.worstMs} ms")
        check("y los TPS vuelven", waitFor(15_000) { sm.getState(id).let { it.silentSinceMs == 0L && it.tps > 15 } }, "${sm.getState(id).tps}")
        Thread.sleep(20_000)
        freeze(9000)
        check("el segundo se suma a la racha", waitFor(12_000) { sm.getState(id).lag.count == 2 }, "${sm.getState(id).lag}")
        val events = sm.getState(id).activityEvents.filter { it.kind == "lag" }
        check("en una sola línea de actividad", events.size == 1 && events[0].title == "El servidor se retrasó 2 veces", events.map { "${it.title} / ${it.subtitle}" }.toString())
        check("sigue el mismo servidor", sm.getState(id).status == ServerStatus.ONLINE && sm.getState(id).onlineCount == 1, "${sm.getState(id).onlineCount} dentro")
        log("HOST stopbots")
    }

    // --- Pregeneración en reposo: enseña el avance y una pausa pedida se respeta sin nadie dentro
    private fun idlePregen() {
        val id = "idlepregen"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        cmd(id, "soulshale config set pregen.idle-radius 3000"); cmd(id, "soulshale config set pregen.idle true")
        fun status() = cmd(id, "soulshale pregen status").joinToString(" · ")
        check("empieza sola sin nadie", waitFor(20_000, 1000) { status().contains("%") }, status())
        check("la app enseña el avance", waitFor(45_000, 500) { sm.getState(id).pregen != null }, "${sm.getState(id).pregen}")
        cmd(id, "soulshale pregen pause"); Thread.sleep(9000)
        check("la pausa se respeta", status().contains("paused", true), status())
        cmd(id, "soulshale pregen continue"); Thread.sleep(7000)
        check("y sigue al pedirlo", !status().contains("paused", true), status())
        // Entra alguien (y con eso ya se para), el móvil se calienta y se enfría: al irse todos tiene que seguir sola.
        log("HOST adb dumpsys battery set temp 300")
        check("entra un jugador y se para", bots(id, 1, 25565) && waitFor(12_000, 1000) { status().contains("paused", true) }, status())
        log("HOST adb dumpsys battery set temp 460")
        check("con calor también", waitFor(15_000) { sm.getState(id).thermalThrottled } && run { Thread.sleep(3000); status().contains("paused", true) }, status())
        log("HOST adb dumpsys battery set temp 300")
        check("se enfría", waitFor(15_000) { !sm.getState(id).thermalThrottled })
        log("HOST stopbots")
        check("se va y sigue sola", waitFor(15_000) { sm.getState(id).onlineCount == 0 } && waitFor(15_000, 1000) { !status().contains("paused", true) }, status())
        log("HOST adb dumpsys battery reset")
        cmd(id, "soulshale pregen pause"); stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
        check("arranca otra vez", startAndWait(id)); Thread.sleep(9000)
        check("la pausa pedida aguanta un reinicio", status().contains("paused", true), status())
        cmd(id, "soulshale pregen continue"); waitFor(45_000, 500) { sm.getState(id).pregen != null }
        cmd(id, "soulshale config set pregen.idle false")
        check("al quitarla acaba", waitFor(15_000, 500) { sm.getState(id).pregen == null }, "${sm.getState(id).pregen}")
    }

    // --- Batería crítica → apagado limpio; vuelve la corriente → se reanuda solo
    private fun battery() {
        val id = "batt"; mk(id)
        app.prefs.autoResumeOnPowerOrWifi = true
        if (!startAndWait(id)) { check("arranca", false); return }
        log("HOST adb dumpsys battery unplug"); log("HOST adb dumpsys battery set level 3")
        check("apagado de emergencia al 3 %", waitFor(40_000) { sm.getState(id).status == ServerStatus.STOPPED }, sm.getState(id).status.name)
        check("recuerda que estaba encendido", app.prefs.wasServerRunningServerId == id)
        check("lo dice en la actividad", sm.getState(id).activityEvents.any { it.title.contains("emergencia") })
        log("HOST adb dumpsys battery set level 80"); log("HOST adb dumpsys battery set ac 1"); log("HOST adb am broadcast -a android.intent.action.ACTION_POWER_CONNECTED")
        Thread.sleep(1500)
        // En la shell no se puede emitir ese aviso protegido: se llama a lo mismo que hace el receptor.
        if (!sm.hasRunningServers()) sm.tryAutoResumeIfPreviouslyRunning("corriente reconectada")
        check("se reanuda al volver la corriente", waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE }, sm.getState(id).lastError ?: "")
        log("HOST adb dumpsys battery reset")
        stopAndWait(id)
        check("parado a mano no se reanuda", !sm.tryAutoResumeIfPreviouslyRunning("prueba") && !sm.hasRunningServers())
        app.prefs.autoResumeOnPowerOrWifi = false
    }

    // --- Reinicio programado, cancelación y arranque imposible
    private fun restarts() {
        val id = "rst"; mk(id)
        if (!startAndWait(id)) { check("arranca", false); return }
        // El motor guarda con tres comillas la que lleva de las dos clases, y la app reescribe ese archivo en cada arranque.
        cmd(id, "soulshale schedule add espada command \"04:00\" give @a diamond_sword[custom_name='{\"text\":\"Espada\"}']")
        stopAndWait(id); waitFor(5000) { !repo.isServerActive(id) }
        check("con una tarea de comillas dobles y simples vuelve a arrancar, y la conserva", startAndWait(id) && cmd(id, "soulshale schedule list").joinToString().contains("espada") && File(repo.serverDir(id), "soulshale.toml").readText().contains("Espada"), sm.getState(id).lastError ?: cmd(id, "soulshale schedule list").joinToString().take(200))
        val pid0 = enginePid()
        cmd(id, "soulshale restart 3 prueba")
        check("el reinicio programado vuelve solo", waitFor(20_000) { sm.getState(id).status != ServerStatus.ONLINE } && waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE } && enginePid() != pid0, "pid $pid0 -> ${enginePid()}")
        android.os.Process.sendSignal(enginePid(), 9)
        check("caída → reinicio pendiente", waitFor(8000) { sm.getState(id).status == ServerStatus.STARTING })
        sm.stopServer(id)
        Thread.sleep(8000)
        check("«Detener» cancela el reinicio pendiente", sm.getState(id).status == ServerStatus.STOPPED && enginePid() == -1, "${sm.getState(id).status}")
        // Puerto ocupado: error claro y sin bucle de reintentos
        val taken = java.net.ServerSocket(25565)
        sm.startServer(id)
        check("puerto ocupado: error explicado", waitFor(20_000) { sm.getState(id).status == ServerStatus.ERROR }, sm.getState(id).lastError ?: "")
        Thread.sleep(6500)
        check("y no lo reintenta en bucle", sm.getState(id).status == ServerStatus.ERROR && enginePid() == -1)
        taken.close()
        check("al liberarse arranca", startAndWait(id))
    }

    // --- 12 jugadores: el motor los da en páginas de 10
    private fun crowd() {
        val id = "crowd"; mk(id) { it.copy(maxPlayers = 20) }
        if (!startAndWait(id)) { check("arranca", false); return }
        check("entran 12", bots(id, 12, 25565), "${sm.getState(id).onlinePlayers.size}")
        waitFor(30_000, 500) { sm.queryPlayerPositionsSync(id).size == 12 }
        val pos = sm.queryPlayerPositionsSync(id)
        check("el radar ve a los 12 con ping", pos.size == 12 && pos.all { it.pingMs >= 0 }, "${pos.size} · sin ping: ${pos.filter { it.pingMs < 0 }.map { it.name }}")
        val recs = await(15, emptyList<dev.jowy05.jscraft.model.PlayerRecord>()) { cb -> sm.queryPlayersAndLists(id) { cb(it) } }
        check("la lista tiene a los 12 con versión", recs.count { it.isOnline && it.clientVersion.isNotEmpty() } == 12)
        log("HOST stopbots")
        check("salen todos", waitFor(20_000) { sm.getState(id).onlinePlayers.isEmpty() && sm.getState(id).onlineCount == 0 })
    }

    // --- Deja el servidor y el panel web encendidos para probarlos desde el PC
    private fun webServe() {
        val id = "web"; mk(id)
        app.prefs.webPanelPin = "123456"
        File(app.filesDir, "web_done").delete()
        check("panel web", app.webPanel.start(8080))
        if (!startAndWait(id)) { check("arranca", false); return }
        check("bot entra", bots(id, 1, 25565))
        log("HOST webtest 8080 $id")
        if (!waitFor(25_000, 300) { File(app.filesDir, "web_done").exists() }) {
            log("  la prueba web tarda: hilos del panel")
            for ((t, st) in Thread.getAllStackTraces()) {
                if (t.name.startsWith("pool-") || t.name.contains("web-panel") || t.name == "main") {
                    log("  hilo ${t.name} ${t.state}: ${st.take(9).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }}")
                }
            }
        }
        waitFor(100_000, 300) { File(app.filesDir, "web_done").exists() }
        File(app.filesDir, "web_done").delete()
        log("HOST stopbots")
        app.webPanel.stop()
    }

    /** Servidor con mods, manejado a pelo: el proceso de Java, su consola y lo que va escribiendo. */
    private inner class FabricRun(rt: ModsRuntime, dir: File, heapMb: Int, bridge: File) {
        val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
        val socket = File(dir, "puente.sock")
        private val process: Process = ProcessBuilder(rt.command(dir, heapMb, bridge).toMutableList().apply { add(2, "-Djsc.socket=${socket.absolutePath}") })
            .directory(dir).redirectErrorStream(true).apply { environment().putAll(rt.environment(dir, app.cacheDir)) }.start()
        val pid: Int = process.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(process)
        private val reader = kotlin.concurrent.thread { try { process.inputStream.bufferedReader().forEachLine { lines += it } } catch (_: java.io.IOException) { } }

        fun send(line: String) = process.outputStream.run { write((line + "\n").toByteArray()); flush() }
        fun closeConsole() = process.outputStream.close()
        fun has(text: String) = lines.any { it.contains(text) }

        /** La primera línea nueva que contenga [text] tras mandar [line]. */
        fun ask(line: String, text: String): String? {
            val from = lines.size
            send(line)
            waitFor(20_000) { lines.drop(from).any { it.contains(text) } }
            return lines.drop(from).firstOrNull { it.contains(text) }
        }

        /** Código de salida, o null si no acaba. */
        fun exit(seconds: Long): Int? = if (process.waitFor(seconds, TimeUnit.SECONDS)) { reader.join(3000); process.exitValue() } else null

        fun memory(): String = try {
            val s = File("/proc/$pid/status").readLines().associate { it.substringBefore(':') to it.substringAfter(':').trim() }
            listOf("VmRSS", "RssAnon", "VmSwap").joinToString(" ") { k -> "$k=${(s[k]?.substringBefore(' ')?.toLongOrNull() ?: 0L) / 1024}" }
        } catch (_: Exception) { "sin datos" }
    }

    private fun fabricProcesses(): Int =
        File("/proc").listFiles()!!.count { f -> try { File(f, "cmdline").readText().contains("libjscjava") } catch (_: Exception) { false } }

    /**
     * Java y Fabric dentro de la app, que es donde cuentan las normas de Android: descarga de los sitios oficiales, arranque, jugadores y
     * mundo guardado parando de las tres maneras. Extras: mods (0 sin ninguno), heap, bots, online (1: con cuentas verificadas) y keep.
     */
    private fun fabric() {
        fun n(k: String, def: Int) = args.getString(k)?.toIntOrNull() ?: def
        val rt = ModsRuntime(app.filesDir, File(app.applicationInfo.nativeLibraryDir))
        val online = n("online", 0) == 1
        if (!args.containsKey("keep")) rt.remove()
        log("quedan por bajar ${rt.pendingBytes() / 1_000_000} MB")
        val t0 = System.currentTimeMillis()
        if (!args.containsKey("keep")) {
            // Se corta a mitad, como si se cerrara la app: lo siguiente tiene que seguir donde iba.
            val whole = rt.pendingBytes()
            try {
                rt.install({ rt.pendingBytes() < whole - 10_000_000 }) {}
                check("se puede cancelar a mitad", false)
            } catch (e: java.io.IOException) {
                check("se puede cancelar a mitad", !rt.isReady() && rt.pendingBytes() in 1 until whole - 9_000_000, "${e.message}, quedan ${rt.pendingBytes() / 1_000_000} MB")
            }
        }
        val steps = ArrayList<String>()
        rt.install({ false }) { p ->
            if (steps.lastOrNull() != p.step) { steps += p.step; log("  ${(System.currentTimeMillis() - t0) / 1000} s: ${p.step} desde ${p.done / 1_000_000} de ${p.total / 1_000_000} MB") }
        }
        check("instalado", rt.isReady() && rt.pendingBytes() == 0L, "${(System.currentTimeMillis() - t0) / 1000} s, ocupa ${rt.diskBytes() / 1_000_000} MB; quedan ${app.filesDir.list()?.sorted()}")

        val dir = File(app.filesDir, "servers/fabric_prueba")
        dir.deleteRecursively(); File(dir, "mods").mkdirs()
        if (n("mods", 1) == 1) for (m in TestPacks.MODS) { val why = TestPacks.download(m, File(dir, "mods")); check("baja ${m.slug}", why == null, why ?: "") }
        File(dir, "eula.txt").writeText("eula=true\n")
        File(dir, "server.properties").writeText(
            "server-port=25565\nonline-mode=$online\nwhite-list=false\nlevel-seed=12345\nview-distance=6\nsimulation-distance=4\n" +
                "spawn-protection=0\nallow-flight=true\nmax-tick-time=-1\npause-when-empty-seconds=0\n"
        )
        // El puente es otra pieza: si esta APK lo lleva, se carga; si no, tiene que arrancar igual.
        val bridge = File(app.cacheDir, "puente.jar").apply { delete() }
        try { app.assets.open("puente.jar").use { i -> bridge.outputStream().use { i.copyTo(it) } } } catch (_: java.io.IOException) { }
        log("puente: ${if (bridge.isFile) "sí" else "no va en esta APK"}")
        val tel = sm.readDeviceTelemetry()
        val heap = n("heap", ModsRuntime.recommendedHeapMb(tel.totalRamMb, tel.availRamMb, dir.resolve("mods").list()!!.size))

        // Cada vez se apunta un número y se pone un bloque distinto: así se ve si se guardan los datos y también el terreno.
        var saved = 0
        val blocks = listOf("minecraft:air", "minecraft:gold_block", "minecraft:iron_block", "minecraft:diamond_block")
        fun put(run: FabricRun) {
            saved++
            run.ask("scoreboard players set prueba guardado $saved", "Set [guardado]")
            run.ask("setblock 8 250 8 ${blocks[saved]}", "Changed the block")
        }
        fun boot(): FabricRun? {
            val start = System.currentTimeMillis()
            val run = FabricRun(rt, dir, heap, bridge)
            val ok = waitFor(900_000, 200) { run.has("]: Done (") || !File("/proc/${run.pid}").exists() } && run.has("]: Done (")
            check("arranca con $heap MB de montón", ok, "${(System.currentTimeMillis() - start) / 1000} s, ${run.memory()}")
            if (!ok) { run.lines.takeLast(25).forEach { log("  consola: $it") }; return null }
            if (saved > 0) {
                check("el mundo guarda el número $saved", run.ask("scoreboard players get prueba guardado", "has $saved ") != null, run.lines.takeLast(2).toString())
                check("y el bloque ${blocks[saved]}", waitFor(20_000, 1000) { run.ask("execute if block 8 250 8 ${blocks[saved]}", "Test passed") != null }, run.lines.takeLast(2).toString())
            }
            return run
        }

        val first = boot() ?: return
        check("carga los mods puestos", n("mods", 1) == 0 || TestPacks.MODS.map { it.slug }.all { m -> first.lines.any { it.trim().startsWith("- $m ") } })
        check("solo un Java", fabricProcesses() == 1, "${fabricProcesses()}")
        if (bridge.isFile) check("el puente abre su enchufe", waitFor(20_000) { first.socket.exists() })
        first.ask("scoreboard objectives add guardado dummy", "Created new objective")
        first.ask("forceload add 8 8", "force loaded")
        val bots = n("bots", 3)
        if (bots > 0 && !online) {
            log("HOST bots $bots 25565 6 random")
            check("entran $bots jugadores", waitFor(90_000) { first.ask("list", "There are $bots of") != null })
            repeat(n("secs", 60) / 15) { Thread.sleep(15_000); log("  ${first.memory()} ${first.ask("tick query", "Average time")?.trim()}") }
            log("HOST stopbots")
        }
        put(first)
        first.send("stop")
        check("«stop» por la consola: sale bien", first.exit(120) == 0)
        val world = File(dir, "world")
        check("hay mundo en disco", File(world, "level.dat").length() > 0 && world.walk().any { it.extension == "mca" && it.length() > 0 }, "${world.walk().count { it.isFile }} archivos")

        val second = boot() ?: return
        put(second)
        android.os.Process.sendSignal(second.pid, 15)
        second.exit(120).let { check("SIGTERM: se para solo", it == 143, "código $it") }

        val third = boot() ?: return
        put(third)
        third.closeConsole()
        third.exit(120).let { check("si se cierra la app también", it == 143 && third.has("se ha cerrado la app"), "código $it") }

        val last = boot() ?: return
        last.send("stop")
        check("cuarto arranque y parada", last.exit(120) == 0)
        check("no queda ningún Java suelto", fabricProcesses() == 0)
        val bad = last.lines.filter { l -> listOf("/ERROR]", "Exception", "UnsatisfiedLink", "Failed ").any { it in l } }
        log("líneas de error en el último arranque: ${bad.size}"); bad.take(12).forEach { log("  $it") }
        if (!args.containsKey("dejar")) dir.deleteRecursively()
    }

    /**
     * Rendimiento en un móvil real. Extras: view, sim, threads (0 = los que elija la app), bots, secs, move,
     * packs (all, all-slug para quitar uno, o solo-slug), pregen (radio en bloques que se genera antes de que entren) y
     * orden (con _ en vez de espacios: la manda cada 15 s y escribe lo que contesta; p. ej. soulshale_memory).
     * Escribe una línea MED cada 5 s y un RESUMEN, para comparar dos configuraciones con el mismo mundo.
     */
    private fun medir() {
        fun n(k: String, def: Int) = args.getString(k)?.toIntOrNull() ?: def
        val id = "medir"
        val players = n("bots", 4); val secs = n("secs", 90)
        val c = mk(id) {
            val base = it.copy(maxPlayers = 20, gamemode = "creative", seed = "424242")
            val view = n("view", 0); val sim = n("sim", 0); val threads = n("threads", 0)
            val auto = DeviceTuning.forThisDevice(sm.readDeviceTelemetry().totalRamMb)
            base.copy(
                viewDistance = if (view > 0) view else auto.viewDistance,
                simulationDistance = if (sim > 0) sim else auto.simulationDistance,
                computeThreads = if (threads > 0) threads else auto.computeThreads
            )
        }
        // ui=1: como lo haría una persona, con la app a la vista al pulsar «Iniciar» y cerrándola después.
        val screen = if (args.getString("ui") == "1") {
            startActivitySync(android.content.Intent(app, dev.jowy05.jscraft.ui.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } else null
        args.getString("packs")?.let { p ->
            val slug = p.split('-', limit = 2).getOrNull(1); val dp = File(repo.serverDir(id), "world/datapacks").apply { mkdirs() }
            for (k in TestPacks.ALL.filter { (it.slug == slug) == p.startsWith("solo-") }) TestPacks.download(k, dp)?.let { check("baja ${k.slug}", false, it) }
            log("PACKS ${dp.list()?.size}")
        }
        val t0 = System.currentTimeMillis()
        if (!startAndWait(id)) { check("arranca", false); return }
        n("pregen", 0).takeIf { it > 0 }?.let { r ->
            cmd(id, "soulshale pregen start minecraft:overworld spawn radius $r blocks shape circle"); cmd(id, "soulshale pregen confirm")
            val done = waitFor(3_600_000, 2000) { sm.getState(id).activityEvents.any { it.title == "Terreno generado" } }
            log("PREGEN radio=$r hecho=$done en ${(System.currentTimeMillis() - t0) / 1000} s ${sm.getState(id).activityEvents.firstOrNull { it.title == "Terreno generado" }?.subtitle}")
        }
        val pid = enginePid()
        fun proc(f: String) = try { File("/proc/$pid/$f").readText() } catch (_: Exception) { "" }
        fun ticks(): Long = proc("stat").substringAfterLast(") ").split(" ").let { (it.getOrNull(11)?.toLongOrNull() ?: 0L) + (it.getOrNull(12)?.toLongOrNull() ?: 0L) }
        fun cpus() = proc("status").lines().firstOrNull { it.startsWith("Cpus_allowed_list") }?.substringAfter(":")?.trim()
        val pm = app.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        fun thermal() = if (android.os.Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else -1
        log("CONFIG visión=${c.viewDistance} simulación=${c.simulationDistance} hilos=${c.computeThreads} ${sm.getState(id).activityEvents.lastOrNull { it.title == "Iniciando servidor" }?.subtitle}")
        log("MOTOR cpus=${cpus()} cpuset=${proc("cpuset").trim()} oom=${proc("oom_score_adj").trim()}")
        if (screen != null) {
            screen.finish(); Thread.sleep(4000)
            log("MOTOR sin pantalla: cpus=${cpus()} cpuset=${proc("cpuset").trim()} oom=${proc("oom_score_adj").trim()}")
        }
        log("HOST bots $players 25565 ${c.viewDistance} ${args.getString("move") ?: "mix"}")
        check("entran $players", waitFor(60_000) { sm.getState(id).onlineCount >= players }, "${sm.getState(id).onlineCount}")
        val mspt = ArrayList<Double>(); val p95 = ArrayList<Double>(); val tps = ArrayList<Double>(); var ram = 0; var worst = 0
        var lastTicks = ticks(); var lastMs = System.currentTimeMillis(); val firstTicks = lastTicks; val firstMs = lastMs
        repeat(secs / 5) {
            Thread.sleep(5000)
            val st = sm.getState(id); val tel = sm.readDeviceTelemetry(); val now = System.currentTimeMillis(); val tk = ticks()
            mspt += st.msptMean; p95 += st.msptP95; tps += st.tps; ram = maxOf(ram, st.serverRamMb); worst = maxOf(worst, thermal())
            log("MED t=${(now - t0) / 1000} tps=%.1f mspt=%.2f p95=%.2f chunks=${st.chunks} ent=${st.entities} jug=${st.onlineCount} ram=${st.serverRamMb} libre=${tel.availRamMb} cpu=%.0f%% bat=%.1f termico=${thermal()} cpus=${cpus()}".format(java.util.Locale.US, st.tps, st.msptMean, st.msptP95, (tk - lastTicks) * 10.0 * 100 / (now - lastMs), tel.batteryTempC))
            lastTicks = tk; lastMs = now
            if (it % 3 == 2) args.getString("orden")?.let { o -> log("ORDEN ${cmd(id, o.replace('_', ' ')).joinToString(" ¦ ")}") }
        }
        // Las esperas de terreno las suma el motor una vez por minuto: falta la del último.
        waitFor(65_000, 1000) { false }
        val lag = sm.lagTotals(id)
        log("PARONES retrasos=${lag.count} peor=${lag.worstMs} ms esperando_terreno=${lag.terrainMs} ms trozos=${sm.getState(id).chunks}")
        log("RESUMEN mspt=%.2f p95max=%.2f tpsmin=%.1f ram=$ram cpu=%.0f%% termico=$worst jugadores=${sm.getState(id).onlineCount}".format(java.util.Locale.US, mspt.average(), p95.maxOrNull() ?: 0.0, tps.minOrNull() ?: 0.0, (lastTicks - firstTicks) * 1000.0 / (lastMs - firstMs)))
        log("HOST stopbots")
    }

    companion object {
        const val TAG = "LIVE"
        const val EXTERNAL_TEST_DIR = "/sdcard/Documents/JSCraft-prueba"
    }
}
