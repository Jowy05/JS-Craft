package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.PlayerStatsEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Reads Vanilla / Soulshale player statistics directly from disk without touching the core
 * or adding RAM overhead to the server process.
 * Supports both Soulshale/MC 26.x (`world/players/stats/<uuid>.json`) and Anvil (`world/stats/<uuid>.json`).
 */
object WorldStatsReader {

    fun loadHallOfFame(serverDir: File, knownUuidNames: Map<String, String> = emptyMap()): List<PlayerStatsEntry> {
        val uuidToName = HashMap<String, String>()
        for ((u, n) in knownUuidNames) {
            uuidToName[u.lowercase(Locale.ROOT)] = n
        }

        // Resolve player names from usercache.json, ops.json, whitelist.json
        for (jsonFileName in listOf(PlayerIdentities.OLD_NAMES_FILE, "usercache.json", "ops.json", "whitelist.json")) {
            val f = File(serverDir, jsonFileName)
            if (!f.exists()) continue
            try {
                val arr = foreignJsonArray(f.readSmall())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val uuid = o.optString("uuid").trim().lowercase(Locale.ROOT)
                    val name = o.optString("name").trim()
                    if (uuid.isNotEmpty() && name.isNotEmpty()) {
                        uuidToName[uuid] = name
                    }
                }
            } catch (_: Exception) {
            }
        }

        val statsDirs = listOf(
            File(serverDir, "world/players/stats"),
            File(serverDir, "world/stats")
        )
        val byUuid = LinkedHashMap<String, PlayerStatsEntry>()
        for (dir in statsDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json", true) } ?: continue
            for (f in files) {
                if (f.length() > 4L * 1024L * 1024L) continue
                val uuid = f.nameWithoutExtension.lowercase(Locale.ROOT)
                if (byUuid.containsKey(uuid)) continue
                val displayName = uuidToName[uuid] ?: "Jugador-${uuid.take(6)}"
                try {
                    parseStatsJson(uuid, displayName, f.readText())?.let { byUuid[uuid] = it }
                } catch (_: Exception) {
                }
            }
        }

        return byUuid.values.sortedWith(
            compareByDescending<PlayerStatsEntry> { it.playTimeMinutes }
                .thenByDescending { it.blocksMined }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun parseStatsJson(uuid: String, playerName: String, jsonText: String): PlayerStatsEntry? {
        if (!jsonText.contains("\"stats\"")) return null
        val custom = extractSectionNumbers(jsonText, "minecraft:custom")
        val mined = extractSectionNumbers(jsonText, "minecraft:mined")
        val killed = extractSectionNumbers(jsonText, "minecraft:killed")
        if (custom.isEmpty() && mined.isEmpty() && killed.isEmpty()) {
            // Still valid empty stats file if it contains an empty stats object
            if (!jsonText.contains("{")) return null
        }

        val playTicks = (custom["minecraft:play_time"]
            ?: custom["minecraft:play_one_minute"]
            ?: 0L).coerceAtLeast(0L)
        val playMinutes = (playTicks / 1200L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        var blocksMined = 0L
        var diamonds = 0L
        for ((k, v) in mined) {
            val safeV = v.coerceAtLeast(0L)
            blocksMined = safeAddLong(blocksMined, safeV)
            if (k == "minecraft:diamond_ore" || k == "minecraft:deepslate_diamond_ore") {
                diamonds = safeAddLong(diamonds, safeV)
            }
        }

        val mobKills = custom["minecraft:mob_kills"]?.coerceAtLeast(0L)
            ?: killed.values.fold(0L) { acc, v -> safeAddLong(acc, v.coerceAtLeast(0L)) }

        val deaths = (custom["minecraft:deaths"] ?: 0L).coerceAtLeast(0L)

        val moveKeys = listOf(
            "minecraft:walk_one_cm",
            "minecraft:sprint_one_cm",
            "minecraft:fly_one_cm",
            "minecraft:aviate_one_cm",
            "minecraft:boat_one_cm",
            "minecraft:horse_one_cm",
            "minecraft:swim_one_cm",
            "minecraft:crouch_one_cm",
            "minecraft:walk_on_water_one_cm",
            "minecraft:walk_under_water_one_cm"
        )
        var distCm = 0L
        for (mk in moveKeys) {
            distCm = safeAddLong(distCm, (custom[mk] ?: 0L).coerceAtLeast(0L))
        }

        return PlayerStatsEntry(
            uuid = uuid,
            name = playerName,
            playTimeMinutes = playMinutes,
            blocksMined = blocksMined,
            diamondsMined = diamonds,
            mobKills = mobKills,
            deaths = deaths,
            distanceMeters = distCm / 100L
        )
    }

    private val sectionPairRegex = Regex(""""([^"]+)"\s*:\s*(-?\d+)""")

    private fun safeAddLong(a: Long, b: Long): Long {
        if (b <= 0L) return a
        return if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
    }

    private fun extractSectionNumbers(jsonText: String, sectionKey: String): Map<String, Long> {
        val marker = "\"$sectionKey\""
        val keyIdx = jsonText.indexOf(marker)
        if (keyIdx < 0) return emptyMap()
        val openBrace = jsonText.indexOf('{', keyIdx + marker.length)
        if (openBrace < 0) return emptyMap()
        var depth = 0
        var inString = false
        var escaped = false
        var closeBrace = -1
        for (i in openBrace until jsonText.length) {
            val ch = jsonText[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        closeBrace = i
                        break
                    }
                }
            }
        }
        if (closeBrace <= openBrace) return emptyMap()
        val body = jsonText.substring(openBrace + 1, closeBrace)
        val out = LinkedHashMap<String, Long>()
        for (m in sectionPairRegex.findAll(body)) {
            val k = m.groupValues[1]
            val v = m.groupValues[2].toLongOrNull() ?: continue
            out[k] = v
        }
        return out
    }

    fun formatPlayTime(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    fun formatDistance(meters: Long): String {
        return if (meters >= 1000L) {
            String.format(Locale.US, "%.1f km", meters / 1000.0)
        } else {
            "$meters m"
        }
    }
}
