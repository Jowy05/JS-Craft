package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.CancelledException
import dev.jowy05.jscraft.core.ModsRuntime
import dev.jowy05.jscraft.core.RemoteFile
import dev.jowy05.jscraft.core.RuntimeParts
import dev.jowy05.jscraft.core.VerifiedDownload
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.Random
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/** Descarga e instalación de Java y Fabric contra un servidor de mentira que corta, cambia archivos o falla. */
class ModsRuntimeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var web: FakeWeb
    private lateinit var files: File
    private lateinit var libs: File

    @Before
    fun prepare() {
        web = FakeWeb()
        files = tmp.newFolder("files")
        libs = tmp.newFolder("lib")
        // Cabecera ELF mínima: lo único que se mira es la arquitectura.
        File(libs, "libjscjava.so").writeBytes(ByteArray(64).also { it[18] = RuntimeParts.ELF_X86_64.toByte() })
    }

    @After
    fun close() = web.close()

    // --- Paquetes de mentira, con la misma forma que los de verdad

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun noise(size: Int, seed: Long = 1) = ByteArray(size).also { Random(seed).nextBytes(it) }

    private class Entry(val name: String, val data: ByteArray = ByteArray(0), val type: Char = '0', val link: String = "")

    private fun tar(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        for (e in entries) {
            val h = ByteArray(512)
            fun put(at: Int, s: String) = s.toByteArray().copyInto(h, at)
            put(0, e.name); put(100, "0000644\u0000"); put(108, "0000000\u0000"); put(116, "0000000\u0000")
            put(124, "%011o\u0000".format(e.data.size)); put(136, "00000000000\u0000"); put(148, "        ")
            h[156] = e.type.code.toByte(); put(157, e.link); put(257, "ustar\u000000")
            put(148, "%06o\u0000 ".format(h.sumOf { it.toInt() and 0xff }))
            out.write(h); out.write(e.data); out.write(ByteArray((512 - e.data.size % 512) % 512))
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    private fun xz(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> XZOutputStream(o, LZMA2Options(1)).use { it.write(b) } }.toByteArray()

    private val javaFiles = listOf(
        Entry("./", type = '5'),
        Entry("./lib/modules", noise(300_000)),
        Entry("./lib/server/libjvm.so", "jvm".toByteArray()),
        Entry("./lib/libjava.so", "java".toByteArray()),
        Entry("./lib/security/cacerts", "certs".toByteArray()),
        Entry("./conf/security/java.security", "conf".toByteArray()),
        Entry("./legal/java.base/LICENSE", type = '2', link = "/etc/passwd"),
        Entry("./bin/java", "no hace falta".toByteArray()),
        Entry("./lib/ct.sym", noise(1000)),
        Entry("./lib/fontconfig.bfc", noise(10))
    )

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return out.toByteArray()
    }

    private val gameJar = zip(
        mapOf(
            "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\n\r\nName: a.class\r\nSHA-384-Digest: xx\r\n\r\n".toByteArray(),
            "META-INF/MOJANGCS.SF" to "firma".toByteArray(), "META-INF/MOJANGCS.RSA" to "firma".toByteArray(),
            "a.class" to noise(5000, 2), "META-INF/LICENSE" to "EULA".toByteArray(), "data/x.json" to "{}".toByteArray()
        )
    )

    private fun bundle(game: ByteArray = gameJar, library: ByteArray = noise(800, 3), listed: ByteArray = library): ByteArray = zip(
        linkedMapOf(
            "META-INF/versions.list" to "${sha256(game)}\t26.4.1\t26.4.1/server-26.4.1.jar".toByteArray(),
            "META-INF/libraries.list" to ("${sha256(listed)}\tcom.x:x:1\tcom/x/x/1/x-1.jar\n" +
                "${sha256(library)}\tio.netty:e:1\tio/netty/e/1/netty-transport-native-epoll-1-linux-aarch_64.jar").toByteArray(),
            "META-INF/versions/26.4.1/server-26.4.1.jar" to game,
            "META-INF/libraries/com/x/x/1/x-1.jar" to library,
            "META-INF/libraries/io/netty/e/1/netty-transport-native-epoll-1-linux-aarch_64.jar" to library
        )
    )

    private fun remote(label: String, path: String, data: ByteArray, vararg reserve: String): RemoteFile {
        web.files[path] = data
        return RemoteFile(label, listOf(web.url(path)) + reserve.map(web::url), data.size.toLong(), sha256(data))
    }

    private fun parts(java: ByteArray = xz(tar(javaFiles)), minecraft: ByteArray = bundle()) = RuntimeParts(
        minecraftVersion = "26.4.1",
        java = mapOf(RuntimeParts.ELF_X86_64 to remote("Java", "java.tar.xz", java)),
        minecraft = remote("Minecraft", "server.jar", minecraft),
        fabric = listOf(remote("Fabric", "fabric-loader-1.jar", noise(2000, 4)), remote("Fabric", "asm-1.jar", noise(900, 5)))
    )

    private fun runtime(parts: RuntimeParts, free: Long = Long.MAX_VALUE, page: Long = 4096) =
        ModsRuntime(files, libs, parts, VerifiedDownload(allowHttp = true, pauseMs = 1), { free }, { page })

    private fun failure(block: () -> Unit): IOException {
        try {
            block()
        } catch (e: IOException) {
            return e
        }
        fail("Tenía que fallar")
        throw IllegalStateException()
    }

    private fun ModsRuntime.install() = install({ false }, {})

    private fun downloaded() = File(files, "mods_descargas").listFiles().orEmpty().sumOf { it.length() }

    // --- Instalación entera

    @Test
    fun installsJavaAndGameAndDropsWhatAServerDoesNotNeed() {
        val rt = runtime(parts())
        assertFalse(rt.isReady())
        assertEquals(web.files.values.sumOf { it.size.toLong() }, rt.pendingBytes())
        val seen = ArrayList<ModsRuntime.Progress>()
        rt.install({ false }, { seen += it })

        assertTrue(rt.isReady())
        assertEquals(0L, rt.pendingBytes())
        assertEquals(listOf("Descargando Java", "Preparando Java", "Descargando Minecraft 26.4.1", "Descargando Fabric", "Preparando Minecraft"), seen.map { it.step }.distinct())
        for (step in seen.groupBy { it.step }.values) assertEquals("${step.last()}", step.last().total, step.last().done)

        val java = File(files, "java25")
        assertArrayEquals(javaFiles[1].data, File(java, "lib/modules").readBytes())
        for (gone in listOf("bin", "legal", "lib/ct.sym", "lib/fontconfig.bfc")) assertFalse(gone, File(java, gone).exists())
        val game = File(files, "fabric/26.4.1")
        assertEquals(listOf("asm-1.jar", "fabric-loader-1.jar", "x-1.jar"), File(game, "libraries").list()!!.sorted())
        assertEquals("No deja restos", listOf("fabric", "java25"), files.list()!!.sorted())
        assertEquals(java.walk().filter { it.isFile }.sumOf { it.length() } + game.walk().filter { it.isFile }.sumOf { it.length() }, rt.diskBytes())
    }

    @Test
    fun secondInstallDownloadsNothing() {
        val p = parts()
        runtime(p).install()
        web.requests.clear()
        runtime(p).install()
        assertEquals(emptyList<String>(), web.requests)
    }

    @Test
    fun gameSignatureIsDroppedAndTheRestSurvives() {
        val rt = runtime(parts())
        rt.install()
        val jar = File(files, "fabric/26.4.1/server.jar")
        JarFile(jar).use { j ->
            assertNull("Sin manifiesto, Java no comprueba firmas", j.manifest)
            assertEquals(listOf("META-INF/LICENSE", "a.class", "data/x.json"), j.entries().toList().map { it.name }.sorted())
            val original = ZipInputStream(ByteArrayInputStream(gameJar)).use { z -> generateSequence { z.nextEntry }.first { it.name == "a.class" }; z.readBytes() }
            assertArrayEquals(original, j.getInputStream(j.getEntry("a.class")).readBytes())
        }
    }

    @Test
    fun newVersionReplacesTheOldOne() {
        runtime(parts()).install()
        val other = parts(java = xz(tar(javaFiles.map { if (it.name.endsWith("libjvm.so")) Entry(it.name, "jvm nueva".toByteArray()) else it })))
        val rt = runtime(other)
        assertFalse("Con otra huella ya no vale lo instalado", rt.isReady())
        File(files, "fabric/26.4").mkdirs()
        rt.install()
        assertEquals("Se borra el Minecraft de antes", listOf("26.4.1"), File(files, "fabric").list()!!.toList())
        assertTrue(rt.isReady())
        assertEquals("jvm nueva", File(files, "java25/lib/server/libjvm.so").readText())
    }

    @Test
    fun removeFreesEverything() {
        val rt = runtime(parts())
        rt.install()
        rt.remove()
        assertFalse(rt.isReady())
        assertEquals(0L, rt.diskBytes())
        assertEquals(emptyList<String>(), files.list()!!.toList())
    }

    @Test
    fun twoServersCreatedAtOnceDownloadOnlyOnce() {
        val p = parts()
        val errors = Collections.synchronizedList(ArrayList<Throwable>())
        (1..4).map { thread { try { runtime(p).install() } catch (t: Throwable) { errors += t } } }.forEach { it.join() }
        assertEquals(emptyList<Throwable>(), errors)
        assertTrue(runtime(p).isReady())
        assertEquals(4, web.requests.size)
    }

    // --- Conexión que se corta

    @Test
    fun cutDownloadContinuesWhereItWas() {
        val p = parts(java = xz(tar(javaFiles)))
        web.cuts["java.tar.xz"] = arrayListOf(100_000, 50_000, 1)
        runtime(p).install()
        assertTrue(runtime(p).isReady())
        val asked = web.requests.filter { it.startsWith("java.tar.xz") }
        assertEquals("Cada vez pide solo lo que falta: $asked", 4, asked.size)
        assertEquals("java.tar.xz", asked[0])
        assertEquals("java.tar.xz desde 100000", asked[1])
        assertEquals("java.tar.xz desde 150000", asked[2])
    }

    @Test
    fun cancelledDownloadContinuesInAnotherRun() {
        val p = parts()
        assertTrue(failure { runtime(p).install({ downloaded() > 60_000 }, {}) } is CancelledException)
        assertFalse(runtime(p).isReady())
        val left = runtime(p).pendingBytes()
        assertTrue("$left", left < web.files.values.sumOf { it.size.toLong() } - 60_000)
        runtime(p).install()
        assertTrue(runtime(p).isReady())
        assertTrue("${web.requests}", web.requests[1].startsWith("java.tar.xz desde "))
    }

    @Test
    fun serverWithoutResumeStillWorks() {
        web.ignoreRange = true
        web.cuts["java.tar.xz"] = arrayListOf(100_000)
        val rt = runtime(parts())
        rt.install()
        assertTrue(rt.isReady())
    }

    @Test
    fun noConnectionSaysSoAndKeepsWhatWasDownloaded() {
        val p = parts()
        web.cuts["java.tar.xz"] = arrayListOf(100_000)
        web.dieAfter = 1
        val e = failure { runtime(p).install() }
        assertTrue(e.message!!, e.message!!.contains("Internet") && e.message!!.contains("seguirá donde iba"))
        assertEquals(100_000L, File(files, "mods_descargas").listFiles()!!.single().length())
    }

    @Test
    fun busyPageIsRetriedAndAMissingFileIsNot() {
        val p = parts()
        web.errors["server.jar"] = arrayListOf(503, 429)
        runtime(p).install()
        assertTrue(runtime(p).isReady())
        runtime(p).remove()
        web.requests.clear()
        web.errors["server.jar"] = arrayListOf(404, 404, 404)
        val e = failure { runtime(p).install() }
        assertTrue(e.message!!, e.message!!.contains("Minecraft") && e.message!!.contains("404"))
        assertEquals(1, web.requests.count { it == "server.jar" })
    }

    // --- Archivos que no son lo que deberían

    @Test
    fun alteredFileIsNeverInstalled() {
        val p = parts()
        web.files["java.tar.xz"] = web.files["java.tar.xz"]!!.copyOf().also { it[it.size / 2]++ }
        val e = failure { runtime(p).install() }
        assertTrue(e.message!!, e.message!!.contains("no es el que se esperaba"))
        assertFalse(File(files, "java25").exists())
        assertEquals("Lo alterado se borra", emptyList<File>(), File(files, "mods_descargas").listFiles()!!.toList())
    }

    @Test
    fun fileOfAnotherSizeIsRejectedWithoutDownloadingIt() {
        val p = parts()
        web.files["java.tar.xz"] = noise(5_000_000)
        assertTrue(failure { runtime(p).install() }.message!!.contains("no es el que se esperaba"))
        assertEquals(1, web.requests.size)
        assertFalse(File(files, "java25").exists())
    }

    @Test
    fun ifThePageChangesTheFileTheCopyIsUsed() {
        val good = xz(tar(javaFiles))
        web.files["copia.tar.xz"] = good
        val p = parts(java = good).let { p ->
            RuntimeParts(p.minecraftVersion, p.java.mapValues { (_, f) -> f.copy(urls = f.urls + web.url("copia.tar.xz")) }, p.minecraft, p.fabric)
        }
        // La página cambia el archivo por otro del mismo tamaño cuando ya había medio descargado del bueno.
        failure { runtime(p).install({ downloaded() > 60_000 }, {}) }
        web.files["java.tar.xz"] = good.copyOf().also { it[it.size - 1000]++ }
        runtime(p).install()
        assertTrue(runtime(p).isReady())
        assertTrue("${web.requests}", web.requests.any { it.startsWith("copia.tar.xz") })
    }

    @Test
    fun libraryThatDoesNotMatchTheListIsRejected() {
        val p = parts(minecraft = bundle(listed = noise(800, 9)))
        val e = failure { runtime(p).install() }
        assertTrue(e.message!!, e.message!!.contains("x-1.jar"))
        assertFalse(File(files, "fabric/26.4.1").exists())
        assertTrue("Java ya estaba bien y se conserva", File(files, "java25").exists())
    }

    @Test
    fun onlySecureAddressesAreAccepted() {
        val rt = ModsRuntime(files, libs, parts(), VerifiedDownload(pauseMs = 1), { Long.MAX_VALUE }, { 4096 })
        assertTrue(failure { rt.install() }.message!!.contains("no es segura"))
        assertEquals(emptyList<String>(), web.requests)
    }

    // --- Paquetes con trampa

    @Test
    fun packageThatEscapesItsFolderIsStopped() {
        for (bad in listOf("../fuera.txt", "./lib/../../fuera.txt", "/fuera.txt", "lib\\..\\..\\fuera.txt")) {
            val p = parts(java = xz(tar(listOf(Entry(bad, "malo".toByteArray())) + javaFiles)))
            val e = failure { runtime(p).install() }
            assertTrue("$bad: ${e.message}", e.message!!.contains("ruta que no vale"))
            assertFalse(bad, runtime(p).isReady())
            assertEquals(bad, emptyList<String>(), tmp.root.walk().filter { it.name == "fuera.txt" }.map { it.path }.toList())
        }
    }

    @Test
    fun linksInThePackageAreNotCreated() {
        val evil = listOf(Entry("lib/atajo", type = '2', link = tmp.root.path), Entry("lib/duro", type = '1', link = "lib/modules"))
        val rt = runtime(parts(java = xz(tar(evil + javaFiles))))
        rt.install()
        assertTrue(rt.isReady())
        assertFalse(File(files, "java25/lib/atajo").exists() || File(files, "java25/lib/duro").exists())
    }

    @Test
    fun incompleteJavaIsNotInstalled() {
        val e = failure { runtime(parts(java = xz(tar(javaFiles.filterNot { it.name.endsWith("libjvm.so") })))).install() }
        assertTrue(e.message!!, e.message!!.contains("libjvm.so"))
        assertEquals("No deja ocupado lo que llevaba", listOf("mods_descargas"), files.list()!!.toList())
        val cut = tar(javaFiles).copyOf(100_000)
        assertTrue(failure { runtime(parts(java = xz(cut))).install() }.message!!.contains("cortado"))
    }

    // --- Sitio en el móvil

    @Test
    fun withoutSpaceNothingIsDownloaded() {
        val e = failure { runtime(parts(), free = 100L shl 20).install() }
        assertTrue(e.message!!, e.message!!.contains("No hay sitio") && e.message!!.contains("quedan 100 MB"))
        assertEquals(emptyList<String>(), web.requests)
    }

    @Test
    fun phoneWithBigPagesIsToldBeforeDownloading() {
        assertTrue(failure { runtime(parts(), page = 16_384).install() }.message!!.contains("16 KB"))
        assertEquals(emptyList<String>(), web.requests)
    }

    // --- Orden de arranque

    @Test
    fun launchOrder() {
        val rt = runtime(parts())
        rt.install()
        val server = tmp.newFolder("servidor")
        val bridge = File(tmp.root, "puente.jar")
        val without = rt.command(server, 512, bridge)
        assertEquals(File(libs, "libjscjava.so").absolutePath, without[0])
        assertEquals(File(files, "java25").absolutePath, without[1])
        assertTrue("-Xmx512m" in without)
        assertFalse("Sin puente arranca igual", without.any { it.startsWith("-Dfabric.addMods") })
        assertEquals(listOf("--", "net/fabricmc/loader/impl/launch/knot/KnotServer", "nogui"), without.takeLast(3))
        val classPath = without.single { it.startsWith("-Djava.class.path=") }
        assertTrue(classPath, listOf("fabric-loader-1.jar", "asm-1.jar", "x-1.jar").all { it in classPath } && "server.jar" !in classPath)
        bridge.writeText("jar")
        assertTrue("-Dfabric.addMods=${bridge.absolutePath}" in rt.command(server, 512, bridge))

        val env = rt.environment(server, tmp.root)
        assertEquals(tmp.root.absolutePath, env["TMPDIR"])
        assertEquals(java.util.TimeZone.getDefault().id, env["TZ"])
    }

    @Test
    fun heapFitsThePhoneAndTheMods() {
        fun heap(total: Int, free: Int, mods: Int) = ModsRuntime.recommendedHeapMb(total, free, mods)
        val phones = listOf(3_700 to 1_800, 3_700 to 1_100, 5_600 to 3_000, 7_500 to 4_500, 11_300 to 8_000)
        for ((total, free) in phones) for (mods in listOf(0, 5, 12, 63, 270)) {
            val h = heap(total, free, mods)
            assertTrue("$total/$free con $mods mods: $h", h >= ModsRuntime.MIN_HEAP_MB)
            // Nunca pide más de lo que el móvil puede dar, salvo que ni lo mínimo quepa.
            val process = h + ModsRuntime.overheadMb(mods)
            assertTrue("$total/$free con $mods mods: $process", h == ModsRuntime.MIN_HEAP_MB || process <= dev.jowy05.jscraft.core.DeviceTuning.memoryBudgetMb(total, free))
        }
        assertTrue("Con más mods, más montón", heap(11_300, 8_000, 63) > heap(11_300, 8_000, 5))
        assertTrue("Con el móvil lleno, menos", heap(3_700, 1_100, 12) < heap(3_700, 1_800, 12))
        assertTrue("Y sin mods no se pide de más", heap(11_300, 8_000, 0) <= 512)
        // El tope del móvil es para todos los servidores juntos: con otro encendido, este se queda con lo que falte.
        assertEquals(ModsRuntime.MIN_HEAP_MB, ModsRuntime.recommendedHeapMb(7_500, 6_000, 63, givenMb = 2_460))
    }

    @Test
    fun withoutLauncherItIsExplained() {
        File(libs, "libjscjava.so").delete()
        val rt = runtime(parts())
        assertFalse(rt.isReady())
        assertTrue(rt.pendingBytes() > 0)
        assertTrue(failure { rt.install() }.message!!.contains("no trae lo necesario"))
    }

    @Test
    fun officialFilesAreSecureAndHaveTheirHash() {
        val all = RuntimeParts.OFFICIAL.let { it.java.values + it.minecraft + it.fabric }
        assertEquals(setOf(RuntimeParts.ELF_ARM64, RuntimeParts.ELF_X86_64), RuntimeParts.OFFICIAL.java.keys)
        for (f in all) {
            assertTrue(f.label, f.urls.isNotEmpty() && f.urls.all { it.startsWith("https://") } && f.bytes > 0 && f.sha256.matches(Regex("[0-9a-f]{64}")))
        }
        assertEquals("Dos archivos no pueden tener la misma huella", all.size, all.map { it.sha256 }.toSet().size)
    }

    /** Página de descargas mínima. [requests] guarda lo que se pide, con «desde N» si se sigue a medias. */
    private class FakeWeb {
        val files = Collections.synchronizedMap(HashMap<String, ByteArray>())
        val cuts = HashMap<String, ArrayList<Int>>()
        val errors = HashMap<String, ArrayList<Int>>()
        val requests: MutableList<String> = Collections.synchronizedList(ArrayList<String>())
        var ignoreRange = false
        /** Peticiones que atiende antes de desaparecer de la red. */
        var dieAfter = Int.MAX_VALUE
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val port = socket.localPort

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = try { socket.accept() } catch (_: IOException) { break }
                    if (requests.size + 1 >= dieAfter) close()
                    thread(isDaemon = true) { try { s.use(::serve) } catch (_: IOException) { } }
                }
            }
        }

        fun url(path: String) = "http://127.0.0.1:$port/$path"

        fun close() = socket.close()

        private fun serve(s: Socket) {
            val lines = generateSequence(s.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
            val path = lines.first().split(' ')[1].removePrefix("/")
            val from = if (ignoreRange) 0 else lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
            requests += if (from > 0) "$path desde $from" else path
            val out = s.getOutputStream()
            val data = files[path]
            val code = errors[path]?.removeFirstOrNull() ?: if (data == null) 404 else if (from > 0) 206 else 200
            if (code >= 400 || data == null) {
                out.write("HTTP/1.1 $code X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val body = data.copyOfRange(from, data.size)
            out.write("HTTP/1.1 $code X\r\nContent-Length: ${body.size}\r\nConnection: close\r\n".toByteArray())
            if (code == 206) out.write("Content-Range: bytes $from-${data.size - 1}/${data.size}\r\n".toByteArray())
            out.write("\r\n".toByteArray())
            out.write(body, 0, minOf(body.size, cuts[path]?.removeFirstOrNull() ?: body.size))
            out.flush()
        }
    }
}
