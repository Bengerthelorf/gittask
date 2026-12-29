package io.gittask.app.data

import android.content.Context
import io.gittask.app.sync.Binding
import io.gittask.app.sync.Payload
import org.json.JSONObject
import android.util.AtomicFile
import io.gittask.app.model.Repository
import io.gittask.app.model.newId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream

sealed interface CatalogState {
    data object Loading : CatalogState
    data object Failed : CatalogState
    data class Ready(val repositories: List<Repository>) : CatalogState
}

class Catalog(context: Context) {
    private val cloudSettings = context.getSharedPreferences("history_sync", Context.MODE_PRIVATE)
    private val disk = AtomicFile(File(context.filesDir, "catalog.json"))
    private val legacy = File(context.getDir("flutter", Context.MODE_PRIVATE), "repositories.hive")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val mutable = MutableStateFlow<CatalogState>(CatalogState.Loading)
    val state = mutable.asStateFlow()
    val items get() = (state.value as? CatalogState.Ready)?.repositories.orEmpty()

    // Written in the same AtomicFile transaction as tasks. File-picker exports
    // intentionally omit cloud bindings, installation IDs and credentials.
    @Volatile private var bindings = emptyMap<String, Binding>()
    internal fun binding(id: String) = bindings[id]

    init { load() }

    fun load() = scope.launch {
        lock.withLock {
            if (mutable.value is CatalogState.Ready) return@withLock
            mutable.value = CatalogState.Loading
            mutable.value = try {
                val data = when {
                    disk.baseFile.exists() || File(disk.baseFile.path + ".bak").exists() ->
                        disk.readFully().decodeToString(throwOnInvalidSequence = true).let { raw ->
                            val connections = JSONObject(raw).optJSONObject("connections")
                            bindings = connections?.keys()?.asSequence()?.associateWith {
                                Binding.read(connections.getJSONObject(it))
                            }.orEmpty()
                            CatalogJson.decode(raw)
                        }
                    legacy.exists() -> readHive(legacy.readBytes()).also { write(it) }
                    else -> emptyList()
                }
                CatalogState.Ready(data)
            } catch (error: Exception) {
                CatalogState.Failed
            }
        }
    }

    private fun write(data: List<Repository>, links: Map<String, Binding> = bindings) {
        val remaining = links.filterKeys { id -> data.any { it.id == id } }
        val root = JSONObject(CatalogJson.encode(data))
        if (remaining.isNotEmpty()) root.put("connections", JSONObject(remaining.mapValues { it.value.json() }))
        val bytes = root.toString().toByteArray()
        val file = disk.startWrite()
        try {
            file.write(bytes)
            disk.finishWrite(file)
            bindings = remaining
        } catch (failure: Throwable) {
            disk.failWrite(file)
            throw failure
        }
    }

    /** Serialize writes, and publish only durable snapshots. Never replace a newer
     * branch head with an old dialog or a merge plan from another window. */
    private suspend fun commit(update: (List<Repository>) -> List<Repository>) =
        withContext(Dispatchers.IO + NonCancellable) {
            lock.withLock {
                val current = (mutable.value as CatalogState.Ready).repositories
                val next = update(current)
                if (current != next) {
                    // Re-importing a removed repository must never resume an old cloud subscription.
                    val removed = current.map { it.id }.toSet() - next.map { it.id }.toSet()
                    if (removed.isNotEmpty()) {
                        val edit = cloudSettings.edit()
                        removed.forEach { edit.remove("repo-$it") }
                        check(edit.commit())
                    }
                    write(next)
                    mutable.value = CatalogState.Ready(next)
                }
            }
        }

    internal suspend fun synced(previous: Repository?, next: Payload) =
        withContext(Dispatchers.IO + NonCancellable) {
            lock.withLock {
                val current = (mutable.value as CatalogState.Ready).repositories
                val id = next.repository.id
                check(current.firstOrNull { it.id == id } == previous)
                val items = if (previous == null) current + next.repository
                    else current.map { if (it.id == id) next.repository else it }
                val links = if (next.binding == null) bindings - id else bindings + (id to next.binding)
                if (current != items || links != bindings) {
                    write(items, links)
                    mutable.value = CatalogState.Ready(items)
                }
            }
        }

    suspend fun replace(previous: Repository?, next: Repository?) = commit { items ->
        when {
            previous == null -> {
                require(next != null && items.none { it.id == next.id })
                items + next
            }
            else -> {
                require(next == null || next.id == previous.id)
                check(items.firstOrNull { it.id == previous.id } == previous)
                items.mapNotNull { if (it.id == previous.id) next else it }
            }
        }
    }

    suspend fun addCopies(incoming: List<Repository>) = commit { current ->
        val ids = current.mapTo(hashSetOf()) { it.id }
        current + incoming.map { if (ids.add(it.id)) it else it.copy(id = newId()) }
    }

    companion object {
        fun readBackup(input: InputStream): List<Repository> {
            // A document provider can return an unbounded stream or a missing file size.
            val output = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val count = input.read(chunk)
                if (count == -1) break
                require(output.size() + count <= 32 * 1024 * 1024)
                output.write(chunk, 0, count)
            }
            val bytes = output.toByteArray()
            // Hive starts with a little-endian length. Its low byte can itself be '{'.
            val frame = bytes.size >= 10 && bytes[4].toInt() == 1 &&
                java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).int in 10..bytes.size
            val result = if (frame) readHive(bytes) else {
                CatalogJson.decode(bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF"))
            }
            require(result.isNotEmpty())
            return result
        }
    }
}
