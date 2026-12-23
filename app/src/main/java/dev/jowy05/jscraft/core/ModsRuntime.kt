package dev.jowy05.jscraft.core

import android.system.Os
import android.system.OsConstants
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipFile
import org.tukaani.xz.XZInputStream

/**
 * Java 25 y Minecraft con el cargador de Fabric, para los servidores con mods. No van en la APK: el móvil los descarga una vez de
 * sus sitios oficiales y los comparten todos los servidores.
 *
 * Todo se prepara en una carpeta aparte y se cambia de nombre al final: si se corta la luz o se cierra la app, no queda nada a medias.
 */
class ModsRuntime internal constructor(
    private val filesDir: File,
    private val nativeLibDir: File,
    private val parts: RuntimeParts,
    private val download: VerifiedDownload,
    private val freeBytes: () -> Long,
    private val pageSize: () -> Long
) {
    /** [step] ya va redactado para la pantalla. [total] es -1 si no se sabe. */
    data class Progress(val step: String, val done: Long, val total: Long)

    constructor(filesDir: File, nativeLibDir: File) :
        this(filesDir, nativeLibDir, RuntimeParts.OFFICIAL, VerifiedDownload(), { filesDir.usableSpace }, { Os.sysconf(OsConstants._SC_PAGESIZE) })

    private val launcher = File(nativeLibDir, "libjscjava.so")
    private val javaDir = File(filesDir, "java25")
    private val fabricRoot = File(filesDir, "fabric")
    private val gameDir = File(fabricRoot, parts.minecraftVersion)
    private val downloadsDir = File(filesDir, "mods_descargas")

    fun isReady(): Boolean = javaReady() && gameReady()

    private fun javaReady() = File(javaDir, JVM).isFile && marked(javaDir, javaPackage()?.sha256)

    private fun gameReady() = File(gameDir, GAME_JAR).isFile && marked(gameDir, gameMark())

    /** Al actualizar la app con otro Java u otro Fabric, lo instalado deja de casar y [install] lo cambia. */
    private fun marked(dir: File, mark: String?): Boolean =
        mark != null && try { File(dir, MARK).readText() == "$LAYOUT $mark" } catch (_: IOException) { false }

    private fun gameMark() = parts.minecraft.sha256 + parts.fabric.joinToString("") { " " + it.sha256.take(12) }

    /** La arquitectura la decide el lanzador que lleva esta APK, no el móvil: Java se abre dentro de él. */
    private fun javaPackage(): RemoteFile? = try {
        RandomAccessFile(launcher, "r").use {
            it.seek(ELF_MACHINE_OFFSET)
            parts.java[it.read() or (it.read() shl 8)]
        }
    } catch (_: IOException) {
        null
    }

    private fun partFile(file: RemoteFile) = File(downloadsDir, "${file.sha256.take(16)}.part")

    private fun missing(file: RemoteFile) = (file.bytes - partFile(file).length()).coerceIn(0, file.bytes)

    /** Lo que queda por descargar. */
    fun pendingBytes(): Long {
        val java = if (javaReady()) 0L else missing(javaPackage() ?: parts.java.values.first())
        return java + if (gameReady()) 0L else missing(parts.minecraft) + parts.fabric.sumOf(::missing)
    }

    /**
     * Descarga e instala lo que falte. Se puede llamar las veces que haga falta: sigue donde se quedó. Si algo falla lanza
     * [IOException] con el motivo listo para enseñar; si se cancela, [CancelledException].
     */
    fun install(cancelled: () -> Boolean, onProgress: (Progress) -> Unit) {
        // Dos servidores que se crean a la vez: el segundo espera y se encuentra todo hecho.
        while (!LOCK.tryLock(200, TimeUnit.MILLISECONDS)) if (cancelled()) throw CancelledException()
        try {
            if (isReady()) return
            val java = javaPackage() ?: throw IOException("Esta versión de la app no trae lo necesario para los servidores con mods")
            // Android no abre en ellos las bibliotecas de este Java: mejor decirlo antes de gastar 100 MB de datos.
            if (pageSize() > JAVA_PAGE) throw IOException("Este móvil usa páginas de memoria de 16 KB, y el Java que hay para Android todavía no funciona en ellos")
            val report = throttled(onProgress)
            for (dir in listOf(stage(javaDir), stage(gameDir))) SafeFiles.deleteTree(dir)
            checkSpace()
            if (!javaReady()) installJava(java, cancelled, report)
            if (!gameReady()) installGame(cancelled, report)
            // Lo descargado y, tras actualizar la app, el Minecraft de la versión anterior.
            fabricRoot.listFiles().orEmpty().filter { it != gameDir }.plus(downloadsDir).forEach { SafeFiles.deleteTree(it) }
        } finally {
            LOCK.unlock()
        }
    }

    private fun checkSpace() {
        val java = if (javaReady()) 0L else JAVA_BYTES
        val game = if (gameReady()) 0L else GAME_BYTES
        // El paquete de Java se borra antes de empezar con Minecraft: solo cuenta el momento en que más ocupan.
        val need = maxOf(
            if (java > 0) java + missing(javaPackage() ?: return) else 0L,
            java + if (game > 0) game + missing(parts.minecraft) + parts.fabric.sumOf(::missing) else 0L
        ) + SPARE_BYTES
        val free = freeBytes()
        if (free < need) {
            throw IOException("No hay sitio en el móvil: hacen falta ${need / MB} MB libres para los servidores con mods y quedan ${free / MB} MB")
        }
    }

    private fun installJava(file: RemoteFile, cancelled: () -> Boolean, report: (Progress) -> Unit) {
        val archive = partFile(file)
        download.fetch(file, archive, cancelled) { report(Progress("Descargando Java", it, file.bytes)) }
        val dir = stage(javaDir)
        preparing("Java", dir) {
            val packed = CountingStream(FileInputStream(archive)) { report(Progress("Preparando Java", it, file.bytes)) }
            XZInputStream(BufferedInputStream(packed, BUFFER)).use { TarFiles.unpack(it, dir, cancelled, ::usefulForServer) }
            for (f in listOf(JVM, "lib/modules", "lib/libjava.so", "lib/security/cacerts", "conf/security/java.security")) {
                if (!File(dir, f).isFile) throw IOException("al paquete le falta $f")
            }
            finish(dir, javaDir, file.sha256)
        }
        archive.delete()
    }

    private fun installGame(cancelled: () -> Boolean, report: (Progress) -> Unit) {
        val mc = parts.minecraft
        val mcStep = "Descargando Minecraft ${parts.minecraftVersion}"
        download.fetch(mc, partFile(mc), cancelled) { report(Progress(mcStep, it, mc.bytes)) }
        val total = parts.fabric.sumOf { it.bytes }
        var before = 0L
        for (f in parts.fabric) {
            download.fetch(f, partFile(f), cancelled) { report(Progress("Descargando Fabric", before + it, total)) }
            before += f.bytes
        }
        val dir = stage(gameDir)
        val libs = File(dir, LIBRARIES)
        preparing("Minecraft", dir) {
            if (!libs.mkdirs()) throw IOException("no se puede crear la carpeta")
            ZipFile(partFile(mc)).use { zip ->
                // Mojang mete el juego y sus librerías dentro de este archivo, con una lista: huella, nombre y ruta.
                val game = bundled(zip, "versions").single()
                val libraries = bundled(zip, "libraries").filter { usefulLibrary(it.path) }
                val bytes = (libraries + game).sumOf { it.entry.size }
                var done = 0L
                for (item in libraries + game) {
                    val target = if (item == game) File(dir, GAME_JAR) else File(libs, File(item.path).name)
                    if (cancelled()) throw CancelledException()
                    zip.getInputStream(item.entry).use { copyVerified(it, target, item.sha256) }
                    done += item.entry.size
                    report(Progress("Preparando Minecraft", done, bytes))
                }
            }
            for (f in parts.fabric) partFile(f).inputStream().use { copyVerified(it, File(libs, File(f.urls.first()).name), f.sha256) }
            dropSignature(File(dir, GAME_JAR))
            finish(dir, gameDir, gameMark())
        }
    }

    private class Bundled(val sha256: String, val path: String, val entry: java.util.zip.ZipEntry)

    private fun bundled(zip: ZipFile, kind: String): List<Bundled> {
        val list = zip.getEntry("META-INF/$kind.list") ?: throw IOException("el archivo de Minecraft no es como se esperaba")
        return zip.getInputStream(list).bufferedReader().use { it.readLines() }.filter { it.isNotBlank() }.map { line ->
            val (sha, _, path) = line.split('\t').also { if (it.size != 3) throw IOException("el archivo de Minecraft no es como se esperaba") }
            Bundled(sha, path, zip.getEntry("META-INF/$kind/$path") ?: throw IOException("al archivo de Minecraft le falta $path"))
        }
    }

    private fun copyVerified(input: InputStream, target: File, sha256: String) {
        val md = MessageDigest.getInstance("SHA-256")
        FileOutputStream(target).use { out ->
            DigestInputStream(input, md).copyTo(out, BUFFER)
            out.fd.sync()
        }
        if (md.digest().joinToString("") { "%02x".format(it) } != sha256) throw IOException("${target.name} ha llegado mal")
    }

    /** Orden que arranca el servidor de [serverDir]. Si [bridgeJar] no existe todavía, arranca sin el puente. */
    fun command(serverDir: File, heapMb: Int, bridgeJar: File): List<String> = buildList {
        // Es de la app y no de Minecraft: puede cambiar de una versión a otra sin instalar nada.
        val logConfig = File(gameDir, LOG_CONFIG)
        if (!logConfig.isFile || logConfig.readText() != LOG4J) SafeFiles.writeAtomically(logConfig, LOG4J)
        add(launcher.absolutePath)
        add(javaDir.absolutePath)
        addAll(memoryOptions(heapMb))
        // Lo pide Fabric: con Java 25, un atajo del procesador lee mal algunos textos en Base64.
        add("-XX:+UnlockDiagnosticVMOptions")
        add("-XX:-UseBASE64Intrinsics")
        // Permisos que Minecraft y sus librerías usan: sin ellos solo cambia que llenan la consola de avisos.
        add("--enable-native-access=ALL-UNNAMED")
        add("--sun-misc-unsafe-memory-access=allow")
        add("-XX:ErrorFile=${File(serverDir, "logs/java-%p.log").absolutePath}")
        add("-Duser.home=${serverDir.absolutePath}")
        add("-Djava.awt.headless=true")
        // Escucha solo donde escucha Soulshale: la entrada directa y el Wi-Fi van por IPv4.
        add("-Djava.net.preferIPv4Stack=true")
        // El otro repartidor de memoria de Netty 4.2.19 tiene un fallo de seguridad conocido (CVE-2026-147409).
        add("-Dio.netty.allocator.type=pooled")
        add("-Dlog4j.configurationFile=${logConfig.absolutePath}")
        add("-Dfabric.gameJarPath=${File(gameDir, GAME_JAR).absolutePath}")
        if (bridgeJar.isFile) add("-Dfabric.addMods=${bridgeJar.absolutePath}")
        val libraries = File(gameDir, LIBRARIES).listFiles { f -> f.name.endsWith(".jar") }.orEmpty().sortedBy { it.name }
        add("-Djava.class.path=" + libraries.joinToString(":") { it.absolutePath })
        add("--")
        add("net/fabricmc/loader/impl/launch/knot/KnotServer")
        add("nogui")
    }

    fun environment(serverDir: File, cacheDir: File): Map<String, String> = mapOf(
        "HOME" to serverDir.absolutePath,
        "TMPDIR" to cacheDir.absolutePath,
        // Java no sabe leer la zona horaria de Android: sin esto, las horas del registro y de las copias saldrían en la de Londres.
        "TZ" to TimeZone.getDefault().id
    )

    fun diskBytes(): Long = listOf(javaDir, fabricRoot, downloadsDir, stage(javaDir)).sumOf(SafeFiles::sizeBytes)

    /** Libera el sitio. Los servidores con mods se quedan como están; al arrancar uno habrá que instalarlo otra vez. */
    fun remove() {
        LOCK.lock()
        try {
            // La marca, primero: a medio borrar no puede parecer instalado.
            for (dir in listOf(javaDir, gameDir)) File(dir, MARK).delete()
            for (dir in listOf(javaDir, fabricRoot, downloadsDir, stage(javaDir))) SafeFiles.deleteTree(dir)
        } finally {
            LOCK.unlock()
        }
    }

    private fun stage(dir: File) = File(dir.parentFile, "${dir.name}.tmp")

    private fun finish(stage: File, final: File, mark: String) {
        SafeFiles.writeAtomically(File(stage, MARK), "$LAYOUT $mark")
        SafeFiles.deleteTree(final)
        if (!stage.renameTo(final)) throw IOException("no se puede cambiar el nombre de la carpeta")
    }

    /** Si algo falla, no deja ocupado el sitio de lo que llevaba hecho en [dir]. */
    private inline fun preparing(what: String, dir: File, block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            SafeFiles.deleteTree(dir)
            if (e is CancelledException) throw e
            throw IOException(
                if (VerifiedDownload.isDiskFull(e)) "No queda sitio en el móvil para $what" else "No se ha podido preparar $what: ${e.message}", e
            )
        }
    }

    /** La pantalla no necesita más de diez avisos por segundo, y cada trozo de 64 KB daría uno. */
    private fun throttled(onProgress: (Progress) -> Unit): (Progress) -> Unit {
        var step = ""
        var last = 0L
        return { p ->
            val now = System.nanoTime()
            if (p.step != step || p.done == p.total || now - last > 100_000_000L) {
                step = p.step
                last = now
                onProgress(p)
            }
        }
    }

    private class CountingStream(private val input: InputStream, private val onRead: (Long) -> Unit) : InputStream() {
        private var count = 0L

        override fun read(): Int = input.read().also { if (it >= 0) onRead(++count) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also {
            if (it > 0) {
                count += it
                onRead(count)
            }
        }

        override fun close() = input.close()
    }

    companion object {
        private val LOCK = ReentrantLock()
        private const val MB = 1024L * 1024L
        private const val BUFFER = 64 * 1024

        /** Subirlo si cambia lo que se guarda en disco: obliga a instalar otra vez. */
        private const val LAYOUT = 1
        private const val MARK = ".listo"
        private const val JVM = "lib/server/libjvm.so"
        private const val GAME_JAR = "server.jar"
        private const val LIBRARIES = "libraries"
        private const val LOG_CONFIG = "log4j2.xml"
        private const val ELF_MACHINE_OFFSET = 18L
        private const val JAVA_PAGE = 4096L

        /** Lo que ocupan ya instalados, y un margen para que el móvil no se quede a cero. */
        private const val JAVA_BYTES = 150 * MB
        private const val GAME_BYTES = 74 * MB
        private const val SPARE_BYTES = 60 * MB

        /** De Java se queda fuera lo que solo sirve para programar o para dibujar en una pantalla. */
        internal fun usefulForServer(path: String): Boolean =
            NOT_FOR_SERVER.none { if (it.endsWith("/")) path.startsWith(it) else path == it } && !path.startsWith("lib/psfont") && !path.startsWith("lib/fontconfig")

        private val NOT_FOR_SERVER = listOf(
            "bin/", "legal/", "man/", "include/", "lib/fonts/", "lib/jfr/", "lib/ct.sym", "lib/jrt-fs.jar", "lib/src.zip", "lib/jexec",
            "lib/jspawnhelper", "lib/libawt_xawt.so", "lib/libjawt.so", "lib/libjdwp.so", "lib/libdt_socket.so", "lib/libjsound.so", "lib/libsplashscreen.so"
        )

        /** Estas traen código de escritorio, que en Android no se puede cargar. Sin ellas el servidor usa la red normal de Java. */
        internal fun usefulLibrary(path: String): Boolean = NATIVE_LIBRARY.find(path) == null

        private val NATIVE_LIBRARY = Regex("""-(linux|osx|windows)-[a-z0-9_]+\.jar$""")

        /**
         * Quita del índice de un ZIP las entradas de su firma. El juego viene firmado archivo por archivo y Java lo comprobaría todo en
         * cada arranque: sin eso gasta un 20 % menos de procesador al arrancar y unos 40 MB menos. La huella ya se ha comprobado aquí.
         */
        internal fun dropSignature(jar: File) {
            RandomAccessFile(jar, "rw").use { f ->
                val tail = ByteArray(minOf(f.length(), 65_557L).toInt())
                f.seek(f.length() - tail.size)
                f.readFully(tail)
                val end = (tail.size - 22 downTo 0).firstOrNull { le(tail, it).int == 0x06054b50 } ?: throw IOException("${jar.name} no es un ZIP")
                val size = le(tail, end + 12).int
                val start = le(tail, end + 16).int.toLong() and 0xffffffffL
                val index = ByteArray(size)
                f.seek(start)
                f.readFully(index)
                val kept = java.io.ByteArrayOutputStream(size)
                var count = 0
                var p = 0
                while (p < size) {
                    val head = le(index, p)
                    if (head.int != 0x02014b50) throw IOException("${jar.name} tiene un índice que no se entiende")
                    val nameLength = head.getShort(p + 28).toInt() and 0xffff
                    val length = 46 + nameLength + (head.getShort(p + 30).toInt() and 0xffff) + (head.getShort(p + 32).toInt() and 0xffff)
                    if (!SIGNATURE.matches(String(index, p + 46, nameLength, Charsets.UTF_8))) {
                        kept.write(index, p, length)
                        count++
                    }
                    p += length
                }
                val foot = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
                foot.putInt(0x06054b50).putInt(0).putShort(count.toShort()).putShort(count.toShort()).putInt(kept.size()).putInt(start.toInt())
                f.seek(start)
                f.write(kept.toByteArray())
                f.write(foot.array())
                f.setLength(f.filePointer)
                f.fd.sync()
            }
        }

        private fun le(b: ByteArray, at: Int): ByteBuffer = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).also { it.position(at) }

        private val SIGNATURE = Regex("""META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))""")

        /**
         * Igual que el registro de Minecraft, sin lo que solo usa su ventana ni las cien líneas que suelta al no poder leer el hardware de
         * Android. Lo que va detrás de un salto de línea sale sangrado, también en los errores: puede venir de un jugador (el nombre de un
         * arma) y así no se confunde con una línea de verdad. Lo mismo hace Soulshale. Tampoco se apunta a quien llama y no entra, y hay un
         * tope por línea y por archivo: quien recorre internet probando servidores podía llenar el móvil.
         */
        private val LOG4J = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Configuration status="WARN">
                <Appenders>
                    <Console name="Consola" target="SYSTEM_OUT">
                        <PatternLayout pattern="[%d{HH:mm:ss}] [%t/%level]: %.-16000replace{%msg{nolookups}%notEmpty{%n%ex}}{[\r\n]+}{&#10;    }%n"/>
                    </Console>
                    <RollingRandomAccessFile name="Archivo" fileName="logs/latest.log" filePattern="logs/%d{yyyy-MM-dd}-%i.log.gz">
                        <PatternLayout pattern="[%d{HH:mm:ss}] [%t/%level]: %.-16000replace{%msg{nolookups}%notEmpty{%n%ex}}{[\r\n]+}{&#10;    }%n"/>
                        <Policies>
                            <TimeBasedTriggeringPolicy/>
                            <OnStartupTriggeringPolicy/>
                            <SizeBasedTriggeringPolicy size="8 MB"/>
                        </Policies>
                        <DefaultRolloverStrategy max="10">
                            <Delete basePath="logs" maxDepth="1">
                                <IfFileName glob="*.log.gz"/>
                                <IfAccumulatedFileCount exceeds="20"/>
                            </Delete>
                        </DefaultRolloverStrategy>
                    </RollingRandomAccessFile>
                </Appenders>
                <Loggers>
                    <Logger name="net.minecraft.SystemReport" level="error"/>
                    <Logger name="oshi" level="error"/>
                    <Logger name="net.minecraft.server.network.ServerLoginPacketListenerImpl" level="off"/>
                    <Logger name="net.minecraft.network.Connection" level="error"/>
                    <Root level="info">
                        <MarkerFilter marker="NETWORK_PACKETS" onMatch="DENY" onMismatch="NEUTRAL"/>
                        <AppenderRef ref="Consola"/>
                        <AppenderRef ref="Archivo"/>
                    </Root>
                </Loggers>
            </Configuration>
        """.trimIndent() + "\n"

        /** Elegidas midiendo en Android con 12 mods ligeros y tres jugadores: la comparación está en native/lanzador-java/LEEME.md. */
        internal fun memoryOptions(heapMb: Int): List<String> = listOf(
            "-Xms64m",
            "-Xmx${heapMb}m",
            // Ocupa lo mismo que el recolector más sencillo, y sus pausas son de décimas de segundo, no de uno o dos segundos.
            "-XX:+UseG1GC",
            "-XX:MaxGCPauseMillis=100",
            "-XX:ParallelGCThreads=4",
            "-XX:ConcGCThreads=1",
            // Lo que no usa se lo devuelve al móvil. A los cinco minutos sin nada que limpiar (vacío y en pausa) hace una limpieza a fondo:
            // con alguien dentro nunca pasan cinco minutos, así que nadie nota ese parón.
            "-XX:MinHeapFreeRatio=10",
            "-XX:MaxHeapFreeRatio=30",
            "-XX:G1PeriodicGCInterval=300000",
            "-XX:-G1PeriodicGCInvokesConcurrent",
            "-XX:+UseCompactObjectHeaders",
            // Compilar a fondo cuesta más al arrancar, pero después cada ciclo del juego gasta un 40 % menos de procesador.
            "-XX:CICompilerCount=2",
            "-XX:ReservedCodeCacheSize=96m",
            // Sin esto hace cuatro limpiezas completas mientras carga las clases del juego.
            "-XX:MetaspaceSize=192m",
            "-XX:-UsePerfData",
            "-XX:-UseContainerSupport",
            // Hilos que generan terreno. Con más, en un móvil, se lo quitan al propio juego.
            "-Dmax.bg.threads=3"
        )

        /** Lo que ocupa Java aparte del montón: las clases del juego y de los mods, su código compilado, los hilos… */
        fun overheadMb(modCount: Int): Int = 250 + 2 * modCount

        /**
         * Montón que conviene con esos mods, sin pasar de lo que el móvil puede dar. El proceso ocupa eso más [overheadMb].
         * [givenMb]: lo que ya tienen los otros servidores encendidos.
         */
        fun recommendedHeapMb(totalRamMb: Int, availRamMb: Int, modCount: Int, givenMb: Int = 0): Int {
            val wanted = 512 + 6 * modCount
            val fits = DeviceTuning.memoryBudgetMb(totalRamMb, availRamMb, givenMb) - overheadMb(modCount)
            return minOf(wanted, fits).coerceAtLeast(MIN_HEAP_MB)
        }

        /** Por debajo de esto, un servidor con mods ligeros se pasa el tiempo limpiando memoria en cuanto entra gente. */
        const val MIN_HEAP_MB = 384
    }
}
