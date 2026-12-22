package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.EnginePlugin
import dev.jowy05.jscraft.core.EnginePlugins
import dev.jowy05.jscraft.core.SafeFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EnginePluginsTest {
    private lateinit var tmp: File
    private lateinit var libs: File
    private lateinit var server: File
    private lateinit var plugins: EnginePlugins

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("jscraft_plugins_").toFile()
        libs = File(tmp, "lib1").apply { mkdirs() }
        server = File(tmp, "server").apply { mkdirs() }
        for (p in EnginePlugin.entries) File(libs, p.libraryFile).writeText("biblioteca de ${p.id}")
        plugins = EnginePlugins({ libs }) { p -> shippedManifest(p).takeIf { it.isFile }?.readText() }
    }

    @After
    fun tearDown() {
        SafeFiles.deleteTree(tmp)
    }

    private fun shippedManifest(p: EnginePlugin) = File("src/main/assets/plugins/${p.id}.toml")
    private fun file(p: EnginePlugin, name: String) = File(server, "plugins/${p.id}/$name")

    @Test
    fun shippedManifestsMatchWhatTheEngineLooksFor() {
        for (p in EnginePlugin.entries) {
            val toml = shippedManifest(p).readText()
            assertEquals("\"${p.id}\"", EnginePlugins.readKey(toml, "id"))
            val library = EnginePlugins.readKey(toml, "library")?.trim('"')
            assertEquals(p.libraryFile, "lib$library.so")
            // Si uno deja de llevarlo, el servidor vacío no se dormiría y la pantalla mentiría.
            assertEquals("true", EnginePlugins.readKey(toml, "sleep-safe"))
        }
    }

    @Test
    fun nothingIsLoadedByDefault() {
        assertTrue(plugins.enabled(server).isEmpty())
        assertEquals("", plugins.install(server))
        assertFalse(File(server, "plugins").exists())
    }

    @Test
    fun choosingDoesNotTouchTheFilesOfARunningEngine() {
        plugins.setEnabled(server, EnginePlugin.VOICE, true)
        assertEquals(setOf(EnginePlugin.VOICE), plugins.enabled(server))
        assertFalse(File(server, "plugins").exists())
    }

    @Test
    fun installsOnlyTheEnabledOnesAndPinsThem() {
        plugins.setEnabled(server, EnginePlugin.VOICE, true)
        plugins.setEnabled(server, EnginePlugin.TABLIST, true)
        val pins = plugins.install(server).split(",").associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(setOf("soulshale-voice", "soulshale-tablist"), pins.keys)
        assertTrue(pins.values.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertEquals("biblioteca de soulshale-voice", file(EnginePlugin.VOICE, "libsoulshale_voice.so").readText())
        assertTrue(file(EnginePlugin.VOICE, "plugin.toml").isFile)
        assertFalse(file(EnginePlugin.TRIM, "plugin.toml").exists())
    }

    @Test
    fun turningOffRemovesThePackageButKeepsItsSettings() {
        plugins.setEnabled(server, EnginePlugin.VOICE, true)
        plugins.install(server)
        plugins.setVoiceHost(server, "casa.ddns.net")
        File(server, "plugins/.cache").mkdirs()
        plugins.setEnabled(server, EnginePlugin.VOICE, false)
        assertEquals("", plugins.install(server))
        assertFalse(file(EnginePlugin.VOICE, "plugin.toml").exists())
        assertFalse(file(EnginePlugin.VOICE, "libsoulshale_voice.so").exists())
        assertFalse(File(server, "plugins/.cache").exists())
        assertEquals("casa.ddns.net", plugins.voiceHost(server))
        assertTrue("la biblioteca de la app no se toca", File(libs, "libsoulshale_voice.so").isFile)
    }

    @Test
    fun anAppUpdateReplacesTheLibrary() {
        plugins.setEnabled(server, EnginePlugin.TRIM, true)
        val before = plugins.install(server)
        libs = File(tmp, "lib2").apply { mkdirs() }
        File(libs, EnginePlugin.TRIM.libraryFile).writeText("versión nueva")
        assertTrue(before != plugins.install(server))
        assertEquals("versión nueva", file(EnginePlugin.TRIM, "libsoulshale_trim.so").readText())
    }

    @Test
    fun importedLeftoversDoNotHideOurLibrary() {
        val foreign = file(EnginePlugin.VOICE, "native/aarch64-linux-android/libsoulshale_voice.so")
        foreign.parentFile!!.mkdirs()
        foreign.writeText("ajena")
        file(EnginePlugin.VOICE, "libsoulshale_voice.so").writeText("ajena")
        plugins.setEnabled(server, EnginePlugin.VOICE, true)
        plugins.install(server)
        assertFalse(foreign.exists())
        assertEquals("biblioteca de soulshale-voice", file(EnginePlugin.VOICE, "libsoulshale_voice.so").readText())
    }

    @Test
    fun anApkWithoutTheLibrariesStartsWithoutPlugins() {
        plugins.setEnabled(server, EnginePlugin.VOICE, true)
        SafeFiles.deleteTree(libs)
        assertFalse(plugins.isIncluded(EnginePlugin.VOICE))
        assertEquals("", plugins.install(server))
    }

    @Test
    fun aBrokenStateFileMeansNoPlugins() {
        for (text in listOf("", "{", "{\"enabled\":7}", "{\"enabled\":[\"otro\",3]}")) {
            File(server, EnginePlugins.STATE_FILE).writeText(text)
            assertTrue(text, plugins.enabled(server).isEmpty())
        }
    }

    @Test
    fun distantTerrainStartsWithPhoneLimits() {
        assertEquals(64, plugins.distantRadius(server))
        plugins.setEnabled(server, EnginePlugin.DISTANT, true)
        plugins.install(server)
        assertEquals(64, plugins.distantRadius(server))
        plugins.setDistantRadius(server, 128)
        plugins.install(server)
        assertEquals(128, plugins.distantRadius(server))
        assertEquals("8", EnginePlugins.readKey(file(EnginePlugin.DISTANT, "config.toml").readText(), "generate-chunks-per-second"))
        assertTrue(EnginePlugins.distantMaxMb(256) in 1024..2048)
    }

    @Test
    fun editsOneSettingAndKeepsTheComments() {
        val toml = "# Nota\r\nport = 24454\r\n# Otra\r\nhost = \"\" # vacía\r\nmax-distance = 48.0"
        val edited = EnginePlugins.replaceKey(toml, "host", "\"1.2.3.4\"")
        assertEquals("# Nota\r\nport = 24454\r\n# Otra\r\nhost = \"1.2.3.4\"\r\nmax-distance = 48.0", edited)
        assertEquals("\"1.2.3.4\"", EnginePlugins.readKey(edited, "host"))
        assertEquals("48.0", EnginePlugins.readKey(edited, "max-distance"))
        assertNull(EnginePlugins.readKey(edited, "distance"))
        assertEquals("a = 1\nb = 2\n", EnginePlugins.replaceKey("a = 1", "b", "2"))
    }

    @Test
    fun voiceAddressCannotBreakTheConfigFile() {
        for (ok in listOf("", "85.12.34.56", "casa.ddns.net", "casa.ddns.net:24454")) assertTrue(ok, EnginePlugins.isValidVoiceHost(ok))
        for (bad in listOf("a\"b", "a b", "http://casa.net", "casa.net:0", "casa.net:99999", "x\ny", "-casa")) {
            assertFalse(bad, EnginePlugins.isValidVoiceHost(bad))
        }
    }
}
