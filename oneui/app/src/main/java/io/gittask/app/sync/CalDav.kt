package io.gittask.app.sync

import io.gittask.app.model.Status
import io.gittask.app.model.newId
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** A collection URL, not an account discovery root. Skip complex resources rather
 * than flattening recurrence sets, alarms or unknown properties on an edit. */
internal class CalDav(private val net: Transport) : TaskService {
    override val provider = Provider.CALDAV
    private val calendar = net.root.toString()
    override fun lists(): List<RemoteList> {
        val result = net.dav("PROPFIND", """
          <d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
            <d:prop><d:displayname/><d:resourcetype/><c:supported-calendar-component-set/></d:prop>
          </d:propfind>
        """.trimIndent(), 0).single()
        val types = result.descendants("comp")
        ensure(result.descendants("calendar").isNotEmpty() &&
            (types.isEmpty() || types.any { it.getAttribute("name") == "VTODO" }), Issue.UNSUPPORTED)
        return listOf(RemoteList(calendar, result.value("displayname") ?: net.root.host))
    }

    override fun fetch(list: String): List<RemoteTask> {
        ensure(list == calendar, Issue.LOGIN)
        return net.dav("REPORT", """
          <c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
            <d:prop><d:getetag/><c:calendar-data/></d:prop>
            <c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VTODO"/></c:comp-filter></c:filter>
          </c:calendar-query>
        """.trimIndent()).map { response ->
            val url = net.href(response)
            ensure(url.query == null && url.encodedPath != net.root.encodedPath)
            VTodo.decode(url.encodedPath, response.value("getetag"), response.value("calendar-data")
                ?: throw SyncFailure(Issue.PARTIAL))
        }
    }

    private fun put(url: HttpUrl, data: String, precondition: Pair<String, String>): RemoteTask {
        val body = data.toRequestBody("text/calendar; charset=utf-8".toMediaType())
        net.call(url, "PUT", body, mapOf(precondition))
        val result = net.call(url)
        return VTodo.decode(url.encodedPath, result.etag, result.text)
    }

    override fun create(list: String, fields: Fields): RemoteTask {
        ensure(list == calendar, Issue.LOGIN)
        val uid = newId()
        return put(net.root.path("$uid.ics"), VTodo.encode(uid, fields), "If-None-Match" to "*")
    }

    override fun patch(list: String, old: RemoteTask, fields: Fields): RemoteTask {
        ensure(list == calendar && old.editable && old.etag != null, Issue.UNSUPPORTED)
        val url = net.checkUrl(net.root.resolve(old.id) ?: throw SyncFailure(Issue.ADDRESS))
        return put(url, VTodo.encode("", fields, old), "If-Match" to checkNotNull(old.etag))
    }
}

internal object VTodo {
    private fun lines(raw: String) = raw.replace(Regex("\\r?\\n[ \\t]"), "").lines().filter { it.isNotEmpty() }
    private fun key(line: String) = line.substringBefore(':').substringBefore(';').uppercase()
    private fun escape(text: String) = text.replace("\\", "\\\\").replace("\r\n", "\n")
        .replace("\r", "\n").replace("\n", "\\n").replace(";", "\\;").replace(",", "\\,")
    private fun unescape(text: String) = Regex("""\\([nN\\;,])""").replace(text) {
        it.groupValues[1].let { ch -> if (ch.equals("n", true)) "\n" else ch }
    }

    fun decode(id: String, etag: String?, raw: String): RemoteTask {
        val all = lines(raw)
        val start = all.indexOfFirst { it.equals("BEGIN:VTODO", true) }
        val end = all.indexOfFirst { it.equals("END:VTODO", true) }
        ensure(start >= 0 && end > start)
        val values = all.subList(start + 1, end)
        fun field(k: String) = unescape(values.firstOrNull { key(it) == k }?.substringAfter(':').orEmpty())
        val title = field("SUMMARY")
        val status = when (field("STATUS").uppercase()) {
            "", "NEEDS-ACTION" -> Status.TODO
            "IN-PROCESS" -> Status.ACTIVE
            "COMPLETED" -> Status.DONE
            else -> null
        }
        val simple = title.isNotBlank() && !etag.isNullOrBlank() && !etag.startsWith("W/") &&
            all.count { it.equals("BEGIN:VTODO", true) } == 1 && field("UID").isNotBlank() &&
            values.none { key(it) in setOf("BEGIN", "RRULE", "RECURRENCE-ID", "RDATE", "EXDATE") } &&
            values.count { key(it) == "DESCRIPTION" } <= 1 &&
            values.none { key(it) in setOf("DESCRIPTION", "SUMMARY") && ';' in it.substringBefore(':') }
        return RemoteTask(id, Fields(title, field("DESCRIPTION"), status ?: Status.TODO),
            etag, raw, simple && status != null)
    }

    // RFC 5545 content lines are folded by octet, never through a UTF-8 character.
    private fun fold(line: String): String = buildString {
        var length = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val n = when { cp < 128 -> 1; cp < 2048 -> 2; cp < 65536 -> 3; else -> 4 }
            if (length + n > 75) { append("\r\n "); length = 1 }
            appendCodePoint(cp)
            length += n
            i += Character.charCount(cp)
        }
    }

    fun encode(uid: String, f: Fields, old: RemoteTask? = null): String {
        val now = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", java.util.Locale.ROOT)
            .withZone(ZoneOffset.UTC).format(Instant.now())
        val raw = old?.let { lines(it.source) } ?: listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//GitTask//OneUI//EN",
            "BEGIN:VTODO", "UID:$uid", "END:VTODO", "END:VCALENDAR",
        )
        val changes = linkedMapOf<String, String?>("DTSTAMP" to now, "LAST-MODIFIED" to now)
        if (old?.fields?.title != f.title) changes["SUMMARY"] = escape(f.title)
        if (old?.fields?.notes != f.notes) changes["DESCRIPTION"] = escape(f.notes)
        if (old?.fields?.status != f.status) {
            changes["STATUS"] = when (f.status) {
                Status.ACTIVE -> "IN-PROCESS"
                Status.DONE -> "COMPLETED"
                Status.TODO -> "NEEDS-ACTION"
            }
            changes["COMPLETED"] = now.takeIf { f.status == Status.DONE }
            changes["PERCENT-COMPLETE"] = if (f.status == Status.DONE) "100" else null
        }
        val result = mutableListOf<String>()
        var inside = false
        for (line in raw) {
            if (line.equals("BEGIN:VTODO", true)) inside = true
            if (line.equals("END:VTODO", true)) {
                for ((k, v) in changes) if (v != null) result += "$k:$v"
                inside = false
            }
            if (!inside || key(line) !in changes) result += line
        }
        return result.joinToString("\r\n", postfix = "\r\n", transform = ::fold)
    }
}
