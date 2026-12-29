package io.gittask.app

import android.os.Bundle
import android.view.Menu
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.appcompat.widget.AppCompatImageView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.data.CatalogState
import io.gittask.app.model.Repository
import io.gittask.app.sync.*
import io.gittask.app.ui.*
import kotlinx.coroutines.*

internal val Destination.title get() = when (this) {
    Destination.WEBDAV -> "WebDAV"
    Destination.DRIVE -> "Google Drive"
    Destination.ONEDRIVE -> "OneDrive"
}
internal val Provider.title get() = when (this) {
    Provider.GOOGLE -> "Google Tasks"
    Provider.MICROSOFT -> "Microsoft To Do"
    Provider.CALDAV -> "CalDAV"
}

class SyncActivity : PageActivity() {
    private lateinit var rows: Rows
    private val login = CloudLogin(this)
    private var selected: String? = null
    private var busy = false
    private val repository get() = catalog.items.firstOrNull { it.id == selected } ?: catalog.items.firstOrNull()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = savedInstanceState?.getString("id") ?: intent.getStringExtra("repository")
        layout(R.layout.home, savedInstanceState)
        if (savedInstanceState == null) bar.setExpanded(false, false)
        bar.setTitle(getString(R.string.sync_title))
        rows = Rows(findViewById(R.id.list))
        watchCatalog()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { cloud.revision.collect { refresh() } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("id", selected)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (!busy) menu.action(R.string.sync_manage) { accounts() }
        return true
    }

    override fun display(items: List<Repository>) = refresh()
    private fun refresh() {
        if (catalog.state.value !is CatalogState.Ready || isFinishing || isDestroyed) return
        invalidateOptionsMenu()
        val repo = repository
        val cfg = repo?.let { cloud.config(it.id) } ?: Config()
        val binding = repo?.let { catalog.binding(it.id) }
        val key = listOf(repo, cfg, binding, busy, catalog.items.size)
        rows.render(buildList {
            if (repo == null) {
                block("empty") { label(getString(R.string.sync_empty), 17).apply { padding(18, 24) } }
            } else {
                block("repo", key) {
                    line().apply {
                        padding(16, 12)
                        child(stack().apply {
                            child(label(repo.name, 21, bold = true))
                            child(label(counts(repo), 14, secondary), top = 4)
                        }, 0, weight = 1f)
                        if (!compact) child(AppCompatImageView(context).apply {
                            setImageResource(R.drawable.branch_diagram)
                        }, dp(90), dp(54), start = 6)
                        if (catalog.items.size > 1) {
                            ripple()
                            setOnClickListener { pickRepo() }
                        }
                    }
                }
                block("heading") { heading(R.string.sync_locations, R.string.sync_multi) }
                group(Destination.entries.map { d ->
                    Row(d.name, key) {
                        val active = d in cfg.destinations
                        val time = cfg.success[d]
                        val info = when {
                            !active -> getString(R.string.sync_disabled)
                            d in cfg.failed || time == null -> getString(R.string.sync_not_ready)
                            else -> getString(if (cfg.primary == d) R.string.sync_last else R.string.sync_backup, formatTime(time))
                        }
                        val icon = when (d) {
                            Destination.WEBDAV -> R.drawable.ic_sync_server
                            Destination.DRIVE -> R.drawable.ic_sync_drive
                            Destination.ONEDRIVE -> R.drawable.ic_sync_one
                        }
                        line().apply {
                            child(option(icon, d.title, info, cfg.primary == d, d in cfg.failed) {
                                if (active) manage(repo, d) else enable(repo, d)
                            }, 0, weight = 1f)
                            child(AppCompatCheckBox(context).apply {
                                isChecked = active
                                contentDescription = d.title
                                isEnabled = !busy
                                setOnClickListener {
                                    isChecked = active
                                    if (active) stop(repo, d) else enable(repo, d)
                                }
                            }, dp(52), touch)
                        }
                    }
                }, 57)
                block("hint", cfg.primary) {
                    label(cfg.primary?.let { getString(R.string.sync_hint, it.title) }
                        ?: getString(R.string.sync_optional), 13, secondary).apply { padding(16, 7) }
                }
                block("tasks") { heading(R.string.sync_lists, R.string.sync_main) }
                group(listOf(Row("list", key) {
                    option(Icons.drawable.ic_oui_calendar_task, binding?.provider?.title ?: getString(R.string.sync_unlinked),
                        when {
                            binding == null -> getString(R.string.sync_services)
                            binding.writer != cloud.device || cfg.reconnect -> getString(R.string.sync_takeover)
                            else -> binding.name
                        }) { tasks(repo, binding) }
                }))
            }
            block("backups") { section(getString(R.string.sync_backup_section)) }
            group(listOf(Row("restore", key) {
                option(Icons.drawable.ic_oui_folder_down, getString(R.string.sync_restore), getString(R.string.sync_restore_detail)) {
                    pick(R.string.sync_restore, Destination.entries.map { it.title }) { restore(Destination.entries[it]) }
                }
            }))
            if (busy) {
                block("busy") { ProgressBar(this).apply { padding(0, 14); contentDescription = getString(R.string.sync_running) } }
            } else if (repo != null) {
                block("buttons", key) {
                    stack().apply {
                        padding(6, 16)
                        child(primary(getString(R.string.sync_button)) { runSync(repo) }.apply {
                            isEnabled = cfg.primary != null || (binding?.writer == cloud.device && !cfg.reconnect)
                        })
                        if (catalog.items.size > 1) child(link(getString(R.string.repositories)) { pickRepo() }, top = 5)
                    }
                }
            }
        })
    }

    private fun counts(repo: Repository) = getString(R.string.sync_counts,
        repo.branches.size, repo.commits.size, repo.tasks(repo.main).size)

    private fun heading(title: Int, note: Int) = line().apply {
        setPaddingRelative(dp(16), dp(16), dp(16), dp(8))
        child(label(getString(title), 14, secondary, true), 0, weight = 1f)
        child(label(getString(note), 13, secondary), WRAP, start = 6)
    }

    private fun option(icon: Int, title: String, desc: String, main: Boolean = false, error: Boolean = false,
                       click: () -> Unit) = line().apply {
        setPaddingRelative(dp(18), dp(12), dp(12), dp(12))
        minimumHeight = dp(70)
        val symbol = if (icon == R.drawable.ic_sync_drive || icon == R.drawable.ic_sync_one ||
            icon == R.drawable.ic_sync_server) AppCompatImageView(context).apply {
            setImageResource(icon)
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } else glyph(icon, accent)
        child(symbol, dp(24), dp(24))
        child(stack().apply {
            child(line().apply {
                child(label(title, 17, bold = true), 0, weight = 1f)
                if (main) child(label(getString(R.string.sync_primary), 12, accent, true), WRAP, start = 4)
            })
            child(label(desc, 14, if (error) danger else secondary), top = 2)
        }, 0, weight = 1f, start = 14)
        ripple()
        setOnClickListener { if (!busy) click() }
    }

    private fun pickRepo() {
        if (busy) return
        val repos = catalog.items
        choose(R.string.repositories, repos.map { it.name }, repos.indexOf(repository)) {
            selected = repos[it].id
            refresh()
        }
    }

    private fun pick(title: Int, labels: List<String>, action: (Int) -> Unit) {
        if (labels.isEmpty()) { toast(R.string.sync_no_files); return }
        AlertDialog.Builder(this).setTitle(title).setItems(labels.toTypedArray()) { _, i -> action(i) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    internal fun <T> runCloud(block: suspend SyncManager.() -> T, success: (T) -> Unit = { toast(R.string.sync_success) }) {
        if (busy) return
        busy = true
        refresh()
        lifecycleScope.launch {
            val result = try {
                cloud.exclusive { cloud.block() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                failure(error)
                return@launch
            } finally {
                busy = false
                refresh()
            }
            if (!isFinishing && !isDestroyed) success(result)
        }
    }

    internal fun failure(error: Exception) {
        if (isFinishing || isDestroyed) return
        val label = when ((error as? SyncFailure)?.issue) {
            Issue.LOGIN -> R.string.sync_login
            Issue.ADDRESS, Issue.OFFLINE -> R.string.sync_offline
            Issue.MISSING -> R.string.sync_missing
            Issue.CONFLICT -> R.string.sync_conflict
            Issue.UNSUPPORTED -> R.string.sync_unsupported
            Issue.PARTIAL -> R.string.sync_partial
            Issue.UNCERTAIN -> R.string.sync_pending
            Issue.REMOTE_CHANGED -> R.string.changed
            Issue.LIMIT -> R.string.sync_limit
            else -> if (error is java.io.IOException) R.string.sync_offline else R.string.sync_invalid
        }
        AlertDialog.Builder(this).setTitle(R.string.sync_error).setMessage(label)
            .setPositiveButton(R.string.close, null).show()
    }

    private fun enable(repo: Repository, d: Destination) {
        AlertDialog.Builder(this).setTitle(getString(R.string.sync_ask, d.title))
            .setMessage(getString(R.string.sync_data, repo.name, d.title))
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.sync_enable) { _, _ ->
                login.authorize(d.name) {
                    runCloud({ sync(repo, d) }) { report(repo, it) }
                }
            }.show()
    }

    private fun report(previous: Repository, current: Repository) {
        val fork = current.branches.any { it.name.contains("-offline-") && previous.branch(it.id) == null }
        toast(if (fork) R.string.sync_fork else R.string.sync_success)
    }

    private fun manage(repo: Repository, d: Destination) {
        val options = buildList {
            add(R.string.sync_button)
            if (cloud.config(repo.id).primary != d) add(R.string.sync_use)
            add(R.string.sync_restore)
            add(R.string.sync_stop)
        }
        pick(R.string.sync_title, options.map(::getString)) { index ->
            when (options[index]) {
                R.string.sync_button -> runSync(repo)
                R.string.sync_use -> promote(repo, d, false)
                R.string.sync_restore -> restore(d, repo.id)
                R.string.sync_stop -> stop(repo, d)
            }
        }
    }

    private fun promote(repo: Repository, d: Destination, removeOld: Boolean) {
        confirm(R.string.sync_use, getString(R.string.sync_switch_hint), R.string.sync_use) {
            runCloud({ promote(repo, d, removeOld) })
        }
    }

    private fun stop(repo: Repository, d: Destination) {
        val cfg = cloud.config(repo.id)
        if (cfg.primary == d && cfg.destinations.size > 1) {
            val others = cfg.destinations.drop(1)
            pick(R.string.sync_choose_primary, others.map { it.title }) { promote(repo, others[it], true) }
        } else confirm(R.string.sync_stop, getString(R.string.sync_stop_hint), R.string.sync_stop) {
            runCloud({ disconnect(repo.id, d) }) { refresh() }
        }
    }

    private fun restore(d: Destination, repo: String? = null) {
        login.authorize(d.name) {
            runCloud({
                val store = accounts.history(d)
                val versions = store.versions().filter { repo == null || it.repo == repo }.sortedByDescending { it.time }
                store to versions
            }) { (store, versions) ->
                pick(R.string.sync_restore, versions.map { formatTime(it.time, true) + "  ·  " + it.repo.take(8) }) { index ->
                    runCloud({ store.open(versions[index]) }) { snap ->
                        val r = snap.data.repository
                        confirm(R.string.sync_restore, r.name + "\n" + counts(r) + "\n\n" +
                            getString(R.string.sync_restore_hint), R.string.sync_restore) {
                            runCloud({ restore(snap) }) { toast(R.string.imported) }
                        }
                    }
                }
            }
        }
    }

    private fun tasks(repo: Repository, binding: Binding?) {
        if (binding == null) {
            pick(R.string.sync_lists, Provider.entries.map { it.title }) { connectTasks(repo, Provider.entries[it]) }
            return
        }
        val options = buildList {
            if (binding.writer == cloud.device && !cloud.config(repo.id).reconnect) add(R.string.sync_button)
            add(R.string.sync_takeover)
            add(R.string.sync_unlink)
        }
        pick(R.string.sync_lists, options.map(::getString)) { index ->
            when (options[index]) {
                R.string.sync_button -> runSync(repo)
                R.string.sync_takeover -> connectTasks(repo, binding.provider)
                R.string.sync_unlink -> confirm(R.string.sync_unlink, getString(R.string.sync_disclaimer), R.string.sync_unlink) {
                    runCloud({ unbind(repo) })
                }
            }
        }
    }

    private fun connectTasks(repo: Repository, p: Provider) {
        login.authorize(p.name) {
            runCloud({ accounts.tasks(p).lists() }) { lists ->
                pick(R.string.sync_lists, lists.map { it.name }) { i ->
                    val list = lists[i]
                    confirm(R.string.sync_connect, getString(R.string.sync_link_hint, list.name, repo.name), R.string.sync_connect) {
                        runCloud({ bind(repo, p, list) })
                    }
                }
            }
        }
    }

    private fun runSync(repo: Repository) {
        if (cloud.config(repo.id).pending != null) {
            confirm(R.string.sync_error, getString(R.string.sync_pending), R.string.sync_checked) {
                runCloud({ clearPending(repo.id) }) { runSync(repo) }
            }
            return
        }
        runCloud({
            val updated = sync(repo)
            updated to plan(updated)
        }) { (updated, plan) ->
            if (plan == null) { report(repo, updated); return@runCloud }
            review(plan)
        }
    }

    private fun review(plan: TaskPlan) {
        val conflict = plan.conflicts.firstOrNull()
        if (conflict != null) {
            fun describe(name: String, fields: Fields) = listOf(
                name, fields.title, fields.notes, statusName(fields.status),
            ).filter { it.isNotBlank() }.joinToString("\n")
            val message = describe("GitTask", conflict.ours) + "\n\n" +
                describe(plan.binding.provider.title, conflict.theirs)
            AlertDialog.Builder(this).setTitle(R.string.choose_version).setMessage(message)
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton("GitTask") { _, _ -> plan.resolve(true); review(plan) }
                .setPositiveButton(plan.binding.provider.title) { _, _ -> plan.resolve(false); review(plan) }
                .show()
            return
        }
        val text = getString(R.string.sync_stats, plan.incoming, plan.outgoing, plan.skipped)
        confirm(R.string.sync_preview, plan.binding.name + "\n\n" + text, R.string.sync_button) {
            runCloud({ apply(plan) })
        }
    }

    private fun accounts() {
        val names = (Destination.entries.map { it.name to it.title } + Provider.entries.map { it.name to it.title })
            .filter { cloud.accounts.vault.has(it.first) }
        if (names.isEmpty()) { toast(R.string.sync_no_accounts); return }
        pick(R.string.sync_manage, names.map { it.second }) { i ->
            val name = names[i].first
            pick(R.string.sync_manage, listOf(getString(R.string.sync_reauth), getString(R.string.sync_forget))) { action ->
                if (action == 0) {
                    login.authorize(name, renew = true) { toast(R.string.sync_success) }
                } else confirm(R.string.sync_forget, getString(R.string.sync_forget_hint), R.string.sync_forget) {
                    runCloud({ forget(name) }) { refresh() }
                }
            }
        }
    }
}
