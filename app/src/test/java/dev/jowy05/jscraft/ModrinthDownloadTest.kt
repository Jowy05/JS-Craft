package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.ModrinthCatalog
import dev.jowy05.jscraft.core.ModrinthCatalog.PackSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Comprobación del SHA-512 de Modrinth antes de instalar un datapack. */
class ModrinthDownloadTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val pack = ModrinthCatalog.TOP_10_PACKS.first()
    private val api = "https://cdn.modrinth.com/api.zip"
    private val reserve = "https://cdn.modrinth.com/reserva.zip"

    private fun datapack(content: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("pack.mcmeta"))
            z.write(content.toByteArray())
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun sha512(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-512").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Red simulada: una URL que no está en [files] falla como si no hubiera conexión. */
    private fun install(sources: List<PackSource>, files: Map<String, ByteArray>): Pair<Boolean, String> =
        ModrinthCatalog.installFirstValid(pack, tmp.root, sources) { url, dest ->
            dest.writeBytes(files[url] ?: throw IOException("sin conexión"))
        }

    private fun installed() = File(tmp.root, pack.fileName)
    private fun filesLeft() = tmp.root.list()!!.toList()

    @Test
    fun correctFileIsInstalled() {
        val good = datapack("bueno")
        val (ok, _) = install(listOf(PackSource(api, sha512(good).uppercase())), mapOf(api to good))
        assertTrue(ok)
        assertArrayEquals(good, installed().readBytes())
        assertEquals(listOf(pack.fileName), filesLeft())
    }

    @Test
    fun alteredFileIsRejectedAndDeleted() {
        // Es un datapack válido, así que solo el hash puede descubrir el cambio.
        val (ok, msg) = install(
            listOf(PackSource(api, sha512(datapack("bueno")))),
            mapOf(api to datapack("alterado"))
        )
        assertFalse(ok)
        assertTrue(msg, msg.contains("no coincide"))
        assertEquals(emptyList<String>(), filesLeft())
    }

    @Test
    fun alteredFileKeepsThePackAlreadyInstalled() {
        val previous = datapack("anterior")
        installed().writeBytes(previous)
        val (ok, _) = install(
            listOf(PackSource(api, sha512(datapack("bueno")))),
            mapOf(api to datapack("alterado"))
        )
        assertFalse(ok)
        assertArrayEquals(previous, installed().readBytes())
        assertEquals(listOf(pack.fileName), filesLeft())
    }

    @Test
    fun reserveUrlIsCheckedAgainstItsOwnHash() {
        val latest = datapack("api")
        val old = datapack("reserva")
        val sources = listOf(PackSource(api, sha512(latest)), PackSource(reserve, sha512(old)))

        // La API da un archivo alterado y la reserva uno correcto: se instala la reserva.
        assertTrue(install(sources, mapOf(api to datapack("alterado"), reserve to old)).first)
        assertArrayEquals(old, installed().readBytes())
        installed().delete()

        // El hash de la API no vale para la reserva.
        assertFalse(install(sources, mapOf(reserve to latest)).first)
        assertEquals(emptyList<String>(), filesLeft())
    }

    @Test
    fun connectionFailureIsNotReportedAsAlteredFile() {
        val (ok, msg) = install(listOf(PackSource(api, sha512(datapack("bueno")))), emptyMap())
        assertFalse(ok)
        assertTrue(msg, msg.contains("Wi-Fi"))
    }

    @Test
    fun everyReserveUrlHasItsOwnHash() {
        val hashes = ModrinthCatalog.TOP_10_PACKS.map { p ->
            val source = ModrinthCatalog.fallbackSource(p)
            assertEquals("Falta el SHA-512 de ${p.slug}", p.fallbackUrl, source?.url)
            source!!.sha512
        }
        assertEquals(hashes.size, hashes.toSet().size)
    }

    private fun version(game: String, vararg files: String) =
        """{"game_versions":["$game"],"files":[${files.joinToString(",")}]}"""

    private fun file(name: String, sha512: String?, primary: Boolean = true): String {
        val hashes = if (sha512 == null) """{"sha1":"abc"}""" else """{"sha1":"abc","sha512":"$sha512"}"""
        return """{"filename":"$name","url":"https://cdn.modrinth.com/$name","primary":$primary,"hashes":$hashes}"""
    }

    @Test
    fun apiHashBelongsToTheChosenFile() {
        val a = "a".repeat(128)
        val b = "b".repeat(128)
        val json = "[" + version("26.4", file("viejo.zip", a)) + "," +
            version("26.4.1", file("extra.zip", a, primary = false), file("bueno.zip", b)) + "]"
        assertEquals(PackSource("https://cdn.modrinth.com/bueno.zip", b), ModrinthCatalog.selectSource(json))
    }

    @Test
    fun apiFileWithoutValidHashIsDiscarded() {
        assertNull(ModrinthCatalog.selectSource("[" + version("26.4.1", file("x.zip", null)) + "]"))
        assertNull(ModrinthCatalog.selectSource("[" + version("26.4.1", file("x.zip", "1234")) + "]"))
    }
}
