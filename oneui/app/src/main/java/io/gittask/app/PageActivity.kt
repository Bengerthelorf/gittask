package io.gittask.app

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.oneuiproject.oneui.layout.ToolbarLayout
import io.gittask.app.data.CatalogState
import io.gittask.app.model.Repository
import io.gittask.app.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

abstract class PageActivity : AppCompatActivity() {
    protected lateinit var bar: ToolbarLayout
    protected var query = ""
    private var palette: String? = null
    private var restoreSearch: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAppTheme()
        palette = paletteName
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        restoreSearch = savedInstanceState?.getString("search")
    }

    protected fun layout(resource: Int, state: Bundle?, back: Boolean = true) {
        setContentView(resource)
        bar = findViewById(R.id.toolbar_layout)
        bar.showNavigationButtonAsBack = back
        bar.showNavigationButton = back
        if (back) {
            bar.setNavigationButtonTooltip(getString(R.string.back))
            bar.setNavigationButtonOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        if (state != null) bar.setExpanded(state.getBoolean("expanded"), false)
    }

    protected fun watchCatalog() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                catalog.state.collect { state ->
                    invalidateOptionsMenu()
                    when (state) {
                        CatalogState.Loading -> unavailable(false)
                        CatalogState.Failed -> unavailable(true)
                        is CatalogState.Ready -> {
                            display(state.repositories)
                            restoreSearch?.let {
                                restoreSearch = null
                                if (!bar.isSearchMode) search(it)
                            }
                        }
                    }
                }
            }
        }
    }

    protected open fun unavailable(failed: Boolean) {
        if (failed) {
            toast(R.string.load_failed)
            finish()
        }
    }

    protected open fun display(items: List<Repository>) {}
    protected open fun searchChanged() {}
    protected open val searchHint = R.string.search

    protected fun search(initial: String = "") {
        bar.startSearchMode(object : ToolbarLayout.SearchModeListener {
            override fun onSearchModeToggle(searchView: SearchView, isActive: Boolean) {
                if (isActive) {
                    searchView.queryHint = getString(searchHint)
                    searchView.setQuery(initial, false)
                } else {
                    query = ""
                    searchChanged()
                }
            }

            override fun onQueryTextChange(newText: String): Boolean {
                query = newText.trim()
                searchChanged()
                return true
            }

            override fun onQueryTextSubmit(query: String): Boolean {
                WindowCompat.getInsetsController(window, bar).hide(WindowInsetsCompat.Type.ime())
                return true
            }
        }, ToolbarLayout.SearchModeOnBackBehavior.DISMISS)
    }

    protected fun Menu.action(label: Int, drawable: Int = 0, id: Int = Menu.NONE, click: () -> Unit) {
        add(Menu.NONE, id, Menu.NONE, getString(label)).apply {
            if (drawable != 0) {
                icon = this@PageActivity.icon(drawable, color(androidx.appcompat.R.attr.actionMenuTextColor))
                setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            }
            setOnMenuItemClickListener { click(); true }
        }
    }

    internal fun saveChange(
        before: Repository?, after: Repository?,
        failed: () -> Unit = {}, success: () -> Unit = {},
    ) {
        lifecycleScope.launch {
            try {
                catalog.replace(before, after)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                toast(if (error is IllegalStateException) R.string.changed else R.string.save_failed)
                failed()
                return@launch
            }
            if (!isFinishing && !isDestroyed) success()
        }
    }

    override fun onResume() {
        super.onResume()
        if (palette != paletteName) recreate()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::bar.isInitialized) {
            outState.putBoolean("expanded", bar.isExpanded)
            if (bar.isSearchMode) outState.putString("search", query)
        }
        super.onSaveInstanceState(outState)
    }
}
