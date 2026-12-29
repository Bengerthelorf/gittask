package io.gittask.app

import android.content.Intent
import androidx.core.graphics.toColorInt
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.widget.ProgressBar
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.data.CatalogState
import io.gittask.app.data.sampleRepositories
import io.gittask.app.model.*
import io.gittask.app.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : PageActivity() {
    private lateinit var rows: Rows
    private val sorting = listOf(R.string.recent, R.string.by_name, R.string.by_created)
    private val sort get() = preferences.getInt("sort", 0).coerceIn(sorting.indices)
    override val searchHint = R.string.search_home

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        layout(R.layout.home, savedInstanceState, back = false)
        cloud // Start publishing only explicitly enabled history locations.
        rows = Rows(findViewById(R.id.list))
        bar.setTitle("GitTask")
        watchCatalog()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (catalog.state.value is CatalogState.Ready) {
            if (catalog.items.isNotEmpty()) {
                menu.action(R.string.search, if (compact) 0 else Icons.drawable.ic_oui_search, R.id.search_action) { search() }
            }
            menu.action(R.string.new_repo, Icons.drawable.ic_oui_add, R.id.add_item) { editRepository() }
        }
        menu.action(R.string.settings) { startActivity(Intent(this, SettingsActivity::class.java)) }
        if (catalog.state.value is CatalogState.Ready && catalog.items.isNotEmpty()) {
            menu.action(R.string.examples) { samples() }
        }
        return true
    }

    override fun unavailable(failed: Boolean) {
        rows.render(listOf(Row("state", failed) {
            if (failed) empty(getString(R.string.load_failed), getString(R.string.load_help), R.string.retry) {
                catalog.load()
            } else stack().apply {
                padding(24, 70)
                child(ProgressBar(context).apply { contentDescription = getString(R.string.loading) }, MATCH, dp(38))
            }
        }))
    }

    override fun display(items: List<Repository>) = show(items)
    override fun searchChanged() = show(catalog.items, top = true)

    private fun show(items: List<Repository>, top: Boolean = false) {
        val list = items.filter { query.isEmpty() || it.name.contains(query, true) || it.description.contains(query, true) }
        val ordered = when (sort) {
            1 -> list.sortedBy { it.name.lowercase() }
            2 -> list.sortedByDescending { it.createdAt }
            else -> list.sortedByDescending { it.lastActivity }
        }
        val (pins, others) = ordered.partition { it.pinned }
        val openCount = items.sumOf { repo -> repo.tasks(repo.main).values.count { it.status != Status.DONE } }
        bar.expandedSubtitle = if (items.isEmpty()) null else quantity(R.plurals.activity_summary, openCount)
        rows.render(buildList {
            if (items.isEmpty()) {
                block("welcome") {
                    empty(getString(R.string.welcome), getString(R.string.welcome_text),
                        R.string.new_repo, R.string.examples to ::samples, books = true) { editRepository() }
                }
                return@buildList
            }
            if (ordered.isNotEmpty()) {
                block("header", Triple(sort, pins.size, others.size)) {
                    line().apply {
                        setPaddingRelative(dp(16), 0, dp(6), 0)
                        child(label(getString(if (pins.isEmpty()) R.string.repositories else R.string.pinned),
                            15, secondary, bold = true), 0, weight = 1f)
                        child(link(getString(sorting[sort]), secondary) {
                            choose(R.string.sort, sorting.map(::getString), sort) { index ->
                                preferences.edit { putInt("sort", index) }
                                show(catalog.items, true)
                            }
                        }.apply {
                            textSize = 14f
                            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                                icon(Icons.drawable.ic_oui_keyboard_arrow_down, secondary), null)
                        }, WRAP)
                    }
                }
                if (pins.isNotEmpty()) {
                    group(pins.map(::repoRow), inset = 78)
                    if (others.isNotEmpty()) block("others") { section(getString(R.string.other_repositories)) }
                }
                group(others.map(::repoRow), inset = 78)
            }
            if (query.isNotBlank()) {
                val matches = items.flatMap { repo ->
                    repo.branches.flatMap { b ->
                        repo.tasks(b).values.filter { it.title.contains(query, true) ||
                            it.description.contains(query, true) }.map { Triple(repo, b, it) }
                    }.distinctBy { (_, _, task) -> task.id to Triple(task.title, task.description, task.status) }
                }
                if (matches.isNotEmpty()) {
                    block("task-matches", matches.size) { section(getString(R.string.tasks), matches.size) }
                    group(matches.map { (repo, branch, task) ->
                        Row(repo.id + branch.id + task.id, Triple(repo.name, branch.name, task)) {
                            line().apply {
                                ripple()
                                padding(6, 9)
                                child(StatusMark(context, task.status), touch, touch)
                                child(stack().apply {
                                    child(label(task.title, 17, lines = 2))
                                    child(label("${repo.name}  ·  ${branch.name}", 14, secondary, lines = 2), top = 3)
                                }, 0, weight = 1f, end = 10)
                                setOnClickListener { open(repo.id, branch.id, task.id) }
                            }
                        }
                    }, inset = 54)
                }
                if (matches.isEmpty() && ordered.isEmpty()) block("no-match") {
                    empty(getString(R.string.no_results), getString(R.string.search_help), R.string.clear_search) {
                        bar.endSearchMode()
                    }
                }
            }
        }, top)
    }

    private fun repoRow(repo: Repository) = Row(repo.id, repo) {
        val tasks = repo.tasks(repo.main).values
        val count = quantity(R.plurals.branch_count, repo.branches.size)
        val progress = getString(R.string.done_count, tasks.count { it.status == Status.DONE }, tasks.size)
        line().apply {
            id = R.id.repo_action
            ripple()
            minimumHeight = dp(84)
            setPaddingRelative(dp(16), dp(15), dp(3), dp(15))
            child(Notebook(context, repo.color.toColorInt()), dp(44), dp(48), end = 16)
            child(stack().apply {
                child(label(repo.name, 18, bold = true, lines = 2))
                if (repo.description.isNotBlank()) {
                    child(label(repo.description, 14, secondary, lines = if (compact) 2 else 1), top = 3)
                }
                val details = when {
                    tasks.isEmpty() -> count
                    compact -> "$count\n$progress"
                    else -> "$count   ·   $progress"
                }
                child(label(details, 13, secondary), top = 4)
            }, 0, weight = 1f)
            child(moreButton(repo.name) { repoMenu(repo.id, it) }, touch, touch)
            setOnClickListener { open(repo.id) }
            setOnLongClickListener { repoMenu(repo.id, it); true }
        }
    }

    private fun repoMenu(id: String, anchor: View) {
        val repo = catalog.items.find { it.id == id } ?: return
        popup(anchor, listOf(
            (if (repo.pinned) R.string.unpin else R.string.pin) to {
                saveChange(repo, repo.copy(pinned = !repo.pinned))
            },
            R.string.edit_repo to { editRepository(repo) },
            R.string.delete to {
                confirm(R.string.repo_delete_title, getString(R.string.repo_delete_message, repo.name)) {
                    saveChange(repo, null)
                }
            },
        ))
    }

    internal fun open(id: String, branch: String? = null, task: String? = null) {
        startActivity(Intent(this, RepositoryActivity::class.java).putExtra("repository", id)
            .putExtra("branch", branch).putExtra("task", task))
    }

    private fun samples() {
        confirm(R.string.examples_confirm, getString(R.string.examples_info), R.string.add) {
            lifecycleScope.launch {
                try {
                    catalog.addCopies(sampleRepositories())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    toast(R.string.save_failed)
                }
            }
        }
    }
}
