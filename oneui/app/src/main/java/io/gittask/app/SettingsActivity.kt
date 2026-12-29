package io.gittask.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import dev.oneuiproject.oneui.ktx.onClick
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.data.Catalog
import io.gittask.app.data.CatalogJson
import io.gittask.app.data.CatalogState
import io.gittask.app.ui.*
import kotlinx.coroutines.*
import java.time.LocalDate

class SettingsActivity : PageActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        layout(R.layout.settings, savedInstanceState)
        bar.setTitle(getString(R.string.settings))
        if (savedInstanceState == null) supportFragmentManager.beginTransaction()
            .replace(R.id.preferences, SettingsList()).commit()
    }
}

class SettingsList : PreferenceFragmentCompat() {
    private val page get() = requireActivity() as SettingsActivity
    private lateinit var backup: Preference
    private lateinit var restore: Preference
    private var pending: Uri? = null
    private var busy = false
    private val createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) export(uri)
    }
    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) previewImport(uri)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        val display = category(R.string.display)
        val nights = listOf(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)
        val modes = listOf(R.string.system, R.string.light, R.string.dark).map(::getString)
        var nightIndex = nights.indexOf(AppCompatDelegate.getDefaultNightMode()).coerceAtLeast(0)
        display.option(R.string.theme, modes[nightIndex], Icons.drawable.ic_oui_brightness_outline) { preference ->
            page.choose(R.string.theme, modes, nightIndex) { i ->
                nightIndex = i
                preference.summary = modes[i]
                page.preferences.edit { putInt("night", nights[i]) }
                AppCompatDelegate.setDefaultNightMode(nights[i])
            }
        }
        if (page.oneUiColorsEnabled()) {
            display.option(R.string.system_palette, getString(R.string.system_palette_help),
                Icons.drawable.ic_oui_color_mix_hue) {}.isSelectable = false
        } else {
            val palettes = buildList {
                if (Build.VERSION.SDK_INT >= 31) add("system" to R.string.system)
                add("blue" to R.string.blue)
                add("violet" to R.string.violet)
                add("teal" to R.string.teal)
                add("rose" to R.string.rose)
            }
            val colorIndex = palettes.indexOfFirst { it.first == page.paletteName }.coerceAtLeast(0)
            val names = palettes.map { getString(it.second) }
            display.option(R.string.accent, names[colorIndex], Icons.drawable.ic_oui_color_mix_hue) {
                page.choose(R.string.accent, names, colorIndex) { i ->
                    if (i != colorIndex) {
                        page.preferences.edit { putString("accent", palettes[i].first) }
                        page.recreate()
                    }
                }
            }
        }
        val languages = listOf(getString(R.string.system), "简体中文", "繁體中文", "English")
        val tags = listOf("", "zh-Hans", "zh-Hant", "en")
        val locale = AppCompatDelegate.getApplicationLocales().get(0)
        val language = when (locale?.language) {
            "zh" -> if (locale.script == "Hant" || locale.country in listOf("TW", "HK", "MO")) 2 else 1
            "en" -> 3
            else -> 0
        }
        display.option(R.string.language, languages[language], Icons.drawable.ic_oui_text) {
            page.choose(R.string.language, languages, language) { i ->
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags[i]))
            }
        }

        val storage = category(R.string.data)
        storage.option(R.string.sync_title, getString(R.string.sync_info), Icons.drawable.ic_oui_sync) {
            startActivity(Intent(page, SyncActivity::class.java))
        }
        backup = storage.option(R.string.export_backup, getString(R.string.export_detail), Icons.drawable.ic_oui_upload) {
            createDocument.launch("GitTask-${LocalDate.now()}.json")
        }
        restore = storage.option(R.string.import_backup, getString(R.string.import_detail), Icons.drawable.ic_oui_import) {
            openDocument.launch(arrayOf("*/*"))
        }
        val about = category(R.string.about_section)
        about.option(R.string.about, BuildConfig.VERSION_NAME, Icons.drawable.ic_oui_info_outline) {
            startActivity(Intent(page, AboutActivity::class.java))
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                page.catalog.state.collect { updateActions() }
            }
        }
        savedInstanceState?.getString("pending")?.let { previewImport(it.toUri()) }
    }

    private fun category(label: Int) = PreferenceCategory(requireContext()).apply {
        setTitle(label)
        preferenceScreen.addPreference(this)
    }

    private fun PreferenceGroup.option(title: Int, info: String, symbol: Int, click: (Preference) -> Unit): Preference =
        Preference(requireContext()).also {
            it.setTitle(title)
            it.summary = info
            it.isPersistent = false
            it.icon = page.icon(symbol, page.accent)
            it.seslSetSummaryColor(android.content.res.ColorStateList.valueOf(page.secondary))
            it.onClick(click)
            addPreference(it)
        }

    private fun updateActions() {
        restore.isEnabled = !busy && page.catalog.state.value is CatalogState.Ready
        backup.isEnabled = restore.isEnabled && page.catalog.items.isNotEmpty()
    }

    private fun operation(errorLabel: Int, block: suspend () -> Unit) {
        lifecycleScope.launch {
            busy = true
            updateActions()
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                page.toast(errorLabel)
                pending = null
            } finally {
                busy = false
                if (isAdded) updateActions()
            }
        }
    }

    private fun export(uri: Uri) = operation(R.string.save_failed) {
        val host = page
        val items = host.catalog.items
        withContext(Dispatchers.IO) {
            val json = CatalogJson.encode(items)
            checkNotNull(host.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(json) }
        }
        host.toast(R.string.backup_saved)
    }

    private fun previewImport(uri: Uri) = operation(R.string.import_failed) {
        val host = page
        pending = uri
        val data = withContext(Dispatchers.IO) {
            checkNotNull(host.contentResolver.openInputStream(uri)).use(Catalog::readBackup)
        }
        if (!isAdded || host.isFinishing) return@operation
        AlertDialog.Builder(host).setTitle(host.quantity(R.plurals.confirm_import, data.size))
            .setMessage(getString(R.string.import_confirm_detail))
            .setNegativeButton(R.string.cancel) { _, _ -> pending = null }
            .setOnCancelListener { pending = null }
            .setPositiveButton(R.string.import_backup) { _, _ ->
                pending = null
                operation(R.string.save_failed) {
                    host.catalog.addCopies(data)
                    host.toast(R.string.imported)
                }
            }.show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pending", pending?.toString())
    }
}
