package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.CuratedPack
import dev.jowy05.jscraft.model.CuratedSeed
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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
            description = "Terror atmosférico y misterio clásico con apariciones de Herobrine. Ojo: hace esperar al servidor a que se genere terreno, y con varios explorando se notan tirones.",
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

    /** Fichero descargable y el SHA-512 (hexadecimal) que publica Modrinth para él. */
    data class PackSource(val url: String, val sha512: String)

    /**
     * SHA-512 publicado por Modrinth para cada `fallbackUrl`, por slug. Va dentro de la app porque
     * esa URL se usa justo cuando la API no responde. Al cambiar una `fallbackUrl` hay que cambiar
     * también su hash (`files[].hashes.sha512` en https://api.modrinth.com/v2/version/<id>).
     */
    val FALLBACK_SHA512: Map<String, String> = mapOf(
        "dungeons-and-taverns" to
            "baadb520b0c5b8c6265291841927ad0ff7de58c814b7592e219ce7d6fa72ddb5a67f5e657413eeaa5818c3146e16087712976dae9b3dfa0d3cbae9e3672d072b",
        "towns-and-towers" to
            "49d52b3dc11439d87c6b01b0cbaed9b9f15a27c1db709d66970892eeb558fbc64bc7ff160199e361a936a6f1479c438faf94576d9723c0e2eed35fca85d6896b",
        "trek" to
            "7030365e3cb1eda9d6a7a249d712c78ecdf7c135e377047a6eb13feef1dfefe355522beee50b1aaa233f34cc5403d76f9e75583c8620b36ed5451e317dce1e72",
        "structory-towers" to
            "fd218bf542db7fd78e635aa04854aef68192a2653d817f08b4585c42bfcf537b4d89d192d90e7ace0a3cd0647c869da8ea676a894701efdcbf4b0095a613c2f4",
        "structory" to
            "b7f17abb4e3d7c2f4b559406df4d6b7bbea5cb4611953009ea8501f266262590a19cac89142edf588de0da7a71c8cd89f17fb91e410c19b41a4a734f6dc723e7",
        "spawn-animations" to
            "73a3f17ed4cd3f81383874b0b24e83c785aff47ee486cdb65659d64b7aa11a4a89713273e593acc9ca362479b6a9bf5a9347ba76490c05e908b1cd741d5054db",
        "from-the-fog" to
            "ea7c6d2e770c779821fcdd116e54e3d7662108842df5e12934dd16b7a7525ee8a69a669cd22f7e0cc8bd6466b79f6a9946faf3492707329651bf50738ee2da35",
        "nullscape" to
            "dbd01225f0e5a9430bff4ca9b3271a5cf6a5b6282c8fa68e4888c7cfe003eda1b5fbab2efe3819c3ccbf57d3a590c06b229ac28ed7c2b0cc609255b92a8616c0",
        "hopo-better-underwater-ruins" to
            "fb861a2da53784487df6abaa435bff88ff5478e4571cdcfa0af689ddaea1a725c662427a0bb46e608dee393414df864f55d40cf8da7c92aabb1bf1ca37b12ae2",
        "amplified-nether" to
            "ebb9c4dd840bf0fc859be4ed868aa6caa8592cc095b21679d20de05c695c0f5ad7195a13a2de11addd5c94e61c2f44592ef8dc33beaf31b6c533a4d5ddb619f8"
    )

    /** URL de reserva del pack con su hash, o null si no hay hash con el que comprobarla. */
    fun fallbackSource(pack: CuratedPack): PackSource? =
        FALLBACK_SHA512[pack.slug]?.takeIf(::isSha512)?.let { PackSource(pack.fallbackUrl, it) }

    /** Último ZIP para 26.4.1 / 26.4 según la API de Modrinth, o null si no responde o no hay ninguno. */
    private fun resolveLatestSource(pack: CuratedPack): PackSource? {
        return try {
            val apiUrl = "https://api.modrinth.com/v2/project/${pack.slug}/version?loaders=%5B%22datapack%22%5D"
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                if (conn.responseCode != 200) return null
                selectSource(conn.inputStream.bufferedReader().use { it.readText() })
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Elige el ZIP de la respuesta de `/project/<slug>/version`: primero 26.4.1 y, si no hay, 26.4 o 26.3.
     * Los ficheros sin un SHA-512 válido se descartan, porque no se podrían comprobar.
     */
    fun selectSource(versionsJson: String): PackSource? {
        val arr = JSONArray(versionsJson)
        var fallback264: PackSource? = null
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
            var source: PackSource? = null
            for (f in 0 until files.length()) {
                val fo = files.optJSONObject(f) ?: continue
                val url = fo.optString("url")
                val sha512 = fo.optJSONObject("hashes")?.optString("sha512").orEmpty()
                if (fo.optString("filename").endsWith(".zip", true) && url.startsWith("https://") && isSha512(sha512)) {
                    source = PackSource(url, sha512)
                    if (fo.optBoolean("primary", false)) break
                }
            }
            if (source == null) continue
            if (has2641) return source
            if (fallback264 == null) fallback264 = source
        }
        return fallback264
    }

    /**
     * Descarga un datapack en [datapacksDir]. Solo se instala si su SHA-512 es el que publica Modrinth,
     * tanto con la URL de la API como con la de reserva.
     */
    fun downloadPack(pack: CuratedPack, datapacksDir: File): Pair<Boolean, String> =
        installFirstValid(pack, datapacksDir, listOfNotNull(resolveLatestSource(pack), fallbackSource(pack)), ::fetch)

    /**
     * Prueba [sources] en orden e instala el primero que supera la comprobación. Lo que no la supera se
     * borra, y el pack que ya estuviera instalado no se toca. [fetch] descarga una URL en un fichero y
     * lanza una excepción si falla.
     */
    fun installFirstValid(
        pack: CuratedPack,
        datapacksDir: File,
        sources: List<PackSource>,
        fetch: (String, File) -> Unit
    ): Pair<Boolean, String> {
        datapacksDir.mkdirs()
        val target = File(datapacksDir, pack.fileName)
        val temp = File(datapacksDir, ".${pack.fileName}.part")
        var rejected = false
        try {
            for (source in sources.distinct()) {
                try {
                    fetch(source.url, temp)
                    if (!sha512Of(temp).equals(source.sha512, ignoreCase = true)) {
                        rejected = true
                        continue
                    }
                    if (ServerRepository.isDatapackZip(temp)) {
                        val kb = temp.length() / 1024
                        SafeFiles.moveReplacing(temp, target)
                        return true to "${pack.title} instalado ($kb KB)"
                    }
                } catch (_: Exception) {
                    // Se prueba con la siguiente URL.
                }
            }
        } finally {
            temp.delete()
        }
        return false to if (rejected) {
            "${pack.title} no se ha instalado: el archivo descargado no coincide con el de Modrinth"
        } else {
            "No se pudo descargar ${pack.title} (revisa el Wi-Fi)"
        }
    }

    private fun fetch(url: String, dest: File) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 8000
            readTimeout = 25000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(dest).use { out -> input.copyTo(out, 16 * 1024) }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun isSha512(hex: String): Boolean =
        hex.length == 128 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun sha512Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-512")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
