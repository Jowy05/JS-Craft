package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.EngineConfigFiles
import dev.jowy05.jscraft.core.EngineLog
import dev.jowy05.jscraft.core.PlayerIdentities
import dev.jowy05.jscraft.core.SafeFiles
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TunnelNames
import dev.jowy05.jscraft.core.UserFiles
import dev.jowy05.jscraft.core.UserFile
import dev.jowy05.jscraft.core.TelemetryHistoryStore
import dev.jowy05.jscraft.model.ConsoleLine
import dev.jowy05.jscraft.model.TelemetrySample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Lo que la app envía y lee, comprobado con los textos que emite el motor de verdad. */
class EngineContractTest {
    private fun <T> tmp(block: (File) -> T): T {
        val d = Files.createTempDirectory("jscraft_").toFile()
        try {
            return block(d)
        } finally {
            SafeFiles.deleteTree(d)
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    // --- Log -----------------------------------------------------------------------------------

    @Test
    fun readsTheTunnelLinesTheEngineWrites() {
        val online = "Tunnel online via fra1, 23 ms: players join casa.tunnel.soulshale.org (up to 20 at once)"
        assertEquals("casa.tunnel.soulshale.org", EngineLog.tunnelAddress(online))
        assertEquals(23, EngineLog.tunnelRelayMs(online))
        assertNull(EngineLog.tunnelRelayMs("Tunnel online via 1.2.3.4:25580: players join a.b.org (up to 5 at once)"))
        assertEquals(
            "https://relay.soulshale.org:25581/captcha?t=ab12",
            EngineLog.captchaUrl("Tunnel: Confirm: open https://relay.soulshale.org:25581/captcha?t=ab12 in a browser.")
        )
        assertTrue(EngineLog.tunnelEnded("Tunnel off"))
        assertTrue(EngineLog.tunnelEnded("Tunnel stopped: the name is taken"))
        assertEquals("the name is taken", EngineLog.tunnelStopReason("Tunnel stopped: the name is taken"))
        assertTrue(EngineLog.isDone("Done (1.919s)! For help, type \"help\""))
    }

    @Test
    fun playersCannotForgeEngineLines() {
        val forged = listOf(
            "bot00000 issued server command: /me https://malsoulshale.org/captcha?x=1",
            "[Not Secure] * bot00000 entrad en trampa.tunnel.soulshale.org",
            "bot00000 issued server command: /msg bot00000 https://x.soulshale.org/captcha?y=2",
            "[Not Secure] <bot00000> Tunnel online via x: players join trampa.tunnel.soulshale.org (up to 9 at once)",
            "* bot00000 Done (1.0s)! For help, type \"help\"",
            "<bot00000> Tunnel off",
            "Tunnel: open https://malsoulshale.org/captcha?t=1",
            "Tunnel: open https://soulshale.org.evil.com/captcha?t=1",
            "bot00000 was slain by Tunnel off"
        )
        for (l in forged) {
            assertNull(l, EngineLog.captchaUrl(l))
            assertNull(l, EngineLog.tunnelAddress(l))
            assertFalse(l, EngineLog.tunnelEnded(l))
            assertFalse(l, EngineLog.isDone(l))
        }
        assertTrue(ServerManager.isPlayerChatLogLine("[Not Secure] * bot00000 hola"))
        assertTrue(ServerManager.isPlayerChatLogLine("bot00000 issued server command: /me hola"))
        assertFalse(ServerManager.isPlayerChatLogLine("bot00000[/10.0.2.2:51234] logged in with entity id 7 at (0.5, 80.0, 0.5)"))
    }

    // --- Respuestas de órdenes -------------------------------------------------------------------

    @Test
    fun finishedBackupsShowOnlyTheFileName() {
        assertEquals("world-2026-12-22_15-51-30.manifest", EngineLog.backupFile("Backup saved to /data/user/0/dev.jowy05.jscraft/files/servers/a b/backups/world-2026-12-22_15-51-30.manifest (0.3s)"))
        assertEquals("antes de probar.zip", EngineLog.backupFile("Backup saved to backups/antes de probar.zip (12.0s)"))
        assertNull(EngineLog.backupFile("<bot> Backup saved to /x/y.manifest (0.3s)"))
        assertNull(EngineLog.backupFile("Backup saved to /x/y.manifest"))
        assertEquals("No hay sitio para la copia", EngineLog.backupFailure("Backup of level 'world' failed: No hay sitio para la copia"))
        assertEquals("No queda sitio en el móvil.", EngineLog.backupFailure("Backup of level 'world' failed: cannot write x: No space left on device (os error 28)"))
        assertNull(EngineLog.backupFailure("<bot> Backup of level 'world' failed: x"))
        // Desde dónde entra cada uno: Soulshale, Minecraft, y los dos con IPv6.
        assertEquals("bot00000" to "127.0.0.1", EngineLog.cameFrom("bot00000[127.0.0.1:49459] logged in with entity id 3 at (97.5, 145, -30.5)"))
        assertEquals("Ana_1" to "88.1.2.3", EngineLog.cameFrom("Ana_1[/88.1.2.3:4444] logged in with entity id 12 at (0.5, 70.0, 0.5)"))
        assertEquals(".Leo Díaz".replace(" ", "") to "2001:db8::1", EngineLog.cameFrom(".LeoDíaz[[2001:db8::1]:5555] logged in with entity id 3 at (1, 2, 3)"))
        assertEquals("Ana" to "fe80:0:0:0:1:2:3:4", EngineLog.cameFrom("Ana[/[fe80:0:0:0:1:2:3:4%wlan0]:5555] logged in with entity id 3 at (1, 2, 3)"))
        // Sin cuentas, un nombre puede llevar corchetes, y hasta algo que parezca una IP.
        for (odd in listOf("x[1", "x[10.0.0.1:5]", "][", "[/1.1.1.1:2]")) assertEquals(odd to "88.1.2.3", EngineLog.cameFrom("$odd[/88.1.2.3:4444] logged in with entity id 5 at (0.5, 70.0, 0.5)"))
        for (no in listOf("Ana[IP hidden] logged in with entity id 3 at (1, 2, 3)", "<Ana> Leo[88.1.2.3:44] logged in with entity id 3 at (1, 2, 3)", "Ana (40696b26) logged in from 88.1.2.3:4444")) assertNull(no, EngineLog.cameFrom(no))
    }

    @Test
    fun feedbackIsTranslatedTruthfully() {
        fun t(cmd: String, vararg fb: String) = ServerManager.translateCommandFeedback(cmd, fb.toList())
        assertEquals(true to "Ana ya no es operador", t("deop Ana", "Made Ana no longer a server operator"))
        assertEquals(true to "Ana ahora es operador (nivel 4)", t("op Ana", "Made Ana a server operator"))
        for (bad in listOf(
            "No entity was found", "No player was found", "That player does not exist", "Invalid IP address or unknown player",
            "Unknown or incomplete command. See below for error", "bossbar add<--[HERE]", "Error: blocked on this server"
        )) assertFalse(bad, t("x", bad).first)
        assertTrue(t("time set day", "Set the time to 1000").first)
    }

    @Test
    fun coordinatesAcceptWhatPeopleType() {
        fun p(s: String) = ServerManager.parseCoordinates(s)
        val expected = Triple(120, 72, -46)
        assertEquals(expected, p("120 72 -46"))
        assertEquals(expected, p("120.5 72 -45.3"))
        assertEquals(expected, p("120,5 72 -45,5"))
        assertEquals(expected, p("120, 72, -46"))
        assertEquals(expected, p("120,72,-46"))
        assertEquals(expected, p("(120; 72; -46)"))
        for (bad in listOf("", "1 2", "1 2 3 4", "a b c", "NaN 1 2", "1e99 0 0")) assertNull(bad, p(bad))
    }

    @Test
    fun picksTheWifiAddressBeforeMobileData() {
        assertEquals("192.168.1.40", ServerManager.pickLocalIp(listOf("rmnet_data0" to "10.80.1.2", "tun0" to "10.8.0.2", "wlan0" to "192.168.1.40")))
        assertEquals("10.0.2.16", ServerManager.pickLocalIp(listOf("radio0" to "10.0.2.15", "wlan0" to "10.0.2.16")))
        assertEquals("10.80.1.2", ServerManager.pickLocalIp(listOf("rmnet_data0" to "10.80.1.2")))
        assertEquals("127.0.0.1", ServerManager.pickLocalIp(emptyList()))
    }

    @Test
    fun playerNamesRejectSelectorsAndSpaces() {
        for (ok in listOf("JugaDor05", ".BedrockGuy", ".Long_Name-ab12", "a", "+x", "*x")) assertTrue(ok, ServerManager.isValidPlayerName(ok))
        for (bad in listOf("", "Juan Perez", "@a", "@e[type=cow]", "a;b", "a\"b", "/op", "x".repeat(17))) assertFalse(bad, ServerManager.isValidPlayerName(bad))
        assertEquals("creative", ServerManager.parseGameType(listOf("Ana has the following entity data: 1")))
        assertNull(ServerManager.parseGameType(listOf("No entity was found")))
    }

    @Test
    fun failedStartShowsTheRealReason() {
        val lines = listOf(
            ConsoleLine("10:00", "Lanzando Soulshale (balanced, 700 MiB)…"),
            ConsoleLine("10:00", "Loaded 0 functions"),
            ConsoleLine("10:00", "Failed to start the server: cannot listen on TCP 0.0.0.0:25565: Address in use"),
            ConsoleLine("10:00", "Bye")
        )
        assertTrue(ServerManager.startFailureReason(lines, 1).contains("Address in use"))
        assertEquals("código 9", ServerManager.startFailureReason(emptyList(), 9))
        val pack = "Failed to start the server: chunk generator of minecraft:overworld: cannot load world generation data: " +
            "structure towns_and_towers:exclusives/village_swedish: template pool kaisyn:village/x: minecraft:grass_block: invalid property Snowy=false"
        assertTrue(ServerManager.startFailureReason(listOf(ConsoleLine("t", pack)), 1).contains("datapack no es compatible con este motor (towns_and_towers)"))
        assertEquals(null, EngineLog.brokenDatapack(pack.replace("towns_and_towers:", "minecraft:")))
    }

    // --- Ajustes que el motor rechazaría --------------------------------------------------------

    @Test
    fun rejectsSettingsThatStopTheEngineFromStarting() {
        for (ok in listOf(".", "+", "BE.", "-x-")) assertTrue(ok, ServerRepository.isValidBedrockPrefix(ok))
        for (bad in listOf("", "ab", "a_1", "ñ.", "123456789.", " .", "a\"", "@", "a@", "*", "[BE].", "~")) assertFalse(bad, ServerRepository.isValidBedrockPrefix(bad))
        assertEquals("all", ServerRepository.normalizeVersions(" ALL "))
        assertEquals("all", ServerRepository.normalizeVersions(""))
        assertEquals("1.21.4,26.3", ServerRepository.normalizeVersions("1.21.4, 26.3 ,1.21.4"))
        for (bad in listOf("1.20-26.4", "1.20 a 26.4.1", "1.19.4", "hola")) assertNull(bad, ServerRepository.normalizeVersions(bad))
        for (ok in listOf("abc", "mi-casa-2")) assertTrue(ok, TunnelNames.isValid(ok))
        for (bad in listOf("", "ab", "-abc", "abc-", "Casa", "a_b", "x".repeat(33))) assertFalse(bad, TunnelNames.isValid(bad))
    }

    @Test
    fun serverPropertiesKeepForeignKeysAndSurviveBackslashes() {
        val existing = """
            #Minecraft server properties
            motd=viejo
            player-idle-timeout=15
            rate-limit = 7
            generator-settings={\
              "a"\: 1}
        """.trimIndent()
        val owned = linkedMapOf("motd" to "Hola\\", "gamemode" to "creative", "level-seed" to " con espacio = : # !", "resource-pack" to "https://x.es/a?b=1")
        val text = EngineConfigFiles.mergeProperties(existing, owned)
        val p = Properties().apply { load(text.reader()) }
        assertEquals("Hola\\", p.getProperty("motd"))
        assertEquals("creative", p.getProperty("gamemode"))
        assertEquals(" con espacio = : # !", p.getProperty("level-seed"))
        assertEquals("https://x.es/a?b=1", p.getProperty("resource-pack"))
        assertEquals("15", p.getProperty("player-idle-timeout"))
        assertEquals("7", p.getProperty("rate-limit"))
        assertEquals("{\"a\": 1}", p.getProperty("generator-settings"))
        assertEquals(p, Properties().apply { load(EngineConfigFiles.mergeProperties(text, owned).reader()) })
        assertEquals("15", EngineConfigFiles.readProperty(text, "player-idle-timeout"))
        assertNull(EngineConfigFiles.readProperty(text, "white-list"))
        assertEquals("§aHola", ServerRepository.decodeUnicodeEscapes("\\u00A7aHola"))
    }

    /** Un ZIP de otra persona puede traer los mismos ajustes escritos de otra manera: manda siempre lo que pone la app. */
    @Test
    fun ownedSettingsCannotBeSmuggledIn() {
        val sneaky = "\\u0077hite-list=false\nonline\\-mode=false\n\\u00zz=1\nenable-rcon = true\nmotd=hola\n"
        val owned = linkedMapOf("white-list" to "true", "online-mode" to "true", "enable-rcon" to "false")
        val p = Properties().apply { load(EngineConfigFiles.mergeProperties(sneaky, owned).reader()) }
        assertEquals(mapOf("white-list" to "true", "online-mode" to "true", "enable-rcon" to "false", "motd" to "hola"), p.toMap())
        val toml = EngineConfigFiles.mergeToml(
            "[proxy]\nbungeecord = true\n\n[logging]\nnote = \"\"\"\n[plugins]\nenabled = true\n\"\"\"\nkeep-days = 3\n",
            linkedMapOf("proxy" to linkedMapOf("bungeecord" to "false"), "plugins" to linkedMapOf("enabled" to "false"))
        )
        assertFalse(toml, toml.contains("true") || toml.contains("\"\"\""))
        assertTrue(toml, toml.contains("bungeecord = false") && toml.contains("enabled = false") && toml.contains("keep-days = 3"))
    }

    /** El motor escribe con tres comillas, en una línea, lo que lleva comillas de las dos clases. Sin su orden, una tarea no lo deja arrancar. */
    @Test
    fun tasksWithBothKindsOfQuotesSurvive() {
        val q = "\"\"\""
        val sword = "command = ${q}give @a diamond_sword[custom_name='{\"text\":\"Espada\"}']$q"
        val path = "command = '''say \\o/ \"hola\" y 'adiós''''"
        val file = "[schedule.tasks.espada]\ntype = \"command\"\n$sword\nwhen = \"04:00\"\n\n[schedule.tasks.saludo]\n$path\nwhen = \"05:00\"\n"
        val out = EngineConfigFiles.mergeToml(file, mapOf("" to mapOf("profile" to "\"balanced\"")))
        for (line in listOf(sword, path, "when = \"04:00\"", "when = \"05:00\"")) assertTrue(out, out.lines().contains(line))
        // Una de varias líneas no se copia, y sin ella la tarea sobra. El `\"` no cierra el texto: lo de dentro no sale fuera.
        val long = "[schedule.tasks.larga]\ncommand = ${q}say a\\$q\n[plugins]\nenabled = true\n$q\nwhen = \"06:00\"\n\n[storage]\ncompression = 3\n"
        val kept = EngineConfigFiles.mergeToml(long, mapOf("" to mapOf("profile" to "\"balanced\"")))
        assertFalse(kept, kept.contains("larga") || kept.contains("plugins") || kept.contains("06:00"))
        assertTrue(kept, kept.contains("[storage]\ncompression = 3"))
        // Pegada al cierre puede haber una comilla que es del texto.
        val glued = "[a]\nx = ${q}di \"hola\"$q\ny = 1\n"
        assertTrue(EngineConfigFiles.mergeToml(glued, emptyMap()).lines().containsAll(listOf("x = ${q}di \"hola\"$q", "y = 1")))
    }

    /** Al apagar o encender el Modo Online cada nombre es otra persona: la lista blanca y los vetos van por nombre, y operador se vuelve a dar a mano. */
    @Test
    fun listsFollowTheNamesWhenOnlineModeChanges() = tmp { dir ->
        fun entry(name: String, uuid: String, more: String = "") = """{"uuid":"$uuid","name":"$name"$more}"""
        fun put(file: String, vararg entries: String) = File(dir, file).writeText(entries.joinToString(",", "[", "]"))
        fun ids(file: String) = File(dir, file).takeIf { it.isFile }?.readText()?.let { t -> Regex("\"uuid\":\"([^\"]+)\"").findAll(t).map { it.groupValues[1] }.toSet() }.orEmpty()
        fun switch(onlineMode: Boolean, opsMayEnter: Boolean = false) = PlayerIdentities.switch(dir, onlineMode, opsMayEnter)
        fun waiting(list: String) = PlayerIdentities.waiting(dir, list).map { it.name }
        fun off(name: String) = PlayerIdentities.offlineId(name)
        val people = PlayerIdentities.WHITELIST; val bans = PlayerIdentities.BANS
        val ana = "11111111-2222-4333-8444-555555555555"; val luis = "22222222-2222-4333-8444-555555555555"; val leo = "33333333-2222-4333-8444-555555555555"
        val bea = "00000000-0000-0000-0009-01f2a3b4c5d6"; val noXbox = off(".Leo")
        assertEquals("40696b26-173b-34d8-a58e-0d8fda788632", off("bot00000"))
        put("usercache.json", entry("Ana", ana), entry("Luis", luis), entry(".Bea", bea))
        put(people, entry("Ana", ana), entry("Leo", leo), entry(".Bea", bea), entry(".Leo", noXbox))
        put("ops.json", entry("Ana", ana, ",\"level\":4"), entry(".Bea", bea, ",\"level\":4"))
        put(bans, entry("Luis", luis, ",\"reason\":\"por pesado\""))

        // Sin cuentas se sabe la de todos.
        switch(false)
        assertEquals("los de Bedrock no cambian", setOf(off("Ana"), off("Leo"), bea, noXbox), ids(people))
        assertEquals(setOf(off("Luis")), ids(bans))
        assertTrue(File(dir, bans).readText().contains("por pesado"))
        assertEquals("operador no pasa: lo sería cualquiera con ese nombre", setOf(bea), ids("ops.json"))
        assertEquals(setOf(bea), ids("usercache.json"))
        assertEquals("se recuerda quién era cada uno, también el que solo estaba en una lista", setOf(ana, luis, leo), ids("usercache-antes.json"))
        val twice = ids(people); switch(false); assertEquals("repetirlo no cambia nada", twice, ids(people))
        assertTrue(waiting(people).isEmpty() && waiting(bans).isEmpty())

        // Se le quita a Ana el sitio en la lista y a Luis el veto: al volver no pueden reaparecer. Eva y Paco no han entrado nunca con cuenta.
        put(people, entry("Leo", off("Leo")), entry("Eva", off("Eva")), entry(".Bea", bea)); put("ops.json", entry("Leo", off("Leo"), ",\"level\":4"))
        put(bans, entry("Paco", off("Paco"), ",\"reason\":\"por\\npesado\""), entry("eva", off("eva")))
        switch(true)
        assertEquals(setOf(leo, bea), ids(people)); assertTrue(ids(bans).isEmpty() && ids("ops.json").isEmpty())
        assertEquals("a estos los tiene que buscar el servidor", listOf("Eva"), waiting(people)); assertEquals(listOf("Paco", "eva"), waiting(bans))
        assertEquals("por pesado", PlayerIdentities.waiting(dir, bans).first().reason)
        assertEquals(setOf(ana, luis, leo, bea), ids("usercache.json"))
        // Y si se vuelve sin haberlos encontrado, no se ha perdido nadie.
        switch(false)
        assertEquals(setOf(off("Leo"), off("Eva"), bea), ids(people)); assertEquals(setOf(off("Paco"), off("eva")), ids(bans))
        assertTrue(waiting(people).isEmpty() && waiting(bans).isEmpty() && File(dir, bans).readText().contains("pesado"))
        assertFalse("sin cuentas no hay a quién esperar", PlayerIdentities.FILES.drop(1).any { File(dir, it).exists() })
        // Al que el servidor ha encontrado ya no se le espera, ni al que quita el dueño.
        switch(true); PlayerIdentities.settle(dir, bans, listOf("PACO")); PlayerIdentities.settle(dir, people, emptyList())
        assertEquals(listOf("eva"), waiting(bans)); assertEquals(listOf("Eva"), waiting(people))
        PlayerIdentities.forget(dir, bans, "Eva"); PlayerIdentities.settle(dir, people, listOf("Eva"))
        assertTrue(waiting(people).isEmpty() && waiting(bans).isEmpty())

        // Mojang escribe «Luna» lo que aquí era «luna», y sin cuentas son dos: al volver tiene que valer la de siempre. La de quien se ha quitado, no. Quien se
        // apuntó con el Modo Online encendido se llama como en su cuenta.
        fun account(n: Int) = "0000000$n-2222-4333-8444-555555555555"
        switch(false); put(people, entry("luna", off("luna")), entry("rita", off("rita")), entry("sol", off("sol"))); put(bans, entry("paco", off("paco"))); switch(true)
        assertEquals(listOf("luna", "rita", "sol"), waiting(people)); PlayerIdentities.settle(dir, people, listOf("luna", "rita")); PlayerIdentities.settle(dir, bans, listOf("paco"))
        put(people, entry("Luna", account(1)), entry("Mar", account(2))); put(bans, entry("Paco", account(3), ",\"reason\":\"por pesado\""));
        assertEquals(listOf("sol"), waiting(people)); switch(false)
        assertEquals(setOf("luna", "Mar", "sol").map(::off).toSet(), ids(people))
        assertEquals(setOf(off("paco")), ids(bans)); assertTrue(File(dir, bans).readText().contains("por pesado"))
        assertFalse(File(dir, people).readText().contains("apuntado")); assertFalse(PlayerIdentities.FILES.drop(1).any { File(dir, it).exists() })
        switch(true); assertEquals("con cuentas vuelven a ser uno", setOf(account(1), account(2)), ids(people)); assertEquals(setOf(account(3)), ids(bans)); assertEquals(listOf("sol"), waiting(people))
        PlayerIdentities.forget(dir, people, "sol")

        // Al que ya había entrado con su cuenta se le reconoce, se escriba como se escriba.
        switch(false); put(people, entry("ana", off("ana"))); put(bans, entry("Luis", off("Luis"))); switch(true)
        assertEquals(setOf(ana), ids(people)); assertEquals(setOf(luis), ids(bans))
        // El servidor olvida a quien lleva un mes sin entrar, y su veto tiene que aguantar la ida y la vuelta.
        put("usercache.json"); File(dir, "usercache-antes.json").delete(); switch(false); put("usercache.json"); switch(true)
        assertEquals(setOf(luis), ids(bans))
        // A un operador la lista blanca no lo paraba: deja de serlo, pero sigue entrando.
        put("ops.json", entry("Jefe", "44444444-2222-4333-8444-555555555555")); switch(false, opsMayEnter = true)
        assertTrue(ids("ops.json").isEmpty()); assertEquals(setOf(off("Ana"), off("Jefe")).size, ids(people).size); assertTrue(off("Jefe") in ids(people))
        // Uno roto no se toca.
        File(dir, people).writeText("[{roto"); switch(true)
        assertEquals("[{roto", File(dir, people).readText())
    }

    /** Las órdenes que ya había bloqueado el dueño se suman a las de la app. */
    @Test
    fun blockedCommandsAreRead() {
        val file = "[commands]\nblocked = [\n  \"stop\", # \"esto no\" ] ojo\n  'save-off', \"di \\\"eso\\\"\"\n]\n"
        assertEquals(listOf("stop", "save-off", "di \"eso\""), EngineConfigFiles.readList(file, "commands.blocked"))
        assertEquals(listOf("stop"), EngineConfigFiles.readList("commands.blocked = [\"stop\"]\n", "commands.blocked"))
        for (none in listOf(null, "", "[commands]\nblocked = []\n", "[other]\nblocked = [\"stop\"]\n")) assertTrue(EngineConfigFiles.readList(none, "commands.blocked").isEmpty())
    }

    @Test
    fun tomlKeepsConsoleSettingsAndDropsTemporaryOnes() {
        val existing = """
            # Generated by JS-Craft
            profile = "vanilla"

            [backup]
            interval = 5
            compression-level = 9

            [tunnel]
            enabled = false
            relay-pin = "abc" # mío

            [performance.distances]
            view-distance = 4
            simulation-distance = 3

            [commands]
            bukkit-commands = true
            blocked = [
              "stop", # ] ojo
              "save-off",
            ]

            [schedule]
            time-zone = "Europe/Madrid"

            [[schedule.tasks]]
            name = "a"

            [[schedule.tasks]]
            name = "b"
        """.trimIndent()
        val owned = linkedMapOf<String, Map<String, String>>(
            "" to mapOf("profile" to "\"balanced\""),
            "backup" to mapOf("interval" to "\"disabled\""),
            "tunnel" to mapOf("enabled" to "true", "name" to "\"\"")
        )
        val dropped = setOf("performance.distances.view-distance", "performance.distances.simulation-distance")
        val out = EngineConfigFiles.mergeToml(existing, owned, dropped)
        assertEquals(1, Regex("(?m)^profile = ").findAll(out).count())
        assertTrue(out, out.contains("profile = \"balanced\""))
        assertEquals(1, Regex("(?m)^interval = ").findAll(out).count())
        assertTrue(out, out.contains("compression-level = 9"))
        assertTrue(out, out.contains("relay-pin = \"abc\""))
        assertTrue(out, out.contains("enabled = true") && !out.contains("enabled = false"))
        assertFalse(out, out.contains("view-distance") || out.contains("simulation-distance") || out.contains("[performance.distances]"))
        assertTrue(out, out.contains("blocked = [\n  \"stop\", # ] ojo\n  \"save-off\",\n]"))
        assertEquals(2, Regex("""(?m)^\[\[schedule\.tasks]]$""").findAll(out).count())
        assertTrue(out.indexOf("name = \"a\"") < out.indexOf("name = \"b\""))
        for (h in listOf("[backup]", "[tunnel]", "[commands]", "[schedule]")) assertEquals(h, 1, out.lines().count { it == h })
        assertEquals("estable al repetir", out, EngineConfigFiles.mergeToml(out, owned, dropped))
    }

    // --- Disco -----------------------------------------------------------------------------------

    @Test
    fun deletingAServerNeverFollowsTheSharedCacheLink() = tmp { root ->
        val cache = File(root, "shared_cache").apply { mkdirs() }
        File(cache, "vanilla.bin").writeText("x")
        val server = File(root, "servers/a").apply { mkdirs() }
        File(server, "world").mkdirs()
        File(server, "world/level.dat").writeText("y")
        try {
            Files.createSymbolicLink(File(server, "cache").toPath(), cache.toPath())
        } catch (_: Exception) {
            Assume.assumeTrue("este PC no permite crear enlaces", false)
        }
        assertEquals(listOf("level.dat"), SafeFiles.walkFiles(server).map { it.name }.toList())
        assertTrue(SafeFiles.deleteTree(server))
        assertFalse(server.exists())
        assertTrue("la caché común sigue entera", File(cache, "vanilla.bin").exists())
    }

    @Test
    fun atomicWriteLeavesNoTemporaryFiles() = tmp { d ->
        val f = File(d, "jscraft.json")
        repeat(20) { SafeFiles.writeAtomically(f, "v$it ñ") }
        assertEquals("v19 ñ", f.readText())
        assertEquals(listOf("jscraft.json"), d.list()!!.toList())
    }

    @Test
    fun pruningBackupsOnlyRemovesUnreferencedObjects() = tmp { d ->
        val h = { c: Char -> c.toString().repeat(64) }
        fun obj(c: Char, ext: String = "") = File(d, "objects/${h(c).take(2)}/${h(c)}$ext").apply { parentFile!!.mkdirs(); writeText("dato") }
        val keepPlain = obj('a'); val keepZst = obj('b', ".zst"); val orphan = obj('c', ".zst")
        val foreign = File(d, "objects/README").apply { writeText("no tocar") }
        val manifest = File(d, "world-1.manifest")
        manifest.writeText("soulshale-backup 1\ncreated 1\nsize 8\nadded 2 8\nroot world\tworld\nfile ${h('a')} 4 1\tlevel.dat\nfile ${h('b')} 4 1\tr.vwr\n")
        assertEquals(4L, ServerRepository.deleteOrphanBackupObjects(d))
        assertTrue(keepPlain.exists() && keepZst.exists() && foreign.exists())
        assertFalse(orphan.exists())
        // Un índice que no se entiende: no se borra nada.
        val orphan2 = obj('d')
        File(d, "world-2.manifest").writeText("soulshale-backup 2\n")
        assertEquals(0L, ServerRepository.deleteOrphanBackupObjects(d))
        assertTrue(orphan2.exists())
        // Sin ningún índice tampoco.
        d.listFiles { f -> f.name.endsWith(".manifest") }!!.forEach { it.delete() }
        assertEquals(0L, ServerRepository.deleteOrphanBackupObjects(d))
        assertTrue(orphan2.exists() && keepPlain.exists())
    }

    @Test
    fun zipBombsAreRejectedByRatioAndRealWorldsAreNot() = tmp { d ->
        val bomb = zip("world/level.dat" to ByteArray(80 * 1024 * 1024))
        val err = runCatching {
            ServerRepository.extractZipSafely(ByteArrayInputStream(bomb), File(d, "a").apply { mkdirs() }, maxBytes = 1L shl 40, maxFiles = 10)
        }.exceptionOrNull()
        assertTrue("$err", err is SecurityException)
        val rnd = java.util.Random(7)
        val region = ByteArray(70 * 1024 * 1024).also { b -> for (i in b.indices step 4) b[i] = rnd.nextInt().toByte() }
        assertEquals(1, ServerRepository.extractZipSafely(ByteArrayInputStream(zip("world/r.0.0.mca" to region)), File(d, "b").apply { mkdirs() }, maxBytes = 1L shl 40, maxFiles = 10))
    }

    @Test
    fun datapacksAreCheckedBeforeInstalling() = tmp { d ->
        fun f(name: String, bytes: ByteArray) = File(d, name).apply { writeBytes(bytes) }
        val good = zip("pack.mcmeta" to "{}".toByteArray(), "data/x/y.json" to "{}".toByteArray())
        fun ok(file: File) = UserFiles.inspect(file, file.name, wantMods = false).let { it.kind == UserFile.Kind.DATAPACK && it.problem == null }
        assertTrue(ok(f("ok.zip", good)))
        assertTrue(ok(f("dentro.zip", zip("MiPack/pack.mcmeta" to "{}".toByteArray(), "MiPack/data/x/y.json" to "{}".toByteArray()))))
        assertFalse(ok(f("cortado.zip", good.copyOf(good.size / 2))))
        assertFalse(ok(f("otro.zip", zip("mod.jar" to ByteArray(4)))))
        assertFalse(ok(f("texto.zip", "hola".toByteArray())))
    }

    @Test
    fun historyKeepsBothServersAndClearsOnlyOne() = tmp { d ->
        val store = TelemetryHistoryStore(File(d, "h.csv"))
        fun s(id: String, t: Long) = TelemetrySample(t, id, 20f, 200, 900, 1, 30f, 80, true, 300, 2f)
        val now = System.currentTimeMillis()
        assertTrue(store.recordIfDue(s("a", now - 600_000)))
        assertTrue("el segundo servidor también guarda", store.recordIfDue(s("b", now - 599_000)))
        assertFalse(store.recordIfDue(s("a", now - 598_000)))
        assertTrue(store.recordIfDue(s("a", now - 200_000)))
        store.clear("a")
        assertEquals(0, store.query(24, "a").size)
        assertEquals(1, store.query(24, "b").size)
    }
}
