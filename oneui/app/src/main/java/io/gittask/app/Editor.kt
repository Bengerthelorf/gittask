package io.gittask.app

import android.app.Dialog
import androidx.core.graphics.toColorInt
import android.os.Bundle
import android.text.InputType
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.GridLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.data.CatalogState
import io.gittask.app.model.*
import io.gittask.app.ui.*

internal fun PageActivity.editRepository(repo: Repository? = null) {
    Editor().apply {
        arguments = bundleOf("mode" to "repo", "repo" to repo?.id, "name" to repo?.name,
            "description" to repo?.description, "color" to repo?.color, "editing" to (repo != null))
    }.show(supportFragmentManager, "editor")
}

internal fun PageActivity.editBranch(repo: Repository, base: Branch, branch: Branch? = null) {
    Editor().apply {
        arguments = bundleOf("mode" to "branch", "repo" to repo.id, "base" to base.id, "parent" to base.name,
            "branch" to branch?.id, "name" to branch?.name, "description" to branch?.description,
            "main" to (branch?.isMain == true), "head" to branch?.head, "editing" to (branch != null))
    }.show(supportFragmentManager, "editor")
}

internal fun PageActivity.editTask(repo: Repository, branch: Branch, task: Task? = null, status: Status = Status.TODO) {
    Editor().apply {
        arguments = bundleOf("mode" to "task", "repo" to repo.id, "branch" to branch.id,
            "branchName" to branch.name, "head" to branch.head, "task" to task?.id, "name" to task?.title,
            "description" to task?.description, "status" to (task?.status ?: status).ordinal, "editing" to (task != null))
    }.show(supportFragmentManager, "editor")
}

class Editor : AppCompatDialogFragment() {
    private lateinit var name: AppCompatEditText
    private lateinit var note: AppCompatEditText
    private lateinit var color: String
    private var parentId: String? = null
    private var parentName: String? = null
    private var status = Status.TODO
    private var saving = false
    private val page get() = requireActivity() as PageActivity
    private val mode get() = requireArguments().getString("mode")
    private val editing get() = requireArguments().getBoolean("editing")
    private val repo get() = page.catalog.items.find { it.id == requireArguments().getString("repo") }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        color = savedInstanceState?.getString("color") ?: args.getString("color") ?: swatches.keys.first()
        parentId = savedInstanceState?.getString("base") ?: args.getString("base")
        parentName = savedInstanceState?.getString("parent") ?: args.getString("parent")
        status = Status.entries[savedInstanceState?.getInt("status") ?: args.getInt("status")]
        val builder = AlertDialog.Builder(page)
        val context = builder.context
        val title = when (mode) {
            "repo" -> if (editing) R.string.edit_repo else R.string.new_repo
            "branch" -> if (editing) R.string.edit_branch else R.string.new_branch
            else -> if (editing) R.string.edit_task else R.string.new_task
        }
        name = AppCompatEditText(context).apply {
            id = R.id.input_title
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            setHint(when (mode) {
                "repo" -> R.string.repo_name
                "branch" -> R.string.branch_name
                else -> R.string.task_title
            })
            setText(savedInstanceState?.getString("name") ?: args.getString("name"))
            setSelectAllOnFocus(editing)
            isEnabled = !args.getBoolean("main")
            minimumHeight = context.touch
        }
        note = AppCompatEditText(context).apply {
            id = R.id.input_description
            setHint(R.string.description)
            setText(savedInstanceState?.getString("note") ?: args.getString("description"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 6
            minLines = 2
            textSize = 16f
            gravity = Gravity.TOP or Gravity.START
        }
        val form = context.stack().apply {
            setPaddingRelative(context.dp(22), context.dp(8), context.dp(22), context.dp(8))
            if (mode == "task") {
                child(context.label(args.getString("branchName").orEmpty(), 14, context.secondary, lines = 2).apply {
                    setCompoundDrawablesRelativeWithIntrinsicBounds(context.icon(R.drawable.ic_branch, context.secondary), null, null, null)
                    compoundDrawablePadding = context.dp(6)
                }, bottom = 8)
            }
            child(name, bottom = 12)
            child(note, bottom = 12)
            if (mode == "repo") {
                child(context.label(getString(R.string.repo_color), 14, context.secondary), bottom = 4)
                child(palette(context))
            }
            if (mode == "branch" && !editing) {
                child(context.label(getString(R.string.base_branch), 14, context.secondary))
                child(context.link(parentName.orEmpty()) { view ->
                    val options = repo?.branches.orEmpty()
                    if (options.isEmpty()) return@link
                    page.choose(R.string.base_branch, options.map { it.name }, options.indexOfFirst { it.id == parentId }) {
                        parentId = options[it].id
                        parentName = options[it].name
                        (view as android.widget.TextView).text = parentName
                    }
                }.apply {
                    id = R.id.input_parent
                    gravity = Gravity.CENTER_VERTICAL
                    setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                        context.icon(Icons.drawable.ic_oui_keyboard_arrow_down, context.secondary), null)
                })
            }
            if (mode == "task") {
                child(context.line().apply {
                    child(context.label(getString(R.string.status), 15, context.secondary), 0, weight = 1f)
                    child(context.link(page.statusName(status), page.statusColor(status)) { view ->
                        page.choose(R.string.status, Status.entries.map(page::statusName), status.ordinal) {
                            status = Status.entries[it]
                            (view as android.widget.TextView).apply {
                                text = page.statusName(status)
                                setTextColor(page.statusColor(status))
                            }
                        }
                    }.apply {
                        id = R.id.input_state
                        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                            context.icon(Icons.drawable.ic_oui_keyboard_arrow_down, context.secondary), null)
                    }, WRAP)
                })
            }
        }
        return builder.setTitle(title).setView(ScrollView(context).apply {
            id = R.id.form_scroll
            addView(form)
        }).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(if (editing) R.string.save else R.string.create, null).create().apply {
                setOnShowListener {
                    val save = getButton(AlertDialog.BUTTON_POSITIVE)
                    fun validate() {
                        val value = name.text.toString().trim()
                        val duplicate = mode == "branch" && value.isNotEmpty() &&
                            repo?.allowsBranch(value, args.getString("branch")) == false
                        save.isEnabled = value.isNotBlank() && !duplicate && !saving
                        name.error = if (duplicate) getString(R.string.branch_exists) else null
                    }
                    name.doAfterTextChanged { validate() }
                    validate()
                    name.setOnEditorActionListener { _, action, _ ->
                        if (action == EditorInfo.IME_ACTION_DONE && save.isEnabled) save.performClick() else false
                    }
                    save.setOnClickListener { submit(it) }
                    if (savedInstanceState == null) (if (name.isEnabled) name else note).requestFocus()
                }
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            }
    }

    private fun palette(context: android.content.Context): View {
        val grid = GridLayout(context).apply { columnCount = 4 }
        val chips = mutableMapOf<String, AppCompatImageButton>()
        fun update() {
            chips.forEach { (hex, button) ->
                button.isSelected = hex == color
                val fill = hex.toColorInt()
                button.setImageDrawable(if (button.isSelected) context.icon(
                    R.drawable.ic_check, foreground(fill),
                ) else null)
            }
        }
        swatches.entries.forEachIndexed { index, (hex, label) ->
            val chip = AppCompatImageButton(context).apply {
                contentDescription = getString(label)
                background = android.graphics.drawable.InsetDrawable(context.box(hex.toColorInt(), 20), context.dp(8))
                setPadding(0, 0, 0, 0)
                ripple(true)
                setOnClickListener {
                    color = hex
                    update()
                }
            }
            chips[hex] = chip
            val cell = android.widget.FrameLayout(context).apply {
                addView(chip, android.widget.FrameLayout.LayoutParams(context.touch, context.touch, Gravity.CENTER))
            }
            grid.addView(cell, GridLayout.LayoutParams(
                GridLayout.spec(index / 4), GridLayout.spec(index % 4, 1f),
            ).apply { width = 0; height = context.touch })
        }
        update()
        return grid
    }

    private fun submit(button: View) {
        val args = requireArguments()
        val title = name.text.toString().trim()
        val description = note.text.toString().trim()
        if (saving || title.isEmpty()) return
        val previous = repo
        val branch = previous?.branch(args.getString("branch"))
        if (page.catalog.state.value !is CatalogState.Ready || (previous == null && args.containsKey("repo") &&
                args.getString("repo") != null)) {
            page.toast(R.string.changed)
            return
        }
        if (editing && mode == "repo" && previous != null &&
            (previous.name != args.getString("name") || previous.description != args.getString("description") ||
                previous.color != args.getString("color"))) return page.toast(R.string.changed)
        if (editing && mode == "branch" && branch?.head != args.getString("head"))
            return page.toast(R.string.changed)
        val updated = when (mode) {
            "repo" -> previous?.copy(name = title, description = description, color = color)
                ?: Repository.create(title, description, color)
            "branch" -> {
                if (previous == null || !previous.allowsBranch(title, branch?.id)) {
                    name.error = getString(R.string.branch_exists)
                    return
                }
                if (editing && branch != null) previous.editBranch(branch, title, description)
                else if (!editing && previous.branch(parentId) != null)
                    previous.fork(previous.branch(parentId)!!, title, description)
                else return page.toast(R.string.changed)
            }
            else -> {
                if (previous == null || branch == null || args.getString("head") != branch.head)
                    return page.toast(R.string.changed)
                val task = previous.tasks(branch)[args.getString("task")]
                if (editing && task == null) return page.toast(R.string.changed)
                previous.save(branch, task?.copy(title = title, description = description, status = status)
                    ?: Task(title, description, status))
            }
        }
        saving = true
        button.isEnabled = false
        val host = page
        host.saveChange(previous, updated, failed = { saving = false; button.isEnabled = true }) {
            if (!isAdded) return@saveChange
            dismissAllowingStateLoss()
            if (!editing && mode == "repo") (host as? MainActivity)?.open(updated.id)
            if (!editing && mode == "branch") (host as? RepositoryActivity)?.selectBranch(updated.branches.last().id)
            if (!editing && mode == "task") (host as? RepositoryActivity)?.reveal(status)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("name", name.text.toString())
        outState.putString("note", note.text.toString())
        outState.putString("color", color)
        outState.putString("base", parentId)
        outState.putString("parent", parentName)
        outState.putInt("status", status.ordinal)
    }
}
