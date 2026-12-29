package io.gittask.app.sync

import io.gittask.app.model.*
import org.json.JSONArray
import org.json.JSONObject

internal data class Fields(val title: String, val notes: String, val status: Status) {
    fun json() = JSONObject().put("title", title).put("notes", notes).put("status", status.name)
    companion object {
        fun read(o: JSONObject) = Fields(o.getString("title"), o.getString("notes"), Status.valueOf(o.getString("status")))
    }
}

internal fun Task.fields() = Fields(title, description, status)
internal data class Link(val task: String, val remote: String, val base: Fields)
internal data class Binding(
    val provider: Provider, val list: String, val name: String, val writer: String,
    val links: List<Link> = emptyList(),
) {
    fun json() = JSONObject().put("provider", provider.name).put("list", list)
        .put("name", name).put("writer", writer).put("links", JSONArray(links.map {
            JSONObject().put("task", it.task).put("remote", it.remote).put("base", it.base.json())
        }))
    companion object {
        fun read(o: JSONObject): Binding {
            val links = o.getJSONArray("links").objects().map {
                Link(it.getString("task"), it.getString("remote"), Fields.read(it.getJSONObject("base")))
            }
            ensure(links.distinctBy { it.task }.size == links.size && links.distinctBy { it.remote }.size == links.size)
            return Binding(Provider.valueOf(o.getString("provider")), o.getString("list"),
                o.getString("name"), o.getString("writer"), links)
        }
    }
}

internal data class RemoteList(val id: String, val name: String)
internal data class RemoteTask(
    val id: String, val fields: Fields, val etag: String? = null,
    val source: String = "", val editable: Boolean = true,
)
internal interface TaskService {
    val provider: Provider
    fun lists(): List<RemoteList>
    fun fetch(list: String): List<RemoteTask>
    fun create(list: String, fields: Fields): RemoteTask
    fun patch(list: String, old: RemoteTask, fields: Fields): RemoteTask
}

internal fun Fields.project(provider: Provider): Fields =
    if (provider == Provider.GOOGLE && status == Status.ACTIVE) copy(status = Status.TODO) else this

/** Compare against BOTH the true local baseline and the value the service could
 * represent. Google showing "needsAction" is not an instruction to reset ACTIVE. */
internal fun combine(provider: Provider, base: Fields, local: Fields, external: Fields, keepLocal: Boolean? = null): Fields {
    val last = base.project(provider)
    val current = local.project(provider)
    fun <T> merge(old: T, here: T, seen: T, sent: T, there: T) = when {
        there == seen || there == sent -> here
        here == old -> there
        keepLocal == true -> here
        keepLocal == false -> there
        else -> throw SyncFailure(Issue.CONFLICT)
    }
    return Fields(
        merge(base.title, local.title, last.title, current.title, external.title),
        merge(base.notes, local.notes, last.notes, current.notes, external.notes),
        merge(base.status, local.status, last.status, current.status, external.status),
    )
}

internal data class TaskUpdate(val local: Task?, val remote: RemoteTask?, val next: Fields) {
    val incoming get() = local?.fields() != next
}

internal data class ListConflict(val local: Task, val external: RemoteTask, val ours: Fields, val theirs: Fields)

internal class TaskPlan(
    val original: Repository, val binding: Binding, private val service: TaskService,
    private val external: List<RemoteTask>,
) {
    private val changes = mutableListOf<TaskUpdate>()
    val conflicts = mutableListOf<ListConflict>()
    fun resolve(keepLocal: Boolean) {
        val conflict = conflicts.removeAt(0)
        changes += TaskUpdate(conflict.local, conflict.external, if (keepLocal) conflict.ours else conflict.theirs)
    }
    val incoming get() = changes.count { it.incoming }
    val outgoing get() = changes.count { it.next.project(binding.provider) != it.remote?.fields }
    var skipped = 0
        private set

    init {
        ensure(binding.provider == service.provider)
        val remote = external.associateBy { it.id }
        ensure(remote.size == external.size, Issue.CONFLICT)
        val links = binding.links.associateBy { it.task }
        val linked = binding.links.mapTo(hashSetOf()) { it.remote }
        val local = original.tasks(original.main)
        skipped += binding.links.count { it.task !in local }
        for (t in local.values) {
            val link = links[t.id]
            val r = link?.let { remote[it.remote] }
            // Never infer deletion from a missing/hidden/moved item.
            if (link != null && (r == null || !r.editable)) { skipped++; continue }
            val next = if (link == null) t.fields() else {
                val other = checkNotNull(r)
                val ours = combine(service.provider, link.base, t.fields(), other.fields, true)
                val theirs = combine(service.provider, link.base, t.fields(), other.fields, false)
                if (ours != theirs) {
                    conflicts += ListConflict(t, other, ours, theirs)
                    continue
                }
                ours
            }
            if (link == null || link.base != next || t.fields() != next || r?.fields != next.project(service.provider))
                changes += TaskUpdate(t, r, next)
        }
        for (r in external) if (r.id !in linked) {
            if (r.editable) changes += TaskUpdate(null, r, r.fields) else skipped++
        }
    }

    /** A successful create is checkpointed before the next request. A timeout
     * leaves a pending ID so that another run cannot submit the same create. */
    suspend fun apply(checkpoint: suspend (Binding, String?) -> Unit): Payload {
        ensure(conflicts.isEmpty(), Issue.CONFLICT)
        val fresh = service.fetch(binding.list)
        ensure(fresh.associateBy { it.id } == external.associateBy { it.id }, Issue.REMOTE_CHANGED)
        var repo = original
        val links = binding.links.associateByTo(linkedMapOf()) { it.task }
        fun updated() = binding.copy(links = links.values.toList())
        // Checkpoint outgoing creates independently of uncommitted incoming edits.
        for (change in changes.filter { it.remote == null }) {
            val id = checkNotNull(change.local).id
            checkpoint(updated(), id)
            val result = service.create(binding.list, change.next.project(binding.provider))
            ensure(result.fields == change.next.project(binding.provider) && result.id.isNotBlank(), Issue.UNCERTAIN)
            links[id] = Link(id, result.id, change.next)
            checkpoint(updated(), null)
        }
        for (change in changes) {
            val remote = change.remote ?: continue
            val next = change.next
            val target = next.project(binding.provider)
            if (target != remote.fields) {
                val response = service.patch(binding.list, remote, target)
                ensure(response.fields == target && response.id == remote.id, Issue.REMOTE_CHANGED)
            }
            val t = change.local ?: Task(next.title)
            if (change.incoming) {
                val value = t.copy(title = next.title, description = next.notes, status = next.status)
                repo = repo.save(repo.main, value)
            }
            links[t.id] = Link(t.id, remote.id, next)
        }
        return Payload(repo, updated())
    }
}
