package io.gittask.app

import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import dev.oneuiproject.oneui.R as Icons
import io.gittask.app.model.*
import io.gittask.app.ui.*

private val branchPalette = listOf("#8A4BCE", "#008176", "#C6631D", "#C13570", "#5265C9")

internal fun Context.branchColor(repo: Repository, id: String): Int {
    if (id == repo.main.id) return accent
    val index = repo.branchOrder.indexOf(id).coerceAtLeast(1)
    val color = branchPalette[(index - 1) % branchPalette.size].toColorInt()
    return if (night) ColorUtils.blendARGB(color, Color.WHITE, .45f) else color
}

internal fun RepositoryActivity.historyRows(repo: Repository, branch: Branch?, query: String): List<Row> = buildList {
    val records = repo.history(branch).filter {
        query.isBlank() || it.branchName.contains(query, true) || event(it).contains(query, true) ||
            it.id.startsWith(query, true) || it.changes.any { c ->
                listOfNotNull(c.before, c.after).any { t -> t.title.contains(query, true) || t.description.contains(query, true) }
            }
    }
    block("history", branch?.name to records.size) {
        val dropdown = link(branch?.name ?: getString(R.string.all_branches), ink) { chooseHistory() }.apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                icon(Icons.drawable.ic_oui_keyboard_arrow_down, secondary), null)
            compoundDrawablePadding = dp(4)
        }
        val summary = label(quantity(R.plurals.branch_activity, records.size), 14, secondary)
        if (compact) stack().apply {
            child(dropdown, WRAP, start = 6, end = 6)
            child(summary, WRAP, start = 14, end = 14, bottom = 12)
        } else line().apply {
            padding(6, 4)
            selector(dropdown)
            child(summary, WRAP, end = 10)
        }
    }
    if (records.isEmpty()) {
        block("empty") {
            empty(getString(R.string.no_results), getString(R.string.search_help), R.string.clear_search) { clearFilter() }
        }
        return@buildList
    }
    val limit = if (compact) 6 else 10
    val graph = historyGraph(records, limit)
    val colors = repo.branchOrder.associateWith { branchColor(repo, it) }
    val count = graph.first().lanes
    // When many branches are present, preserve space for text. A filtered
    // timeline still shows the graph of the chosen branch's ancestors.
    val wide = count > limit
    val step = minOf(18, (if (compact) 58 else 104) / maxOf(1, count - 1))
    val graphWidth = if (wide) 40 else 43 + (count - 1) * step
    group(graph.map { node ->
        val item = node.commit
        Row("commit-${item.id}", node to colors) {
            line().apply {
                id = R.id.history_action
                minimumHeight = dp(75)
                ripple()
                child(GraphMark(context, node, colors, if (wide) 0 else step), dp(graphWidth), MATCH)
                child(stack().apply {
                    padding(0, 14)
                    child(label(event(item), 16, bold = true, lines = 3))
                    val branchLabel = label(item.branchName, 13, colors.getValue(item.branchId), bold = true, lines = 1)
                    val date = label(formatTime(item.timestamp), 13, secondary, lines = 1)
                    if (compact) {
                        child(branchLabel, top = 4)
                        child(date, top = 2)
                    } else {
                        child(line().apply {
                            child(branchLabel, 0, weight = 1f)
                            child(date, WRAP, start = 6)
                        }, top = 5)
                    }
                }, 0, weight = 1f, end = 18)
                setOnClickListener { revision(item.id) }
            }
        }
    }, inset = graphWidth)
}

private class GraphMark(
    context: Context, val row: GraphRow, val colors: Map<String, Int>, val laneStep: Int,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = resources.displayMetrics.density * 2f
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private fun x(lane: Int) = if (laneStep == 0) width / 2f else context.dp(23 + lane * laneStep).toFloat()

    override fun onDraw(canvas: Canvas) {
        val mid = height / 2f
        val center = x(row.lane)
        val color = colors.getValue(row.commit.branchId)
        if (laneStep > 0) {
            paint.style = Paint.Style.STROKE
            fun connect(segment: Segment, end: Float) {
                val control = (end + mid) / 2f
                paint.color = colors.getValue(segment.branchId)
                path.rewind()
                path.moveTo(x(segment.center), mid)
                path.cubicTo(x(segment.center), control, x(segment.edge), control, x(segment.edge), end)
                canvas.drawPath(path, paint)
            }
            row.above.forEach { connect(it, 0f) }
            row.below.forEach { connect(it, height.toFloat()) }
        }
        val tight = laneStep in 1..13
        val prominent = row.commit.action == Action.MERGE || row.commit.action == Action.FORK
        paint.style = Paint.Style.FILL
        paint.color = context.surface
        canvas.drawCircle(center, mid, context.dp(if (tight) 5 else 7).toFloat(), paint)
        paint.color = color
        canvas.drawCircle(center, mid, context.dp(if (tight) 4 else if (prominent) 6 else 5).toFloat(), paint)
        if (prominent) {
            paint.color = context.surface
            canvas.drawCircle(center, mid, context.dp(if (tight) 2 else 3).toFloat(), paint)
        }
    }
}
