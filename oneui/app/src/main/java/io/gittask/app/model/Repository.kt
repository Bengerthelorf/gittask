package io.gittask.app.model

import java.util.UUID

internal fun newId(): String = UUID.randomUUID().toString()

enum class Status { TODO, ACTIVE, DONE }

data class Task(
    val title: String,
    val description: String = "",
    val status: Status = Status.TODO,
    val id: String = newId(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
) {
    init { require(title.isNotBlank() && id.isNotBlank()) }

    fun sameContent(other: Task?): Boolean =
        other != null && id == other.id && title == other.title &&
            description == other.description && status == other.status
}

data class Change(val before: Task?, val after: Task?) {
    init {
        require(before != null || after != null)
        require(before == null || after == null || before.id == after.id)
    }

    val taskId get() = (after ?: checkNotNull(before)).id
}

enum class Action { ROOT, FORK, RENAME, CHANGE, MERGE, IMPORT }

data class Commit(
    val branchId: String,
    val branchName: String,
    val action: Action,
    val parent: String? = null,
    val merged: String? = null,
    val related: String = "",
    val changes: List<Change> = emptyList(),
    val timestamp: Long = System.currentTimeMillis(),
    val id: String = newId(),
)

data class Branch(
    val name: String,
    val head: String,
    val id: String = newId(),
    val description: String = "",
    val parentId: String? = null,
    val isMain: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
)

/** A branch is a pointer. A fork shares its ancestors, never a mutable task list. */
data class Repository(
    val name: String,
    val description: String,
    val color: String,
    val branches: List<Branch>,
    val commits: List<Commit>,
    val id: String = newId(),
    val createdAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
) {
    companion object {
        fun create(
            name: String, description: String = "", color: String = "#487CE6",
            now: Long = System.currentTimeMillis(),
        ): Repository {
            val root = Commit(newId(), "main", Action.ROOT, timestamp = now)
            val main = Branch(root.branchName, root.id, root.branchId, isMain = true, createdAt = now)
            return Repository(name.trim(), description.trim(), color, listOf(main), listOf(root), createdAt = now)
        }
    }

    init {
        require(name.isNotBlank() && id.isNotBlank())
        require(branches.count { it.isMain } == 1)
    }

    val main: Branch get() = branches.first { it.isMain }
    val lastActivity get() = commits.last().timestamp
    val branchOrder: List<String> by lazy { commits.map { it.branchId }.distinct() }
    val byId: Map<String, Commit> by lazy { commits.associateBy { it.id } }
    private val heads by lazy { branches.associate { it.head to lazy { snapshot(it.head) } } }

    fun branch(id: String?) = branches.find { it.id == id }
    fun tasks(branch: Branch): Map<String, Task> = heads.getValue(branch.head).value

    /** Merges store their delta against the first parent. We can stop at the newest
     * occurrence of each task, including tombstones, without replaying the whole DAG. */
    internal fun snapshot(head: String?): Map<String, Task> {
        val latest = LinkedHashMap<String, Task?>()
        var cursor = head
        while (cursor != null) {
            val commit = byId.getValue(cursor)
            for (change in commit.changes) {
                if (!latest.containsKey(change.taskId)) latest[change.taskId] = change.after
            }
            cursor = commit.parent
        }
        return latest.values.filterNotNull().associateBy { it.id }
    }

    fun reachable(head: String): Set<String> {
        val result = mutableSetOf<String>()
        val pending = ArrayDeque<String>()
        pending.add(head)
        while (pending.isNotEmpty()) {
            val current = pending.removeLast()
            if (!result.add(current)) continue
            val item = byId.getValue(current)
            item.parent?.let(pending::add)
            item.merged?.let(pending::add)
        }
        return result
    }

    fun history(branch: Branch? = null, taskId: String? = null): List<Commit> {
        val ancestors = branch?.let { reachable(it.head) }
        return commits.asReversed().filter { item ->
            (ancestors == null || item.id in ancestors) &&
                (taskId == null || item.changes.any { it.taskId == taskId })
        }
    }

    fun allowsBranch(name: String, excludeId: String? = null) = name.isNotBlank() &&
        branches.none { it.id != excludeId && it.name.equals(name.trim(), ignoreCase = true) }

    fun fork(
        parent: Branch, name: String, description: String = "", now: Long = System.currentTimeMillis(),
    ): Repository {
        require(parent in branches && allowsBranch(name))
        val fork = Commit(newId(), name.trim(), Action.FORK, parent.head, related = parent.name, timestamp = now)
        val branch = Branch(fork.branchName, fork.id, fork.branchId, description.trim(), parent.id, createdAt = now)
        return copy(branches = branches + branch, commits = commits + fork)
    }

    fun editBranch(branch: Branch, name: String, description: String): Repository {
        require(branch in branches && allowsBranch(name, branch.id))
        require(!branch.isMain || name == branch.name)
        val edited = branch.copy(name = name.trim(), description = description.trim())
        if (edited == branch) return this
        val revision = Commit(branch.id, edited.name, Action.RENAME, branch.head, related = branch.name)
        return copy(
            branches = branches.map { if (it == branch) edited.copy(head = revision.id) else it },
            commits = commits + revision,
        )
    }

    fun removeBranch(branch: Branch): Repository {
        require(branch in branches && !branch.isMain)
        val keep = branches.filterNot { it == branch }.map {
            if (it.parentId == branch.id) it.copy(parentId = branch.parentId) else it
        }
        // Preserve merged commits and ancestors shared by descendants.
        val referenced = keep.flatMapTo(hashSetOf()) { reachable(it.head) }
        return copy(branches = keep, commits = commits.filter { it.id in referenced })
    }

    fun save(branch: Branch, task: Task, now: Long = System.currentTimeMillis()): Repository {
        val before = tasks(branch)[task.id]
        if (task.sameContent(before)) return this
        val after = task.copy(createdAt = before?.createdAt ?: task.createdAt, updatedAt = now)
        return append(branch, listOf(Change(before, after)), now)
    }

    fun delete(branch: Branch, taskId: String, now: Long = System.currentTimeMillis()) =
        append(branch, listOf(Change(tasks(branch).getValue(taskId), null)), now)

    internal fun append(branch: Branch, changes: List<Change>, now: Long, source: Branch? = null): Repository {
        require(branch in branches)
        val revision = Commit(
            branch.id, branch.name, if (source == null) Action.CHANGE else Action.MERGE,
            branch.head, source?.head, source?.name.orEmpty(), changes, now,
        )
        return copy(
            branches = branches.map { if (it == branch) branch.copy(head = revision.id) else it },
            commits = commits + revision,
        )
    }
}
