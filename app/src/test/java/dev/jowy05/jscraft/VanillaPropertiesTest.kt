package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.EngineConfigFiles
import dev.jowy05.jscraft.core.VanillaProperties
import dev.jowy05.jscraft.core.VanillaScope
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.WorldFormat
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Properties

class VanillaPropertiesTest {
    private fun prop(key: String) = VanillaProperties.ALL.first { it.key == key }
    private fun canonical(key: String, raw: String) = VanillaProperties.canonical(prop(key), raw)
    private fun rejected(key: String, raw: String) {
        val e = assertThrows("$key=$raw", IllegalArgumentException::class.java) { canonical(key, raw) }
        assertFalse(e.message.isNullOrBlank())
    }

    private fun load(text: String) = Properties().apply { load(text.reader()) }

    private fun tmp(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("jscraft-props").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Las claves que conoce el motor (`ServerProperties::KEYS`): o están en el catálogo o hay un motivo. */
    @Test
    fun everyEngineKeyIsOfferedOrLeftOutOnPurpose() {
        val managed = setOf(
            "motd", "gamemode", "difficulty", "hardcore", "level-name", "level-seed", "level-type", "generate-structures",
            "max-players", "online-mode", "white-list", "enforce-whitelist", "spawn-protection", "server-port", "view-distance",
            "simulation-distance", "pause-when-empty-seconds", "enforce-secure-profile", "op-permission-level",
            "function-permission-level", "enable-status", "sync-chunk-writes", "broadcast-rcon-to-ops", "resource-pack",
            "resource-pack-sha1", "require-resource-pack", "resource-pack-prompt"
        )
        val dangerous = setOf("enable-rcon", "rcon.password", "rcon.port", "enable-query", "query.port", "server-ip", "enable-code-of-conduct", "resource-pack-id")
        val useless = setOf(
            "enable-jmx-monitoring", "use-native-transport", "status-heartbeat-interval", "text-filtering-config",
            "text-filtering-version", "broadcast-console-to-ops"
        )
        val offered = VanillaProperties.ALL.map { it.key }
        assertEquals("sin repetir", offered.size, offered.toSet().size)
        assertTrue(offered.none { it in managed || it in dangerous || it in useless })
        assertEquals(61, offered.size + managed.size + dangerous.size + useless.size)
        for (key in managed + dangerous + useless) {
            assertThrows(key, IllegalArgumentException::class.java) { VanillaProperties.withChanges(null, mapOf(key to "1")) }
        }
    }

    @Test
    fun officialValuesAreValidAndCountAsUnchanged() {
        for (p in VanillaProperties.ALL) {
            assertEquals(p.key, p.official, VanillaProperties.canonical(p, p.official))
            assertEquals(p.key, p.official, VanillaProperties.effective(p, p.official))
            assertEquals(p.key, p.official, VanillaProperties.effective(p, null))
            assertTrue(p.key, VanillaProperties.describe(p, p.official).isNotBlank())
        }
    }

    @Test
    fun numbersStayInRangeAndAllowTheOffValue() {
        assertEquals("15", canonical("player-idle-timeout", " 15 "))
        assertEquals("0", canonical("player-idle-timeout", "0"))
        assertEquals("-1", canonical("network-compression-threshold", "-1"))
        assertEquals("-1", canonical("max-tick-time", "-1"))
        for ((key, bad) in listOf(
            "player-idle-timeout" to "-1", "player-idle-timeout" to "", "player-idle-timeout" to "diez", "player-idle-timeout" to "99999999999999999999",
            "network-compression-threshold" to "-2", "rate-limit" to "7", "max-tick-time" to "50", "max-chained-neighbor-updates" to "0",
            "entity-broadcast-range-percentage" to "9", "entity-broadcast-range-percentage" to "1001", "max-world-size" to "29999985", "max-world-size" to "0"
        )) rejected(key, bad)
        assertEquals("Nunca", VanillaProperties.describe(prop("player-idle-timeout"), "0"))
        assertEquals("29.999.984 bloques", VanillaProperties.describe(prop("max-world-size"), "29999984"))
        assertEquals("Sin comprimir", VanillaProperties.describe(prop("network-compression-threshold"), "-1"))
        assertEquals("0 bytes", VanillaProperties.describe(prop("network-compression-threshold"), "0"))
    }

    /** Lo escrito a mano se enseña como lo entiende el motor, no como si estuviera mal. */
    @Test
    fun handWrittenValuesReadLikeTheEngineDoes() {
        fun eff(key: String, raw: String) = VanillaProperties.effective(prop(key), raw)
        assertEquals("true", eff("allow-flight", "TRUE"))
        assertEquals("false", eff("log-ips", "yes"))
        assertEquals("1000", eff("entity-broadcast-range-percentage", "5000"))
        assertEquals("7", eff("rate-limit", "7"))
        assertEquals("256", eff("network-compression-threshold", "mucho"))
        assertEquals("lz4", eff("region-file-compression", "LZ4"))
        assertEquals("lz4", eff("region-file-compression", "1"))
        assertEquals("deflate", eff("region-file-compression", "zstd"))
        assertEquals("{}", eff("generator-settings", ""))
    }

    /** Con un JSON que no sea estricto el motor se niega a arrancar. */
    @Test
    fun generatorSettingsAreAlwaysStrictJson() {
        val saved = canonical("generator-settings", "{\n  'layers': [{block: 'minecraft:stone', height: 3}],\n  biome: 'minecraft:plains'\n}")
        assertFalse(saved, saved.contains('\'') || saved.contains('\n') || saved.contains("\\/"))
        assertTrue(saved, saved.contains("\"block\":\"minecraft:stone\"") && saved.contains("\"height\":3"))
        assertEquals("plains", JSONObject(canonical("generator-settings", """{"layers":[],"biome":"plains"}""")).getString("biome"))
        assertEquals("{}", canonical("generator-settings", ""))
        for (bad in listOf("[]", "3", "hola", "{", """{"layers":[]""", """{"layers":[]} sobra""", """{"biome":"plains"}""", """{"layers":3}""")) {
            rejected("generator-settings", bad)
        }
    }

    @Test
    fun linksAndPackListsAreChecked() {
        assertEquals("https://ejemplo.es/fallos?a=1", canonical("bug-report-link", " https://ejemplo.es/fallos?a=1 "))
        assertEquals("", canonical("bug-report-link", ""))
        for (bad in listOf("ejemplo.es", "javascript:alert(1)", "https://", "https://ejemplo.es/a b", "ftp://ejemplo.es")) rejected("bug-report-link", bad)
        assertEquals("vanilla,trade_rebalance", canonical("initial-enabled-packs", "vanilla, trade_rebalance,,vanilla"))
        rejected("initial-enabled-packs", "trade_rebalance")
        rejected("initial-enabled-packs", "")
        assertEquals("", canonical("initial-disabled-packs", ""))
        rejected("initial-disabled-packs", "file/a.zip,vanilla")
        rejected("allow-flight", "quizás")
        rejected("region-file-compression", "zstd")
    }

    @Test
    fun savingOnlyTouchesTheChangedKeys() = tmp { dir ->
        val file = File(dir, VanillaProperties.FILE)
        file.writeText(
            """
            #Minecraft server properties
            allow-flight=false
            motd=\u00A7aHola\: mundo
            clave-de-un-plugin = valor raro
            rate-limit=7
            enable-rcon=true
            white-list=true
            """.trimIndent() + "\r\n"
        )
        val before = load(file.readText())
        VanillaProperties.write(file, mapOf("allow-flight" to "true", "bug-report-link" to "https://x.es/a?b=1#c"))
        val after = load(file.readText())
        assertEquals("true", after.getProperty("allow-flight"))
        assertEquals("https://x.es/a?b=1#c", after.getProperty("bug-report-link"))
        for (key in before.stringPropertyNames() - "allow-flight") assertEquals(key, before.getProperty(key), after.getProperty(key))
        assertEquals("no deja temporales", listOf(VanillaProperties.FILE), dir.list()!!.toList())

        val values = VanillaProperties.read(file)
        assertEquals(VanillaProperties.ALL.map { it.key }.toSet(), values.keys)
        assertEquals("true", values["allow-flight"])
        assertEquals("https://x.es/a?b=1#c", values["bug-report-link"])
        assertEquals("7", values["rate-limit"])
        assertEquals("60000", values["max-tick-time"])
    }

    @Test
    fun oneBadValueWritesNothing() = tmp { dir ->
        val file = File(dir, VanillaProperties.FILE).apply { writeText("allow-flight=false\n") }
        assertThrows(IllegalArgumentException::class.java) {
            VanillaProperties.write(file, mapOf("allow-flight" to "true", "rate-limit" to "-5"))
        }
        assertEquals("allow-flight=false\n", file.readText())
        assertEquals(1, dir.list()!!.size)
    }

    /** Un arranque reescribe el fichero con las claves de la app: las opciones oficiales tienen que seguir. */
    @Test
    fun optionsSurviveARestart() = tmp { dir ->
        val file = File(dir, VanillaProperties.FILE)
        assertEquals("sin fichero, los oficiales", VanillaProperties.ALL.associate { it.key to it.official }, VanillaProperties.read(file))
        val layers = """{"layers":[{"block":"stone","height":3}]}"""
        VanillaProperties.write(file, mapOf("generator-settings" to layers, "player-idle-timeout" to "15", "log-ips" to "false"))
        val saved = VanillaProperties.read(file)
        file.writeText(EngineConfigFiles.mergeProperties(file.readText(), linkedMapOf("motd" to "Hola", "white-list" to "false")))
        assertEquals(saved, VanillaProperties.read(file))
        assertEquals("15", saved["player-idle-timeout"])
        val layer = JSONObject(saved.getValue("generator-settings")).getJSONArray("layers").getJSONObject(0)
        assertEquals("stone" to 3, layer.getString("block") to layer.getInt("height"))
        // El motor escribe con `\:` y `\"`: se tiene que leer igual.
        file.writeText("generator-settings={\"layers\"\\:[{\"block\"\\:\"stone\",\"height\"\\:3}]}\n")
        assertEquals(layers, VanillaProperties.read(file)["generator-settings"])
    }

    @Test
    fun searchIgnoresAccentsAndOrder() {
        fun found(q: String) = VanillaProperties.ALL.filter { VanillaProperties.matches(it, q) }.map { it.key }
        assertEquals(VanillaProperties.ALL.size, found("").size)
        assertEquals(listOf("region-file-compression"), found("ANVIL compresion"))
        assertTrue("allow-flight" in found("vólar"))
        assertEquals(listOf("player-idle-timeout"), found("idle-timeout"))
        assertTrue(found("zzz").isEmpty())
    }

    @Test
    fun messagesSayWhenItApplies() {
        val restart = "Guardado · reinicia el servidor para aplicarlo"
        fun msg(vararg keys: String, active: Boolean, online: Boolean) = VanillaProperties.savedMessage(keys.toList(), active, online)
        assertEquals("Opciones guardadas", msg("allow-flight", active = false, online = false))
        assertEquals(restart, msg("allow-flight", active = true, online = true))
        assertEquals("Opciones guardadas", msg("player-idle-timeout", active = true, online = true))
        assertEquals(restart, msg("player-idle-timeout", active = true, online = false))
        assertEquals("Guardado · se usará al crear un mundo nuevo", msg("generator-settings", active = true, online = true))
        for (p in VanillaProperties.ALL) {
            assertEquals(p.key, p.scope == VanillaScope.LIVE, VanillaProperties.liveCommand(p.key, p.official) != null)
        }
        assertEquals("setidletimeout 15", VanillaProperties.liveCommand("player-idle-timeout", "15"))
    }

    @Test
    fun optionsWithoutEffectSaySo() {
        val cfg = ServerConfig(id = "a", name = "A")
        assertNotNull(VanillaProperties.idleNote(prop("generator-settings"), cfg))
        assertNull(VanillaProperties.idleNote(prop("generator-settings"), cfg.copy(levelType = "minecraft:flat")))
        assertNotNull(VanillaProperties.idleNote(prop("region-file-compression"), cfg))
        assertNull(VanillaProperties.idleNote(prop("region-file-compression"), cfg.copy(worldFormat = WorldFormat.ANVIL)))
        assertNull(VanillaProperties.idleNote(prop("prevent-proxy-connections"), cfg))
        assertNotNull(VanillaProperties.idleNote(prop("prevent-proxy-connections"), cfg.copy(onlineMode = false)))
        assertNull(VanillaProperties.idleNote(prop("allow-flight"), cfg))
    }
}
