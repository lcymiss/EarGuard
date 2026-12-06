package com.earguard.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.earguard.app.R
import com.earguard.app.data.DailyStat

class WeeklyBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private var stats: List<DailyStat> = emptyList()

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_muted)
        textSize = 10.5f * density
        textAlign = Paint.Align.CENTER
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = 10f * density
        textAlign = Paint.Align.CENTER
    }

    private val rect = RectF()

    fun setStats(newStats: List<DailyStat>) {
        if (newStats != stats) {
            stats = newStats
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (stats.isEmpty()) return

        val count = stats.size
        val slotW = width.toFloat() / count
        val barW = (slotW * 0.42f).coerceAtMost(24f * density)
        val topPadding = 18f * density
        val bottomLabelArea = 22f * density
        val maxBarH = (height - topPadding - bottomLabelArea).coerceAtLeast(16f * density)
        val maxMinutes = (stats.maxOfOrNull { it.seconds / 60 } ?: 0).coerceAtLeast(45)
        val radius = 6f * density

        val todayColor = ContextCompat.getColor(context, R.color.brand_teal)
        val pastColor = ContextCompat.getColor(context, R.color.ring_track)
        val pastActiveColor = ContextCompat.getColor(context, R.color.brand_blue_soft)

        stats.forEachIndexed { idx, stat ->
            val cx = slotW * idx + slotW / 2f
            val mins = stat.seconds / 60
            val ratio = (mins.toFloat() / maxMinutes.toFloat()).coerceIn(0f, 1f)
            val barH = if (mins > 0) (maxBarH * ratio).coerceAtLeast(6f * density) else 4f * density

            val left = cx - barW / 2f
            val right = cx + barW / 2f
            val bottom = height - bottomLabelArea
            val top = bottom - barH

            barPaint.color = when {
                stat.isToday -> todayColor
                mins > 0 -> pastActiveColor
                else -> pastColor
            }
            rect.set(left, top, right, bottom)
            canvas.drawRoundRect(rect, radius, radius, barPaint)

            if (mins > 0) {
                canvas.drawText("${mins}m", cx, top - 4f * density, valuePaint)
            }
            canvas.drawText(stat.label, cx, height - 4f * density, labelPaint)
        }
    }
}
