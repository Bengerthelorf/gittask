package io.gittask.app.ui

import android.content.Context
import androidx.core.graphics.toColorInt
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import io.gittask.app.R

/** The content key describes what is visible, not an entire repository. */
internal class Row(val id: String, val content: Any?, val build: Context.() -> View) {
    // Keys are value objects (strings, immutable snapshots or tuples of those values).
    fun hasSameContent(other: Row) = content == other.content
}

internal class Rows(val list: RecyclerView) : ListAdapter<Row, Rows.Holder>(object : DiffUtil.ItemCallback<Row>() {
    override fun areItemsTheSame(oldItem: Row, newItem: Row) = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem.hasSameContent(newItem)
}) {
    class Holder(val host: FrameLayout) : RecyclerView.ViewHolder(host)

    init {
        stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
        list.layoutManager = LinearLayoutManager(list.context)
        list.adapter = this
        list.clipToPadding = false
        list.setPaddingRelative(list.context.dp(16), 0, list.context.dp(16), list.context.dp(34))
        (list.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        list.seslSetGoToTopEnabled(true)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(FrameLayout(parent.context).apply {
        layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
    })

    override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.host) {
        removeAllViews()
        addView(getItem(position).build(context), FrameLayout.LayoutParams(MATCH, WRAP))
    }

    fun render(rows: List<Row>, top: Boolean = false, applied: (() -> Unit)? = null) {
        submitList(rows) {
            if (top) list.scrollToPosition(0)
            applied?.invoke()
        }
    }
}

internal fun MutableList<Row>.block(id: String, content: Any? = id, build: Context.() -> View) {
    add(Row(id, content, build))
}

internal fun MutableList<Row>.group(
    items: List<Row>, inset: Int = 18,
) {
    items.forEachIndexed { index, row ->
        val first = index == 0
        val last = index == items.lastIndex
        block(row.id, Triple(row.content, first, last)) {
            val radius = resources.getDimension(R.dimen.group_radius)
            val top = if (first) radius else 0f
            val bottom = if (last) radius else 0f
            FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    setColor(context.surface)
                    cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
                }
                clipToOutline = true
                addView(row.build(context), FrameLayout.LayoutParams(MATCH, WRAP))
                if (!last && inset >= 0) {
                    addView(View(context).apply { setBackgroundColor(context.divider) },
                        FrameLayout.LayoutParams(MATCH, 1, Gravity.BOTTOM).apply {
                            marginStart = context.dp(inset)
                            marginEnd = context.dp(18)
                        })
                }
            }
        }
    }
}

internal fun Context.empty(
    title: String, body: String = "", button: Int? = null, extra: Pair<Int, () -> Unit>? = null,
    books: Boolean = false, action: () -> Unit = {},
): LinearLayout = stack().apply {
    gravity = Gravity.CENTER_HORIZONTAL
    val short = resources.configuration.screenHeightDp < 480
    padding(if (compact) 14 else 24, when {
        short -> 10
        compact -> 32
        else -> 54
    })
    if (books) {
        val art = FrameLayout(context)
        for ((index, color) in listOf("#9461DE", "#04A58E", "#487CE6").withIndex()) {
            val book = Notebook(context, color.toColorInt()).apply {
                rotation = listOf(-16f, 16f, 0f)[index]
                translationX = dp(listOf(-30, 30, 0)[index]).toFloat()
                translationY = dp(if (index == 2) 4 else -3).toFloat()
            }
            art.addView(book, FrameLayout.LayoutParams(dp(56), dp(61), Gravity.CENTER))
        }
        child(art, dp(144), dp(if (short) 74 else 90), bottom = if (short) 6 else 15)
    }
    child(label(title, 21, ink, true).apply {
        gravity = Gravity.CENTER
        ViewCompat.setAccessibilityHeading(this, true)
    })
    if (body.isNotBlank()) child(label(body, 15, secondary).apply {
        gravity = Gravity.CENTER
        setLineSpacing(dp(2).toFloat(), 1.05f)
    }, top = 9)
    val main = button?.let { primary(getString(it), action).apply { minimumWidth = dp(168) } }
    val other = extra?.let { link(getString(it.first), secondary) { _ -> it.second() } }
    if (short && !compact && resources.configuration.screenWidthDp >= 600 && main != null && other != null) {
        child(line().apply {
            child(other, WRAP)
            child(main, WRAP, start = 8)
        }, WRAP, top = 12)
    } else {
        if (main != null) child(main, WRAP, top = if (short) 12 else 22)
        if (other != null) child(other, WRAP, top = 8)
    }
}
