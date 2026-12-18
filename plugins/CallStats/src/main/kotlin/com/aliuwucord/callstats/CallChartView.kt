package com.aliuwucord.callstats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

class CallChartView(context: Context) : View(context) {
    data class Bin(val key: String, val short: String, val ms: Long)

    var bins: List<Bin> = emptyList()
        set(value) {
            field = value
            selected = -1
            invalidate()
        }

    var onSelect: ((Bin) -> Unit)? = null

    private var selected = -1

    private val density = resources.displayMetrics.density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5865F2")
    }

    private val selectedBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7983F5")
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 128, 128, 128)
        strokeWidth = dp(1f)
    }

    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 128, 128, 128)
        textSize = dp(10f)
        textAlign = Paint.Align.RIGHT
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(130, 128, 128, 128)
        textSize = dp(9f)
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bins.isEmpty()) return

        val left = dp(46f)
        val right = dp(4f)
        val top = dp(10f)
        val labelHeight = dp(18f)
        val chartWidth = width - left - right
        val chartHeight = height - top - labelHeight
        if (chartWidth <= 0f || chartHeight <= 0f) return

        val maximum = bins.maxOf { it.ms }.coerceAtLeast(1L)

        for (index in 0..2) {
            val y = top + chartHeight * index / 2f
            canvas.drawLine(left, y, left + chartWidth, y, gridPaint)
            val value = when (index) {
                0 -> maximum
                1 -> maximum / 2L
                else -> 0L
            }
            canvas.drawText(CallStatsFormat.duration(value), left - dp(6f), y + dp(3.5f), axisPaint)
        }

        val slot = chartWidth / bins.size
        val barWidth = (slot * 0.62f).coerceAtLeast(dp(1.5f))

        for (index in bins.indices) {
            val bin = bins[index]
            val height = if (bin.ms > 0L) {
                (bin.ms.toFloat() / maximum.toFloat() * chartHeight).coerceAtLeast(dp(2f))
            } else {
                0f
            }
            val x = left + slot * index + (slot - barWidth) / 2f
            val y = top + chartHeight - height
            canvas.drawRoundRect(
                x,
                y,
                x + barWidth,
                top + chartHeight,
                dp(2f),
                dp(2f),
                if (index == selected) selectedBarPaint else barPaint,
            )
        }

        if (bins.size <= 7) {
            for (index in bins.indices) {
                val center = left + slot * index + slot / 2f
                canvas.drawText(bins[index].short, center, height - dp(4f), labelPaint)
            }
        } else {
            labelPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(bins.first().short, left, height - dp(4f), labelPaint)
            labelPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(bins.last().short, left + chartWidth, height - dp(4f), labelPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                if (bins.isEmpty()) return false
                val left = dp(46f)
                val right = dp(4f)
                val chartWidth = width - left - right
                if (chartWidth <= 0f || event.x < left || event.x > left + chartWidth) return false

                val slot = chartWidth / bins.size
                val index = ((event.x - left) / slot).toInt().coerceIn(0, bins.size - 1)
                selected = index
                invalidate()
                onSelect?.invoke(bins[index])
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun dp(value: Float): Float = value * density
}
