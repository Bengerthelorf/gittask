package io.gittask.app

import android.view.View
import androidx.core.graphics.ColorUtils
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.model.*
import io.gittask.app.ui.*

internal fun RepositoryActivity.branchRows(
    repo: Repository, selected: Branch, query: String,
): List<Row> = buildList {
    val branches = repo.branches.filter { it.name.contains(query, true) || it.description.contains(query, true) }
    block("branches", branches.size) {
        line().apply {
            setPaddingRelative(dp(16), dp(5), dp(6), 0)
            child(label(getString(R.string.branches) + "  " + branches.size, 14, secondary, true), 0, weight = 1f)
            child(link(getString(R.string.new_branch)) { editBranch(repository, current) }.apply { textSize = 14f }, WRAP)
        }
    }
    if (branches.isEmpty()) block("empty") {
        empty(getString(R.string.no_results), getString(R.string.search_help), R.string.clear_search) { clearFilter() }
    }
    val included = repo.reachable(selected.head)
    group(branches.map { branch ->
        val isCurrent = branch.id == selected.id
        val merged = !isCurrent && branch.head in included
        val parentName = repo.branch(branch.parentId)?.name
        Row("branch-${branch.id}", Triple(branch, selected.id to selected.name, merged to parentName)) {
            val tasks = repo.tasks(branch).values
            val tint = branchColor(repo, branch.id)
            val subtitle = when {
                branch.description.isNotEmpty() -> branch.description
                branch.isMain -> getString(R.string.main_branch)
                parentName != null -> getString(R.string.fork_from, parentName)
                else -> getString(R.string.branch)
            }
            line().apply {
                ripple()
                minimumHeight = dp(84)
                setPaddingRelative(dp(16), dp(14), dp(3), dp(14))
                child(glyph(R.drawable.ic_branch, tint).apply {
                    background = box(ColorUtils.blendARGB(surface, tint, if (night) .19f else .11f), 20)
                    padding(8)
                }, dp(40), dp(40), end = 14)
                child(stack().apply {
                    child(label(branch.name, 18, if (isCurrent) accent else ink, bold = true, lines = 2))
                    child(label(subtitle, 14, secondary, lines = 2), top = 3)
                    if (tasks.isNotEmpty()) child(label(getString(R.string.done_count,
                        tasks.count { it.status == Status.DONE }, tasks.size), 13, secondary), top = 3)
                }, 0, weight = 1f)
                if (isCurrent) {
                    child(glyph(R.drawable.ic_check, accent).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        contentDescription = getString(R.string.current)
                    }, dp(24), dp(24))
                } else if (merged && !compact) {
                    child(label(getString(R.string.already_merged), 14, secondary).apply {
                        contentDescription = getString(R.string.in_branch, selected.name)
                    }, WRAP, start = 4, end = 4)
                } else if (!compact) {
                    child(link(getString(R.string.merge)) { merge(branch) }.apply {
                        textSize = 15f
                        contentDescription = getString(R.string.merge_description, branch.name, selected.name)
                    }, WRAP)
                }
                child(moreButton(branch.name) { branchMenu(branch.id, it) }, touch, touch)
                setOnClickListener { selectBranch(branch.id) }
                setOnLongClickListener { branchMenu(branch.id, it); true }
            }
        }
    }, inset = 70)
}

private fun RepositoryActivity.branchMenu(id: String, anchor: View) {
    val repo = repository
    val branch = repo.branch(id) ?: return
    popup(anchor, buildList {
        add(R.string.open_tasks to { selectBranch(id) })
        add(R.string.new_branch to { editBranch(repo, branch) })
        if (repo.branches.size > 1) add(R.string.merge_into to { merge(branch) })
        add(R.string.view_history to { viewHistory(id) })
        add(R.string.edit_branch to { editBranch(repo, branch, branch) })
        if (!branch.isMain) {
            add(R.string.delete to {
                confirm(R.string.branch_delete_title, getString(R.string.branch_delete_message, branch.name)) {
                    saveChange(repo, repo.removeBranch(branch))
                }
            })
        }
    })
}
