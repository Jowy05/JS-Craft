package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.CuratedPack
import dev.jowy05.jscraft.model.CuratedSeed
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Curated catalog of the Top 10 most-downloaded Modrinth datapacks verified for Minecraft 26.4/26.4.1
 * (100% compatible with Vanilla Soulshale — friends join with zero client mods)
 * plus curated Minecraft 26.4.1 seeds.
 */
object ModrinthCatalog {
    private const val USER_AGENT = "Jowy05/JS-Craft/0.3.0 (Android Soulshale Host)"

    val TOP_10_PACKS: List<CuratedPack> = listOf(
        CuratedPack(
            rank = 1,
            slug = "dungeons-and-taverns",
            title = "Dungeons and Taverns",
            downloadsLabel = "22,8 M",
            sizeLabel = "21,4 MB",
            description = "Mazmorras, tabernas, fuertes y estructuras nuevas por todo el mundo.",
            fallbackUrl = "https://cdn.modrinth.com/data/tpehi7ww/versions/oEMI4EMf/Dungeons%20and%20Taverns%20v6.2.0.zip",
            fileName = "dungeons-and-taverns.zip",
            defaultSelected = false
        ),
        CuratedPack(
            rank = 2,
            slug = "towns-and-towers",
            title = "Towns and Towers",
            downloadsLabel = "19,5 M",
            sizeLabel = "3,1 MB",
            description = "Aldeas mejoradas, torres de saqueadores y barcos en todos los biomas.",
            fallbackUrl = "https://cdn.modrinth.com/data/DjLobEOy/versions/pQmAWlaS/t_and_t-datapack-26.3.zip",
            fileName = "towns-and-towers.zip",
            defaultSelected = true
        ),
        CuratedPack(
            rank = 3,
            slug = "trek",
            title = "Trek",
            downloadsLabel = "13,2 M",
            sizeLabel = "5,8 MB",
            description = "Más de 100 estructuras vanilla-friendly para incentivar la exploración.",
            fallbackUrl = "https://cdn.modrinth.com/data/h2jngREY/versions/EFOWTJsX/Trek%2026.4%20B0.6.2.2.zip",
            fileName = "trek.zip",
            defaultSelected = false
        ),
        CuratedPack(
            rank = 4,
            slug = "structory-towers",
            title = "Structory: Towers",
            downloadsLabel = "10,5 M",
            sizeLabel = "473 KB",
            description = "Torres temáticas con botín repartidas por cada bioma.",
            fallbackUrl = "https://cdn.modrinth.com/data/j3FONRYr/versions/ZlHUPsT8/Structory_Towers_v1.0.20%2B26.4.zip",
            fileName = "structory-towers.zip",
            defaultSelected = true
        ),
        CuratedPack(
            rank = 5,
            slug = "structory",
            title = "Structory",
            downloadsLabel = "9,9 M",
            sizeLabel = "1,2 MB",
            description = "Ruinas, cabañas, puentes y pequeñas estructuras con historia.",
            fallbackUrl = "https://cdn.modrinth.com/data/aKCwCJlY/versions/8LQhE2PU/Structory_v1.3.18%2B26.4.zip",
            fileName = "structory.zip",
            defaultSelected = true
        ),
        CuratedPack(
            rank = 6,
            slug = "spawn-animations",
            title = "Spawn Animations",
            downloadsLabel = "7,5 M",
            sizeLabel = "205 KB",
            description = "Animación al aparecer: los mobs hostiles salen cavando del suelo.",
            fallbackUrl = "https://cdn.modrinth.com/data/zrzYrlm0/versions/FYh6BhAO/spawnanimations-v1.11.7-mc1.17-26.4.9-datapack.zip",
            fileName = "spawn-animations.zip",
            defaultSelected = false
        ),
        CuratedPack(
            rank = 7,
            slug = "from-the-fog",
            title = "From The Fog",
            downloadsLabel = "6,2 M",
            sizeLabel = "19,8 MB",
            description = "Terror atmosférico y misterio clásico con apariciones de Herobrine.",
            fallbackUrl = "https://cdn.modrinth.com/data/p1WH6sHr/versions/cYef6IaH/From-The-Fog-Data-Resource-Pack-26.4-v1.11.4.zip",
            fileName = "from-the-fog.zip",
            defaultSelected = false
        ),
        CuratedPack(
            rank = 8,
            slug = "nullscape",
            title = "Nullscape",
            downloadsLabel = "6,1 M",
            sizeLabel = "250 KB",
            description = "Rediseño espectacular de The End con nuevos biomas y terreno vertical.",
            fallbackUrl = "https://cdn.modrinth.com/data/LPjGiSO4/versions/kH65SjXk/Nullscape_v2.0.1%2B26.4.zip",
            fileName = "nullscape.zip",
            defaultSelected = true
        ),
        CuratedPack(
            rank = 9,
            slug = "hopo-better-underwater-ruins",
            title = "Hopo Better Underwater Ruins",
            downloadsLabel = "2,8 M",
            sizeLabel = "702 KB",
            description = "Ruinas submarinas ampliadas y cofres del tesoro en el océano.",
            fallbackUrl = "https://cdn.modrinth.com/data/BuWCQzqf/versions/Ih4smrsj/hopobetterunderwaterruins-26-4-1-2-10.zip",
            fileName = "hopo-better-underwater-ruins.zip",
            defaultSelected = false
        ),
        CuratedPack(
            rank = 10,
            slug = "amplified-nether",
            title = "Amplified Nether",
            downloadsLabel = "2,5 M",
            sizeLabel = "87 KB",
            description = "Nether vertical con el doble de altura (256 bloques) y terreno épico.",
            fallbackUrl = "https://cdn.modrinth.com/data/wXiGiyGX/versions/acjBwoCr/Amplified_Nether_v1.3.1%2B26.4.zip",
            fileName = "amplified-nether.zip",
            defaultSelected = true
        )
    )

    val CURATED_SEEDS: List<CuratedSeed> = listOf(
        CuratedSeed(
            name = "Aldea en el spawn (26.4.1)",
            seed = "4294967477179017795",
            description = "Apareces justo al lado de una aldea completa con recursos desde el minuto 1."
        ),
        CuratedSeed(
            name = "Aldea + Pradera y Bosque",
            seed = "-7047992820341835852",
            description = "Spawn limpio con aldea cercana, llanuras amplias para construir y cuevas ricas."
        ),
        CuratedSeed(
            name = "Valle de Cerezos (Cherry Grove)",
            seed = "1691256543523180978",
            description = "Anillo de montañas con bosque de cerezos rodeando un valle perfecto para base."
        ),
        CuratedSeed(
            name = "Isla de Supervivencia",
            seed = "-3986431919820767085",
            description = "Isla rodeada de océano con madera, arena y monumento oceánico cercano."
        ),
        CuratedSeed(
            name = "Picos Nevados y Aldea Alpina",
            seed = "8624896",
            description = "Montañas heladas espectaculares con aldeas en el valle y cuevas profundas."
        ),
        CuratedSeed(
            name = "Biomas variados para grupo",
            seed = "5552202641",
            description = "Llanura, taiga, desierto y jungla accesibles a pocos minutos del spawn."
        )
    )

    /**
     * Queries Modrinth API for the latest 26.4.1 / 26.4 datapack zip URL, falling back to the
     * verified CDN URL if offline or rate-limited.
     */
    fun resolveDownloadUrl(pack: CuratedPack): String {
        return try {
            val apiUrl = "https://api.modrinth.com/v2/project/${pack.slug}/version?loaders=%5B%22datapack%22%5D"
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (conn.responseCode != 200) {
                conn.disconnect()
                return pack.fallbackUrl
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val arr = JSONArray(body)
            var bestUrl: String? = null
            var fallback264: String? = null
            for (i in 0 until arr.length()) {
                val ver = arr.optJSONObject(i) ?: continue
                val gvs = ver.optJSONArray("game_versions") ?: continue
                var has2641 = false
                var has264 = false
                for (g in 0 until gvs.length()) {
                    val v = gvs.optString(g)
                    if (v == "26.4.1") has2641 = true
                    if (v.startsWith("26.4") || v == "26.3") has264 = true
                }
                if (!has2641 && !has264) continue
                val files = ver.optJSONArray("files") ?: continue
                var zipUrl: String? = null
                for (f in 0 until files.length()) {
                    val fo = files.optJSONObject(f) ?: continue
                    val fn = fo.optString("filename")
                    val u = fo.optString("url")
                    if (fn.endsWith(".zip", true) && u.startsWith("https://")) {
                        zipUrl = u
                        if (fo.optBoolean("primary", false)) break
                    }
                }
                if (zipUrl != null) {
                    if (has2641) {
                        bestUrl = zipUrl
                        break
                    } else if (fallback264 == null) {
                        fallback264 = zipUrl
                    }
                }
            }
            bestUrl ?: fallback264 ?: pack.fallbackUrl
        } catch (_: Exception) {
            pack.fallbackUrl
        }
    }

    /**
     * Downloads a curated Modrinth datapack zip safely into [datapacksDir], validating ZIP header.
     */
    fun downloadPack(pack: CuratedPack, datapacksDir: File): Pair<Boolean, String> {
        datapacksDir.mkdirs()
        val target = File(datapacksDir, pack.fileName)
        val temp = File(datapacksDir, ".${pack.fileName}.part")
        val urlsToTry = listOf(resolveDownloadUrl(pack), pack.fallbackUrl).distinct()

        for (urlStr in urlsToTry) {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 8000
                    readTimeout = 25000
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                if (conn.responseCode !in 200..299) {
                    conn.disconnect()
                    continue
                }
                var totalBytes = 0L
                BufferedInputStream(conn.inputStream).use { input ->
                    val magic = ByteArray(4)
                    val firstRead = input.read(magic)
                    val isZip = firstRead == 4 &&
                        magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
                        (magic[2] == 0x03.toByte() || magic[2] == 0x05.toByte())
                    if (!isZip) {
                        conn.disconnect()
                        return@use
                    }
                    FileOutputStream(temp).use { out ->
                        out.write(magic, 0, firstRead)
                        totalBytes += firstRead
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            totalBytes += n
                        }
                    }
                }
                conn.disconnect()
                if (temp.exists() && totalBytes >= 100) {
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                    return true to "${pack.title} instalado (${totalBytes / 1024} KB)"
                }
            } catch (_: Exception) {
                temp.delete()
            }
        }
        temp.delete()
        return false to "No se pudo descargar ${pack.title} (revisa el Wi-Fi)"
    }
}
