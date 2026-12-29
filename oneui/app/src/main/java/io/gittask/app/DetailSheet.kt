package io.gittask.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import dev.oneuiproject.oneui.R as Icons
import dev.oneuiproject.oneui.app.SemBottomSheetDialogFragment
import io.gittask.app.data.CatalogState
import io.gittask.app.model.*
import io.gittask.app.ui.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class DetailSheet : SemBottomSheetDialogFragment(R.layout.sheet) {
    companion object {
        fun open(
            host: RepositoryActivity, taskId: String? = null, branchId: String? = null, commitId: String? = null,
        ) {
            DetailSheet().apply {
                arguments = bundleOf("repo" to host.repository.id, "task" to taskId,
                    "branch" to branchId, "commit" to commitId)
            }.show(host.supportFragmentManager, "detail")
        }
    }

    private val page get() = requireActivity() as RepositoryActivity
    override fun getTheme() = R.style.SheetTheme

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val content = view.findViewById<LinearLayout>(R.id.sheet_content)
        val sheet = dialog as BottomSheetDialog
        sheet.behavior.apply {
            skipCollapsed = true
            maxHeight = (resources.displayMetrics.heightPixels * .86).toInt()
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.window?.decorView?.setPadding(page.dp(8), 0, page.dp(8), 0)
        viewLifecycleOwner.lifecycleScope.launch {
            val state = page.catalog.state.first { it !is CatalogState.Loading }
            val args = requireArguments()
            val repo = (state as? CatalogState.Ready)?.repositories?.find { it.id == args.getString("repo") }
                ?: return@launch dismissAllowingStateLoss()
            val branch = repo.branch(args.getString("branch"))
            val commit = repo.byId[args.getString("commit")]
            val task = branch?.let { repo.tasks(it)[args.getString("task")] }
            when {
                task != null -> content.task(repo, branch, task)
                commit != null -> content.commit(repo, commit)
                else -> dismissAllowingStateLoss()
            }
        }
    }

    private fun LinearLayout.heading(title: String) {
        child(page.label(title, 22, bold = true).apply {
            ViewCompat.setAccessibilityHeading(this, true)
            setTextIsSelectable(true)
        }, top = 4, bottom = 8)
    }

    private fun LinearLayout.task(repo: Repository, branch: Branch, task: Task) = with(page) {
        heading(task.title)
        child(line().apply {
            child(glyph(R.drawable.ic_branch, secondary), dp(19), dp(19))
            child(label(branch.name, 14, secondary, lines = 2), 0, weight = 1f, start = 6)
            child(link(statusName(task.status), statusColor(task.status)) {
                choose(R.string.status, Status.entries.map(::statusName), task.status.ordinal) {
                    dismiss()
                    changeStatus(task.id, Status.entries[it])
                }
            }.apply {
                textSize = 15f
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                    icon(Icons.drawable.ic_oui_keyboard_arrow_down, currentTextColor), null)
            }, WRAP)
        })
        if (task.description.isNotBlank()) child(label(task.description, 16).apply {
            setLineSpacing(dp(2).toFloat(), 1.05f)
            setTextIsSelectable(true)
        }, top = 6)
        child(label(getString(R.string.created, formatTime(task.createdAt, true)), 13, secondary), top = 12)
        val next = Status.entries[(task.status.ordinal + 1) % Status.entries.size]
        val buttons = if (compact) stack() else line()
        val edit = link(getString(R.string.edit)) { dismiss(); editTask(repo, branch, task) }
        val action = when (next) {
            Status.ACTIVE -> R.string.start_task
            Status.DONE -> R.string.finish_task
            Status.TODO -> R.string.reopen_task
        }
        val advance = buttons.primary(getString(action)) { dismiss(); changeStatus(task.id, next) }
        if (compact) {
            buttons.child(advance)
            buttons.child(edit)
            (edit.layoutParams as LinearLayout.LayoutParams).topMargin = buttonGap
        } else {
            buttons.child(edit, 0, WRAP, 1f)
            buttons.child(advance, 0, WRAP, 1f)
            (advance.layoutParams as LinearLayout.LayoutParams).marginStart = buttonGap
        }
        child(buttons, top = 16, bottom = 12)
        child(View(this).apply { setBackgroundColor(divider) }, MATCH, 1)
        child(label(getString(R.string.task_history), 15, secondary, true), top = 18, bottom = 4)
        val history = repo.history(branch, task.id)
        var shown = 0
        fun nextPage() {
            for (item in history.drop(shown).take(12)) {
                val change = item.changes.first { it.taskId == task.id }
                val subtitle = if (change.before != null && change.after != null && change.before.status != change.after.status)
                    "${statusName(change.before.status)}  →  ${statusName(change.after.status)}"
                    else event(item)
                child(line().apply {
                    ripple()
                    padding(0, 12)
                    minimumHeight = touch
                    child(View(context).apply { background = box(branchColor(repo, item.branchId), 5) },
                        dp(9), dp(9), start = 3, end = 12)
                    child(stack().apply {
                        child(label(subtitle, 16, lines = 3))
                        child(label("${item.branchName}  ·  ${formatTime(item.timestamp)}", 13, secondary), top = 4)
                    }, 0, weight = 1f)
                    child(glyph(Icons.drawable.ic_oui_keyboard_arrow_right, secondary), dp(21), dp(21))
                    setOnClickListener { revision(item.id) }
                })
                shown++
            }
            if (shown < history.size) child(link(getString(R.string.show_more)) { button ->
                removeView(button)
                nextPage()
            })
        }
        nextPage()
    }

    private fun LinearLayout.commit(repo: Repository, commit: Commit) = with(page) {
        heading(event(commit))
        child(line().apply {
            child(glyph(R.drawable.ic_branch, branchColor(repo, commit.branchId)), dp(20), dp(20))
            child(label(commit.branchName, 15, branchColor(repo, commit.branchId), true), 0, weight = 1f, start = 6)
            child(link(commit.id.take(8), secondary) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("GitTask", commit.id))
                if (android.os.Build.VERSION.SDK_INT < 33) toast(R.string.commit_copied)
            }.apply {
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 14f
                contentDescription = getString(R.string.copy_id) + " " + commit.id
                compoundDrawablePadding = dp(5)
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, icon(Icons.drawable.ic_oui_copy, secondary), null)
            }, WRAP)
        })
        child(label(formatTime(commit.timestamp, true), 14, secondary), bottom = 10)
        val panels = stack()
        child(panels)
        var shown = 0
        fun nextPage() {
            val end = minOf(shown + 10, commit.changes.size)
            while (shown < end) {
                panels.child(diff(commit.changes[shown++], titleInHeader = commit.action == Action.CHANGE), top = 10)
            }
            if (shown < commit.changes.size) panels.child(link(getString(R.string.show_more)) { button ->
                panels.removeView(button)
                nextPage()
            }, top = 8)
        }
        nextPage()
        child(link(getString(R.string.close)) { dismiss() }, top = 14)
    }
}

internal fun Context.diff(change: Change, titleInHeader: Boolean = false) = stack().apply {
    val before = change.before
    val after = change.after
    if (!titleInHeader && before != null && after != null && before.title == after.title)
        child(label(after.title, 16, bold = true), bottom = 8)
    fun panel(task: Task, other: Task?, addition: Boolean) {
        val tint = if (addition) positive else danger
        val labelId = if (addition) R.string.after else R.string.before
        child(stack().apply {
            background = box(ColorUtils.blendARGB(surface, tint, if (night) .15f else .075f), 16)
            padding(14, 12)
            child(label((if (addition) "＋  " else "−  ") + getString(labelId), 13, tint, true))
            if (task.title != other?.title) child(label(task.title, 16, bold = true).apply {
                setTextIsSelectable(true)
            }, top = 5)
            if (task.description != other?.description && (other != null || task.description.isNotEmpty()))
                child(label(task.description.ifEmpty { getString(R.string.no_description) }, 15).apply {
                    setTextIsSelectable(true)
                }, top = 5)
            if (task.status != other?.status) child(label(statusName(task.status), 15), top = 5)
        }, bottom = 6)
    }
    if (before != null) panel(before, after, false)
    if (after != null) panel(after, before, true)
}
