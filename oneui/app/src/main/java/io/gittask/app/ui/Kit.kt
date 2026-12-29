package io.gittask.app.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.view.ViewGroup.LayoutParams.*
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.*
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.R
import io.gittask.app.model.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val MATCH = MATCH_PARENT
internal const val WRAP = WRAP_CONTENT
internal fun Context.quantity(@androidx.annotation.PluralsRes id: Int, number: Int) =
    resources.getQuantityString(id, number, number)

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
internal val Context.touch get() = resources.getDimensionPixelSize(R.dimen.control_touch_size)
internal val Context.buttonGap get() = resources.getDimensionPixelSize(R.dimen.action_button_spacing)
internal val Context.night get() = resources.configuration.uiMode and
    Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
internal val Context.compact get() = resources.configuration.run { screenWidthDp < 360 || fontScale > 1.2f }

internal fun Context.color(attr: Int): Int {
    val values = obtainStyledAttributes(intArrayOf(attr))
    return try { values.getColorStateList(0)?.defaultColor ?: values.getColor(0, Color.BLACK) }
    finally { values.recycle() }
}

internal val Context.accent get() = color(androidx.appcompat.R.attr.colorAccent)
internal val Context.ink get() = color(android.R.attr.textColorPrimary)
internal val Context.secondary get() = ColorUtils.blendARGB(color(android.R.attr.textColorSecondary), ink, .2f)
internal val Context.surface get() = color(android.R.attr.colorBackground)
internal val Context.canvas get() = color(androidx.appcompat.R.attr.roundedCornerColor)
internal val Context.divider get() = color(androidx.appcompat.R.attr.listDividerColor)
internal val Context.danger get() = getColor(R.color.danger)
internal val Context.positive get() = getColor(R.color.positive)

internal fun foreground(background: Int): Int =
    if (ColorUtils.calculateContrast(Color.WHITE, ColorUtils.setAlphaComponent(background, 255)) >= 4.5)
        Color.WHITE else Color.BLACK

internal fun Context.icon(resource: Int, tint: Int = ink) =
    AppCompatResources.getDrawable(this, resource)!!.mutate().apply { setTint(tint) }

internal fun Context.box(fill: Int, radius: Int = 22) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = dp(radius).toFloat()
}

internal fun Context.stack() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.line() = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

internal fun View.padding(x: Int, y: Int = x) =
    setPaddingRelative(context.dp(x), context.dp(y), context.dp(x), context.dp(y))

internal fun View.ripple(borderless: Boolean = false) {
    val value = TypedValue()
    val attr = if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
    if (context.theme.resolveAttribute(attr, value, true) && value.resourceId != 0) {
        foreground = AppCompatResources.getDrawable(context, value.resourceId)
    }
}

internal fun LinearLayout.child(
    view: View, width: Int = MATCH, height: Int = WRAP, weight: Float = 0f,
    top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0,
) {
    addView(view, LinearLayout.LayoutParams(width, height, weight).apply {
        topMargin = context.dp(top)
        bottomMargin = context.dp(bottom)
        marginStart = context.dp(start)
        marginEnd = context.dp(end)
    })
}

internal fun Context.label(
    value: CharSequence, size: Int = 16, tint: Int = ink, bold: Boolean = false, lines: Int = Int.MAX_VALUE,
) = AppCompatTextView(this).apply {
    text = value
    textSize = size.toFloat()
    setTextColor(tint)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    if (lines != Int.MAX_VALUE) {
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
    }
    if (lines > 1) setLineSpacing(0f, 1.06f)
    includeFontPadding = false
}

internal fun Context.glyph(resource: Int, tint: Int = ink) = AppCompatImageView(this).apply {
    setImageDrawable(icon(resource, tint))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.iconButton(resource: Int, name: String, tint: Int = ink, action: (View) -> Unit) =
    AppCompatImageButton(this).apply {
        background = null
        ripple(true)
        contentDescription = name
        tooltipText = name
        minimumWidth = touch
        minimumHeight = touch
        setImageDrawable(icon(resource, tint))
        setOnClickListener(action)
    }

internal fun Context.moreButton(title: String, action: (View) -> Unit) =
    iconButton(Icons.drawable.ic_oui_more, getString(R.string.more_for, title), secondary, action).apply {
        id = R.id.overflow
    }

internal fun ViewGroup.primary(textValue: String, action: () -> Unit) =
    (LayoutInflater.from(context).inflate(R.layout.primary, this, false) as AppCompatButton).apply {
        text = textValue
        setTextColor(foreground(context.accent))
        setOnClickListener { action() }
    }

internal fun Context.link(value: CharSequence, tint: Int = accent, action: (View) -> Unit) =
    label(value, 16, tint, true).apply {
        gravity = Gravity.CENTER
        minimumHeight = touch
        minimumWidth = touch
        padding(8, 6)
        ripple()
        setOnClickListener(action)
        ViewCompat.setAccessibilityDelegate(this, ButtonDelegate)
    }

private object ButtonDelegate : androidx.core.view.AccessibilityDelegateCompat() {
    override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
        super.onInitializeAccessibilityNodeInfo(host, info)
        info.className = android.widget.Button::class.java.name
    }
}

/** Constrain a selector to the available width while keeping the arrow beside short labels. */
internal fun LinearLayout.selector(view: TextView) {
    child(android.widget.FrameLayout(context).apply {
        addView(view, android.widget.FrameLayout.LayoutParams(WRAP, WRAP, Gravity.START or Gravity.CENTER_VERTICAL))
    }, 0, weight = 1f)
}

internal fun Context.section(value: String, count: Int? = null) = line().apply {
    setPaddingRelative(dp(16), dp(19), dp(16), dp(8))
    child(label(value, 14, secondary, true).apply { ViewCompat.setAccessibilityHeading(this, true) }, WRAP)
    if (count != null) child(label(count.toString(), 14, accent, true), WRAP, start = 7)
}

internal fun Context.toast(value: CharSequence) = Toast.makeText(this, value, Toast.LENGTH_SHORT).show()
internal fun Context.toast(resource: Int) = toast(getString(resource))

internal fun Context.confirm(
    title: Int, message: String, action: Int = R.string.delete, block: () -> Unit,
) {
    val dialog = AlertDialog.Builder(this).setTitle(title).setMessage(message)
        .setNegativeButton(R.string.cancel, null).setPositiveButton(action) { _, _ -> block() }.show()
    if (action == R.string.delete) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(danger)
}

internal fun Context.choose(title: Int, labels: List<String>, selected: Int, picked: (Int) -> Unit) {
    AlertDialog.Builder(this).setTitle(title)
        .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
            dialog.dismiss()
            picked(index)
        }
        .setNegativeButton(R.string.cancel, null).show()
}

internal fun Context.popup(anchor: View, actions: List<Pair<Int, () -> Unit>>) {
    val popup = PopupMenu(this, anchor, Gravity.END)
    actions.forEachIndexed { i, (label, action) ->
        popup.menu.add(Menu.NONE, i, Menu.NONE, getString(label)).setOnMenuItemClickListener {
            action()
            true
        }
    }
    popup.show()
}

internal fun Context.statusName(status: Status) = getString(when (status) {
    Status.TODO -> R.string.todo
    Status.ACTIVE -> R.string.active
    Status.DONE -> R.string.done
})

internal fun Context.statusColor(status: Status) = when (status) {
    Status.TODO -> secondary
    Status.ACTIVE -> accent
    Status.DONE -> positive
}

internal fun Context.formatTime(time: Long, full: Boolean = false): String {
    val instant = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    fun format(pattern: String) = instant.format(DateTimeFormatter.ofPattern(pattern, resources.configuration.locales[0]))
    return when {
        full -> format("yyyy-MM-dd HH:mm")
        instant.toLocalDate() == today -> getString(R.string.today_time, format("HH:mm"))
        instant.toLocalDate() == today.minusDays(1) -> getString(R.string.yesterday_time, format("HH:mm"))
        instant.year == today.year -> format("MM-dd HH:mm")
        else -> format("yyyy-MM-dd")
    }
}

internal fun Context.event(item: Commit): String = with(item) {
    when (action) {
        Action.ROOT -> getString(R.string.root_event)
        Action.FORK -> getString(R.string.fork_event, related)
        Action.RENAME -> if (related == branchName) getString(R.string.branch_event)
            else getString(R.string.renamed_event, related, branchName)
        Action.MERGE -> if (merged == null && related.isNotBlank()) related
            else getString(R.string.merge_event, related, branchName)
        Action.IMPORT -> getString(R.string.import_event)
        Action.CHANGE -> with(changes.single()) {
            val label = when {
                before == null -> R.string.created_task
                after == null -> R.string.deleted_task
                before.title != after.title || before.description != after.description -> R.string.updated_task
                after.status == Status.DONE -> R.string.finished_task
                after.status == Status.ACTIVE -> R.string.started_task
                else -> R.string.reopened_task
            }
            getString(label, (after ?: before!!).title)
        }
    }
}
