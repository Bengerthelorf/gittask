package io.gittask.app.data

import android.content.Context
import io.gittask.app.R
import io.gittask.app.model.*

/** Opt-in, editable examples go through the same fork and merge operations as user data. */
internal fun Context.sampleRepositories(): List<Repository> {
    val now = System.currentTimeMillis()
    val hour = 3_600_000L
    fun simple(name: String, note: Int, color: String, titles: Int, completed: Int, age: Int): Repository {
        val start = now - age * hour
        var repo = Repository.create(name, getString(note), color, start)
        getString(titles).split(" · ").forEachIndexed { index, title ->
            val time = start + (index + 1) * 630_000L
            val status = when {
                index < completed -> Status.DONE
                index == completed -> Status.ACTIVE
                else -> Status.TODO
            }
            repo = repo.save(repo.main, Task(title, status = status, createdAt = time), time)
        }
        if (name == "GitTask") repo = repo.fork(repo.main, "oneui", now = start + 2 * hour)
        return repo
    }

    var time = now - 23 * hour
    fun tick(): Long { time += 51 * 60_000L; return time }
    var repo = Repository.create(getString(R.string.demo_name), getString(R.string.demo_note), "#487CE6", time)
    fun add(title: Int, description: Int? = null, branch: Branch = repo.main): Task {
        val task = Task(getString(title), description?.let(::getString).orEmpty(), createdAt = tick())
        repo = repo.save(branch, task, time)
        return task
    }
    fun set(task: Task, status: Status, branch: Branch = repo.main) {
        repo = repo.save(branch, task.copy(status = status), tick())
    }

    val cover = add(R.string.demo_album)
    val grid = add(R.string.demo_grid)
    val preset = add(R.string.demo_film, R.string.demo_film_info)
    val export = add(R.string.demo_export, R.string.demo_export_info)
    val gesture = add(R.string.demo_gesture)
    set(cover, Status.DONE)
    set(grid, Status.DONE)
    add(R.string.demo_backup)
    repo = repo.fork(repo.main, "filters", getString(R.string.demo_branch_filters), tick())
    set(preset, Status.ACTIVE, repo.branches.last())
    set(gesture, Status.DONE)
    add(R.string.demo_remember, R.string.demo_remember_info, repo.branches.last())
    set(preset, Status.DONE, repo.branches.last())
    repo = repo.planMerge(repo.branches.last(), repo.main).apply(emptyMap(), tick())
    val preview = add(R.string.demo_preview, R.string.demo_preview_info)
    val list = add(R.string.demo_list, R.string.demo_list_info)
    repo = repo.fork(repo.main, "export", getString(R.string.demo_branch_export), tick())
    repo = repo.save(repo.branches.last(), export.copy(description = getString(R.string.demo_export_b)), tick())
    repo = repo.save(repo.main, export.copy(description = getString(R.string.demo_export_a)), tick())
    add(R.string.demo_share, R.string.demo_share_info, repo.branches.last())
    set(list, Status.ACTIVE)
    set(preview, Status.ACTIVE)
    return listOf(
        repo.copy(pinned = true),
        simple("GitTask", R.string.demo_product_note, "#9561DF", R.string.demo_product_tasks, 4, 8),
        simple(getString(R.string.demo_route), R.string.demo_route_note, "#F58B35", R.string.demo_route_tasks, 2, 18),
        simple(getString(R.string.demo_home), R.string.demo_home_note, "#00A297", R.string.demo_home_tasks, 1, 36),
    )
}
