package io.gittask.app.sync

import io.gittask.app.data.CatalogJson
import io.gittask.app.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal enum class Destination { WEBDAV, DRIVE, ONEDRIVE }
internal enum class Provider { GOOGLE, MICROSOFT, CALDAV }

internal enum class Issue {
    LOGIN, ADDRESS, INVALID, OFFLINE, MISSING, CONFLICT, UNSUPPORTED, PARTIAL, UNCERTAIN, REMOTE_CHANGED, LIMIT
}
internal class SyncFailure(val issue: Issue) : IOException(issue.name)
internal fun ensure(ok: Boolean, issue: Issue = Issue.INVALID) {
    if (!ok) throw SyncFailure(issue)
}

internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
internal fun JSONArray.strings() = (0 until length()).map { getString(it) }

/** Each file is an immutable, self-contained version. Its parents are publication IDs,
 * distinct from the task commit parents inside the catalog. Concurrent publishes
 * form multiple tips instead of replacing each other or relying on device time. */
internal data class Version(
    val repo: String, val id: String = newId(), val parents: List<String> = emptyList(),
    val time: Long = System.currentTimeMillis(),
) {
    val filename get() = (listOf("gittask", repo, id, time.toString()) + parents).joinToString("_") + ".json"

    companion object {
        private val uuid = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        fun parse(file: String): Version? {
            if (!file.startsWith("gittask_") || !file.endsWith(".json")) return null
            val parts = file.removeSuffix(".json").split('_')
            if (parts.size !in 4..6 || !parts[1].matches(uuid) || !parts[2].matches(uuid) ||
                parts.drop(4).any { !it.matches(uuid) || it == parts[2] }) return null
            val time = parts[3].toLongOrNull() ?: return null
            return Version(parts[1], parts[2], parts.drop(4), time).takeIf { it.filename == file }
        }
    }
}

internal data class Payload(val repository: Repository, val binding: Binding? = null)
internal data class Snapshot(val version: Version, val data: Payload) {
    fun encode(): ByteArray {
        ensure(version.repo == data.repository.id && Version.parse(version.filename) == version)
        val encoded = JSONObject().put("format", FORMAT).put("file", version.filename)
            .put("catalog", JSONObject(CatalogJson.encode(listOf(data.repository))))
            .put("binding", data.binding?.json()).toString().toByteArray()
        ensure(encoded.size <= FILE_LIMIT, Issue.LIMIT)
        return encoded
    }

    companion object {
        const val FILE_LIMIT = 32 * 1024 * 1024
        const val FORMAT = "io.gittask.history.v1"
        fun decode(version: Version, bytes: ByteArray): Snapshot {
            ensure(bytes.size <= FILE_LIMIT, Issue.LIMIT)
            try {
                val o = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
                ensure(o.getString("format") == FORMAT && o.getString("file") == version.filename)
                val catalog = o.getJSONObject("catalog")
                ensure(catalog.getString("format") == "io.gittask.catalog.v1")
                val repo = CatalogJson.decode(catalog.toString()).single()
                ensure(repo.id == version.repo && repo.branches.none { it.name.isBlank() })
                val binding = if (o.has("binding")) Binding.read(o.getJSONObject("binding")) else null
                return Snapshot(version, Payload(repo, binding))
            } catch (failure: SyncFailure) {
                throw failure
            } catch (_: Exception) {
                throw SyncFailure(Issue.INVALID)
            }
        }
    }
}

internal interface HistoryStore {
    fun versions(): List<Version>
    fun read(version: Version): ByteArray
    fun create(version: Version, bytes: ByteArray)
}
internal fun HistoryStore.open(version: Version) = Snapshot.decode(version, read(version))
internal fun HistoryStore.putVerified(snapshot: Snapshot) {
    val bytes = snapshot.encode()
    create(snapshot.version, bytes)
    ensure(read(snapshot.version).contentEquals(bytes))
}

/** Preserve diverging heads as real branches. The existing merge screen can then
 * resolve them using the original common ancestor. Never flatten task history. */
internal fun reconcile(left: Payload, right: Payload, base: Payload?): Payload {
    if (left == right || right == base) return left
    if (left == base) return right
    val a = left.repository
    val b = right.repository
    val old = base?.repository
    ensure(a.id == b.id && a.main.id == b.main.id &&
        a.commits.first().id == b.commits.first().id, Issue.CONFLICT)
    fun <T> field(l: T, r: T, previous: T?): T = when {
        l == r || r == previous -> l
        l == previous -> r
        else -> throw SyncFailure(Issue.CONFLICT)
    }
    val info = field(left.binding, right.binding, base?.binding)
    val union = a.commits.toMutableList()
    b.commits.forEach { c ->
        val prior = a.byId[c.id]
        if (prior == null) union += c else ensure(prior == c)
    }
    val branches = mutableListOf<Branch>()
    val names = (a.branches + b.branches).mapTo(mutableSetOf()) { it.name.lowercase() }
    for (id in (a.branches + b.branches).map { it.id }.distinct()) {
        val l = a.branch(id)
        val r = b.branch(id)
        val previous = old?.branch(id)
        when {
            l == r || r == previous -> l?.let(branches::add)
            l == previous -> r?.let(branches::add)
            l == null || r == null -> throw SyncFailure(Issue.CONFLICT)
            l.head in b.reachable(r.head) -> branches += r
            r.head in a.reachable(l.head) -> branches += l
            else -> {
                // The published head stays on the shared branch until reviewed.
                branches += r
                var n = 1
                while (!names.add("${l.name}-offline-$n".lowercase())) n++
                val fork = Commit(newId(), "${l.name}-offline-$n", Action.FORK, parent = l.head, related = l.name)
                union += fork
                branches += Branch(fork.branchName, fork.id, fork.branchId, l.description, id, createdAt = fork.timestamp)
            }
        }
    }
    ensure(branches.distinctBy { it.name.lowercase() }.size == branches.size, Issue.CONFLICT)
    return Payload(a.copy(
        name = field(a.name, b.name, old?.name), color = field(a.color, b.color, old?.color),
        description = field(a.description, b.description, old?.description),
        pinned = field(a.pinned, b.pinned, old?.pinned), branches = branches, commits = union,
    ), info)
}

internal class History(private val store: HistoryStore) {
    fun sync(local: Payload, acknowledged: String?): Snapshot {
        val id = local.repository.id
        val versions = store.versions().filter { it.repo == id }.distinct()
        ensure(versions.distinctBy { it.id }.size == versions.size)
        val index = versions.associateBy { it.id }
        val known = acknowledged?.let { index[it] ?: throw SyncFailure(Issue.MISSING) }
        val parents = versions.flatMapTo(hashSetOf()) { it.parents }
        val tips = versions.filterNot { it.id in parents }.sortedBy { it.id }
        ensure(versions.isEmpty() || tips.isNotEmpty())
        ensure(tips.size <= 2, Issue.CONFLICT)
        val latest = tips.map { store.open(it) }
        if (latest.size == 1 && latest.first().data == local) return latest.first()
        val base = known?.let { k -> latest.find { it.version == k } ?: store.open(k) }?.data
        var merged = local
        for (snapshot in latest) merged = reconcile(merged, snapshot.data, base)
        if (latest.size == 1 && latest.first().data == merged) return latest.first()
        val version = Version(id, parents = tips.map { it.id })
        return Snapshot(version, merged).also(store::putVerified)
    }

    fun replicate(snapshot: Snapshot, source: HistoryStore? = null) {
        val versions = store.versions().filter { it.repo == snapshot.version.repo }
        if (snapshot.version in versions) {
            ensure(store.open(snapshot.version) == snapshot)
        } else {
            ensure(versions.none { it.id == snapshot.version.id })
            // If the backup missed several syncs, fill the intervening chain.
            // Otherwise a stale head would look like an independent edit on promotion.
            val present = versions.mapTo(mutableSetOf()) { it.id }
            if (source != null && present.isNotEmpty() && snapshot.version.parents.any { it !in present }) {
                val available = source.versions().filter { it.repo == snapshot.version.repo }.associateBy { it.id }
                val missing = linkedSetOf<Version>()
                val pending = ArrayDeque(snapshot.version.parents)
                while (pending.isNotEmpty()) {
                    val id = pending.removeFirst()
                    if (id in present) continue
                    val v = available[id] ?: throw SyncFailure(Issue.MISSING)
                    if (missing.add(v)) pending.addAll(v.parents)
                }
                for (v in missing.toList().asReversed()) store.putVerified(source.open(v))
            }
            store.putVerified(snapshot)
        }
    }
}
