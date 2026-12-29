package io.gittask.app

import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.view.Menu
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.model.*
import io.gittask.app.ui.*

class RepositoryActivity : PageActivity() {
    private val repoId by lazy { intent.getStringExtra("repository")!! }
    private var selectedId: String? = null
    private var filter: Status? = null
    private var historyFilter: String? = null
    private var initialTask: String? = null
    private lateinit var pager: ViewPager2
    private lateinit var pages: List<Rows>
    private val positions = mutableMapOf<String, Parcelable>()
    private val tabs = listOf(R.string.tasks, R.string.branches, R.string.history)
    private val page get() = pager.currentItem
    internal val repository get() = catalog.items.first { it.id == repoId }
    internal val current get() = repository.branch(selectedId) ?: repository.main
    private var displayed: Repository? = null
    private data class PageContent(
        val repo: Repository, val branch: String?, val filter: Status?, val query: String,
    )
    private val rendered = arrayOfNulls<PageContent>(tabs.size)
    private var snackbar: Snackbar? = null

    private val merging = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra("target")?.let { id ->
            val target = catalog.items.find { it.id == repoId }?.branch(id) ?: return@let
            selectBranch(target.id)
            message(getString(R.string.merge_success, target.name))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        layout(R.layout.repository, savedInstanceState)
        selectedId = savedInstanceState?.getString("selected") ?: intent.getStringExtra("branch")
            ?: preferences.getString("branch.$repoId", null)
        historyFilter = savedInstanceState?.getString("history")
        filter = savedInstanceState?.getString("filter")?.let(Status::valueOf)
        if (savedInstanceState == null) initialTask = intent.getStringExtra("task")
        savedInstanceState?.getBundle("scroll")?.let { saved ->
            @Suppress("DEPRECATION")
            for (key in saved.keySet()) saved.getParcelable<Parcelable>(key)?.let { positions[key] = it }
        }
        val strip = findViewById<TabLayout>(R.id.tabs).apply { seslSetSubTabStyle() }
        pager = findViewById(R.id.pages)
        pages = tabs.map { Rows(RecyclerView(this)) }
        pager.adapter = Pages()
        pager.setCurrentItem(savedInstanceState?.getInt("page") ?: 0, false)
        TabLayoutMediator(strip, pager) { tab, index ->
            tab.text = getString(tabs[index])
            tab.contentDescription = tab.text
        }.attach()
        var previous = page
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (previous != position && bar.isSearchMode) bar.endSearchMode()
                previous = position
                render()
                snackbar?.dismiss()
                invalidateOptionsMenu()
            }
        })
        watchCatalog()
    }

    private inner class Pages : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount() = pages.size
        override fun getItemViewType(position: Int) = position
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = PageHolder(FrameLayout(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
        })
        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val view = pages[position].list
            (view.parent as? ViewGroup)?.removeView(view)
            holder.host.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
            renderPage(position)
        }
    }

    private class PageHolder(val host: FrameLayout) : RecyclerView.ViewHolder(host)

    override val searchHint get() = listOf(R.string.search_tasks, R.string.search_branches, R.string.search_history)[page]
    override fun searchChanged() {
        if (displayed != null) render(scrollToTop = true)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val repo = catalog.items.find { it.id == repoId } ?: return false
        val searchIcon = if (compact && page != 2) 0 else Icons.drawable.ic_oui_search
        menu.action(R.string.search, searchIcon, R.id.search_action) { search() }
        if (page == 0) menu.action(R.string.new_task, Icons.drawable.ic_oui_add, R.id.add_item) {
            editTask(repository, current, status = filter ?: Status.TODO)
        }
        if (page == 1) menu.action(R.string.new_branch, Icons.drawable.ic_oui_add, R.id.add_item) {
            editBranch(repository, current)
        }
        if (page == 0) menu.action(R.string.filter) { chooseFilter() }
        if (page != 1) menu.action(R.string.new_branch) { editBranch(repository, current) }
        if (repo.branches.size > 1) menu.action(R.string.merge_branch) {
            merge(if (current.isMain) repository.branches.last() else current)
        }
        menu.action(R.string.edit_repo) { editRepository(repository) }
        menu.action(R.string.sync_title) {
            startActivity(Intent(this, SyncActivity::class.java).putExtra("repository", repoId))
        }
        menu.action(R.string.settings) { startActivity(Intent(this, SettingsActivity::class.java)) }
        return true
    }

    override fun display(items: List<Repository>) {
        val repo = items.find { it.id == repoId } ?: return finish()
        val first = displayed == null
        if (repo.branch(selectedId) == null) selectedId = repo.main.id
        if (repo.branch(historyFilter) == null) historyFilter = null
        displayed = repo
        bar.setTitle(repo.name)
        bar.expandedSubtitle = repo.description.takeIf(String::isNotBlank)
        render()
        if (first) {
            restoreScroll(0, current.id)
            restoreScroll(1, "branches")
            restoreScroll(2, "history")
            initialTask?.let { taskId ->
                initialTask = null
                if (taskId in repo.tasks(current)) details(taskId)
            }
        }
    }

    private fun render(scrollToTop: Boolean = false, afterTasks: (() -> Unit)? = null) {
        for (index in pages.indices) {
            if (index == page || pages[index].list.isAttachedToWindow || (index == 0 && afterTasks != null)) {
                renderPage(index, scrollToTop && index == page, if (index == 0) afterTasks else null)
            }
        }
    }

    // Search should only rebuild the page whose query changed. In particular, opening
    // a repository or typing a task title need not build an off-screen commit graph.
    private fun renderPage(index: Int, top: Boolean = false, applied: (() -> Unit)? = null) {
        val repo = displayed ?: return
        val branch = repo.branch(selectedId) ?: repo.main
        val term = if (page == index) query else ""
        val content = PageContent(repo, if (index == 2) historyFilter else branch.id, filter.takeIf { index == 0 }, term)
        if (rendered[index] == content && !top && applied == null) return
        rendered[index] = content
        val items = when (index) {
            0 -> taskRows(repo, branch, filter, term)
            1 -> branchRows(repo, branch, term)
            else -> historyRows(repo, repo.branch(historyFilter), term)
        }
        pages[index].render(items, top, applied)
    }

    internal fun selectBranch(id: String) {
        if (bar.isSearchMode) bar.endSearchMode()
        if (id != selectedId) {
            saveScroll(0, selectedId)
            selectedId = id
            filter = null
            preferences.edit { putString("branch.$repoId", id) }
            displayed = repository
            render { if (selectedId == id) restoreScroll(0, id) }
        }
        pager.currentItem = 0
    }

    internal fun reveal(status: Status) {
        if (bar.isSearchMode) bar.endSearchMode()
        if (filter != null) filter = status
        displayed = repository
        render {
            val index = pages[0].currentList.indexOfFirst { it.id == "status-$status" }
            if (index >= 0) pages[0].list.scrollToPosition(index)
        }
    }

    private fun saveScroll(index: Int, key: String?) {
        if (key == null) return
        pages[index].list.layoutManager?.onSaveInstanceState()?.let { positions[key] = it }
    }

    private fun restoreScroll(index: Int, key: String) {
        val list = pages[index].list
        val scroll = positions[key]
        if (scroll == null) list.scrollToPosition(0) else list.layoutManager?.onRestoreInstanceState(scroll)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveScroll(0, selectedId)
        saveScroll(1, "branches")
        saveScroll(2, "history")
        outState.putBundle("scroll", Bundle().apply { positions.forEach { (key, value) -> putParcelable(key, value) } })
        outState.putString("selected", selectedId)
        outState.putString("filter", filter?.name)
        outState.putInt("page", page)
        outState.putString("history", historyFilter)
        super.onSaveInstanceState(outState)
    }

    internal fun chooseBranch() {
        val branches = repository.branches
        choose(R.string.switch_branch, branches.map { it.name } + getString(R.string.new_branch),
            branches.indexOf(current)) { index ->
            if (index == branches.size) editBranch(repository, current)
            else selectBranch(branches[index].id)
        }
    }

    internal fun chooseHistory() {
        val options = listOf(null) + repository.branches
        choose(R.string.history, options.map { it?.name ?: getString(R.string.all_branches) },
            options.indexOfFirst { it?.id == historyFilter }) { index -> viewHistory(options[index]?.id) }
    }

    internal fun viewHistory(id: String?) {
        historyFilter = id
        if (bar.isSearchMode) bar.endSearchMode()
        pager.currentItem = 2
        render(scrollToTop = true)
    }

    internal fun chooseFilter() {
        val choices = listOf(null) + Status.entries
        choose(R.string.filter, choices.map { it?.let(::statusName) ?: getString(R.string.all_statuses) },
            choices.indexOf(filter)) { index ->
            filter = choices[index]
            render(scrollToTop = true)
        }
    }

    internal fun clearFilter() {
        filter = null
        if (bar.isSearchMode) bar.endSearchMode()
        render(scrollToTop = true)
    }

    internal fun merge(source: Branch) {
        merging.launch(Intent(this, MergeActivity::class.java)
            .putExtra("repository", repoId).putExtra("source", source.id)
            .putExtra("target", current.takeUnless { it == source }?.id))
    }

    internal fun changeStatus(taskId: String, status: Status) {
        val repo = repository
        val branch = current
        val task = repo.tasks(branch)[taskId] ?: return
        if (task.status == status) return
        val next = repo.save(branch, task.copy(status = status))
        saveChange(repo, next) {
            message(getString(R.string.changed_status, statusName(status))) {
                val saved = repository
                val b = saved.branch(branch.id) ?: return@message
                val latest = saved.tasks(b)[taskId]
                if (latest != null && latest.status == status) {
                    saveChange(saved, saved.save(b, latest.copy(status = task.status)))
                }
            }
        }
    }

    private fun message(value: String, undo: (() -> Unit)? = null) {
        snackbar?.dismiss()
        snackbar = Snackbar.make(pager, value, Snackbar.LENGTH_LONG).apply {
            if (undo != null) setAction(R.string.undo) { undo() }
            show()
        }
    }

    internal fun removeTask(task: Task) {
        val repo = repository
        val branch = current
        confirm(R.string.task_delete_title, getString(R.string.task_delete_message, task.title, branch.name)) {
            saveChange(repo, repo.delete(branch, task.id))
        }
    }

    internal fun details(taskId: String) = DetailSheet.open(this, taskId = taskId, branchId = current.id)
    internal fun revision(commitId: String) = DetailSheet.open(this, commitId = commitId)
}
