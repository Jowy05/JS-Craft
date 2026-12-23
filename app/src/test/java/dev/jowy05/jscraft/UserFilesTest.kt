package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.Copier
import dev.jowy05.jscraft.core.DirectAccess
import dev.jowy05.jscraft.core.EngineLog
import dev.jowy05.jscraft.core.FabricVersions
import dev.jowy05.jscraft.core.ForeignZipStream
import dev.jowy05.jscraft.core.FriendAddress
import dev.jowy05.jscraft.core.HomeNetwork
import dev.jowy05.jscraft.core.LocalWebPanelServer
import dev.jowy05.jscraft.core.ModPack
import dev.jowy05.jscraft.core.ModsLog
import dev.jowy05.jscraft.core.OutsideWorld
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TunnelDirectory
import dev.jowy05.jscraft.core.TunnelKeys
import dev.jowy05.jscraft.core.TunnelNames
import dev.jowy05.jscraft.core.UserFile
import dev.jowy05.jscraft.core.UserFiles
import dev.jowy05.jscraft.model.DirectState
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerKind
import dev.jowy05.jscraft.model.ServerRuntimeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** Lo que trae el usuario: su dirección, sus mods y sus datapacks. */
class UserFilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun bytes(vararg entries: Pair<String, Any>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z ->
            for ((name, body) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(if (body is ByteArray) body else body.toString().toByteArray())
                z.closeEntry()
            }
        }
    }.toByteArray()

    private fun zip(name: String, vararg entries: Pair<String, Any>): File = File(tmp.root, name).apply { writeBytes(bytes(*entries)) }

    private fun mod(id: String, extra: String = "", vararg more: Pair<String, Any>) =
        zip("$id.jar", "fabric.mod.json" to """{"schemaVersion":1,"id":"$id","version":"1.0","name":"Mod $id"$extra}""", "a/B.class" to "x", *more)

    @Test
    fun whatIsTypedBecomesAnAddress() {
        assertEquals("el-mundo-de-inigo", TunnelNames.clean("El Mundo de Íñigo"))
        assertEquals("lobo-azul", TunnelNames.clean("Lobo-Azul.tunnel.soulshale.org"))
        assertEquals("lobo-azul", TunnelNames.clean("https://lobo-azul.tunnel.soulshale.org"))
        assertEquals("a-b", TunnelNames.clean("--a___b!!"))
        // Escribiendo no se puede comer el guion: viene otra palabra detrás.
        assertEquals("mi-", TunnelNames.clean("mi ", typing = true))
        assertEquals("mi-", TunnelNames.clean("mi-", typing = true))
        assertEquals(32, TunnelNames.clean("x".repeat(60)).length)
        assertEquals("", TunnelNames.clean("¡¿?!"))
    }

    @Test
    fun generatedNamesAreValidAndShort() {
        val rnd = Random(7)
        val seen = (0 until 3000).map { TunnelNames.random(it % 7, rnd) }
        for (n in seen) assertTrue(n, TunnelNames.isValid(n) && n.length <= 24 && TunnelNames.clean(n) == n)
        assertTrue("poca variedad: ${seen.toSet().size}", seen.toSet().size > 900)
    }

    /** Las direcciones del túnel: de quién es cada una, sin pedir ninguna. */
    @Test
    fun addressesFollowTheirKeys() {
        val owners = hashSetOf<String>()
        var online = true
        val keys = TunnelKeys(tmp.root) { if (online) it in owners else null }
        fun server(id: String) = File(tmp.root, "servers/$id").apply { mkdirs() }
        // Lo que hace el motor la primera vez que sale a internet, y lo que apunta la app al verlo.
        fun online(dir: File, name: String) {
            File(dir, "tunnel.key").takeIf { !it.isFile }?.writeText("clave-de-$name")
            owners.add(name)
            TunnelKeys.noteName(dir, name)
        }
        fun key(dir: File) = File(dir, "tunnel.key").takeIf { it.isFile }?.readText()

        assertEquals(TunnelKeys.State.FREE, keys.look("lobo-azul"))
        val a = server("a").also { online(it, "lobo-azul") }
        assertEquals(TunnelKeys.State.TAKEN, keys.look("lobo-azul"))
        online = false
        assertEquals("sin red no se puede decir que está libre", TunnelKeys.State.UNKNOWN, keys.look("isla-roja"))
        online = true

        // Se borra el servidor: su dirección se puede volver a usar, pero antes se pregunta.
        keys.keep(a)
        a.deleteRecursively()
        assertEquals(TunnelKeys.State.KEPT, keys.look("lobo-azul"))
        val b = server("b").also { online(it, "cueva-verde") }
        keys.equip(b, "lobo-azul")
        assertEquals("clave-de-lobo-azul", key(b))
        assertEquals("ahora la lleva un servidor", TunnelKeys.State.TAKEN, keys.look("lobo-azul"))
        assertEquals("y la que tenía ese no se pierde", TunnelKeys.State.KEPT, keys.look("cueva-verde"))
        keys.equip(b, "cueva-verde")
        assertEquals("clave-de-cueva-verde", key(b))
        // Una que no está guardada la estrena el motor: aquí no se toca nada.
        keys.equip(b, "faro-eterno")
        assertEquals("clave-de-cueva-verde", key(b))
        assertEquals("a la suya siempre puede volver", TunnelKeys.State.OWN, keys.look("cueva-verde", b))
        assertEquals("para otro, está cogida", TunnelKeys.State.TAKEN, keys.look("cueva-verde", server("c")))
        // Uno de antes de la 0.7.0, que no se sabe cuál tiene: al menos no se tira.
        val old = server("viejo").also { File(it, "tunnel.key").writeText("clave-vieja") }
        keys.keep(old)
        assertTrue(File(tmp.root, "tunnel_keys").walkTopDown().any { it.isFile && it.readText() == "clave-vieja" })
        assertFalse(keys.isKept("../fuera"))
    }

    @Test
    fun guestsAreUnderstoodHoweverTheyAreWritten() {
        assertEquals(listOf("JugaDor05", "Ana_12", "Leo"), ServerRepository.parseGuests("JugaDor05, Ana_12;Leo\n  jugador05"))
        assertEquals(emptyList<String>(), ServerRepository.parseGuests(" , ; "))
        // Se mandan al servidor dentro de una orden: nada que no pueda ser un nombre.
        assertEquals(emptyList<String>(), ServerRepository.parseGuests("/op, a\"b, ñandú, @a, x"))
    }

    @Test
    fun onlyVanillaServersMayUseTheTunnel() {
        assertEquals(listOf(OutsideAccess.DIRECT, OutsideAccess.HOME, OutsideAccess.TUNNEL), OutsideAccess.of(ServerKind.VANILLA))
        for (kind in listOf(ServerKind.DATAPACKS, ServerKind.MODS)) assertEquals(listOf(OutsideAccess.DIRECT, OutsideAccess.HOME), OutsideAccess.of(kind))
        val cfg = ServerConfig(id = "a", name = "A")
        assertEquals("uno sin configurar no se abre a nadie", OutsideAccess.HOME, cfg.outside)
        for (way in OutsideAccess.entries) assertEquals(way, cfg.withOutside(way).outside)
        assertTrue(EngineLog.noMoreNamesToday("Tunnel stopped: Too many new names from your network today; clear the name to use the generated one, or choose another one tomorrow."))
        assertFalse(EngineLog.noMoreNamesToday("Tunnel stopped: This name is reserved; choose another one."))
    }

    /** El servidor de nombres del servicio, de mentira: existen los que tienen dueño y del resto dice que no. */
    @Test
    fun theNameServerSaysWhoHasWhat() {
        val taken = setOf("lobo-azul")
        java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress()).use { server ->
            kotlin.concurrent.thread(isDaemon = true) {
                try {
                    while (true) {
                        val p = java.net.DatagramPacket(ByteArray(512), 512)
                        server.receive(p)
                        val q = p.data.copyOf(p.length)
                        val host = buildString { var i = 12; while (q[i] > 0) { append(String(q, i + 1, q[i].toInt())).append('.'); i += q[i] + 1 } }
                        val name = host.removeSuffix(".tunnel.soulshale.org.")
                        q[2] = 0x84.toByte()
                        q[3] = when (name) { in taken -> 0; "averiado" -> 2; else -> 3 }
                        q[7] = if (name in taken) 1 else 0
                        if (name != "mudo") server.send(java.net.DatagramPacket(q, q.size, p.socketAddress))
                    }
                } catch (_: java.io.IOException) {
                }
            }
            val directory = TunnelDirectory(listOf(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), server.localPort)))
            assertEquals(true, directory.hasOwner("lobo-azul"))
            assertEquals(false, directory.hasOwner("isla-roja"))
            assertNull("si falla no se puede decir que está libre", directory.hasOwner("averiado"))
            assertNull(directory.hasOwner("mudo"))
        }
    }

    /** Entrar directo: la dirección, si se llega y qué se dice cuando algo cambia. */
    @Test
    fun directAccessTellsTheTruth() {
        assertEquals("lobo-azul.88-12-34-56.sslip.io", DirectAccess.address("lobo-azul", "88.12.34.56", 25565))
        assertEquals("lobo-azul.88-12-34-56.sslip.io:25570", DirectAccess.address("lobo-azul", "88.12.34.56", 25570))
        assertEquals("lobo-azul", TunnelNames.clean("lobo-azul.88-12-34-56.sslip.io:25570"))
        var ip: String? = "88.12.34.56"
        var reach: Boolean? = false
        var asked = 0
        var home: HomeNetwork? = HomeNetwork("192.168.1.50", "192.168.1.1")
        var kept = 70_000L
        val world = object : OutsideWorld() {
            override val keptAnswerMs get() = kept
            override fun myIp() = ip
            override fun reaches(ip: String, port: Int) = reach.also { asked++ }
        }
        val seen = ArrayList<DirectState>()
        val direct = DirectAccess("lobo-azul", 25565, world, { home }) { seen.add(it) }
        fun step() = direct.step().let { seen.last() }

        step().let { assertEquals(false, it.reachable); assertTrue(it.note, it.note.contains("25565") && it.note.contains("192.168.1.50")) }
        reach = true
        step().let { assertEquals(true, it.reachable); assertEquals("lobo-azul.88-12-34-56.sslip.io", it.address) }
        // Si nada cambia, no se molesta al servicio que lo mira.
        val before = asked
        repeat(5) { step() }
        assertEquals(before, asked)
        // Recién pedido, un «sí» puede ser el de hace un minuto: se vuelve a preguntar hasta que la respuesta sea nueva.
        direct.checkNow()
        assertEquals(true, step().reachable)
        reach = false
        assertEquals(false, step().reachable)
        reach = true
        repeat(2) { step() }
        kept = 0L
        assertEquals(true, step().reachable)
        assertEquals(before + 5, asked)
        repeat(3) { step() }
        assertEquals("y después se le deja en paz", before + 5, asked)
        ip = "88.99.1.2"
        assertEquals("lobo-azul.88-99-1-2.sslip.io", step().address)
        assertEquals("al cambiar de IP se vuelve a mirar", before + 6, asked)
        // El router le da otra IP al móvil: la regla ya no lleva a él.
        home = HomeNetwork("192.168.1.77", "192.168.1.1")
        reach = false
        assertTrue(step().note.contains("192.168.1.77"))
        reach = null
        assertEquals("si falla quien lo mira, vale lo último que dijo", false, step().reachable)
        ip = "88.7.7.7"
        step().let { assertNull("de una IP nueva no se sabe nada", it.reachable); assertTrue(it.address.isNotEmpty()); assertEquals("88.7.7.7", it.ip) }
        home = HomeNetwork("192.168.1.77", "192.168.1.1", vpn = true)
        reach = false
        assertTrue(step().note.contains("VPN"))
        home = null
        assertTrue(step().let { it.address.isEmpty() && it.note.contains("datos móviles") })

        // Vigilando que esté cerrado se pregunta siempre: se espera a que alguien quite la regla del router.
        home = HomeNetwork("192.168.1.77", "192.168.1.1")
        reach = true
        kept = 70_000L
        val guard = DirectAccess("", 25565, world, { home }, guarding = true) { seen.add(it) }
        val from = asked
        val told = seen.size
        repeat(3) { guard.step() }
        assertEquals(from + 3, asked)
        // Recién cerrado, el «sí» es de antes de cerrar: nada de alarmas, tampoco si se pide mirar.
        guard.checkNow()
        guard.step()
        assertEquals(told, seen.size)
        kept = 0L
        repeat(2) { guard.step() }
        assertEquals("si al minuto se sigue llegando, se dice", listOf(true, true), seen.drop(told).map { it.reachable })
        // Se borra la regla y se pide mirar: hasta que caduque la respuesta de antes, se repite cada poco.
        kept = 70_000L
        guard.checkNow()
        assertEquals(20_000L, guard.step())
        assertEquals(20_000L, guard.step())
        kept = 0L
        assertTrue(guard.step() > 60_000L)
        reach = false
        guard.step()
        assertEquals(false, seen.last().reachable)
    }

    @Test
    fun versionRangesFollowFabricRules() {
        fun m(range: String, v: String = "26.4.1") = FabricVersions.matches(listOf(range), v)
        for (r in listOf("*", ">=26.4", ">=26.4 <26.5", "26.4.x", "26.x", "~26.4", "~26.4.1", "^26.1", "=26.4.1", "26.4.1", ">=26.4-", ">26.4", "<=26.4.1")) assertEquals(r, true, m(r))
        for (r in listOf("1.20.1", "1.20.x", "<26.4", ">=26.5", "~26.3", "^1.21", ">26.4.1", ">=26.4 <26.4.1", "26.3.x")) assertEquals(r, false, m(r))
        assertEquals("una de varias", true, FabricVersions.matches(listOf("1.20.1", "26.4.1"), "26.4.1"))
        assertNull("no se entiende: que decida Fabric", m("quien-sabe"))
        assertEquals(false, FabricVersions.matches(listOf(">=1.0.0"), "1.0.0-beta.2"))
        assertEquals(true, FabricVersions.matches(listOf(">=1.0.0-beta.2"), "1.0.0-beta.10"))
    }

    @Test
    fun modsAreRecognised() {
        val f = UserFiles.inspect(mod("bueno", ""","description":"Hace   cosas","depends":{"minecraft":">=26.4","java":">=25","fabric-api":"*"}"""), "bueno.jar", wantMods = true)
        assertEquals(UserFile.Kind.MOD, f.kind)
        assertNull(f.problem)
        assertEquals("Mod bueno", f.title)
        assertEquals("Hace cosas", f.description)
        assertEquals(setOf("fabric-api"), f.needs)

        assertTrue(UserFiles.inspect(mod("viejo", ""","depends":{"minecraft":"~1.20.1"}"""), "viejo.jar", true).problem!!.contains("1.20.1"))
        assertNotNull(UserFiles.inspect(mod("solo-cliente", ""","environment":"client","depends":{"modmenu":"*"}"""), "c.jar", true).run { assertTrue(needs.isEmpty()); notice })
        for ((entry, word) in listOf("META-INF/neoforge.mods.toml" to "NeoForge", "META-INF/mods.toml" to "Forge", "quilt.mod.json" to "Quilt", "plugin.yml" to "plugin")) {
            assertTrue(word, UserFiles.inspect(zip("x.jar", entry to "x", "a/B.class" to "x"), "x.jar", true).problem!!.contains(word))
        }
        fun raw(name: String, vararg start: Int) = UserFiles.inspect(File(tmp.root, name).apply { writeBytes(ByteArray(500) { start.getOrElse(it) { 0 }.toByte() }) }, name, true).problem
        assertEquals("un archivo a medias", "El archivo está dañado o a medio descargar.", raw("roto.jar", 0x50, 0x4b, 3, 4))
        assertEquals("una foto no está dañada", "No es un mod ni un datapack.", raw("IMG_1234.jpg", 0xff, 0xd8, 0xff, 0xe0))
        assertNotNull("vacío", UserFiles.inspect(File(tmp.root, "vacio.jar").apply { writeBytes(ByteArray(0)) }, "vacio.jar", true).problem)
        assertNotNull("fabric.mod.json que no es JSON", UserFiles.inspect(zip("mal.jar", "fabric.mod.json" to "no soy json"), "mal.jar", true).problem)
    }

    @Test
    fun missingDependenciesAreNamed() {
        val needy = UserFiles.inspect(mod("a", ""","depends":{"fabric-api":"*","fabric-networking-api-v1":"*","rareza":">=2"}"""), "a.jar", true)
        assertEquals(mapOf("Fabric API" to listOf("Mod a"), "rareza" to listOf("Mod a")), UserFiles.missing(listOf(needy)))
        assertEquals("fabric-language-kotlin no es una pieza suya", "Fabric Language Kotlin", UserFiles.displayName("fabric-language-kotlin"))
        // Fabric API trae sus partes dentro, y una de ellas otra más.
        val part = bytes("fabric.mod.json" to """{"id":"fabric-networking-api-v1"}""", "META-INF/jars/z.jar" to bytes("fabric.mod.json" to """{"id":"honda","provides":["rareza"]}"""))
        val api = UserFiles.inspect(mod("fabric-api", ""","provides":["fabric"]""", "META-INF/jars/y.jar" to part), "api.jar", true)
        assertTrue(UserFiles.missing(listOf(needy, api)).toString(), UserFiles.missing(listOf(needy, api)).isEmpty())
    }

    @Test
    fun datapacksAreRecognisedWhateverTheirShape() {
        val meta = """{"pack":{"description":{"text":"§aBosques"},"pack_format":107}}"""
        val plain = UserFiles.inspect(zip("p.zip", "pack.mcmeta" to meta, "data/x/f.json" to "{}"), "Bosques v2.zip", false)
        assertEquals(UserFile.Kind.DATAPACK, plain.kind)
        assertEquals("Bosques v2", plain.title)
        assertEquals("Bosques", plain.description)
        assertEquals(UserFile.Kind.DATAPACK, UserFiles.inspect(zip("g.zip", "repo-main/pack.mcmeta" to meta, "repo-main/data/x/f.json" to "{}"), "g.zip", false).kind)
        // Un datapack que también se reparte como mod: vale para lo que se esté montando.
        val both = zip("b.jar", "pack.mcmeta" to meta, "data/x/f.json" to "{}", "fabric.mod.json" to """{"id":"b","version":"1"}""")
        assertEquals(UserFile.Kind.DATAPACK, UserFiles.inspect(both, "b.jar", false).kind)
        assertEquals(UserFile.Kind.MOD, UserFiles.inspect(both, "b.jar", true).kind)
        assertTrue(UserFiles.inspect(zip("t.zip", "pack.mcmeta" to meta, "assets/x.png" to "x"), "t.zip", false).problem!!.contains("texturas"))
        assertTrue(UserFiles.inspect(zip("m.zip", "mundo/level.dat" to "x"), "m.zip", false).problem!!.contains("mundo"))
        assertNotNull(UserFiles.inspect(zip("w.zip", "pack.mcmeta" to meta, "data/watching/f.json" to "{}"), "w.zip", false).notice)
        assertNotNull(UserFiles.inspect(zip("n.zip", "leeme.txt" to "x"), "n.zip", false).problem)
    }

    @Test
    fun modpacksAreReadWithCare() {
        val sha = "a".repeat(128)
        fun file(path: String, server: String = "required", url: String = "https://cdn.modrinth.com/x.jar") =
            """{"path":"$path","hashes":{"sha512":"$sha"},"env":{"client":"required","server":"$server"},"downloads":["$url"],"fileSize":10}"""
        fun pack(deps: String, vararg files: String) = zip(
            "p.mrpack", "modrinth.index.json" to """{"formatVersion":1,"game":"minecraft","versionId":"1.2","name":"Paquete","files":[${files.joinToString(",")}],"dependencies":{$deps}}"""
        )
        val good = """"minecraft":"26.4.1","fabric-loader":"0.20.1""""
        ZipFile(pack(good, file("mods/a.jar"), file("mods/cliente.jar", "unsupported"), file("resourcepacks/t.zip"), file("../fuera.jar"), file("server.properties"))).use {
            val index = ModPack.read(it)
            assertNull(index.problem)
            assertEquals(listOf("mods/a.jar"), index.files.map { f -> f.path })
        }
        fun problem(f: File) = ZipFile(f).use { ModPack.read(it).problem }
        assertTrue(problem(pack(""""minecraft":"1.20.1","fabric-loader":"0.15.0"""", file("mods/a.jar")))!!.contains("1.20.1"))
        assertTrue(problem(pack(""""minecraft":"26.4.1","neoforge":"1"""", file("mods/a.jar")))!!.contains("NeoForge"))
        assertNotNull(problem(pack(good, file("mods/a.jar", url = "https://malo.example/x.jar"))))
        assertNotNull(problem(pack(good, file("mods/a.jar", url = "http://cdn.modrinth.com/x.jar"))))
        assertEquals(UserFile.Kind.MODPACK, UserFiles.inspect(pack(good, file("mods/a.jar")), "p.mrpack", true).kind)
        for (bad in listOf("a//b", "../x", "a/../../x", "world/level.dat", "tunnel.key", ".fabric/x", "C:/x", "OPS.json")) assertFalse(bad, ModPack.isOurBusiness(bad))
        assertTrue(ModPack.isOurBusiness("config/lithium.properties"))
    }

    /** Las líneas son de Fabric Loader 0.20.1, copiadas de arranques fallidos de verdad. */
    @Test
    fun fabricStartFailuresAreExplained() {
        val titles = mapOf("chunky" to "Chunky", "fallingtree" to "FallingTree", "pide" to "Mod Pide", "fabric-api" to "Fabric API", "viejo" to "Mod Viejo")
        fun why(vararg l: String, have: Map<String, String> = titles) = ModsLog.failure(l.toList(), have).orEmpty()
        val missing = why(
            "[02:08:24] [main/INFO]: Immediate reason: [HARD_DEP_NO_CANDIDATE chunky 1.5.123 {depends fabric-api @ [>=0.169.3]}, ROOT_FORCELOAD_SINGLE chunky 1.5.123]",
            "[02:08:24] [main/INFO]: Reason: [HARD_DEP chunky 1.5.123 {depends fabric-api @ [>=0.169.3]}, HARD_DEP fallingtree 25 {depends fabric-lifecycle-events-v1 @ [*]}, HARD_DEP fallingtree 25 {depends fabric-api @ [>=0.160]}]",
            "[02:08:24] [main/ERROR]: Incompatible mods found!",
            have = titles - "fabric-api"
        )
        assertEquals("Falta Fabric API: lo piden «Chunky» y «FallingTree».", missing)
        assertEquals("«a», «b», «c» y 2 más", ModsLog.listed(listOf("a", "b", "c", "d", "e")))
        assertEquals("«Mod Pide» necesita otra versión de «Fabric API» (>=9.0.0).", why("Reason: [HARD_DEP pide 1.0.0 {depends fabric-api @ [>=9.0.0]}]"))
        assertEquals("«uno» y «dos» no pueden ir juntos: quita uno.", why("[02:08:50] [main/INFO]: Reason: [NEG_HARD_DEP uno 1.0.0 {breaks dos @ [*]}]"))
        assertEquals("«Mod Viejo» es para otro Minecraft (~1.20.1) y este es 26.4.1.", why("Reason: [HARD_DEP viejo 1.0.0 {depends minecraft @ [~1.20.1]}]"))
        assertEquals("El puerto ya lo usa otra app o servidor. Cámbialo en Conexión.", why("**** FAILED TO BIND TO PORT!", "The exception was: java.net.BindException: Address already in use"))
        assertTrue("el de un mod no se cambia en Conexión", why("[voicechat] java.net.BindException: Address already in use").let { it.contains("ajustes de ese mod") && !it.contains("Conexión") })
        assertTrue(why("java.lang.RuntimeException: Could not execute entrypoint stage 'main' due to errors, provided by 'malo' at 'no.existe.Clase'!").contains("«malo»"))
        assertEquals("", why("[02:08:23] [main/INFO]: Loading Minecraft 26.4.1 with Fabric Loader 0.20.1"))
        assertEquals("Cargando 13 mods…", ModsLog.step("Loading 13 mods:")!!.second)
        assertNull(ModsLog.step("una línea cualquiera"))
    }

    /** Archivos que hacen daño a propósito, y otros que solo son raros. */
    @Test
    fun strangeFilesAreHandled() {
        // JSON con miles de niveles: agotaba la pila y cerraba la app, cada vez que se abría.
        val deep = """{"pack":{"description":""" + "[".repeat(300_000)
        assertNotNull(UserFiles.inspect(zip("hondo.jar", "fabric.mod.json" to deep), "hondo.jar", true).problem)
        assertEquals("", UserFiles.inspect(zip("hondo.zip", "pack.mcmeta" to deep, "data/x/f.json" to "{}"), "hondo.zip", false).description)

        // Un ZIP del Explorador de Windows: los nombres van en su codificación antigua, y como UTF-8 no se podían leer.
        val meta = """{"pack":{"description":"x","pack_format":107}}"""
        fun fromWindows(name: String, vararg entries: Pair<String, String>) = File(tmp.root, name).also { f ->
            ZipOutputStream(f.outputStream(), java.nio.charset.Charset.forName("IBM850")).use { z ->
                for ((n, body) in entries) { z.putNextEntry(ZipEntry(n)); z.write(body.toByteArray()); z.closeEntry() }
            }
        }
        val mods = fromWindows("mods.zip", "Mods año nuevo/uno.jar" to "x")
        assertEquals(UserFile.Kind.MODS_ZIP, UserFiles.inspect(mods, "mods.zip", true).kind)
        val pack = UserFiles.inspect(fromWindows("pack.zip", "Montaña/pack.mcmeta" to meta, "Montaña/data/x/f.json" to "{}"), "pack.zip", false)
        assertEquals(UserFile.Kind.DATAPACK, pack.kind)
        assertTrue("va dentro de una carpeta", pack.nested)
        val out = tmp.newFolder("sale")
        assertEquals(1, fromWindows("mundo.zip", "Montaña/level.dat" to "x").inputStream().use { ServerRepository.extractZipSafely(it, out) })

        // Algo pequeño que lleva dentro algo enorme: se deja de mirar.
        val zeros = bytes("x" to ByteArray(3_000_000), "y" to "fin")
        fun read(budget: Long) = ForeignZipStream(zeros.inputStream(), longArrayOf(budget)).use { z -> generateSequence { z.nextEntry }.count() }
        assertEquals(2, read(4_000_000))
        assertThrows(java.io.IOException::class.java) { read(1_000_000) }
    }

    @Test
    fun packsStopBeforeFillingThePhone() {
        val file = """{"path":"mods/a.jar","hashes":{"sha512":"${"a".repeat(128)}"},"downloads":["https://cdn.modrinth.com/x.jar"],"fileSize":300000000}"""
        val pack = zip("g.mrpack", "modrinth.index.json" to """{"name":"P","versionId":"1","files":[$file],"dependencies":{"minecraft":"26.4.1","fabric-loader":"0.20.1"}}""")
        val target = tmp.newFolder("destino")
        fun why(copier: Copier) = assertThrows(java.io.IOException::class.java) { ModPack.install(pack, target, copier) { _, _ -> } }.message!!
        val message = why(Copier({ 400L * 1024 * 1024 }))
        assertTrue(message, message.contains("hacen falta 486 MB") && message.contains("quedan 400 MB"))
        assertEquals("ni siquiera empieza", 0, target.list()!!.size)
        assertEquals("Cancelado.", assertThrows(java.io.IOException::class.java) { Copier({ Long.MAX_VALUE }, { true }).copy("x".byteInputStream(), ByteArrayOutputStream()) }.message)
        var free = 10L * 1024 * 1024 * 1024
        val filling = Copier({ free.also { free -= 4L * 1024 * 1024 * 1024 } })
        assertEquals(Copier.NO_ROOM, assertThrows(java.io.IOException::class.java) { filling.copy(object : java.io.InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len // no se acaba nunca
        }, object : java.io.OutputStream() { override fun write(b: Int) {} ; override fun write(b: ByteArray, off: Int, len: Int) {} }) }.message)
    }

    @Test
    fun addressAndNameGoBothWays() {
        assertEquals("silent-sunny-hill-7138", TunnelNames.ofAddress("silent-sunny-hill-7138.tunnel.soulshale.org"))
        for (bad in listOf("", "lobo-azul", "malo.example.com", ".tunnel.soulshale.org", "a.b.tunnel.soulshale.org")) assertNull(bad, TunnelNames.ofAddress(bad))
    }

    @Test
    fun invitationSaysWhatFriendsNeed() {
        val base = dev.jowy05.jscraft.model.ServerConfig(id = "a", name = "A", tunnelEnabled = true, tunnelName = "lobo-azul")
        fun invite(cfg: dev.jowy05.jscraft.model.ServerConfig, address: String, mods: List<String> = emptyList()) = ServerRepository.formatServerInvite(cfg, address, "1.2.3.4", 0, false, emptyList(), mods)
        assertTrue(invite(base, "lobo-azul.tunnel.soulshale.org").let { it.contains("lobo-azul.tunnel.soulshale.org") && it.contains("0 mods") })
        assertTrue(invite(base.copy(kind = dev.jowy05.jscraft.model.ServerKind.MODS), "x.y", listOf("Lithium")).let { it.contains("con Fabric") && it.contains("Lithium") && !it.contains("0 mods") })
        assertTrue("sin saberla, no se da la de casa", invite(base, "").let { it.contains("cuando lo encienda") && !it.contains("1.2.3.4") })
        assertTrue(invite(base.withOutside(OutsideAccess.HOME), "192.168.1.5:25565").contains("solo en mi Wi-Fi"))
    }

    /** La dirección que se da a los amigos, en cada caso. Nunca la de casa a quien está fuera ni la que tiene otro. */
    @Test
    fun friendsGetAnAddressThatWorks() {
        val cfg = ServerConfig(id = "a", name = "A", directName = "lobo-azul", tunnelName = "cueva-roja")
        val off = ServerRuntimeState(serverId = "a")
        fun give(way: OutsideAccess, state: ServerRuntimeState = off, lastIp: String = "", keyName: String = "") = FriendAddress.of(cfg.withOutside(way), state, "192.168.1.5", { lastIp }, { keyName })

        assertEquals("192.168.1.5:25565", give(OutsideAccess.HOME).text)
        assertEquals("aún no se ha llegado nunca", "", give(OutsideAccess.DIRECT).text)
        assertEquals("lobo-azul.88-1-2-3.sslip.io", give(OutsideAccess.DIRECT, lastIp = "88.1.2.3").text)
        val closed = off.copy(direct = DirectState("lobo-azul.88-9-9-9.sslip.io", false, "Abre el puerto", "88.9.9.9"))
        give(OutsideAccess.DIRECT, closed, lastIp = "88.1.2.3").let { assertEquals("lobo-azul.88-9-9-9.sslip.io", it.text); assertEquals("Abre el puerto", it.note) }
        assertEquals("", give(OutsideAccess.DIRECT, off.copy(direct = DirectState("lobo-azul.88-9-9-9.sslip.io", true, "Se llega", "88.9.9.9"))).note)

        assertEquals("cueva-roja.tunnel.soulshale.org", give(OutsideAccess.TUNNEL, keyName = "cueva-roja").text)
        assertEquals("todavía no es suya", "", give(OutsideAccess.TUNNEL, keyName = "otra-de-antes").text)
        assertEquals("", give(OutsideAccess.TUNNEL, off.copy(tunnelProblem = "Es de otro"), keyName = "cueva-roja").text)
        assertEquals("nube-gris.tunnel.soulshale.org", give(OutsideAccess.TUNNEL, off.copy(tunnelAddress = "nube-gris.tunnel.soulshale.org"), keyName = "cueva-roja").text)
    }

    @Test
    fun onlyTheHomeNetworkReachesTheWebPanel() {
        for (home in listOf("192.168.1.7", "10.0.0.2", "172.20.1.1", "127.0.0.1", "169.254.3.3")) assertTrue(home, LocalWebPanelServer.isFromHome(java.net.InetAddress.getByName(home)))
        for (away in listOf("88.12.34.56", "100.70.1.1", "172.32.0.1", "2001:db8::1")) assertFalse(away, LocalWebPanelServer.isFromHome(java.net.InetAddress.getByName(away)))
        for (ok in listOf("192.168.1.7:8080", "127.0.0.1", "localhost:8080", null)) assertTrue("$ok", LocalWebPanelServer.isIpHost(ok))
        for (bad in listOf("mala.example.com", "192.168.1.7.nip.io:8080", "")) assertFalse(bad, LocalWebPanelServer.isIpHost(bad))
        for (ip in listOf("88.12.34.56", "100.128.0.1", "172.15.0.1")) assertTrue(ip, OutsideWorld.isPublic(ip))
        for (ip in listOf("192.168.1.1", "10.1.1.1", "100.64.0.1", "127.0.0.1", "300.1.1.1", "hola", "0.0.0.0")) assertFalse(ip, OutsideWorld.isPublic(ip))
        for (ip in listOf("88.12.34.56", "::ffff:88.12.34.56", "2001:db8::1", "2a02:9130:1::5")) assertTrue(ip, OutsideWorld.isOutside(ip))
        for (ip in listOf("192.168.1.37", "::ffff:192.168.1.37", "100.100.1.2", "127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "fd12::1", "fe80::1", "hola")) assertFalse(ip, OutsideWorld.isOutside(ip))
    }

    @Test
    fun namesInsideCommandsMeanOnePlayer() {
        assertEquals("JugaDor05", ServerManager.target("JugaDor05"))
        assertEquals(".Ana", ServerManager.target(".Ana"))
        assertEquals("@a[limit=1,name=\"Luis~\"]", ServerManager.target("Luis~"))
        // Para quitarle el veto no puede estar dentro: ahí va el nombre tal cual.
        assertEquals("Luis~", ServerManager.profile("Luis~"))
        assertEquals("@a[limit=1,name=\"@a\"]", ServerManager.profile("@a"))
        assertEquals("@a[limit=1,name=\"@a\"]", ServerManager.target("@a"))
        assertEquals("@a[limit=1,name=\"a\\\"b\\\\\"]", ServerManager.target("a\"b\\"))
        for (bad in listOf("casa-1-2-3-4", "88-12-34-56", "1-2-3-4-casa")) assertTrue(bad, TunnelNames.hidesAnIp(bad))
        for (ok in listOf("lobo-azul", "casa-12", "a-1-2-3", "casa1-2-3-4")) assertFalse(ok, TunnelNames.hidesAnIp(ok))
        assertEquals(listOf("José", "@a"), ServerRepository.badGuests("Jowy05, José, .Ana @a"))
        assertEquals(listOf("Jowy05", ".Ana"), ServerRepository.parseGuests("Jowy05, José, .Ana @a"))
    }

    @Test
    fun fileNamesAreSafe() {
        assertEquals("fabric-api-0.170.1+26.4.1.jar", ServerRepository.safeFileName("fabric-api-0.170.1+26.4.1.jar"))
        assertEquals("_etc_pas.jar", ServerRepository.safeFileName("../../ñetc pas.JAR"))
        assertEquals("archivo", ServerRepository.safeFileName("..."))
        assertTrue(ServerRepository.safeFileName("x".repeat(300) + ".jar").let { it.length <= 90 && it.endsWith(".jar") })
    }
}
