package dev.jowy05.jscraft.live

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.core.DeviceTuning
import dev.jowy05.jscraft.core.ExternalBackups
import dev.jowy05.jscraft.core.ModrinthCatalog
import dev.jowy05.jscraft.core.ServerManager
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
        val ok = waitFor(ms) { sm.getState(id).status == ServerStatus.ONLINE }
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

    private fun bots(id: String, n: Int, port: Int): Boolean {
        log("HOST bots $n $port")
        return waitFor(45_000) { sm.getState(id).onlinePlayers.size >= n }
    }

    override fun onStart() {
        super.onStart()
        waitForIdleSync()
        val sc = args.getString("scenario") ?: "core"
        log("BEGIN $sc")
        try {
            // Ajustes de fábrica: un Monkey anterior pudo tocar cualquier interruptor.
            app.getSharedPreferences("jscraft_prefs", 0).edit().clear().putBoolean("migrated_default_tunnel_v030", true).commit()
            app.prefs.eulaAccepted = true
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
                "modrinth" -> modrinth()
                "packs" -> packs()
                "reposo" -> prepararReposo()
                "wifi" -> wifi()
                "sleep" -> sleep()
                "pantallas" -> pantallas()
                "copiaauto" -> copiaAuto()
                "opciones" -> opciones()
                "external" -> external()
                "tuning" -> tuning()
                "back" -> back()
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
        cmd(id, "save-all")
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
        check("importar paquete completo", imp.first != null, imp.second)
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
        cmd(id, "gamemode creative bot00000"); cmd(id, "op bot00001")
        val on = await(60, false to "") { cb -> sm.activatePanicMode(id) { o, m -> cb(o to m) } }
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

    // --- Temperatura: baja visión, pausa pregeneración, y todo vuelve
    private fun heat() {
        val id = "heat"; mk(id) { it.copy(viewDistance = 8, simulationDistance = 6) }
        log("HOST adb dumpsys battery set temp 300")
        if (!startAndWait(id)) { check("arranca", false); return }
        cmd(id, "soulshale pregen start minecraft:overworld spawn radius 3000 blocks shape circle")
        cmd(id, "soulshale pregen confirm")
        check("pregeneración en marcha", waitFor(8000, 500) { cmd(id, "soulshale pregen status").joinToString().contains("%") || cmd(id, "soulshale pregen status").joinToString().contains("chunks", true) }, cmd(id, "soulshale pregen status").joinToString(" · "))
        log("HOST adb dumpsys battery set temp 460")
        check("se activa la protección a 46 °C", waitFor(15_000) { sm.getState(id).thermalThrottled })
        Thread.sleep(2500)
        val toml = { File(repo.serverDir(id), "soulshale.toml").readText() }
        check("visión reducida a 4", toml().contains("view-distance = 4"))
        check("pregeneración pausada", cmd(id, "soulshale pregen status").joinToString().contains("paused", true), cmd(id, "soulshale pregen status").joinToString(" · "))
        log("HOST adb dumpsys battery set temp 330")
        check("se restaura a 33 °C", waitFor(15_000) { !sm.getState(id).thermalThrottled })
        Thread.sleep(2500)
        check("visión restaurada", !toml().contains("view-distance = 4"), toml().lines().filter { it.contains("distance") }.toString())
        check("pregeneración reanudada", !cmd(id, "soulshale pregen status").joinToString().contains("paused", true), cmd(id, "soulshale pregen status").joinToString(" · "))
        cmd(id, "soulshale pregen cancel")
        // Corte en plena protección: al volver no se puede quedar en 4 para siempre
        log("HOST adb dumpsys battery set temp 460")
        waitFor(15_000) { sm.getState(id).thermalThrottled }; Thread.sleep(2500)
        log("HOST adb dumpsys battery set temp 300")
        android.os.Process.sendSignal(enginePid(), 9)
        check("vuelve tras el corte", waitFor(30_000) { sm.getState(id).status == ServerStatus.STARTING } && waitFor(40_000) { sm.getState(id).status == ServerStatus.ONLINE })
        check("sin la visión reducida pegada", !toml().contains("view-distance = 4"), toml().lines().filter { it.contains("distance") }.toString())
        log("HOST adb dumpsys battery reset")
    }

    // --- Modo noche: se activa vacío, y el primero que entra lo quita sin perder su saludo
    private fun night() {
        val id = "night"; mk(id) { it.copy(viewDistance = 8, simulationDistance = 6) }
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        app.prefs.nightModeStartHour = h; app.prefs.nightModeEndHour = (h + 2) % 24; app.prefs.nightModeEnabled = true
        if (!startAndWait(id)) { check("arranca", false); return }
        val toml = { File(repo.serverDir(id), "soulshale.toml").readText() }
        check("vacío: entra en modo noche", waitFor(12_000) { sm.getState(id).nightModeActive } && waitFor(8000) { toml().contains("view-distance = 4") })
        check("entra un jugador", bots(id, 1, 25565))
        log("HOST expect saludo-en-modo-noche|confiar en JS-Servers")
        check("vuelve a la normalidad", waitFor(12_000) { !sm.getState(id).nightModeActive } && waitFor(12_000) { !toml().contains("view-distance = 4") }, toml().lines().filter { it.contains("distance") }.toString())
        check("sigue conectado y consta su entrada", sm.getState(id).onlinePlayers == listOf("bot00000") && sm.getState(id).activityEvents.count { it.title.contains("se ha conectado") } == 1, sm.getState(id).activityEvents.map { it.title }.toString())
        Thread.sleep(4000) // El saludo llega unos segundos después de entrar: si el bot se va antes, no lo ve.
        log("HOST stopbots")
        check("se va: vuelve el modo noche", waitFor(20_000) { sm.getState(id).nightModeActive })
        app.prefs.nightModeEnabled = false
        // Vacío y sin nadie mirando, la app consulta el motor cada 15 s.
        check("al apagarlo se restaura", waitFor(25_000) { !sm.getState(id).nightModeActive } && waitFor(12_000) { !toml().contains("view-distance = 4") })
    }

    // --- Órdenes sobre un jugador justo después de entrar: ¿hacen efecto de verdad?
    private fun joinOrder() {
        for (round in 1..3) {
            val id = "jo"; mk(id)
            if (!startAndWait(id)) { check("arranca", false); return }
            check("ronda $round: bot entra", bots(id, 1, 25565))
            val t0 = System.currentTimeMillis()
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

    /** El motor se duerme vacío, contesta a la lista de servidores sin despertar y se despierta con una orden. */
    private fun sleep() {
        val id = "zzz"; mk(id)
        repo.loadServer(id)!!.let { repo.saveServer(it.copy(pauseWhenEmptySec = 5)) }
        android.system.Os.setenv("SOULSHALE_PERFORMANCE__SLEEP__AFTER", "15", true)
        try {
            if (!startAndWait(id)) { check("arranca", false); return }
            val pid = enginePid(); val ram = sm.getState(id).serverRamMb
            check("se duerme", waitFor(90_000, 500) { sm.getState(id).status == ServerStatus.SLEEPING }, "${sm.getState(id).status}")
            check("mismo proceso y casi sin RAM", waitFor(35_000, 500) { sm.getState(id).serverRamMb in 1..59 } && enginePid() == pid, "$ram → ${sm.getState(id).serverRamMb} MB")
            val t = System.currentTimeMillis()
            log("orden: " + cmd(id, "time query daytime"))
            check("despierta con una orden", waitFor(30_000, 100) { sm.getState(id).status == ServerStatus.ONLINE }, "${System.currentTimeMillis() - t} ms")
            check("vuelve a dormirse", waitFor(90_000, 500) { sm.getState(id).status == ServerStatus.SLEEPING })
            check("un jugador lo despierta y entra", bots(id, 1, 25565), "${sm.getState(id).status}")
            log("HOST stopbots")
            check("al irse vuelve a dormirse", waitFor(120_000, 500) { sm.getState(id).status == ServerStatus.SLEEPING })
            stopAndWait(id)
            check("se detiene dormido", waitFor(8000) { !repo.isServerActive(id) }, "${sm.getState(id).status}")
        } finally {
            android.system.Os.unsetenv("SOULSHALE_PERFORMANCE__SLEEP__AFTER")
        }
    }

    /** Las opciones de server.properties llegan al motor y sobreviven a su reescritura. */
    private fun opciones() {
        val id = "opc"; mk(id); val f = File(repo.serverDir(id), "server.properties"); val vp = dev.jowy05.jscraft.core.VanillaProperties
        check("primer arranque", startAndWait(id)); stopAndWait(id)
        val wanted = mapOf("allow-flight" to "true", "force-gamemode" to "true", "hide-online-players" to "true", "player-idle-timeout" to "7",
            "rate-limit" to "500", "network-compression-threshold" to "512", "max-world-size" to "5000", "entity-broadcast-range-percentage" to "80",
            "max-chained-neighbor-updates" to "50000", "max-tick-time" to "30000", "region-file-compression" to "lz4", "bug-report-link" to "https://example.com/fallos",
            "generator-settings" to """{"layers":[{"block":"stone","height":3}],"biome":"plains"}""", "initial-enabled-packs" to "vanilla,trade_rebalance")
        vp.write(f, wanted)
        check("arranca con las opciones cambiadas", startAndWait(id))
        check("el motor no las deshace", wanted.all { (k, v) -> vp.read(f)[k] == v }, wanted.filter { (k, v) -> vp.read(f)[k] != v }.map { (k, v) -> "$k: $v → ${vp.read(f)[k]}" }.joinToString())
        check("entra un jugador", bots(id, 1, 25565)); log("HOST stopbots")
        check("inactividad en vivo", cmd(id, vp.liveCommand("player-idle-timeout", "9")!!).also { log("orden: $it") }.isNotEmpty() && waitFor(5000) { vp.read(f)["player-idle-timeout"] == "9" }, "${vp.read(f)["player-idle-timeout"]}")
        captura(id, dev.jowy05.jscraft.ui.ServerDetailActivity.SubPage.VANILLA_PROPERTIES)
        stopAndWait(id)
    }

    /** Copia automática con el servidor encendido: parar limpio, empaquetar y volver. Sin tocar carpetas del usuario. */
    private fun copiaAuto() {
        val id = "cauto"; mk(id); val zip = File(app.cacheDir, "cauto.zip")
        fun vuelve() = waitFor(60_000) { sm.getState(id).status == ServerStatus.ONLINE }
        if (!startAndWait(id)) { check("arranca", false); return }
        cmd(id, "setblock 0 200 0 diamond_block"); cmd(id, "scoreboard objectives add prueba dummy")
        var pid = enginePid(); var t = System.currentTimeMillis()
        val r = sm.exportBundlePaused(id, zip)
        check("copia con el servidor encendido", r.first && zip.length() > 0, "${r.second} · ${zip.length() / 1024} KB")
        check("vuelve solo", vuelve() && enginePid() != pid, "${System.currentTimeMillis() - t} ms fuera")
        check("el ZIP está entero", ZipFile(zip).use { z -> z.entries().asSequence().sumOf { e -> z.getInputStream(e).use { it.readBytes().size.toLong() } } } > 0)
        check("un jugador entra", bots(id, 1, 25565)); pid = enginePid(); zip.delete()
        val r2 = sm.exportBundlePaused(id, zip)
        check("con alguien dentro no toca nada", !r2.first && r2.second == ServerManager.COPY_POSTPONED && enginePid() == pid && sm.getState(id).onlineCount == 1 && !zip.exists(), r2.second)
        log("HOST stopbots"); waitFor(20_000) { sm.getState(id).onlineCount == 0 }; Thread.sleep(2000)
        // «Detener» en mitad de la copia: se queda apagado.
        val done = CountDownLatch(1)
        Thread { sm.exportBundlePaused(id, zip); done.countDown() }.start()
        waitFor(30_000, 5) { !sm.activeServerIds().contains(id) }
        sm.stopServer(id); done.await(90, TimeUnit.SECONDS); Thread.sleep(8000)
        check("«Detener» durante la copia lo deja apagado", !repo.isServerActive(id) && sm.getState(id).status == ServerStatus.STOPPED, "${sm.getState(id).status}")
        // Dormido
        android.system.Os.setenv("SOULSHALE_PERFORMANCE__SLEEP__AFTER", "15", true)
        try {
            repo.loadServer(id)!!.let { repo.saveServer(it.copy(pauseWhenEmptySec = 5)) }
            startAndWait(id); check("se duerme", waitFor(90_000, 500) { sm.getState(id).status == ServerStatus.SLEEPING }); zip.delete()
            val r3 = sm.exportBundlePaused(id, zip)
            check("copia estando dormido", r3.first && zip.length() > 0, r3.second); check("y vuelve", vuelve())
        } finally { android.system.Os.unsetenv("SOULSHALE_PERFORMANCE__SLEEP__AFTER") }
        stopAndWait(id)
        // Lo que vale de una copia es que arranque y traiga lo que había.
        val imp = java.io.FileInputStream(zip).use { repo.importFullServerBundleFromStream(it) }; zip.delete()
        val newId = imp.first?.id; check("la copia se importa", newId != null, imp.second)
        if (newId != null) {
            check("arranca y trae lo guardado", startAndWait(newId) && cmd(newId, "scoreboard objectives list").joinToString().contains("prueba"))
            stopAndWait(newId); repo.deleteServer(newId)
        }
        check("sin webhook no hay avisos", !app.adminAlerts.webhook.enabled)
    }

    /** Abre todas las pantallas de un servidor, parado y en marcha: ninguna debe cerrar la app. */
    private fun pantallas() {
        val id = "pant"; mk(id)
        for (on in listOf(false, true)) {
            if (on && !startAndWait(id)) { check("arranca", false); return }
            for (page in dev.jowy05.jscraft.ui.ServerDetailActivity.SubPage.entries) captura(id, page)
        }
        stopAndWait(id)
        val act = startActivitySync(android.content.Intent(app, dev.jowy05.jscraft.ui.WebhookAlertsActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1500); guardarVentana(act, "WEBHOOK"); check("se dibuja Avisos en Discord", File(app.filesDir, "captura-WEBHOOK.png").length() > 10_000)
    }

    private fun guardarVentana(act: Activity, name: String) = runOnMainSync {
        val v = act.window.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(b))
        File(app.filesDir, "captura-$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
        act.finish()
    }

    /** Dibuja solo la ventana de la app, nunca la pantalla del móvil. */
    private fun captura(id: String, page: dev.jowy05.jscraft.ui.ServerDetailActivity.SubPage) {
        val act = startActivitySync(android.content.Intent(app, dev.jowy05.jscraft.ui.ServerDetailActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(dev.jowy05.jscraft.ui.ServerDetailActivity.EXTRA_SERVER_ID, id)) as dev.jowy05.jscraft.ui.ServerDetailActivity
        runOnMainSync { act.openSubPage(page) }; Thread.sleep(1500)
        guardarVentana(act, page.name)
        check("se dibuja ${page.title}", File(app.filesDir, "captura-${page.name}.png").length() > 10_000)
    }

    /** Coge cada tipo de bloqueo Wi-Fi durante 20 s; el guion del PC mira cuál aplica Android con la pantalla apagada. */
    @Suppress("DEPRECATION")
    private fun wifi() {
        val wm = app.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        for ((name, mode) in listOf("ALTO_RENDIMIENTO" to 3, "BAJA_LATENCIA" to 4)) {
            val l = wm.createWifiLock(mode, "JS-Craft::Prueba").apply { setReferenceCounted(false); acquire() }
            log("COGIDO $name"); Thread.sleep(20_000); l.release(); log("SOLTADO $name"); Thread.sleep(3000)
        }
        check("fin", true)
    }

    /** Deja creado el servidor «reposo», con los ajustes de fábrica, para que reposo.py lo encienda sin instrumentación. */
    private fun prepararReposo() {
        val id = "reposo"; File(repo.serverDir(id), "cache").let { if (it.exists()) it.delete() }; repo.serverDir(id).deleteRecursively()
        val t = DeviceTuning.forThisDevice(sm.readDeviceTelemetry().totalRamMb)
        repo.saveServer(ServerConfig(id = id, name = "Reposo", onlineMode = false, tunnelEnabled = false, seed = "12345", maxPlayers = 20,
            viewDistance = t.viewDistance, simulationDistance = t.simulationDistance, computeThreads = t.computeThreads))
        check("arranca", startAndWait(id)); stopAndWait(id)
        // La app lo reanuda sola al abrirse, como tras un corte.
        app.prefs.autoResumeOnPowerOrWifi = true
        app.prefs.wasServerRunningServerId = id
        Thread.sleep(1000)
    }

    // --- Descarga real de Modrinth con su SHA-512, y arranque con el pack puesto
    private fun modrinth() {
        val id = "mod"; mk(id)
        val dp = File(repo.serverDir(id), "world/datapacks").apply { mkdirs() }
        val pack = ModrinthCatalog.TOP_10_PACKS.first { it.slug == "structory" }
        val r = ModrinthCatalog.downloadPack(pack, dp)
        check("se descarga y supera el SHA-512", r.first, r.second)
        val before = dp.listFiles()!!.associate { it.name to it.length() }
        val bad = ModrinthCatalog.PackSource(pack.fallbackUrl, "0".repeat(128))
        val r2 = ModrinthCatalog.installFirstValid(pack, dp, listOf(bad)) { _, f -> f.writeBytes(ByteArray(2000)) }
        check("uno alterado se rechaza sin tocar el instalado", !r2.first && dp.listFiles()!!.associate { it.name to it.length() } == before, r2.second)
        check("arranca con el pack", startAndWait(id))
        val list = cmd(id, "datapack list enabled").joinToString(" ")
        check("el motor lo carga", before.keys.any { list.contains(it) }, list)
    }

    /** Los diez datapacks recomendados: juntos, y Towns and Towers solo, que es el que viene marcado. */
    private fun packs() {
        for ((id, list) in listOf(
            "packdef" to ModrinthCatalog.TOP_10_PACKS.filter { it.defaultSelected },
            "packall" to ModrinthCatalog.TOP_10_PACKS
        )) {
            mk(id); val dp = File(repo.serverDir(id), "world/datapacks").apply { mkdirs() }
            for (p in list) { val r = ModrinthCatalog.downloadPack(p, dp); check("$id: baja ${p.slug}", r.first, r.second) }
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
        val (cfg, msg) = repo.importFullServerBundle(android.net.Uri.parse(newest.file.ref))
        check("la copia se importa", cfg != null, msg)
        if (cfg != null) { check("y el servidor recuperado arranca", startAndWait(cfg.id)); stopAndWait(cfg.id); waitFor(3000) { !repo.isServerActive(cfg.id) }; if (cfg.id != id) repo.deleteServer(cfg.id) }
        check("con el servidor en marcha se niega", startAndWait(id) && !ext.backupNow(id).ok)
        // Copia automática de verdad: la lanza Android, con el servidor encendido y vacío.
        val prefs = app.getSharedPreferences("jscraft_external_backups", 0)
        fun pendiente() { prefs.edit().remove("last_ok_$id").commit(); app.autoBackups.setPeriod(id, dev.jowy05.jscraft.core.AutoBackupPeriod.DAILY) }
        val last = ext.listBackups(id)!!.first().file.name; val pid = enginePid()
        pendiente(); log("HOST adb cmd jobscheduler run -f dev.jowy05.jscraft 7001")
        check("automática: Android la hace sola", waitFor(200_000, 500) { app.autoBackups.lastOkMs(id) > 0 } && ext.listBackups(id)!!.first().file.name != last, "${app.autoBackups.lastError(id)}")
        check("automática: el servidor vuelve", waitFor(30_000) { sm.getState(id).status == ServerStatus.ONLINE } && enginePid() != pid)
        check("automática: respeta el límite", ext.listBackups(id)?.size == 2)
        check("entra un jugador", bots(id, 1, 25565)); val pid2 = enginePid(); Thread.sleep(3000)
        pendiente(); log("HOST adb cmd jobscheduler run -f dev.jowy05.jscraft 7001"); Thread.sleep(140_000)
        check("automática: con alguien dentro espera", app.autoBackups.lastOkMs(id) == 0L && enginePid() == pid2 && sm.getState(id).onlineCount == 1 && app.autoBackups.lastError(id) == null)
        log("HOST stopbots"); app.autoBackups.setPeriod(id, dev.jowy05.jscraft.core.AutoBackupPeriod.OFF)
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
        Thread.sleep(2500)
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

    /**
     * Rendimiento en un móvil real. Extras: view, sim, threads (0 = los que elija la app), bots, secs, move.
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
                computeThreads = if (threads > 0) threads else auto.computeThreads,
                profile = dev.jowy05.jscraft.model.ServerProfile.entries.firstOrNull { p -> p.key == args.getString("perfil") } ?: base.profile
            )
        }
        // ui=1: como lo haría una persona, con la app a la vista al pulsar «Iniciar» y cerrándola después.
        val screen = if (args.getString("ui") == "1") {
            startActivitySync(android.content.Intent(app, dev.jowy05.jscraft.ui.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        } else null
        val t0 = System.currentTimeMillis()
        if (!startAndWait(id)) { check("arranca", false); return }
        val pid = enginePid()
        fun proc(f: String) = try { File("/proc/$pid/$f").readText() } catch (_: Exception) { "" }
        fun ticks(): Long = proc("stat").substringAfterLast(") ").split(" ").let { (it.getOrNull(11)?.toLongOrNull() ?: 0L) + (it.getOrNull(12)?.toLongOrNull() ?: 0L) }
        fun cpus() = proc("status").lines().firstOrNull { it.startsWith("Cpus_allowed_list") }?.substringAfter(":")?.trim()
        val pm = app.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        fun thermal() = if (android.os.Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else -1
        log("CONFIG perfil=${c.profile.key} visión=${c.viewDistance} simulación=${c.simulationDistance} hilos=${c.computeThreads} memoria=${sm.computeAutoMemoryBudgetMb()} MB")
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
        }
        log("RESUMEN mspt=%.2f p95max=%.2f tpsmin=%.1f ram=$ram cpu=%.0f%% termico=$worst jugadores=${sm.getState(id).onlineCount}".format(java.util.Locale.US, mspt.average(), p95.maxOrNull() ?: 0.0, tps.minOrNull() ?: 0.0, (lastTicks - firstTicks) * 1000.0 / (lastMs - firstMs)))
        log("HOST stopbots")
    }

    companion object {
        const val TAG = "LIVE"
        const val EXTERNAL_TEST_DIR = "/sdcard/Documents/JSCraft-prueba"
    }
}
