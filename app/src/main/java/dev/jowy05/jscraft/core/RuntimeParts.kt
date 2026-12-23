package dev.jowy05.jscraft.core

/**
 * Lo que descarga el móvil para los servidores con mods, con la dirección y la huella de cada archivo fijas aquí.
 *
 * Para cambiar de versión: la dirección y el SHA-1 de Minecraft salen del manifiesto oficial
 * (https://piston-meta.mojang.com/mc/game/version_manifest_v2.json), y las librerías de Fabric, de
 * https://meta.fabricmc.net/v2/versions/loader/<minecraft>/<cargador>/server/json. El SHA-256 se calcula sobre el archivo ya comprobado.
 */
class RuntimeParts(
    val minecraftVersion: String,
    /** Java para cada arquitectura: la clave es el número de máquina que llevan sus archivos ELF. */
    val java: Map<Int, RemoteFile>,
    val minecraft: RemoteFile,
    val fabric: List<RemoteFile>
) {
    companion object {
        const val ELF_ARM64 = 183
        const val ELF_X86_64 = 62

        private const val LOADER = "0.20.1"

        /**
         * OpenJDK 25.0.5 para Android, el que usan los lanzadores de Minecraft Java. Su página no guarda las versiones viejas: si
         * algún día cambia el archivo, la huella deja de casar y se usa la copia del propio proyecto.
         */
        private fun java(abi: String, bytes: Long, sha256: String) = RemoteFile(
            "Java",
            listOf(
                "https://github.com/AngelAuraMC/angelauramc-openjdk-build/releases/download/download_jre25/jre25-android-$abi.tar.xz",
                "https://github.com/Jowy05/JS-Craft/releases/download/java25/jre25-android-$abi.tar.xz"
            ),
            bytes,
            sha256
        )

        private fun fabric(path: String, bytes: Long, sha256: String) =
            RemoteFile("Fabric", listOf("https://maven.fabricmc.net/$path"), bytes, sha256)

        val OFFICIAL = RuntimeParts(
            minecraftVersion = "26.4.1",
            java = mapOf(
                ELF_ARM64 to java("arm64", 38_031_580, "d3eb7afe2240c26728a1bb440502c5f18ac3883e932d202dd7f0c9bcbbce4c37"),
                ELF_X86_64 to java("x86_64", 39_061_384, "7fca862ee1b2d5fe23cd9c9c3d9b7ad3c241947ad1a6cc9464ef2e674867105d")
            ),
            minecraft = RemoteFile(
                "Minecraft",
                listOf("https://piston-data.mojang.com/v1/objects/20079a472e74225dc17f924ae69eb7710b372f58/server.jar"),
                64_187_408,
                "ca9ff6a1b27e603d4abb3660eb00884019675471f8cfe99a4f4659d2c79ffa96"
            ),
            fabric = listOf(
                fabric("net/fabricmc/fabric-loader/$LOADER/fabric-loader-$LOADER.jar", 1_988_880, "d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad"),
                fabric("net/fabricmc/sponge-mixin/0.17.5+mixin.0.8.7/sponge-mixin-0.17.5+mixin.0.8.7.jar", 1_551_593, "03f0065023bfc3045d71bfb99872451d9ad5a0800a5a0dac34ab8c7d5c134f5d"),
                fabric("org/ow2/asm/asm/9.10.1/asm-9.10.1.jar", 126_151, "ed825d10ab1399c8c0cb669e688cf0c8c82629b4c8399b58352b68e92ca10fcb"),
                fabric("org/ow2/asm/asm-analysis/9.10.1/asm-analysis-9.10.1.jar", 35_140, "dede75a21306b65974ecd8f87114ff6970f09fb794157a4ca09ab25c888c2bfc"),
                fabric("org/ow2/asm/asm-commons/9.10.1/asm-commons-9.10.1.jar", 74_840, "6d0abefb7cbf972ea16edb37ec14835372505063a45f976ab7ea889ed9497895"),
                fabric("org/ow2/asm/asm-tree/9.10.1/asm-tree-9.10.1.jar", 51_958, "3dfb0d5b6a106cd40b5b250e39935fbf2f927f4477546a5369a3ac609cf0506b"),
                fabric("org/ow2/asm/asm-util/9.10.1/asm-util-9.10.1.jar", 95_628, "1bb99d091fba2597dc6d51193e9bbcf0d8447e7ed96bd8f0198b18152f09655c")
            )
        )
    }
}
