package dev.jowy05.jscraft.core.mods

import dev.jowy05.jscraft.core.mods.FakeModrinth.Companion.MC
import dev.jowy05.jscraft.core.mods.FakeModrinth.Companion.needs
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InterruptedIOException

class ModInstallerTest {
    private val modrinth = FakeModrinth()
    private val dir = tempDir("jscraft-mods")
    private val installer = ModInstaller(dir, modrinth.http.client)

    @After
    fun close() {
        modrinth.close()
        dir.deleteRecursively()
    }

    private fun plan(vararg mods: ModRequest) = modrinth.catalog.resolve(mods.toList(), MC, installer.installed())
    private fun install(vararg mods: String) = installer.install(plan(*mods.map { ModRequest(it) }.toTypedArray()))
    private fun jars() = installer.modsDir.list().orEmpty().sorted()

    @Test
    fun installsWithDependenciesAndRemembersThem() {
        val jar = modrinth.version("A", "a1", fileName = "mod+a 1.jar", environment = "server_only", dependencies = listOf(needs("LIB")))
        modrinth.version("LIB", "lib1")
        val plan = plan(ModRequest("A"))
        val progress = ArrayList<Pair<Long, Long>>()

        installer.install(plan) { done, total -> progress += done to total }

        assertEquals(listOf("lib1.jar", "mod+a 1.jar"), jars())
        assertArrayEquals(jar, File(installer.modsDir, "mod+a 1.jar").readBytes())
        assertEquals(plan.downloadBytes to plan.downloadBytes, progress.last())
        val saved = ModInstaller(dir).installed()
        assertEquals(listOf("Mod A", "Mod LIB"), saved.map { it.title })
        assertEquals(ModSide.SERVER_ONLY, saved[0].side)
        assertEquals(listOf(ModDependency(DependencyKind.REQUIRED, "LIB", null)), saved[0].dependencies)
        assertEquals(plan.install.last().version.published, saved[0].published)
        assertEquals(emptyList<InstalledMod>(), installer.missing())
        assertEquals(emptyList<String>(), installer.untracked())
    }

    @Test
    fun ifOneDownloadIsWrongNothingChanges() {
        modrinth.version("A", "a1", day = 1)
        install("A")
        modrinth.version("A", "a2", day = 2, dependencies = listOf(needs("LIB")))
        modrinth.version("LIB", "lib1")
        val plan = plan(ModRequest("A"))
        val good = modrinth.files.getValue("/cdn/a2")

        fun failure(bytes: ByteArray): String? {
            modrinth.files["/cdn/a2"] = bytes
            val message = assertThrows(ModsException::class.java) { installer.install(plan) }.message
            assertEquals(listOf("a1.jar"), jars())
            assertEquals(listOf("a1"), installer.installed().map { it.versionId })
            return message
        }

        assertEquals("a2 no coincide con el archivo publicado: se ha descartado", failure(good.reversedArray()))
        assertEquals("La descarga de a2 se ha quedado a medias", failure(good.copyOf(3)))
        assertEquals("a2 ocupa más de lo que dice su ficha", failure(good + good))
        modrinth.files.remove("/cdn/a2")
        assertEquals("127.0.0.1 ha contestado con el error 404", assertThrows(HttpStatusException::class.java) { installer.install(plan) }.message)

        modrinth.files["/cdn/a2"] = good
        installer.install(plan)
        assertEquals(listOf("a2.jar", "lib1.jar"), jars())
    }

    @Test
    fun blockedPlanIsNotInstalled() {
        modrinth.version("A", "a1", dependencies = listOf(needs("B", type = "incompatible")))
        modrinth.version("B", "b1")
        val error = assertThrows(ModsException::class.java) { install("A", "B") }
        assertEquals("Mod A no es compatible con Mod B", error.message)
        assertEquals(emptyList<String>(), jars())
    }

    @Test
    fun removingWarnsAboutEveryoneAffected() {
        modrinth.version("A", "a1", dependencies = listOf(needs("MID")))
        modrinth.version("MID", "m1", dependencies = listOf(needs("LIB")))
        modrinth.version("LIB", "lib1")
        modrinth.version("Z", "z1", dependencies = listOf(needs("LIB", type = "optional")))
        install("A", "Z")

        val needed = installer.remove("LIB") as RemoveResult.NeededBy
        assertEquals(setOf("Mod A", "Mod MID"), needed.mods.map { it.title }.toSet())
        assertEquals("No se ha tocado nada", 4, jars().size)

        assertTrue(installer.remove("A") is RemoveResult.Removed)
        assertTrue(installer.remove("LIB", force = true) is RemoveResult.Removed)
        assertEquals(listOf("m1.jar", "z1.jar"), jars())
        assertEquals(listOf("MID", "Z"), installer.installed().map { it.projectId })
        assertEquals(RemoveResult.NotInstalled, installer.remove("LIB"))
    }

    @Test
    fun removingWorksWithDependencyCycles() {
        modrinth.version("A", "a1", dependencies = listOf(needs("B")))
        modrinth.version("B", "b1", dependencies = listOf(needs("A")))
        install("A")
        assertEquals(listOf("B"), (installer.remove("A") as RemoveResult.NeededBy).mods.map { it.projectId })
    }

    @Test
    fun updatesReplaceTheOldFileEvenWithTheSameName() {
        modrinth.version("A", "a1", day = 1, fileName = "igual.jar")
        modrinth.version("B", "b1", day = 1)
        modrinth.version("BETA", "x1", day = 1, type = "beta")
        install("A", "B", "BETA")
        assertEquals(emptyList<ModUpdate>(), installer.updates(modrinth.catalog, MC).available)

        // FallingTree publica así: mismo nombre de archivo en dos versiones distintas.
        val new = modrinth.version("A", "a2", day = 5, fileName = "igual.jar")
        modrinth.version("B", "b2", day = 5)
        modrinth.version("B", "b3", day = 6, type = "beta")
        modrinth.version("BETA", "x2", day = 5, type = "beta")
        val updates = installer.updates(modrinth.catalog, MC).available
        assertEquals("No propone betas a quien usa la estable", setOf("a2", "b2", "x2"), updates.map { it.version.id }.toSet())

        installer.install(plan(*updates.map { ModRequest(it.installed.projectId, it.version.id) }.toTypedArray()))
        assertEquals(listOf("b2.jar", "igual.jar", "x2.jar"), jars())
        assertArrayEquals(new, File(installer.modsDir, "igual.jar").readBytes())
    }

    @Test
    fun updatesForAnotherMinecraftSayWhoIsLeftOut() {
        modrinth.version("A", "a1", day = 1)
        modrinth.version("A", "a2", day = 2, games = listOf("26.5"))
        modrinth.version("B", "b1", day = 1)
        modrinth.version("C", "c1", day = 1, games = listOf(MC, "26.5"))
        install("A", "B", "C")
        val updates = installer.updates(modrinth.catalog, "26.5")
        assertEquals(listOf("a2"), updates.available.map { it.version.id })
        assertEquals(listOf("Mod B"), updates.withoutVersion.map { it.title })
    }

    @Test
    fun strangeFileNamesNeverLeaveTheFolder() {
        for (bad in listOf("../../fuera.jar", "a/b.jar", "a\\b.jar", ".oculto.jar", "a\u0000.jar", "x.jar.exe", ".jar", "")) {
            assertFalse(bad, ModInstaller.isSafeJarName(bad))
        }
        modrinth.version("A", "a1", fileName = "../../fuera.jar")
        install("A")
        assertEquals(listOf("A-a1.jar"), jars())
        assertFalse(File(dir, "../fuera.jar").exists())
    }

    @Test
    fun nameTakenByAnotherModOrByTheUser() {
        modrinth.version("A", "a1", fileName = "mod.jar")
        modrinth.version("B", "b1", fileName = "MOD.jar")
        modrinth.version("C", "c1", fileName = "mio.jar")
        val same = modrinth.version("D", "d1", fileName = "bajado.jar")
        installer.modsDir.mkdirs()
        File(installer.modsDir, "mio.jar").writeText("de otro sitio")
        File(installer.modsDir, "bajado.jar").writeBytes(same)

        install("A", "B", "C", "D")

        assertEquals(setOf("mod.jar", "B-b1.jar", "mio.jar", "C-c1.jar", "bajado.jar"), jars().toSet())
        assertEquals("de otro sitio", File(installer.modsDir, "mio.jar").readText())
        assertEquals("El que era igual se adopta", listOf("mio.jar"), installer.untracked())
    }

    @Test
    fun brokenListIsKeptAsideAndForeignPathsAreIgnored() {
        val index = File(dir, ModInstaller.INDEX_NAME)
        index.writeText("{ roto")
        assertEquals(emptyList<InstalledMod>(), installer.installed())
        assertEquals("{ roto", File(dir, "${ModInstaller.INDEX_NAME}.roto").readText())

        index.writeText("""{"mods":[{"project_id":"A","file":"../server.properties.jar","sha512":"${"a".repeat(128)}"}]}""")
        assertEquals(emptyList<InstalledMod>(), installer.installed())
    }

    @Test
    fun interruptingCancelsTheDownload() {
        modrinth.version("A", "a1")
        val plan = plan(ModRequest("A"))
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { installer.install(plan) }
        } finally {
            Thread.interrupted()
        }
        assertEquals(emptyList<String>(), jars())
    }
}
