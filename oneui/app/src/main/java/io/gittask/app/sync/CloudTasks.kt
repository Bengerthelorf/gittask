package io.gittask.app.sync

import io.gittask.app.model.Status
import org.json.JSONObject

internal class CloudTasks(private val net: Transport, override val provider: Provider) : TaskService {
    private val google = provider == Provider.GOOGLE
    private val listsUrl = if (google) net.root.path("users", "@me", "lists") else net.root.path("todo", "lists")
    private fun items(list: String) =
        (if (google) net.root.path("lists") else listsUrl).path(list, "tasks")

    override fun lists() = net.pages(if (google) listsUrl.query("maxResults" to "100") else listsUrl, google)
        .filterNot { !google && it.optString("wellknownListName") == "flaggedEmails" }
        .map { RemoteList(it.getString("id"), it.getString(if (google) "title" else "displayName")) }

    override fun fetch(list: String): List<RemoteTask> {
        val url = if (google) items(list).query("showCompleted" to "true", "showHidden" to "true",
            "showDeleted" to "false", "maxResults" to "100") else items(list)
        return net.pages(url, google).filterNot { it.optBoolean("deleted") }.map(::decode)
    }

    private fun decode(o: JSONObject): RemoteTask {
        val body = o.optJSONObject("body")
        val title = o.optString("title")
        val status = when (o.optString("status")) {
            "completed" -> Status.DONE
            "needsAction", "notStarted" -> Status.TODO
            "inProgress" -> Status.ACTIVE
            else -> null
        }
        val notes = if (google) o.optString("notes") else body?.optString("content").orEmpty()
        val plain = google || body == null || body.optString("contentType").equals("text", true)
        val safe = plain && status != null && title.isNotBlank() && o.isNull("assignmentInfo") && o.isNull("recurrence")
        return RemoteTask(o.getString("id"), Fields(title, notes, status ?: Status.TODO),
            o.optString(if (google) "etag" else "@odata.etag").takeIf { it.isNotBlank() },
            editable = safe)
    }

    private fun body(f: Fields, old: Fields? = null) = JSONObject().apply {
        if (f.title != old?.title) put("title", f.title)
        if (f.notes != old?.notes) {
            if (google) put("notes", f.notes)
            else put("body", JSONObject().put("contentType", "text").put("content", f.notes))
        }
        if (f.status != old?.status) put("status", when (f.status) {
            Status.TODO -> if (google) "needsAction" else "notStarted"
            Status.ACTIVE -> "inProgress"
            Status.DONE -> "completed"
        })
    }.body()

    override fun create(list: String, fields: Fields) =
        decode(net.call(items(list), "POST", body(fields)).json)

    override fun patch(list: String, old: RemoteTask, fields: Fields): RemoteTask {
        val url = items(list).path(old.id)
        val response = net.call(url, "PATCH", body(fields, old.fields),
            old.etag?.let { mapOf("If-Match" to it) }.orEmpty())
        return decode(if (response.bytes.isEmpty()) net.call(url).json else response.json)
    }
}
