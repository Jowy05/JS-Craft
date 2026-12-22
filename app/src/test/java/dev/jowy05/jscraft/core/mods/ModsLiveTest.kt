package dev.jowy05.jscraft.core.mods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Comprobación a mano contra las API reales. No se ejecuta sola: hace falta Internet.
 * `JSCRAFT_MODS_EN_VIVO=26.4.1 ./gradlew.bat testDebugUnitTest --tests '*ModsLiveTest' --rerun -i`
 * No descarga nada de Mojang, solo su ficha; los mods y las librerías de Fabric van a una carpeta temporal que se borra.
 */
class ModsLiveTest {
    private val minecraft = System.getenv("JSCRAFT_MODS_EN_VIVO").orEmpty()

    @Before
    fun onlyByHand() = assumeTrue(minecraft.isNotEmpty())

    @Test
    fun modrinth() {
        val catalog = ModCatalog()
        val first = catalog.search("", minecraft, limit = 5)
        val second = catalog.search("", minecraft, offset = first.nextOffset!!, limit = 5)
        println("${first.total} mods de Fabric para $minecraft con parte de servidor")
        (first.mods + second.mods).forEach { println("  ${it.title} · ${it.downloads} · ${it.side.label}") }
        assertEquals(10, (first.mods + second.mods).distinctBy { it.projectId }.size)

        val plan = catalog.resolve(listOf("fallingtree", "village-spawn-point", "healing-campfire", "jade", "simple-voice-chat").map { ModRequest(it) }, minecraft)
        println("Plan: ${plan.downloadBytes / 1024} KB, problemas ${plan.problems}, ciclos ${plan.cycles}")
        plan.install.forEach { println("  ${it.title} ${it.version.number} · ${it.side.label} · pedido=${it.requested}") }

        val dir = tempDir("jscraft-vivo")
        try {
            val installer = ModInstaller(dir)
            installer.install(plan)
            println("Instalados: ${installer.modsDir.list()?.sorted()}")
            assertEquals(plan.install.size, installer.installed().size)
            assertEquals(emptyList<InstalledMod>(), installer.missing())
            println("Al quitar una dependencia: ${plan.install.filterNot { it.requested }.map { it.title to installer.remove(it.version.projectId)::class.simpleName }}")
            val updates = installer.updates(catalog, minecraft)
            println("Actualizaciones: ${updates.available.map { it.version.number }}; sin versión: ${updates.withoutVersion.map { it.title }}")
            assertEquals(emptyList<InstalledMod>(), updates.withoutVersion)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fabric() {
        val fabric = FabricServerFiles()
        for (version in listOf(minecraft, "1.21.1")) {
            val plan = fabric.plan(version)
            println("Minecraft $version · Fabric ${plan.loader} · Java ${plan.javaMajor} · ${plan.mainClass} · ${plan.jvmArgs}")
            plan.files.forEach { println("  ${it.path} · ${it.size} · ${it.hash?.algorithm} · ${it.url}") }
            assertTrue(plan.files.all { it.hash != null })
        }
        val dir = tempDir("jscraft-vivo")
        try {
            val plan = fabric.plan(minecraft)
            for (file in plan.libraries) ModsHttp.fabric.download(file.url, file.size, file.hash!!, File(dir, file.path))
            println("Librerías descargadas y comprobadas: ${plan.libraries.size}")
        } finally {
            dir.deleteRecursively()
        }
    }
}
