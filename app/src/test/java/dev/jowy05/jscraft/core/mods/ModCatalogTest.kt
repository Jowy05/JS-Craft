package dev.jowy05.jscraft.core.mods

import dev.jowy05.jscraft.core.mods.FakeModrinth.Companion.MC
import dev.jowy05.jscraft.core.mods.FakeModrinth.Companion.needs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModCatalogTest {
    private val modrinth = FakeModrinth()
    private val catalog = modrinth.catalog

    @After
    fun close() = modrinth.close()

    private fun plan(vararg mods: String, installed: List<InstalledMod> = emptyList()) =
        catalog.resolve(mods.map { ModRequest(it) }, MC, installed)

    private fun ModPlan.ids() = install.map { it.version.id }
    private fun ModPlan.kinds() = problems.map { it.kind }

    private fun installedFrom(plan: ModPlan) = plan.install.map {
        InstalledMod(
            it.version.projectId, it.slug, it.title, it.version.id, it.version.number, it.version.published,
            it.version.gameVersions, it.side, it.version.file.name, it.version.file.size, it.version.file.sha512, it.version.dependencies
        )
    }

    /** Recorte de una respuesta real de /v2/search (22-12-2026). */
    private val searchJson = """{"hits":[
        {"project_id":"P7dR8mSH","slug":"fabric-api","author":"modmuss50","title":"Fabric API","description":"Lightweight and modular API",
         "downloads":305787073,"client_side":"optional","server_side":"optional","environment":["client_or_server_prefers_both"]},
        {"project_id":"Fb4jn8m6","slug":"fallingtree","author":"Rakambda","title":"FallingTree","description":"Break down your trees",
         "downloads":13698501,"client_side":"optional","server_side":"required","environment":["server_only_client_optional"]},
        {"project_id":"1bokaNcj","slug":"xaeros-minimap","author":"xaero96","title":"Xaero's Minimap","description":null,
         "downloads":100,"client_side":"required","server_side":"required","environment":["client_and_server","client_only"]}
        ],"offset":20,"limit":3,"total_hits":2761}"""

    @Test
    fun searchReadsPagesAndWhoNeedsEachMod() {
        LocalHttp { LocalAnswer(searchJson) }.use { http ->
            val page = ModCatalog(http.client, http.base).search(" árbol & más ", MC, offset = 20, limit = 3)

            assertEquals(listOf("Fabric API", "FallingTree", "Xaero's Minimap"), page.mods.map { it.title })
            assertEquals(listOf(ModSide.PLAYER_CHOICE, ModSide.SERVER_ONLY, ModSide.EVERYONE), page.mods.map { it.side })
            assertEquals(305787073L, page.mods[0].downloads)
            assertEquals("Un null de JSON no es el texto «null»", "", page.mods[2].description)
            assertEquals(23, page.nextOffset)

            val request = http.requests.single()
            assertEquals("árbol & más", request.query["query"])
            assertEquals("relevance", request.query["index"])
            assertEquals("20", request.query["offset"])
            assertEquals(
                """[["project_type:mod"],["categories:fabric"],["versions:26.4.1"],["server_side!=unsupported"]]""",
                request.query["facets"]
            )
        }
    }

    @Test
    fun lastPageHasNoNextOffset() {
        assertNull(ModPage(emptyList(), 40, 100).nextOffset)
        val mod = ModSummary("a", "a", "a", "", "", 0, ModSide.UNKNOWN)
        assertNull(ModPage(listOf(mod), 9, 10).nextOffset)
        assertEquals(9, ModPage(listOf(mod), 8, 10).nextOffset)
    }

    @Test
    fun sideCoversBothModrinthFormats() {
        assertEquals(ModSide.EVERYONE, ModSide.of(null, "required", "required"))
        assertEquals(ModSide.SERVER_ONLY, ModSide.of(null, "unsupported", "required"))
        assertEquals(ModSide.SERVER_ONLY, ModSide.of(null, "optional", "optional"))
        assertEquals(ModSide.PLAYER_CHOICE, ModSide.of(null, "required", "optional"))
        assertEquals(ModSide.CLIENT_ONLY, ModSide.of(null, "required", "unsupported"))
        assertEquals(ModSide.UNKNOWN, ModSide.of(null, "unknown", "unknown"))
        assertEquals("El campo nuevo manda", ModSide.CLIENT_ONLY, ModSide.of("client_only", "optional", "optional"))
        assertEquals("«unknown» no aporta nada", ModSide.EVERYONE, ModSide.of("unknown", "required", "required"))
    }

    @Test
    fun choosesNewestStableVersionForThatMinecraft() {
        modrinth.version("A", "vieja", day = 1)
        modrinth.version("A", "estable", day = 2)
        modrinth.version("A", "beta", day = 3, type = "beta")
        modrinth.version("A", "otra", day = 4, games = listOf("26.3"))
        modrinth.version("B", "soloalfa", day = 1, type = "alpha")

        assertEquals(listOf("estable", "vieja", "beta"), catalog.versions("A", MC).map { it.id })
        assertEquals(listOf("soloalfa"), plan("B").ids())
    }

    @Test
    fun versionsThatCannotBeCheckedAreIgnored() {
        val good = "a".repeat(128)
        fun version(id: String, name: String, url: String, sha: String, size: Int) =
            """{"id":"$id","project_id":"A","version_type":"release","date_published":"2026-12-01T00:00:00Z","game_versions":["$MC"],
               "files":[{"url":"$url","filename":"$name","primary":true,"size":$size,"hashes":{"sha512":"$sha"}}],"dependencies":[]}"""
        lateinit var http: LocalHttp
        http = LocalHttp {
            LocalAnswer(
                "[" + listOf(
                    version("sinhash", "a.jar", "${http.base}/a", "", 5),
                    version("hashmalo", "a.jar", "${http.base}/a", "z".repeat(128), 5),
                    version("nojar", "a.zip", "${http.base}/a", good, 5),
                    version("ajena", "a.jar", "https://example.com/a.jar", good, 5),
                    version("vacia", "a.jar", "${http.base}/a", good, 0),
                    version("buena", "a.jar", "${http.base}/a", good, 5)
                ).joinToString(",") + "]"
            )
        }
        http.use { assertEquals(listOf("buena"), ModCatalog(http.client, http.base).versions("A", MC).map { it.id }) }
    }

    @Test
    fun resolvesTransitiveDependenciesFirst() {
        modrinth.version("A", "a1", dependencies = listOf(needs("B"), needs("X", type = "optional"), needs("Y", type = "embedded")))
        modrinth.version("B", "b1", dependencies = listOf(needs("C")))
        modrinth.version("C", "c1")
        modrinth.version("D", "d1", dependencies = listOf(needs("C")))

        val plan = plan("a", "D")

        assertEquals(listOf("c1", "b1", "a1", "d1"), plan.ids())
        assertEquals(listOf(false, false, true, true), plan.install.map { it.requested })
        assertEquals(emptyList<ModProblem>(), plan.problems)
        assertEquals(plan.install.sumOf { it.version.file.size }, plan.downloadBytes)
    }

    @Test
    fun cyclesEndAndAreReported() {
        modrinth.version("A", "a1", dependencies = listOf(needs("B")))
        modrinth.version("B", "b1", dependencies = listOf(needs("C")))
        modrinth.version("C", "c1", dependencies = listOf(needs("A"), needs("C")))

        val plan = plan("A")

        assertEquals(setOf("a1", "b1", "c1"), plan.ids().toSet())
        assertTrue(listOf("Mod A", "Mod B", "Mod C") in plan.cycles)
        assertTrue(listOf("Mod C") in plan.cycles)
        assertFalse("Un ciclo no impide instalar", plan.blocked)
    }

    @Test
    fun exactVersionOfADependencyWins() {
        modrinth.version("LIB", "lib1", day = 1, dependencies = listOf(needs("EXTRA")))
        modrinth.version("LIB", "lib2", day = 2)
        modrinth.version("EXTRA", "e1")
        // A elige la última de LIB antes de que B pida la 1: hay que rehacer el recorrido con sus dependencias.
        modrinth.version("A", "a1", dependencies = listOf(needs("LIB")))
        modrinth.version("B", "b1", dependencies = listOf(needs("MID")))
        modrinth.version("MID", "m1", dependencies = listOf(needs("LIB", "lib1")))

        val plan = plan("A", "B")

        assertEquals(setOf("lib1", "e1", "a1", "m1", "b1"), plan.ids().toSet())
        assertEquals(emptyList<ModProblem>(), plan.problems)
    }

    @Test
    fun twoExactVersionsUseTheNewestAndWarn() {
        modrinth.version("LIB", "lib1", day = 1)
        modrinth.version("LIB", "lib2", day = 2)
        modrinth.version("A", "a1", dependencies = listOf(needs("LIB", "lib1")))
        modrinth.version("B", "b1", dependencies = listOf(needs("LIB", "lib2")))

        for (order in listOf(arrayOf("A", "B"), arrayOf("B", "A"))) {
            val plan = plan(*order)
            assertEquals(setOf("lib2", "a1", "b1"), plan.ids().toSet())
            assertEquals(listOf(ModProblem.Kind.VERSION_MISMATCH), plan.kinds())
            assertFalse(plan.blocked)
        }
    }

    @Test
    fun dependencyKnownOnlyByVersionIsFound() {
        modrinth.version("LIB", "lib1")
        modrinth.version("A", "a1", dependencies = listOf(needs(null, "lib1")))
        assertEquals(listOf("lib1", "a1"), plan("A").ids())
    }

    @Test
    fun problemsThatBlockAreExplained() {
        modrinth.project("CLI", client = "required", server = "unsupported")
        modrinth.version("CLI", "cli1")
        modrinth.version("OLD", "old1", games = listOf("26.3"))
        modrinth.version("A", "a1", dependencies = listOf(needs("OLD"), needs(null, fileName = "cosa.jar")))

        assertEquals(listOf(ModProblem.Kind.NOT_FOUND), plan("nada").kinds())
        assertEquals(listOf(ModProblem.Kind.NOT_FOR_SERVER), plan("CLI").kinds())
        assertEquals(listOf(ModProblem.Kind.NO_VERSION), plan("OLD").kinds())
        val plan = plan("A")
        assertEquals(setOf(ModProblem.Kind.EXTERNAL_FILE, ModProblem.Kind.NO_VERSION), plan.kinds().toSet())
        assertTrue(plan.blocked)
        assertTrue(plan.problems.any { it.message == "Mod OLD no tiene versión de Fabric para Minecraft 26.4.1 (lo necesita Mod A)" })
        assertTrue(plan.problems.any { "cosa.jar" in it.message })
        val wrong = catalog.resolve(listOf(ModRequest("A", "old1")), MC)
        assertTrue(ModProblem.Kind.NO_VERSION in wrong.kinds())
    }

    @Test
    fun incompatibleModsAreDetectedAlsoWithInstalledOnes() {
        modrinth.version("A", "a1", dependencies = listOf(needs("B", type = "incompatible")))
        modrinth.version("B", "b1")
        modrinth.version("C", "c1", dependencies = listOf(needs("B", "otra", type = "incompatible")))

        val together = plan("A", "B")
        assertEquals(listOf(ModProblem(ModProblem.Kind.INCOMPATIBLE, "Mod A no es compatible con Mod B")), together.problems)
        assertTrue(together.blocked)

        assertEquals(listOf(ModProblem.Kind.INCOMPATIBLE), plan("A", installed = installedFrom(plan("B"))).kinds())
        assertEquals(
            "Lo dice el instalado, no el nuevo",
            listOf(ModProblem.Kind.INCOMPATIBLE), plan("B", installed = installedFrom(plan("A"))).kinds()
        )
        assertEquals("Solo choca con otra versión", emptyList<ModProblem.Kind>(), plan("C", "B").kinds())
        assertEquals("No es asunto de este plan", emptyList<ModProblem.Kind>(), plan("C", installed = installedFrom(plan("A")) + installedFrom(plan("B"))).kinds())
    }

    @Test
    fun installedDependenciesAreKeptUnlessTheyAreTooOld() {
        modrinth.version("LIB", "lib1", day = 1, games = listOf("26.3", MC))
        modrinth.version("LIB", "lib2", day = 2)
        modrinth.version("A", "a1", dependencies = listOf(needs("LIB")))
        modrinth.version("B", "b1", dependencies = listOf(needs("LIB", "lib2")))
        modrinth.version("C", "c1", dependencies = listOf(needs("LIB", "lib1")))
        val lib1 = installedFrom(catalog.resolve(listOf(ModRequest("LIB", "lib1")), MC))
        val lib2 = installedFrom(plan("LIB"))

        assertEquals(listOf("a1"), plan("A", installed = lib1).ids())
        assertEquals(listOf("lib2", "b1"), plan("B", installed = lib1).ids())
        assertEquals("Una dependencia no hace retroceder", listOf("c1"), plan("C", installed = lib2).ids())
        assertEquals("El usuario sí puede", listOf("lib1"), catalog.resolve(listOf(ModRequest("LIB", "lib1")), MC, lib2).ids())
        assertEquals("Ya está", emptyList<String>(), plan("LIB", installed = lib2).ids())
        val otherGame = lib1.map { it.copy(gameVersions = listOf("26.3")) }
        assertEquals("No vale para este Minecraft", listOf("lib2", "a1"), plan("A", installed = otherGame).ids())
    }

    @Test
    fun versionEnvironmentWinsOverProject() {
        modrinth.project("A", client = "required", server = "required")
        modrinth.version("A", "a1", environment = "server_only")
        modrinth.project("B", client = "required", server = "required")
        modrinth.version("B", "b1")
        val plan = plan("A", "B")
        assertEquals(listOf(ModSide.SERVER_ONLY, ModSide.EVERYONE), plan.install.map { it.side })
        assertEquals(listOf("Mod B"), plan.everyoneNeeds.map { it.title })
    }

    @Test
    fun onlyTalksToAllowedHttpsHosts() {
        val modrinth = ModsHttp.modrinth
        assertTrue(modrinth.accepts("https://cdn.modrinth.com/data/a/b.jar"))
        assertFalse(modrinth.accepts("http://cdn.modrinth.com/data/a/b.jar"))
        assertFalse(modrinth.accepts("https://cdn.modrinth.com.example.com/b.jar"))
        assertFalse(modrinth.accepts("https://cdn.modrinth.com@example.com/b.jar"))
        assertFalse(modrinth.accepts("https://example.com/b.jar"))
        assertFalse(modrinth.accepts("file:///data/b.jar"))
        assertFalse(modrinth.accepts("cualquier cosa"))
        val error = assertThrows(ModsException::class.java) { modrinth.getText("http://api.modrinth.com/v2/") }
        assertEquals("Dirección no permitida: http://api.modrinth.com", error.message)
    }

    @Test
    fun redirectsAreCheckedToo() {
        LocalHttp { r ->
            when (r.path) {
                "/fuera" -> LocalAnswer(302, headers = mapOf("Location" to "http://example.com/x"))
                "/dentro" -> LocalAnswer(302, headers = mapOf("Location" to "/fin"))
                "/bucle" -> LocalAnswer(302, headers = mapOf("Location" to "/bucle"))
                else -> LocalAnswer("hola")
            }
        }.use { http ->
            assertEquals("hola", http.client.getText("${http.base}/dentro"))
            assertEquals(
                "Dirección no permitida: http://example.com",
                assertThrows(ModsException::class.java) { http.client.getText("${http.base}/fuera") }.message
            )
            assertThrows(ModsException::class.java) { http.client.getText("${http.base}/bucle") }
        }
    }

    @Test
    fun userAgentIdentifiesTheAppWithoutPersonalData() {
        LocalHttp { LocalAnswer("{}") }.use { http ->
            http.client.getText(http.base + "/")
            val agent = http.requests.single().headers.getValue("user-agent")
            assertTrue(agent, Regex("""JS-Craft/[0-9.]+ \(Android; servidores de Minecraft\)""").matches(agent))
        }
    }

    @Test
    fun limiterWaitsWhenTheMinuteIsFull() {
        var clock = 0L
        val waits = ArrayList<Long>()
        val limiter = RequestLimiter(maxPerMinute = 3, now = { clock }, sleep = { waits += it; clock += it })
        repeat(3) { limiter.acquire(); clock += 1000 }
        assertEquals(emptyList<Long>(), waits)
        limiter.acquire()
        assertEquals("Hasta que la primera cumpla un minuto", listOf(57_000L), waits)
        limiter.pause(5)
        limiter.acquire()
        assertEquals(listOf(57_000L, 5_000L), waits)
        limiter.pause(999_999)
        limiter.acquire()
        assertEquals("Con tope", 60_000L, waits.last())
    }

    @Test
    fun tooManyRequestsIsRetriedAfterWaiting() {
        var clock = 0L
        val waits = ArrayList<Long>()
        var calls = 0
        LocalHttp {
            if (++calls == 1) LocalAnswer(429, headers = mapOf("X-Ratelimit-Reset" to "7")) else LocalAnswer("ya")
        }.use { http ->
            val client = ModsHttp(RequestLimiter(now = { clock }, sleep = { waits += it; clock += it })) { true }
            assertEquals("ya", client.getText(http.base + "/"))
            assertEquals(listOf(7000L), waits)
        }
    }

    @Test
    fun brokenAnswersBecomeReadableErrors() {
        LocalHttp { LocalAnswer("<html>mantenimiento</html>") }.use { http ->
            val error = assertThrows(ModsException::class.java) { ModCatalog(http.client, http.base).search("", MC) }
            assertEquals("No se entiende la respuesta de Modrinth", error.message)
        }
    }
}
