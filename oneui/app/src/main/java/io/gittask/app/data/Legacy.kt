package io.gittask.app.data

import io.gittask.app.data.CatalogJson.branch
import io.gittask.app.data.CatalogJson.items
import io.gittask.app.data.CatalogJson.repository
import io.gittask.app.data.CatalogJson.task
import io.gittask.app.model.*
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Read only the Hive 2 Box<String> with UUID keys written by StorageService.
 * Validate complete frames before accepting the last value for each key. */
internal fun readHive(bytes: ByteArray): List<Repository> {
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val live = linkedMapOf<String, String>()
    fun text(size: Int): String {
        require(size in 0..buffer.remaining())
        return ByteArray(size).also { buffer.get(it) }.decodeToString(throwOnInvalidSequence = true)
    }
    while (buffer.hasRemaining()) {
        val offset = buffer.position()
        val size = buffer.int
        require(size in 10..(bytes.size - offset))
        val end = offset + size - 4
        val crc = CRC32().apply { update(bytes, offset, size - 4) }
        require(buffer.getInt(end) == crc.value.toInt())
        require(buffer.get().toInt() == 1)
        val key = text(buffer.get().toInt() and 255)
        if (buffer.position() == end) {
            live.remove(key)
        } else {
            require(buffer.get().toInt() == 4)
            val length = buffer.int
            require(length == end - buffer.position())
            live[key] = text(length)
        }
        buffer.position(end + 4)
    }
    return live.map { (id, json) -> readLegacy(JSONObject(json)).also { require(it.id == id) } }
}

/** Flutter copied the parent's commit array at fork time. Deduplicate by commit
 * ID, then reconcile with the stored branch snapshot. Old merge messages did
 * not record per-task deltas, so the saved snapshot is authoritative. */
internal fun readLegacy(root: JSONObject): Repository {
    val branches = root.items("branches").sortedByDescending { it.getBoolean("isMain") }
    val main = branches.first()
    val first = Commit(main.getString("id"), main.getString("name"), Action.ROOT,
        timestamp = root.getLong("createdAt"))
    val log = linkedMapOf(first.id to first)
    val heads = mutableListOf<Branch>()
    for (record in branches) {
        val id = record.getString("id")
        val name = record.getString("name")
        val tasks = mutableMapOf<String, Task>()
        var head = first.id
        for (item in record.items("commits")) {
            val commitId = item.getString("id")
            val commit = log.getOrPut(commitId) {
                val before = item.getJSONObject("oldState")
                val after = item.getJSONObject("newState")
                val kind = when (item.getString("taskId")) {
                    "branch" -> if (before.has("parentBranchId")) Action.FORK else Action.RENAME
                    "merge" -> Action.MERGE
                    else -> Action.CHANGE
                }
                val changes = if (kind == Action.CHANGE) listOf(
                    Change(before.takeIf { it.has("id") }?.task(), after.takeIf { it.has("id") }?.task()),
                ) else emptyList()
                val relatedId = before.optString("branchId", before.optString("parentBranchId"))
                val related = when (kind) {
                    Action.MERGE -> item.getString("message")
                    Action.FORK -> branches.find { it.getString("id") == relatedId }?.getString("name")
                        ?: before.optString("name", item.optString("message"))
                    Action.RENAME -> before.optString("name")
                    else -> ""
                }
                Commit(id, name, kind, head, related = related, changes = changes,
                    timestamp = item.getLong("timestamp"), id = commitId)
            }
            head = commit.id
            for (change in commit.changes) {
                if (change.after == null) tasks.remove(change.taskId) else tasks[change.taskId] = change.after
            }
        }
        val saved = record.items("tasks").associate { it.getString("id") to it.task() }
        val delta = (tasks.keys + saved.keys).filter { tasks[it] != saved[it] }.map { Change(tasks[it], saved[it]) }
        if (delta.isNotEmpty() || (!record.getBoolean("isMain") && log.getValue(head).branchId != id)) {
            val imported = Commit(id, name, Action.IMPORT, head, changes = delta,
                timestamp = maxOf(record.getLong("createdAt"), log.getValue(head).timestamp))
            log[imported.id] = imported
            head = imported.id
        }
        heads += record.branch(head)
    }
    // Preserve parent order even if the device clock changed between edits.
    val ordered = mutableListOf<Commit>()
    val visited = mutableSetOf<String>()
    for (item in log.values.sortedBy { it.timestamp }) {
        var cursor: Commit? = item
        val missing = mutableListOf<Commit>()
        while (cursor != null && visited.add(cursor.id)) {
            missing += cursor
            cursor = cursor.parent?.let(log::getValue)
        }
        ordered += missing.asReversed()
    }
    return root.repository(heads, ordered)
}
