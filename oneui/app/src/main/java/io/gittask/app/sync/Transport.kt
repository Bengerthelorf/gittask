package io.gittask.app.sync

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

internal val jsonType = "application/json; charset=utf-8".toMediaType()
internal val xmlType = "application/xml; charset=utf-8".toMediaType()
internal fun JSONObject.body() = toString().toRequestBody(jsonType)
internal fun HttpUrl.path(vararg parts: String) = newBuilder().apply {
    for (part in parts) {
        ensure(part.isNotBlank() && part !in setOf(".", ".."))
        addPathSegment(part)
    }
}.build()
internal fun HttpUrl.query(vararg pairs: Pair<String, String?>) = newBuilder().apply {
    for ((name, value) in pairs) if (value != null) addQueryParameter(name, value)
}.build()
internal fun endpoint(value: String): HttpUrl {
    val url = value.trim().toHttpUrlOrNull() ?: throw SyncFailure(Issue.ADDRESS)
    ensure(url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
        url.query == null && url.fragment == null, Issue.ADDRESS)
    return url.newBuilder().apply { if (url.pathSegments.last() != "") addPathSegment("") }.build()
}

internal data class Reply(val status: Int, val bytes: ByteArray, val headers: Headers) {
    val text get() = bytes.decodeToString(throwOnInvalidSequence = true)
    val json get() = JSONObject(text)
    val etag get() = headers["ETag"]
}

internal class Transport(
    val root: HttpUrl, private val authorization: String? = null,
    private val client: OkHttpClient = shared,
) {
    companion object {
        private val shared = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(45, TimeUnit.SECONDS).build()
    }

    // Never forward a bearer token or DAV password to a redirect, foreign nextLink or href.
    fun checkUrl(url: HttpUrl): HttpUrl {
        ensure(url.scheme == root.scheme && url.host == root.host && url.port == root.port &&
            url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
            url.encodedPath.startsWith(root.encodedPath), Issue.ADDRESS)
        return url
    }

    fun call(
        url: HttpUrl, method: String = "GET", body: RequestBody? = null,
        headers: Map<String, String> = emptyMap(), accept: Set<Int> = emptySet(),
    ): Reply {
        val req = Request.Builder().url(checkUrl(url)).method(method, body)
        authorization?.let { req.header("Authorization", it) }
        headers.forEach { (k, v) -> req.header(k, v) }
        client.newCall(req.build()).execute().use { res ->
            if (!res.isSuccessful && res.code !in accept) throw SyncFailure(when (res.code) {
                401, 403 -> Issue.LOGIN
                404, 410 -> Issue.MISSING
                409, 412 -> Issue.REMOTE_CHANGED
                405, 415, 501 -> Issue.UNSUPPORTED
                413, 507 -> Issue.LIMIT
                else -> Issue.OFFLINE
            })
            val bytes = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            res.body?.byteStream()?.let { stream ->
                while (true) {
                    val n = stream.read(chunk)
                    if (n == -1) break
                    ensure(bytes.size() + n <= Snapshot.FILE_LIMIT, Issue.LIMIT)
                    bytes.write(chunk, 0, n)
                }
            }
            return Reply(res.code, bytes.toByteArray(), res.headers)
        }
    }

    fun pages(url: HttpUrl, google: Boolean): List<JSONObject> {
        val all = mutableListOf<JSONObject>()
        var next: HttpUrl? = url
        val seen = hashSetOf<HttpUrl>()
        while (next != null) {
            ensure(seen.add(next) && seen.size <= 200, Issue.LIMIT)
            val page = call(next).json
            if (google) ensure(!page.optBoolean("incompleteSearch"), Issue.PARTIAL)
            val key = if (google) "nextPageToken" else "@odata.nextLink"
            next = page.optString(key).takeIf { it.isNotBlank() }?.let {
                if (google) url.query("pageToken" to it) else checkUrl(it.toHttpUrl())
            }
            val array = page.optJSONArray(if (!google) "value" else if (page.has("files")) "files" else "items")
            if (!google) ensure(array != null)
            if (array != null) all.addAll(array.objects())
            ensure(all.size <= 50000, Issue.LIMIT)
        }
        return all
    }
}

internal fun Element.descendants(name: String): List<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return (0 until nodes.length).map { nodes.item(it) as Element }
}
internal fun Element.value(name: String): String? = descendants(name).firstOrNull()?.textContent

internal fun Transport.dav(method: String, request: String, depth: Int = 1): List<Element> {
    val response = call(root, method, request.toRequestBody(xmlType), mapOf("Depth" to depth.toString()))
    val text = response.text
    ensure(response.status == 207 && !text.contains("<!DOCTYPE", true) && !text.contains("<!ENTITY", true))
    // Parse the already decoded text so another XML encoding cannot bypass the DTD guard.
    val parser = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }.newDocumentBuilder()
    parser.setEntityResolver { _, _ -> throw IOException("No external entities") }
    val document = parser.parse(org.xml.sax.InputSource(text.reader())).documentElement
    ensure(document.localName == "multistatus" && document.namespaceURI == "DAV:")
    return document.descendants("response").onEach {
        ensure(it.descendants("status").any { s -> s.textContent.contains(" 200") }, Issue.PARTIAL)
    }
}

internal fun Transport.href(element: Element): HttpUrl {
    val raw = element.value("href") ?: throw SyncFailure(Issue.INVALID)
    return checkUrl(root.resolve(raw.trim()) ?: throw SyncFailure(Issue.ADDRESS))
}

internal class WebDav(private val net: Transport) : HistoryStore {
    override fun versions(): List<Version> = net.dav("PROPFIND",
        """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>""")
        .mapNotNull {
            if (it.descendants("collection").isNotEmpty()) null
            else Version.parse(net.href(it).pathSegments.last())
        }
    override fun read(version: Version) = net.call(net.root.path(version.filename)).bytes
    override fun create(version: Version, bytes: ByteArray) {
        net.call(net.root.path(version.filename), "PUT", bytes.toRequestBody(jsonType),
            mapOf("If-None-Match" to "*"))
    }
}

internal const val GOOGLE_FILES = "https://www.googleapis.com/"
internal const val MS_GRAPH = "https://graph.microsoft.com/v1.0/me/"
internal const val GOOGLE_TASKS = "https://tasks.googleapis.com/tasks/v1/"

internal class DriveStore(private val net: Transport) : HistoryStore {
    private val files = linkedMapOf<Version, String>()
    override fun versions(): List<Version> {
        val url = net.root.path("drive", "v3", "files").query(
            "spaces" to "appDataFolder", "q" to "trashed = false and name contains 'gittask_'",
            "fields" to "nextPageToken,incompleteSearch,files(id,name)", "pageSize" to "1000")
        files.clear()
        net.pages(url, true).forEach { file ->
            val version = Version.parse(file.getString("name")) ?: return@forEach
            val id = file.getString("id")
            // Concurrent replicas may create duplicate Drive names. Only identical
            // content is interchangeable. Never choose a winner by timestamp.
            if (files.containsKey(version)) {
                val previous = read(version)
                files[version] = id
                ensure(previous.contentEquals(read(version)), Issue.CONFLICT)
            } else files[version] = id
        }
        return files.keys.toList()
    }

    override fun read(version: Version): ByteArray {
        if (version !in files) versions()
        val id = files[version] ?: throw SyncFailure(Issue.MISSING)
        return net.call(net.root.path("drive", "v3", "files", id).query("alt" to "media")).bytes
    }

    override fun create(version: Version, bytes: ByteArray) {
        val meta = JSONObject().put("name", version.filename)
            .put("parents", JSONArray(listOf("appDataFolder")))
        val upload = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.body()).addPart(bytes.toRequestBody(jsonType)).build()
        val url = net.root.path("upload", "drive", "v3", "files").query("uploadType" to "multipart")
        files[version] = net.call(url, "POST", upload).json.getString("id")
    }
}

internal class OneDriveStore(private val net: Transport) : HistoryStore {
    private val folder = net.root.path("drive", "special", "approot")
    override fun versions(): List<Version> =
        net.pages(folder.path("children").query("\$select" to "name,id"), false)
            .mapNotNull { Version.parse(it.getString("name")) }

    private fun content(version: Version) =
        net.root.path("drive", "special", "approot:", version.filename + ":", "content")

    override fun read(version: Version): ByteArray {
        val res = net.call(content(version), accept = setOf(302, 307))
        if (res.status == 200) return res.bytes
        // Graph's /content can issue a signed, temporary URL with a different origin.
        val url = res.headers["Location"]?.toHttpUrlOrNull() ?: throw SyncFailure(Issue.ADDRESS)
        ensure(url.isHttps && url.username.isEmpty() && url.password.isEmpty(), Issue.ADDRESS)
        return Transport(url).call(url).bytes
    }

    override fun create(version: Version, bytes: ByteArray) {
        net.call(content(version).query("@microsoft.graph.conflictBehavior" to "fail"),
            "PUT", bytes.toRequestBody(jsonType), mapOf("If-None-Match" to "*"))
    }
}
