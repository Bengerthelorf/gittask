package io.gittask.app

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.model.*
import io.gittask.app.ui.*

class MergeActivity : PageActivity() {
    private lateinit var rows: Rows
    private lateinit var confirm: AppCompatButton
    private lateinit var repository: Repository
    private lateinit var plan: MergePlan
    private var fromId: String? = null
    private var intoId: String? = null
    private var signature: String? = null
    private val choices = mutableMapOf<String, Side>()
    private val expanded = mutableSetOf<String>()
    private var submitting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        layout(R.layout.merge, savedInstanceState)
        bar.setTitle(getString(R.string.merge_branch))
        rows = Rows(findViewById(R.id.list))
        confirm = findViewById(R.id.confirm_merge)
        confirm.isEnabled = false
        confirm.setOnClickListener { applyMerge() }
        fromId = savedInstanceState?.getString("from") ?: intent.getStringExtra("source")
        intoId = savedInstanceState?.getString("into") ?: intent.getStringExtra("target")
        signature = savedInstanceState?.getString("heads")
        savedInstanceState?.getBundle("choices")?.let { bundle ->
            for (id in bundle.keySet()) choices[id] = Side.valueOf(bundle.getString(id)!!)
        }
        savedInstanceState?.getStringArrayList("expanded")?.let(expanded::addAll)
        watchCatalog()
    }

    override fun display(items: List<Repository>) {
        if (submitting) return
        repository = items.find { it.id == intent.getStringExtra("repository") } ?: return finish()
        if (repository.branches.size < 2) return finish()
        buildPlan(false)
    }

    private fun buildPlan(scroll: Boolean) {
        val source = repository.branch(fromId) ?: return finish()
        val target = repository.branch(intoId) ?: repository.branches.first { it != source }
        intoId = target.id
        val heads = "${source.head}/${target.head}"
        if (heads != signature) {
            choices.clear()
            expanded.clear()
            signature = heads
        }
        plan = repository.planMerge(source, target)
        render(scroll)
    }

    private fun selectSource(source: Boolean) {
        val other = if (source) plan.target else plan.source
        val current = if (source) plan.source else plan.target
        val options = repository.branches.filterNot { it == other }
        choose(if (source) R.string.source_branch else R.string.target_branch, options.map { it.name },
            options.indexOf(current)) { position ->
            if (source) fromId = options[position].id else intoId = options[position].id
            buildPlan(true)
        }
    }

    private fun render(top: Boolean = false) {
        val source = plan.source
        val target = plan.target
        val hasConflicts = plan.conflicts.isNotEmpty()
        val enabled = !submitting && !plan.upToDate && plan.conflicts.all { it.id in choices }
        val command = getString(R.string.merge_confirm, target.name)
        confirm.text = if (target.name.length > 22 || (compact && target.name.length > 12))
            getString(R.string.merge_action) else command
        confirm.contentDescription = command
        confirm.isEnabled = enabled
        // Keep a disabled action readable against both SESL surfaces.
        val tint = if (enabled) accent else ColorUtils.blendARGB(canvas, ink, if (night) .18f else .12f)
        confirm.backgroundTintList = ColorStateList.valueOf(tint)
        confirm.setTextColor(if (enabled) foreground(accent) else secondary)
        findViewById<View>(R.id.merge_actions).isVisible = !plan.upToDate
        rows.render(buildList {
            block("selectors", source to target) {
                stack().apply {
                    child(line().apply {
                        background = box(surface, 26)
                        padding(10, 8)
                        child(stack().apply {
                            child(selector(source, true))
                            child(View(context).apply { setBackgroundColor(divider) }, MATCH, 1, start = 12, end = 12)
                            child(selector(target, false))
                        }, 0, weight = 1f)
                        child(iconButton(Icons.drawable.ic_oui_sync, getString(R.string.swap), accent) {
                            fromId = target.id
                            intoId = source.id
                            buildPlan(true)
                        }, touch, touch)
                    }, top = 8)
                    if (!plan.upToDate) child(label(getString(R.string.merge_help, target.name, source.name),
                        14, secondary), top = 9, start = 16, end = 16)
                }
            }
            if (plan.upToDate) {
                block("merged", source to target) {
                    empty(getString(R.string.no_merge), getString(R.string.no_merge_help, target.name, source.name),
                        R.string.close) { finish() }
                }
                return@buildList
            }
            if (hasConflicts) {
                block("progress", choices.size to plan.conflicts.size) {
                    section(getString(R.string.conflict_progress, choices.size, plan.conflicts.size))
                }
                plan.conflicts.forEach { conflict ->
                    block("conflict-${conflict.id}", Triple(conflict, choices[conflict.id], signature)) {
                        conflictCard(conflict, source, target)
                    }
                }
            }
            if (plan.automatic.isNotEmpty()) {
                block("auto", plan.automatic.size to hasConflicts) {
                    section(getString(if (hasConflicts) R.string.auto_changes else R.string.preview, plan.automatic.size))
                }
                group(plan.automatic.map { change ->
                    val open = change.taskId in expanded
                    Row("diff-${change.taskId}", change to open) {
                        stack().apply {
                            val (title, tint) = when {
                                change.before == null -> R.string.merge_added to positive
                                change.after == null -> R.string.merge_deleted to danger
                                else -> R.string.merge_changed to accent
                            }
                            child(line().apply {
                                minimumHeight = dp(60)
                                padding(16, 11)
                                ripple()
                                child(label(getString(title), 14, tint, true), WRAP, end = 13)
                                child(label((change.after ?: change.before!!).title, 16), 0, weight = 1f)
                                child(glyph(if (open) Icons.drawable.ic_oui_keyboard_arrow_up else
                                    Icons.drawable.ic_oui_keyboard_arrow_down, secondary), dp(22), dp(22), start = 5)
                                setOnClickListener {
                                    if (open) expanded.remove(change.taskId) else expanded.add(change.taskId)
                                    render()
                                }
                            })
                            if (open) child(diff(change), bottom = 10, start = 16, end = 16)
                        }
                    }
                })
            } else if (!hasConflicts) {
                block("ancestry") { label(getString(R.string.merge_ancestry), 15, secondary).apply { padding(16) } }
            }
        }, top)
    }

    private fun selector(branch: Branch, from: Boolean) = line().apply {
        padding(10, 10)
        minimumHeight = touch
        ripple()
        child(glyph(R.drawable.ic_branch, branchColor(repository, branch.id)), dp(22), dp(22), end = 12)
        child(stack().apply {
            child(label(getString(if (from) R.string.source_branch else R.string.target_branch), 13, secondary))
            child(label(branch.name, 17, bold = true), top = 3)
        }, 0, weight = 1f)
        if (repository.branches.size > 2) {
            child(glyph(Icons.drawable.ic_oui_keyboard_arrow_down, secondary), dp(22), dp(22))
            setOnClickListener { selectSource(from) }
        }
    }

    private fun conflictCard(conflict: Conflict, source: Branch, target: Branch) = stack().apply {
        padding(0, 4)
        child(stack().apply {
            background = box(surface, 26)
            padding(14, 16)
            val shared = conflict.base ?: conflict.target ?: conflict.source!!
            child(line().apply {
                child(stack().apply {
                    child(label(shared.title, 18, bold = true))
                    child(label(getString(R.string.choose_version), 14, secondary), top = 4)
                }, 0, weight = 1f, start = 5, end = 5)
                if (!compact && conflict.base != null) child(originalButton(conflict.base), WRAP)
            }, bottom = 4)
            if (compact && conflict.base != null) child(originalButton(conflict.base), WRAP)
            fun option(side: Side, branch: Branch, task: Task?) {
                val chosen = choices[conflict.id] == side
                val panel = line().apply {
                    val fill = ColorUtils.blendARGB(surface, if (chosen) accent else ink,
                        if (chosen) { if (night) .20f else .095f } else .05f)
                    background = box(fill, 18)
                    padding(4, 10)
                    ripple()
                    minimumHeight = touch
                    isSelected = chosen
                    androidx.core.view.ViewCompat.replaceAccessibilityAction(
                        this, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                        getString(R.string.conflict_source, branch.name),
                    ) { view, _ -> view.performClick() }
                    child(AppCompatRadioButton(context).apply {
                        isChecked = chosen
                        isClickable = false
                        isFocusable = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        gravity = Gravity.CENTER
                    }, dp(40), dp(40), end = 2)
                    child(stack().apply {
                        child(label(branch.name, 15, if (chosen) accent else secondary, true))
                        if (task == null) {
                            child(label(getString(R.string.keep_deletion), 16, danger), top = 4)
                        } else {
                            if (task.title != shared.title || conflict.keepTarget?.title != conflict.takeSource?.title)
                                child(label(task.title, 16, bold = true), top = 5)
                            if (task.description.isNotEmpty() || conflict.keepTarget?.description != conflict.takeSource?.description)
                                child(label(task.description.ifEmpty { getString(R.string.no_description) }, 15), top = 4)
                            child(label(statusName(task.status), 14, statusColor(task.status)), top = 5)
                        }
                    }, 0, weight = 1f, end = 10)
                    setOnClickListener {
                        choices[conflict.id] = side
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        render()
                    }
                }
                child(panel, top = 8)
            }
            option(Side.TARGET, target, conflict.keepTarget)
            option(Side.SOURCE, source, conflict.takeSource)
        })
    }

    private fun originalButton(task: Task) = link(getString(R.string.original)) {
        val body = stack().apply {
            padding(22, 10)
            child(label(task.title, 18, bold = true))
            if (task.description.isNotEmpty()) child(label(task.description, 16).apply {
                setTextIsSelectable(true)
            }, top = 10)
            child(label(statusName(task.status), 15, statusColor(task.status), true), top = 12)
            child(label(getString(R.string.latest_change, formatTime(task.updatedAt, true)),
                14, secondary), top = 4)
        }
        AlertDialog.Builder(this).setTitle(R.string.common_version)
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton(R.string.close, null).show()
    }.apply {
        textSize = 14f
        contentDescription = "$text, ${task.title}"
    }

    private fun applyMerge() {
        if (submitting || !confirm.isEnabled) return
        submitting = true
        confirm.isEnabled = false
        saveChange(repository, plan.apply(choices), failed = {
            submitting = false
            display(catalog.items)
        }) {
            setResult(RESULT_OK, Intent().putExtra("target", plan.target.id))
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("from", fromId)
        outState.putString("into", intoId)
        outState.putString("heads", signature)
        outState.putStringArrayList("expanded", ArrayList(expanded))
        outState.putBundle("choices", Bundle().apply { choices.forEach { (id, side) -> putString(id, side.name) } })
    }
}
