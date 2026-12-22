package dev.jowy05.jscraft.core.mods

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FabricServerFilesTest {
    private val files = HashMap<String, ByteArray>()
    private val http = LocalHttp { r -> files[r.path]?.let { LocalAnswer(200, it) } ?: LocalAnswer(if (r.path.startsWith("/meta")) 400 else 404) }
    private val fabric = FabricServerFiles(http.client, "${http.base}/manifest.json", "${http.base}/meta")
    private val dir = tempDir("jscraft-fabric")

    private val serverJar = "servidor de mentira".toByteArray()
    private val asm = "asm de mentira".toByteArray()
    private val loader = "loader de mentira".toByteArray()
    private val loaderPath = "net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar"

    init {
        files["/server.jar"] = serverJar
        files["/maven/org/ow2/asm/asm/9.10.1/asm-9.10.1.jar"] = asm
        files["/maven/$loaderPath"] = loader
        files["/maven/$loaderPath.sha512"] = hex("SHA-512", loader).toByteArray()
        files["/meta/versions/loader"] = """[{"version":"0.21.0","stable":false},{"version":"0.20.1","stable":true},{"version":"0.19.0","stable":true}]""".toByteArray()
        version()
        profile(
            """{"name":"org.ow2.asm:asm:9.10.1","url":"${http.base}/maven/","sha1":"${hex("SHA-1", asm)}","sha512":"${hex("SHA-512", asm)}","size":${asm.size}}""",
            """{"name":"net.fabricmc:fabric-loader:0.20.1","url":"${http.base}/maven/"}"""
        )
    }

    /** Mismo formato que la ficha y la lista de Mojang, recortado. */
    private fun version(
        downloads: String = """{"server":{"sha1":"${hex("SHA-1", serverJar)}","size":${serverJar.size},"url":"${http.base}/server.jar"}}""",
        listedSha1: String? = null
    ) {
        val json = """{"id":"26.4.1","javaVersion":{"component":"java-runtime-epsilon","majorVersion":25},"downloads":$downloads}""".toByteArray()
        files["/26.4.1.json"] = json
        files["/manifest.json"] = """{"versions":[{"id":"26.4.1","type":"release","url":"${http.base}/26.4.1.json","sha1":"${listedSha1 ?: hex("SHA-1", json)}"}]}""".toByteArray()
    }

    private fun profile(vararg libraries: String) {
        files["/meta/versions/loader/26.4.1/0.20.1/server/json"] =
            """{"mainClass":"net.fabricmc.loader.impl.launch.knot.KnotServer","arguments":{"game":[],"jvm":["-XX:+UnlockDiagnosticVMOptions"]},
               "libraries":[${libraries.joinToString(",")}]}""".toByteArray()
    }

    @After
    fun close() {
        http.close()
        dir.deleteRecursively()
    }

    @Test
    fun plansEveryOfficialFile() {
        val plan = fabric.plan("26.4.1")

        assertEquals("La última estable, no la última", "0.20.1", plan.loader)
        assertEquals(25, plan.javaMajor)
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotServer", plan.mainClass)
        assertEquals(listOf("-XX:+UnlockDiagnosticVMOptions"), plan.jvmArgs)
        assertEquals(listOf("libraries/org/ow2/asm/asm/9.10.1/asm-9.10.1.jar", "libraries/$loaderPath", "server.jar"), plan.files.map { it.path })
        assertEquals(FileHash(FileHash.Algorithm.SHA1, hex("SHA-1", serverJar)), plan.gameJar.hash)
        assertEquals("El más fuerte de los que publica", FileHash.Algorithm.SHA512, plan.libraries[0].hash?.algorithm)
        assertEquals("El del Loader está al lado, en su Maven", FileHash(FileHash.Algorithm.SHA512, hex("SHA-512", loader)), plan.libraries[1].hash)
        assertNull(plan.libraries[1].size)
        assertEquals((asm.size + serverJar.size).toLong(), plan.knownBytes)
        assertFalse("Solo calcula", http.requests.any { it.path.endsWith(".jar") })
    }

    @Test
    fun downloadsChecksAndResumes() {
        val plan = fabric.plan("26.4.1")
        val progress = ArrayList<Pair<Long, Long>>()
        fabric.download(plan, dir) { done, total -> progress += done to total }

        assertArrayEquals(serverJar, File(dir, "server.jar").readBytes())
        assertArrayEquals(loader, File(dir, "libraries/$loaderPath").readBytes())
        assertEquals(plan.knownBytes to plan.knownBytes, progress.last())
        assertFalse("El EULA lo acepta el usuario", File(dir, "eula.txt").exists())
        assertEquals("Sin restos", 3, dir.walk().count { it.isFile })

        // Un archivo dañado se vuelve a descargar; los buenos, no.
        File(dir, "libraries/$loaderPath").writeText("roto")
        val before = http.requests.size
        fabric.download(plan, dir)
        assertEquals(listOf("/maven/$loaderPath"), http.requests.drop(before).map { it.path })
        assertArrayEquals(loader, File(dir, "libraries/$loaderPath").readBytes())
    }

    @Test
    fun tamperedFilesAreRejected() {
        val plan = fabric.plan("26.4.1")
        files["/server.jar"] = serverJar.reversedArray()
        val error = assertThrows(ModsException::class.java) { fabric.download(plan, dir) }
        assertEquals("server.jar no coincide con el archivo publicado: se ha descartado", error.message)
        assertFalse(File(dir, "server.jar").exists())

        version(listedSha1 = "0".repeat(40))
        assertThrows(ModsException::class.java) { fabric.plan("26.4.1") }
    }

    @Test
    fun fileWithoutHashIsNotDownloaded() {
        files.remove("/maven/$loaderPath.sha512")
        val plan = fabric.plan("26.4.1")
        assertNull(plan.libraries[1].hash)
        assertThrows(ModsException::class.java) { fabric.download(plan, dir) }
        assertFalse(http.requests.any { it.path.endsWith(".jar") })

        files["/maven/$loaderPath.sha1"] = "${hex("SHA-1", loader)}\n".toByteArray()
        assertEquals(FileHash.Algorithm.SHA1, fabric.plan("26.4.1").libraries[1].hash?.algorithm)
    }

    @Test
    fun missingVersionsAreExplained() {
        fun error(block: () -> Unit) = assertThrows(ModsException::class.java) { block() }.message
        assertEquals("Minecraft 99.9 no está en la lista de Mojang", error { fabric.plan("99.9") })
        assertEquals("Fabric 9.9.9 no está disponible para Minecraft 26.4.1", error { fabric.plan("26.4.1", "9.9.9") })
        assertEquals("Versión no válida: ../x", error { fabric.plan("../x") })
        version(downloads = "{}")
        assertEquals("Mojang no publica servidor para Minecraft 26.4.1", error { fabric.plan("26.4.1") })
    }

    @Test
    fun librariesCannotEscapeNorComeFromElsewhere() {
        profile("""{"name":"org.ow2..asm:asm:1","url":"${http.base}/maven/"}""")
        assertThrows(ModsException::class.java) { fabric.plan("26.4.1") }
        profile("""{"name":"a:..:1","url":"${http.base}/maven/"}""")
        assertThrows(ModsException::class.java) { fabric.plan("26.4.1") }
        profile("""{"name":"a:b:1","url":"https://example.com/","sha1":"${"a".repeat(40)}"}""")
        val error = assertThrows(ModsException::class.java) { fabric.plan("26.4.1") }
        assertTrue(error.message, error.message!!.endsWith("no viene de una fuente oficial"))
    }
}
