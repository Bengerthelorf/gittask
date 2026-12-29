package io.gittask.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.graphics.ColorUtils
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AboutActivity : PageActivity() {
    private lateinit var rows: Rows
    private val expanded = mutableSetOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        layout(R.layout.home, savedInstanceState)
        if (savedInstanceState == null) bar.setExpanded(false, false)
        bar.setTitle(getString(R.string.about))
        savedInstanceState?.getIntArray("expanded")?.let { expanded.addAll(it.toList()) }
        rows = Rows(findViewById(R.id.list))
        showInfo()
    }

    private fun showInfo() {
        rows.render(buildList {
            block("version") {
                stack().apply {
                    padding(0, 8)
                    child(stack().apply {
                        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                            ColorUtils.blendARGB(surface, accent, if (night) .08f else .04f),
                            ColorUtils.blendARGB(surface, accent, if (night) .21f else .15f),
                        )).apply { cornerRadius = resources.getDimension(R.dimen.group_radius) }
                        child(line().apply {
                            child(AppCompatImageView(context).apply {
                                setImageResource(R.mipmap.ic_launcher)
                            }, dp(68), dp(68), start = 22)
                            child(AppCompatImageView(context).apply {
                                setImageResource(R.drawable.branch_diagram)
                                scaleType = android.widget.ImageView.ScaleType.FIT_END
                            }, 0, dp(92), 1f, start = 16)
                        }, top = 8)
                        child(label(getString(R.string.app_name), 28, bold = true), start = 22, end = 22)
                        child(label(BuildConfig.VERSION_NAME, 15, secondary), top = 4, start = 22, end = 22)
                        child(label(getString(R.string.about_body), 16).apply {
                            setLineSpacing(dp(3).toFloat(), 1.06f)
                        }, top = 16, bottom = 22, start = 22, end = 22)
                    })
                }
            }
            block("tips") { section(getString(R.string.tips)) }
            group(listOf(
                entry(R.string.tip_status, Icons.drawable.ic_oui_calendar_task, R.string.tip_status_body),
                entry(R.string.tip_branch, R.drawable.ic_branch, R.string.tip_branch_body),
                entry(R.string.tip_merge, Icons.drawable.ic_oui_sync, R.string.tip_merge_body),
                entry(R.string.tip_files, Icons.drawable.ic_oui_import, R.string.tip_files_body),
            ), inset = 58)
            block("project") { section(getString(R.string.credits)) }
            group(listOf(
                entry(R.string.design, Icons.drawable.ic_oui_color_mix_hue, R.string.design_body),
                entry(R.string.project, Icons.drawable.ic_oui_open) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/Bengerthelorf/gittask".toUri()))
                    } catch (_: ActivityNotFoundException) {
                        toast(R.string.open_error)
                    }
                },
                entry(R.string.licenses, Icons.drawable.ic_oui_document_outline, action = ::licenses),
            ), inset = 58)
        })
    }

    private fun entry(title: Int, symbol: Int, note: Int? = null, action: (() -> Unit)? = null): Row {
        val open = title in expanded
        return Row("item-$title", open) {
            stack().apply {
                child(line().apply {
                    minimumHeight = dp(62)
                    padding(18, 12)
                    child(glyph(symbol, accent), dp(24), dp(24), end = 16)
                    child(label(getString(title), 17), 0, weight = 1f)
                    val arrow = when {
                        note == null -> Icons.drawable.ic_oui_keyboard_arrow_right
                        open -> Icons.drawable.ic_oui_keyboard_arrow_up
                        else -> Icons.drawable.ic_oui_keyboard_arrow_down
                    }
                    child(glyph(arrow, secondary), dp(22), dp(22), start = 8)
                    ripple()
                    if (note != null) ViewCompat.setStateDescription(this, getString(
                        if (open) R.string.collapse else R.string.expand,
                    ))
                    setOnClickListener {
                        if (action != null) action()
                        else {
                            if (open) expanded.remove(title) else expanded.add(title)
                            showInfo()
                        }
                    }
                })
                if (open && note != null) child(label(getString(note), 15, secondary).apply {
                    setLineSpacing(dp(3).toFloat(), 1.06f)
                }, start = if (compact) 18 else 58, end = 20, bottom = 18)
            }
        }
    }

    private fun licenses() {
        val notices = linkedMapOf(
            "GitTask  ·  GPLv3" to "gpl-3.0.txt",
            "One UI Design  ·  MIT" to "oneui-design.txt",
            "One UI Icons  ·  MIT" to "oneui-icons.txt",
            "SESL, AndroidX, PikPak-Droid  ·  Apache 2.0" to "apache-2.0.txt",
            "OkHttp, Okio  ·  Apache 2.0" to "apache-2.0.txt",
        )
        val names = notices.keys.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.licenses).setItems(names) { _, index ->
            val name = names[index]
            lifecycleScope.launch {
                val body = withContext(Dispatchers.IO) {
                    assets.open("licenses/${notices.getValue(name)}").bufferedReader().use { it.readText() }
                }
                if (isFinishing || isDestroyed) return@launch
                val text = label(body, 14).apply {
                    padding(22, 12)
                    setTextIsSelectable(true)
                }
                AlertDialog.Builder(this@AboutActivity).setTitle(name)
                    .setView(ScrollView(this@AboutActivity).apply { addView(text) })
                    .setPositiveButton(R.string.close, null).show()
            }
        }.setNegativeButton(R.string.close, null).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putIntArray("expanded", expanded.toIntArray())
        super.onSaveInstanceState(outState)
    }
}
