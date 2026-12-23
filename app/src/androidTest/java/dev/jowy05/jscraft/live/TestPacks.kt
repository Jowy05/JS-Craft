package dev.jowy05.jscraft.live

import java.io.File
import java.net.URL
import java.security.MessageDigest

/**
 * Diez datapacks de Modrinth para las pruebas: son los que más terreno y edificios añaden, y con los que salieron los fallos de memoria.
 * La app no trae ninguno.
 */
object TestPacks {
    class Pack(val slug: String, val fileName: String, val url: String, val sha512: String, val heavy: Boolean)

    val ALL = listOf(
        Pack(
            "dungeons-and-taverns", "dungeons-and-taverns.zip",
            "https://cdn.modrinth.com/data/tpehi7ww/versions/oEMI4EMf/Dungeons%20and%20Taverns%20v6.2.0.zip",
            "baadb520b0c5b8c6265291841927ad0ff7de58c814b7592e219ce7d6fa72ddb5a67f5e657413eeaa5818c3146e16087712976dae9b3dfa0d3cbae9e3672d072b",
            heavy = false
        ),
        Pack(
            "towns-and-towers", "towns-and-towers.zip",
            "https://cdn.modrinth.com/data/DjLobEOy/versions/pQmAWlaS/t_and_t-datapack-26.3.zip",
            "49d52b3dc11439d87c6b01b0cbaed9b9f15a27c1db709d66970892eeb558fbc64bc7ff160199e361a936a6f1479c438faf94576d9723c0e2eed35fca85d6896b",
            heavy = true
        ),
        Pack(
            "trek", "trek.zip",
            "https://cdn.modrinth.com/data/h2jngREY/versions/EFOWTJsX/Trek%2026.4%20B0.6.2.2.zip",
            "7030365e3cb1eda9d6a7a249d712c78ecdf7c135e377047a6eb13feef1dfefe355522beee50b1aaa233f34cc5403d76f9e75583c8620b36ed5451e317dce1e72",
            heavy = false
        ),
        Pack(
            "structory-towers", "structory-towers.zip",
            "https://cdn.modrinth.com/data/j3FONRYr/versions/ZlHUPsT8/Structory_Towers_v1.0.20%2B26.4.zip",
            "fd218bf542db7fd78e635aa04854aef68192a2653d817f08b4585c42bfcf537b4d89d192d90e7ace0a3cd0647c869da8ea676a894701efdcbf4b0095a613c2f4",
            heavy = true
        ),
        Pack(
            "structory", "structory.zip",
            "https://cdn.modrinth.com/data/aKCwCJlY/versions/8LQhE2PU/Structory_v1.3.18%2B26.4.zip",
            "b7f17abb4e3d7c2f4b559406df4d6b7bbea5cb4611953009ea8501f266262590a19cac89142edf588de0da7a71c8cd89f17fb91e410c19b41a4a734f6dc723e7",
            heavy = true
        ),
        Pack(
            "spawn-animations", "spawn-animations.zip",
            "https://cdn.modrinth.com/data/zrzYrlm0/versions/FYh6BhAO/spawnanimations-v1.11.7-mc1.17-26.4.9-datapack.zip",
            "73a3f17ed4cd3f81383874b0b24e83c785aff47ee486cdb65659d64b7aa11a4a89713273e593acc9ca362479b6a9bf5a9347ba76490c05e908b1cd741d5054db",
            heavy = false
        ),
        Pack(
            "from-the-fog", "from-the-fog.zip",
            "https://cdn.modrinth.com/data/p1WH6sHr/versions/cYef6IaH/From-The-Fog-Data-Resource-Pack-26.4-v1.11.4.zip",
            "ea7c6d2e770c779821fcdd116e54e3d7662108842df5e12934dd16b7a7525ee8a69a669cd22f7e0cc8bd6466b79f6a9946faf3492707329651bf50738ee2da35",
            heavy = false
        ),
        Pack(
            "nullscape", "nullscape.zip",
            "https://cdn.modrinth.com/data/LPjGiSO4/versions/kH65SjXk/Nullscape_v2.0.1%2B26.4.zip",
            "dbd01225f0e5a9430bff4ca9b3271a5cf6a5b6282c8fa68e4888c7cfe003eda1b5fbab2efe3819c3ccbf57d3a590c06b229ac28ed7c2b0cc609255b92a8616c0",
            heavy = true
        ),
        Pack(
            "hopo-better-underwater-ruins", "hopo-better-underwater-ruins.zip",
            "https://cdn.modrinth.com/data/BuWCQzqf/versions/Ih4smrsj/hopobetterunderwaterruins-26-4-1-2-10.zip",
            "fb861a2da53784487df6abaa435bff88ff5478e4571cdcfa0af689ddaea1a725c662427a0bb46e608dee393414df864f55d40cf8da7c92aabb1bf1ca37b12ae2",
            heavy = false
        ),
        Pack(
            "amplified-nether", "amplified-nether.zip",
            "https://cdn.modrinth.com/data/wXiGiyGX/versions/acjBwoCr/Amplified_Nether_v1.3.1%2B26.4.zip",
            "ebb9c4dd840bf0fc859be4ed868aa6caa8592cc095b21679d20de05c695c0f5ad7195a13a2de11addd5c94e61c2f44592ef8dc33beaf31b6c533a4d5ddb619f8",
            heavy = true
        )
    )

    private const val CDN = "https://cdn.modrinth.com/data"

    /** Mods ligeros de Fabric para 26.4.1. Chunky pide Fabric API, que va el primero para poder quitarlo. */
    val MODS = listOf(
        Pack(
            "fabric-api", "fabric-api-0.170.1+26.4.1.jar", "$CDN/P7dR8mSH/versions/PBs6hru1/fabric-api-0.170.1%2B26.4.1.jar",
            "376b56e67cd1fba6d07580b5fe905e7a8ae9b624aa19ea5014cee05e077c72153f50a03b6c23dc8f3f28069c86418260149201a787eb21a7aed4c07852d0f5f4", false
        ),
        Pack(
            "chunky", "Chunky-Fabric-1.5.123.jar", "$CDN/fALzjamp/versions/bxJB76HB/Chunky-Fabric-1.5.123.jar",
            "adb09d4569c920da284b905524ea04b0934d46ef7f24cbe2cf8a6cf0dd9baf104d2ecbe20f1f3d1f691a9bf1fd37e92d2294b95aa9644c404296bfbd2e1ef470", false
        ),
        Pack(
            "lithium", "lithium-fabric-0.27.1+mc26.4.jar", "$CDN/gvQqBUqZ/versions/8yeb3Imo/lithium-fabric-0.27.1%2Bmc26.4.jar",
            "fa48f8b2626f7186eb8764dd29e946f489e0b158696e69e1626a204b0036d1d95964f50f774ab18097ed4b71ffeafd6b9d1b1fb8ca10eaa1eec10d1ca2b2599a", false
        ),
        Pack(
            "ferritecore", "ferritecore-9.0.0-fabric.jar", "$CDN/uXXizFIs/versions/d5ddUdiB/ferritecore-9.0.0-fabric.jar",
            "d81fa97e11784c19d42f89c2f433831d007603dd7193cee45fa177e4a6a9c52b384b198586e04a0f7f63cd996fed713322578bde9a8db57e1188854ae5cbe584", false
        ),
        Pack(
            "fallingtree", "FallingTree-26.4.1-25.jar", "$CDN/Fb4jn8m6/versions/PSRv4vFM/FallingTree-26.4.1-25.jar",
            "c3bfcaf23c4f3e8290240b0acdc76837b8bba01bcb4c44dbd00f95bce62d68c58e8ea09e843fa6cc63d59146076f859d4b7cd6ae8e14db7f5810bf1bf1a5fe59", false
        )
    )

    /** Lo descarga y comprueba su huella. Si algo falla devuelve el motivo. */
    fun download(pack: Pack, dir: File): String? = try {
        val out = File(dir, pack.fileName)
        val md = MessageDigest.getInstance("SHA-512")
        URL(pack.url).openStream().use { i ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                    o.write(buf, 0, n)
                }
            }
        }
        if (md.digest().joinToString("") { "%02x".format(it) } == pack.sha512) null else "la huella no coincide".also { out.delete() }
    } catch (e: Exception) {
        e.toString()
    }
}
