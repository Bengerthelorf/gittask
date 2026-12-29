package io.gittask.app.ui

import android.content.Context
import android.graphics.*
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.ColorUtils
import io.gittask.app.R
import io.gittask.app.model.Status
import io.gittask.app.model.Task

internal val swatches = linkedMapOf(
    "#487CE6" to R.string.blue,
    "#9561DF" to R.string.violet,
    "#00A297" to R.string.teal,
    "#F58B35" to R.string.color_orange,
    "#E75A82" to R.string.rose,
    "#5E63C5" to R.string.color_indigo,
    "#49A765" to R.string.color_green,
    "#E75854" to R.string.color_red,
)

/** Small repository notebook. The three nodes echo GitTask’s original launcher mark. */
internal class Notebook(context: Context, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val deep = ColorUtils.blendARGB(color, Color.BLACK, .19f)
    private val cover = LinearGradient(10f, 6f, 36f, 46f,
        ColorUtils.blendARGB(color, Color.WHITE, .19f), color, Shader.TileMode.CLAMP)
    private val wire = Path().apply {
        moveTo(18f, 21f)
        lineTo(18f, 22f)
        quadTo(18f, 26f, 24.5f, 26f)
        quadTo(31f, 26f, 31f, 22f)
        lineTo(31f, 21f)
        moveTo(24.5f, 26f)
        lineTo(24.5f, 29f)
    }
    private val stroke = if (ColorUtils.calculateLuminance(color) > .64) deep else Color.WHITE

    override fun onDraw(canvas: Canvas) = with(canvas) {
        scale(this@Notebook.width / 44f, this@Notebook.height / 48f)
        paint.style = Paint.Style.FILL
        paint.color = deep
        drawRoundRect(2f, 1f, 40f, 46.5f, 7.5f, 7.5f, paint)
        paint.color = ColorUtils.blendARGB(deep, Color.WHITE, .88f)
        drawRoundRect(6f, 3f, 38f, 13f, 4f, 4f, paint)
        paint.shader = cover
        drawRoundRect(2f, 5.4f, 42f, 47f, 7.5f, 7.5f, paint)
        paint.shader = null
        paint.color = ColorUtils.setAlphaComponent(deep, 105)
        drawRect(9f, 5.4f, 10.4f, 47f, paint)
        paint.color = stroke
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.15f
        drawPath(wire, paint)
        drawCircle(18f, 18.4f, 2.45f, paint)
        drawCircle(31f, 18.4f, 2.45f, paint)
        drawCircle(24.5f, 31.5f, 2.45f, paint)
    }
}

internal class StatusMark(context: Context, private val status: Status) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (status == Status.TODO) ColorUtils.blendARGB(context.surface, context.ink, .47f)
            else context.statusColor(status)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val check = Path().apply {
        moveTo(-5f, 0f)
        lineTo(-1.75f, 3.3f)
        lineTo(5.25f, -3.8f)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (isClickable) info.className = android.widget.Button::class.java.name
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        translate(this@StatusMark.width / 2f, this@StatusMark.height / 2f)
        scale(resources.displayMetrics.density, resources.displayMetrics.density)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.85f
        when (status) {
            Status.TODO -> drawCircle(0f, 0f, 10f, paint)
            Status.ACTIVE -> {
                drawCircle(0f, 0f, 10f, paint)
                paint.style = Paint.Style.FILL
                drawArc(-7f, -7f, 7f, 7f, -90f, 180f, true, paint)
            }
            Status.DONE -> {
                paint.style = Paint.Style.FILL
                drawCircle(0f, 0f, 11f, paint)
                val fill = paint.color
                paint.color = if (context.night) Color.BLACK else Color.WHITE
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.1f
                drawPath(check, paint)
                paint.color = fill
            }
        }
    }
}

internal class TaskProgress(context: Context, tasks: Collection<Task>) : View(context) {
    private val done = tasks.count { it.status == Status.DONE }
    private val active = tasks.count { it.status == Status.ACTIVE }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val segments = listOf(
        done to context.positive, active to context.accent,
        (tasks.size - done - active) to ColorUtils.blendARGB(context.canvas, context.ink, .13f),
    ).filter { it.first > 0 }

    init {
        contentDescription = context.getString(R.string.done_count, done, tasks.size)
    }

    override fun onDraw(canvas: Canvas) {
        val gap = context.dp(3).toFloat()
        val unit = (width - gap * (segments.size - 1)) / segments.sumOf { it.first }.coerceAtLeast(1)
        var x = 0f
        for ((count, color) in segments) {
            paint.color = color
            canvas.drawRoundRect(x, 0f, x + count * unit, height.toFloat(), height / 2f, height / 2f, paint)
            x += unit * count + gap
        }
    }
}
