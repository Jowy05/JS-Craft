package dev.jowy05.jscraft.core.mods

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class LocalRequest(val method: String, val target: String, val headers: Map<String, String>, val body: String) {
    val path: String = target.substringBefore('?')
    val query: Map<String, String> = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
    }
}

class LocalAnswer(val code: Int = 200, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap()) {
    constructor(json: String) : this(200, json.toByteArray())
}

/** Servidor HTTP mínimo en 127.0.0.1 para probar sin Internet. */
class LocalHttp(private val handler: (LocalRequest) -> LocalAnswer) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${socket.localPort}"
    val requests = CopyOnWriteArrayList<LocalRequest>()

    /** Cliente que solo puede hablar con este servidor, sin esperas del límite de peticiones. */
    val client = ModsHttp(RequestLimiter(maxPerMinute = 100_000, sleep = {})) { it.host == "127.0.0.1" && it.port == socket.localPort }

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = client.getInputStream().buffered()
        fun line(): String = buildString {
            while (true) {
                val c = input.read()
                if (c < 0 || c == '\n'.code) break
                if (c != '\r'.code) append(c.toChar())
            }
        }
        val (method, target) = line().split(' ')
        val headers = generateSequence { line().ifEmpty { null } }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0).toString(Charsets.UTF_8)
        val request = LocalRequest(method, target, headers, body)
        requests += request
        val answer = handler(request)
        client.getOutputStream().run {
            val extra = answer.headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
            val length = if ("Content-Length" in answer.headers) "" else "Content-Length: ${answer.body.size}\r\n"
            write("HTTP/1.1 ${answer.code} X\r\n$length${extra}Connection: close\r\n\r\n".toByteArray())
            write(answer.body)
            flush()
        }
    }

    override fun close() = socket.close()
}

fun hex(algorithm: String, bytes: ByteArray): String =
    MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

/** Una Modrinth de mentira, con las respuestas en el mismo formato que la de verdad. */
class FakeModrinth : AutoCloseable {
    private val projects = LinkedHashMap<String, JSONObject>()
    private val versions = ArrayList<JSONObject>()
    val files = HashMap<String, ByteArray>()
    val http = LocalHttp(::answer)
    val catalog = ModCatalog(http.client, http.base)

    fun project(id: String, title: String = "Mod $id", client: String = "optional", server: String = "optional", environment: List<String> = emptyList()) {
        projects[id] = JSONObject().put("id", id).put("slug", id.lowercase()).put("title", title)
            .put("client_side", client).put("server_side", server).put("environment", JSONArray(environment))
    }

    /** [day] ordena las versiones: la mayor es la más nueva. */
    fun version(
        project: String,
        id: String,
        day: Int = 1,
        type: String = "release",
        games: List<String> = listOf(MC),
        fileName: String = "$id.jar",
        environment: String? = null,
        dependencies: List<JSONObject> = emptyList()
    ): ByteArray {
        if (project !in projects) project(project)
        val jar = "jar de $id".toByteArray()
        files["/cdn/$id"] = jar
        val file = JSONObject().put("url", "${http.base}/cdn/$id").put("filename", fileName).put("primary", true)
            .put("size", jar.size).put("file_type", JSONObject.NULL).put("hashes", JSONObject().put("sha512", hex("SHA-512", jar)))
        versions += JSONObject().put("id", id).put("project_id", project).put("version_number", "v-$id").put("version_type", type)
            .put("date_published", "2026-12-%02dT10:00:00.123456Z".format(day)).put("game_versions", JSONArray(games))
            .put("environment", environment ?: JSONObject.NULL).put("files", JSONArray().put(file)).put("dependencies", JSONArray(dependencies))
        return jar
    }

    private fun answer(r: LocalRequest): LocalAnswer {
        val part = r.path.split('/').drop(1)
        return when {
            r.path == "/projects" -> JSONArray(r.query.getValue("ids")).let { ids ->
                val wanted = (0 until ids.length()).map { ids.getString(it) }
                LocalAnswer(JSONArray(projects.values.filter { it.getString("id") in wanted || it.getString("slug") in wanted }).toString())
            }
            part[0] == "project" && part.getOrNull(2) == "version" -> {
                val project = projects[part[1]] ?: return LocalAnswer(404)
                val game = JSONArray(r.query.getValue("game_versions")).getString(0)
                LocalAnswer(JSONArray(versions.filter { it.getString("project_id") == project.getString("id") && it.supports(game) }).toString())
            }
            part[0] == "version" -> versions.find { it.getString("id") == part[1] }?.let { LocalAnswer(it.toString()) } ?: LocalAnswer(404)
            r.path == "/version_files/update" -> {
                val body = JSONObject(r.body)
                val types = body.texts("version_types")
                val result = JSONObject()
                for (hash in body.texts("hashes")) {
                    val owner = versions.find { it.objects("files")[0].getJSONObject("hashes").getString("sha512") == hash } ?: continue
                    versions.filter {
                        it.getString("project_id") == owner.getString("project_id") && it.getString("version_type") in types &&
                            it.supports(body.texts("game_versions")[0])
                    }.maxByOrNull { it.getString("date_published") }?.let { result.put(hash, it) }
                }
                LocalAnswer(result.toString())
            }
            else -> files[r.path]?.let { LocalAnswer(200, it) } ?: LocalAnswer(404)
        }
    }

    private fun JSONObject.supports(game: String): Boolean = game in texts("game_versions")

    override fun close() = http.close()

    companion object {
        const val MC = "26.4.1"

        fun needs(project: String?, version: String? = null, type: String = "required", fileName: String? = null): JSONObject =
            JSONObject().put("dependency_type", type).put("project_id", project ?: JSONObject.NULL)
                .put("version_id", version ?: JSONObject.NULL).put("file_name", fileName ?: JSONObject.NULL)
    }
}

fun tempDir(name: String): File = java.nio.file.Files.createTempDirectory(name).toFile()
