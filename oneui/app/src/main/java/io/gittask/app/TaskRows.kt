package io.gittask.app

import android.graphics.Paint
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.model.*
import io.gittask.app.ui.*

internal fun RepositoryActivity.taskRows(
    repo: Repository, branch: Branch, filter: Status?, query: String,
): List<Row> = buildList {
    val all = repo.tasks(branch).values
    val tasks = all.filter {
        (filter == null || it.status == filter) &&
            (query.isBlank() || it.title.contains(query, true) || it.description.contains(query, true))
    }
    block("summary", Triple(branch, filter, all.size)) {
        stack().apply {
            padding(4, 0)
            child(line().apply {
                selector(link(branch.name, ink) { chooseBranch() }.apply {
                    id = R.id.branch_action
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setCompoundDrawablesRelativeWithIntrinsicBounds(icon(R.drawable.ic_branch, accent), null, null, null)
                    compoundDrawablePadding = dp(7)
                    val arrow = icon(Icons.drawable.ic_oui_keyboard_arrow_down, secondary)
                    arrow.setBounds(0, 0, dp(18), dp(18))
                    setCompoundDrawablesRelative(compoundDrawablesRelative[0], null, arrow, null)
                    tooltipText = getString(R.string.switch_branch)
                    contentDescription = "${getString(R.string.switch_branch)}, ${branch.name}"
                })
                val completed = all.count { it.status == Status.DONE }
                if (all.isNotEmpty()) {
                    val summary = when {
                        filter != null -> statusName(filter)
                        compact -> "$completed/${all.size}"
                        else -> getString(R.string.done_count, completed, all.size)
                    }
                    child(link(summary, if (filter == null) secondary else accent) { chooseFilter() }.apply {
                        textSize = 14f
                        tooltipText = getString(R.string.filter)
                        contentDescription = "${getString(R.string.filter)}, $summary"
                        maxWidth = dp(resources.configuration.screenWidthDp * 45 / 100)
                        compoundDrawablePadding = dp(5)
                        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                            icon(Icons.drawable.ic_oui_list_filter, currentTextColor), null)
                    }, WRAP)
                }
            }, top = 6)
            if (all.isNotEmpty()) child(TaskProgress(context, all), MATCH, dp(5), start = 10, end = 10, bottom = 3)
        }
    }
    if (tasks.isEmpty()) {
        block("empty", Triple(branch.name, filter, query)) {
            when {
                query.isNotEmpty() -> empty(getString(R.string.no_results), getString(R.string.search_help),
                    R.string.clear_search) { clearFilter() }
                filter != null -> empty(getString(R.string.empty_status), button = R.string.show_all) { clearFilter() }
                else -> empty(getString(R.string.empty_tasks), getString(R.string.empty_tasks_text, branch.name),
                    R.string.new_task) { editTask(repository, current) }
            }
        }
    }
    for (state in listOf(Status.ACTIVE, Status.TODO, Status.DONE)) {
        val group = tasks.filter { it.status == state }
        if (group.isEmpty()) continue
        block("status-$state", group.size) {
            section(statusName(state), group.size)
        }
        group(group.map { task ->
            Row("task-${task.id}", task) {
                taskRow(task)
            }
        }, inset = 57)
    }
}

private fun RepositoryActivity.taskRow(task: Task) = line().apply {
    id = R.id.task_action
    minimumHeight = dp(64)
    val next = Status.entries[(task.status.ordinal + 1) % Status.entries.size]
    ripple()
    contentDescription = listOf(getString(R.string.task_named, task.title), task.description, statusName(task.status))
        .filter(String::isNotEmpty).joinToString(", ")
    setPaddingRelative(dp(5), dp(8), dp(3), dp(8))
    child(StatusMark(context, task.status).apply {
        id = R.id.status_action
        contentDescription = getString(R.string.cycle_status, task.title, statusName(task.status), statusName(next))
        tooltipText = statusName(next)
        ripple(true)
        setOnClickListener {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            changeStatus(task.id, next)
        }
        setOnLongClickListener { dragStatus(it, task) }
    }, touch, touch, end = 4)
    val completed = task.status == Status.DONE
    child(stack().apply {
        padding(0, 5)
        child(label(task.title, 17, if (completed) secondary else ink, lines = if (compact) 3 else 2).apply {
            if (completed) paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        })
        if (task.description.isNotEmpty() && !completed)
            child(label(task.description, 14, secondary, lines = if (compact) 2 else 1), top = 4)
    }, 0, weight = 1f)
    child(moreButton(task.title) { taskMenu(task, it) }, touch, touch)
    setOnClickListener { details(task.id) }
    setOnLongClickListener { details(task.id); true }
}

private fun RepositoryActivity.taskMenu(task: Task, anchor: View) {
    popup(anchor, listOf(
        R.string.edit_task to { editTask(repository, current, task) },
        R.string.change_status to {
            choose(R.string.change_status, Status.entries.map(::statusName), task.status.ordinal) {
                changeStatus(task.id, Status.entries[it])
            }
        },
        R.string.task_history to { details(task.id) },
        R.string.delete to { removeTask(task) },
    ))
}

/** A long press on the status mark exposes three drop targets even when the
 * destination group is empty or outside the viewport. Tapping also works. */
private fun RepositoryActivity.dragStatus(handle: View, task: Task): Boolean {
    val container = findViewById<ViewGroup>(android.R.id.content)
    val bar = line().apply {
        background = box(surface, 24)
        padding(6, 6)
        elevation = dp(10).toFloat()
    }
    val source = current.id
    for (status in Status.entries) {
        val target = stack().apply {
            gravity = Gravity.CENTER
            padding(2, 4)
            child(StatusMark(context, status), touch, dp(32))
            child(label(statusName(status), 14, bold = true).apply { gravity = Gravity.CENTER })
            setOnDragListener { view, event ->
                if (event.localState != task.id) return@setOnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        view.background = box(ColorUtils.blendARGB(surface, statusColor(status), .18f), 18)
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                    DragEvent.ACTION_DRAG_EXITED -> view.background = null
                    DragEvent.ACTION_DROP -> if (current.id == source) changeStatus(task.id, status)
                    DragEvent.ACTION_DRAG_ENDED -> container.post { container.removeView(bar) }
                }
                true
            }
        }
        bar.child(target, 0, WRAP, 1f)
    }
    container.addView(bar, android.widget.FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
        setMargins(dp(16), 0, dp(16), dp(50))
    })
    bar.post {
        if (!handle.isAttachedToWindow || !handle.startDragAndDrop(null, View.DragShadowBuilder(handle), task.id, 0)) {
            container.removeView(bar)
        }
    }
    return true
}
