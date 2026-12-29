package io.gittask.app.data

import io.gittask.app.model.*
import org.json.JSONArray
import org.json.JSONObject

/** Stable wire names are independent of the language selected in Android. */
object CatalogJson {
    private const val FORMAT = "io.gittask.catalog.v1"

    fun encode(repositories: List<Repository>): String = JSONObject()
        .put("format", FORMAT)
        .put("repositories", JSONArray(repositories.map(::writeRepository)))
        .toString()

    fun decode(json: String): List<Repository> {
        val root = JSONObject(json)
        if (!root.has("format") && root.has("branches")) return listOf(readLegacy(root))
        require(root.getString("format") == FORMAT)
        val items = root.items("repositories").map(::readRepository)
        require(items.distinctBy { it.id }.size == items.size)
        return items
    }

    private fun writeRepository(repository: Repository) = with(repository) {
        JSONObject().put("id", id).put("name", name).put("description", description)
            .put("color", color).put("createdAt", createdAt).put("pinned", pinned)
            .put("branches", JSONArray(branches.map { b ->
                JSONObject().put("id", b.id).put("name", b.name).put("description", b.description)
                    .put("isMain", b.isMain).put("parentBranchId", b.parentId)
                    .put("createdAt", b.createdAt).put("head", b.head)
            }))
            .put("commits", JSONArray(commits.map { c ->
                JSONObject().put("id", c.id).put("timestamp", c.timestamp).put("branchId", c.branchId)
                    .put("branchName", c.branchName).put("action", c.action.name).put("related", c.related)
                    .put("parent", c.parent).put("merged", c.merged)
                    .put("changes", JSONArray(c.changes.map { change ->
                        JSONObject().put("before", change.before?.let(::writeTask))
                            .put("after", change.after?.let(::writeTask))
                    }))
            }))
    }

    private fun writeTask(task: Task) = with(task) {
        JSONObject().put("id", id).put("title", title).put("description", description)
            .put("status", status.ordinal).put("createdAt", createdAt).put("updatedAt", updatedAt)
    }

    private fun readRepository(root: JSONObject): Repository {
        val branches = root.items("branches").map { b ->
            b.branch(b.getString("head"))
        }
        val commits = root.items("commits").map { c ->
            Commit(
                c.getString("branchId"), c.getString("branchName"), Action.valueOf(c.getString("action")),
                c.optional("parent"), c.optional("merged"), c.optString("related"),
                c.items("changes").map {
                    Change(it.optJSONObject("before")?.task(), it.optJSONObject("after")?.task())
                },
                c.getLong("timestamp"), c.getString("id"),
            )
        }
        return root.repository(branches, commits)
    }

    internal fun JSONObject.repository(branches: List<Branch>, commits: List<Commit>): Repository {
        val owner = hashMapOf<String, String>()
        require(commits.count { it.action == Action.ROOT } == 1)
        for (commit in commits) {
            // Require topological order so malformed imports cannot create cycles.
            require((commit.parent == null) == (commit.action == Action.ROOT))
            require(commit.parent == null || commit.parent in owner)
            require(commit.merged == null || (commit.action == Action.MERGE &&
                commit.merged != commit.parent && commit.merged in owner))
            require(commit.branchId.isNotBlank() && commit.branchName.isNotBlank())
            require(commit.id.isNotBlank() && owner.put(commit.id, commit.branchId) == null)
            require(commit.changes.distinctBy { it.taskId }.size == commit.changes.size)
            if (commit.action == Action.CHANGE) require(commit.changes.size == 1)
        }
        require(branches.all { owner[it.head] == it.id && it.id.isNotBlank() && it.name.isNotBlank() })
        require(branches.distinctBy { it.id }.size == branches.size)
        val color = optString("color", "#487CE6")
        require(color.matches(Regex("#[0-9a-fA-F]{6}")))
        return Repository(getString("name"), optString("description"), color, branches, commits,
            getString("id"), getLong("createdAt"), optBoolean("pinned"))
    }

    internal fun JSONObject.branch(head: String) = Branch(
        getString("name"), head, getString("id"), optString("description"),
        optional("parentBranchId"), getBoolean("isMain"), getLong("createdAt"),
    )

    internal fun JSONObject.task(): Task {
        val created = getLong("createdAt")
        return Task(getString("title"), optString("description"), Status.entries[getInt("status")],
            getString("id"), created, optLong("updatedAt", created))
    }

    internal fun JSONObject.items(key: String): List<JSONObject> = getJSONArray(key).let { array ->
        List(array.length(), array::getJSONObject)
    }

    private fun JSONObject.optional(key: String): String? = if (isNull(key)) null else getString(key)
}
