package io.gittask.app.sync

import android.content.Context
import io.gittask.app.data.Catalog
import io.gittask.app.data.CatalogState
import io.gittask.app.model.Repository
import io.gittask.app.model.newId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class Config(
    val destinations: List<Destination> = emptyList(), val head: String? = null,
    val success: Map<Destination, Long> = emptyMap(), val failed: Set<Destination> = emptySet(),
    val pending: String? = null, val reconnect: Boolean = false,
) {
    val primary get() = destinations.firstOrNull()

    fun json() = JSONObject().put("destinations", JSONArray(destinations.map { it.name }))
        .put("head", head).put("success", JSONObject(success.mapKeys { it.key.name }))
        .put("failed", JSONArray(failed.map { it.name })).put("pending", pending).put("reconnect", reconnect)
    companion object {
        fun read(raw: String?): Config {
            val o = JSONObject(raw ?: return Config())
            val success = o.getJSONObject("success")
            return Config(o.getJSONArray("destinations").strings().map(Destination::valueOf),
                o.optString("head").ifEmpty { null },
                success.keys().asSequence().associate { Destination.valueOf(it) to success.getLong(it) },
                o.getJSONArray("failed").strings().mapTo(mutableSetOf(), Destination::valueOf),
                o.optString("pending").ifEmpty { null }, o.optBoolean("reconnect"))
        }
    }
}

internal class SyncManager(
    context: Context, private val catalog: Catalog,
    val accounts: Accounts = Accounts(context),
    private val openStore: (Destination) -> HistoryStore = accounts::history,
) {
    private val prefs = context.getSharedPreferences("history_sync", Context.MODE_PRIVATE)
    val device = prefs.getString("writer", null) ?: newId().also {
        check(prefs.edit().putString("writer", it).commit())
    }
    val revision = MutableStateFlow(0)
    private val lock = Mutex()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun config(id: String) = Config.read(prefs.getString("repo-$id", null))
    private fun persist(id: String, value: Config) {
        check(prefs.edit().putString("repo-$id", value.json().toString()).commit())
        revision.value++
    }

    /** Shared by automatic history publishing and interactive account changes. */
    suspend fun <T> exclusive(block: suspend () -> T) = withContext(Dispatchers.IO) {
        lock.withLock { block() }
    }

    init {
        // Only user-enabled repositories. Publishing after a burst of edits and on
        // process startup needs no background service, alarms or saved OAuth UI.
        scope.launch {
            catalog.state.collectLatest { state ->
                if (state !is CatalogState.Ready) return@collectLatest
                delay(2500)
                for (repo in state.repositories) {
                    if (config(repo.id).primary == null) continue
                    // Don't cancel a network transaction when its own catalog update emits.
                    withContext(NonCancellable) {
                        exclusive {
                            if (config(repo.id).primary != null && catalog.items.contains(repo)) {
                                try { sync(repo) } catch (_: Exception) { /* failure recorded per target */ }
                            }
                        }
                    }
                }
            }
        }
    }

    fun disconnect(id: String, d: Destination) {
        val c = config(id)
        ensure(c.primary != d || c.destinations.size == 1, Issue.CONFLICT)
        val remaining = c.destinations - d
        persist(id, c.copy(destinations = remaining, failed = c.failed - d, success = c.success - d,
            head = c.head.takeIf { remaining.isNotEmpty() }))
    }

    fun forget(name: String) {
        for (repo in catalog.items) {
            ensure(config(repo.id).destinations.none { it.name == name } &&
                catalog.binding(repo.id)?.let { it.writer == device && it.provider.name == name && !config(repo.id).reconnect } != true, Issue.CONFLICT)
        }
        accounts.vault.forget(name)
    }

    suspend fun promote(repo: Repository, d: Destination, removePrevious: Boolean) {
        val c = config(repo.id)
        val old = c.primary ?: throw SyncFailure(Issue.MISSING)
        ensure(d in c.destinations && d != old && c.head != null, Issue.MISSING)
        val store = openStore(d)
        val versions = store.versions().filter { it.repo == repo.id }
        val parents = versions.flatMap { it.parents }.toSet()
        val tip = versions.singleOrNull { it.id !in parents }
        ensure(tip != null && tip.id == c.head, Issue.CONFLICT)
        ensure(store.open(checkNotNull(tip)).data == Payload(repo, catalog.binding(repo.id)), Issue.CONFLICT)
        assertCurrent(repo)
        val kept = if (removePrevious) c.destinations - old else c.destinations
        persist(repo.id, c.copy(destinations = listOf(d) + (kept - d), failed = c.failed - d))
    }

    fun assertCurrent(repo: Repository) = ensure(catalog.items.any { it == repo }, Issue.REMOTE_CHANGED)

    suspend fun sync(repo: Repository, add: Destination? = null): Repository {
        assertCurrent(repo)
        val id = repo.id
        var cfg = config(id)
        val targets = (cfg.destinations + listOfNotNull(add)).distinct()
        val primary = targets.firstOrNull() ?: return repo
        val data = Payload(repo, catalog.binding(id))
        val source: HistoryStore
        val snapshot = try {
            source = openStore(primary)
            val next = History(source).sync(data, cfg.head)
            if (data != next.data) catalog.synced(repo, next.data) else assertCurrent(repo)
            next
        } catch (failure: Exception) {
            if (primary == cfg.primary) persist(id, cfg.copy(failed = cfg.failed + primary))
            throw failure
        }
        cfg = cfg.copy(destinations = targets, head = snapshot.version.id,
            success = cfg.success + (primary to System.currentTimeMillis()), failed = cfg.failed - primary)
        persist(id, cfg)
        val failed = mutableSetOf<Destination>()
        for (d in targets.drop(1)) {
            try {
                History(openStore(d)).replicate(snapshot, source)
                cfg = cfg.copy(success = cfg.success + (d to System.currentTimeMillis()))
            } catch (_: Exception) { failed += d }
        }
        persist(id, cfg.copy(failed = failed))
        if (failed.isNotEmpty()) throw SyncFailure(Issue.PARTIAL)
        return snapshot.data.repository
    }

    suspend fun restore(snapshot: Snapshot) {
        val data = snapshot.data
        val id = data.repository.id
        // A historical restore never implicitly resumes writes, even on the old device.
        if (catalog.items.any { it.id == id }) {
            catalog.addCopies(listOf(data.repository))
        } else {
            persist(id, Config(reconnect = data.binding != null))
            catalog.synced(null, data)
        }
    }

    suspend fun bind(repo: Repository, provider: Provider, list: RemoteList) {
        val previous = catalog.binding(repo.id)
        ensure(catalog.items.none { other ->
            val b = catalog.binding(other.id)
            other.id != repo.id && b?.provider == provider && b.list == list.id
        }, Issue.CONFLICT)
        val links = previous?.takeIf { it.provider == provider && it.list == list.id }?.links.orEmpty()
        val b = Binding(provider, list.id, list.name, device, links)
        ensure(config(repo.id).pending == null, Issue.UNCERTAIN)
        catalog.synced(repo, Payload(repo, b))
        persist(repo.id, config(repo.id).copy(reconnect = false))
        sync(repo)
    }

    suspend fun unbind(repo: Repository) {
        catalog.synced(repo, Payload(repo))
        clearPending(repo.id)
        sync(repo)
    }

    fun clearPending(id: String) = persist(id, config(id).copy(pending = null))

    fun plan(repo: Repository): TaskPlan? {
        val binding = catalog.binding(repo.id) ?: return null
        if (binding.writer != device || config(repo.id).reconnect) return null
        ensure(config(repo.id).pending == null, Issue.UNCERTAIN)
        val service = accounts.tasks(binding.provider)
        ensure(service.lists().any { it.id == binding.list }, Issue.MISSING)
        return TaskPlan(repo, binding, service, service.fetch(binding.list))
    }

    suspend fun apply(plan: TaskPlan) {
        val repo = plan.original
        assertCurrent(repo)
        ensure(catalog.binding(repo.id) == plan.binding && config(repo.id).pending == null, Issue.REMOTE_CHANGED)
        // Recheck the writer and the branch after the confirmation dialog.
        ensure(sync(repo) == repo && catalog.binding(repo.id) == plan.binding, Issue.REMOTE_CHANGED)
        val data = plan.apply { binding, pending ->
            // Network operations are synchronous on the IO worker. Persist success
            // before moving to another create even if the activity disappears.
            catalog.synced(repo, Payload(repo, binding))
            persist(repo.id, config(repo.id).copy(pending = pending))
        }
        catalog.synced(repo, data)
        sync(data.repository)
    }
}
