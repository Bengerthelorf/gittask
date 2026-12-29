package io.gittask.app.data

import android.content.Context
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
    private val disk = AtomicFile(File(context.filesDir, "catalog.json"))
    private val legacy = File(context.getDir("flutter", Context.MODE_PRIVATE), "repositories.hive")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val mutable = MutableStateFlow<CatalogState>(CatalogState.Loading)
    val state = mutable.asStateFlow()
    val items get() = (state.value as? CatalogState.Ready)?.repositories.orEmpty()

    init { load() }

    fun load() = scope.launch {
        lock.withLock {
            if (mutable.value is CatalogState.Ready) return@withLock
            mutable.value = CatalogState.Loading
            mutable.value = try {
                val data = when {
                    disk.baseFile.exists() || File(disk.baseFile.path + ".bak").exists() ->
                        CatalogJson.decode(disk.readFully().decodeToString(throwOnInvalidSequence = true))
                    legacy.exists() -> readHive(legacy.readBytes()).also(::write)
                    else -> emptyList()
                }
                CatalogState.Ready(data)
            } catch (error: Exception) {
                CatalogState.Failed
            }
        }
    }

    private fun write(data: List<Repository>) {
        val bytes = CatalogJson.encode(data).toByteArray()
        val file = disk.startWrite()
        try {
            file.write(bytes)
            disk.finishWrite(file)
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
                    write(next)
                    mutable.value = CatalogState.Ready(next)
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
