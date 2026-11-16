package com.fahim.agent.agent

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View

/**
 * Full-screen accessibility overlay drawing every agent's cursor arrow in
 * its own color with a task chip and an expanding ripple right after an
 * action. Non-touchable: the phone stays under your finger at all times.
 */
class AgentOverlayView(context: Context) : View(context) {

    data class Cursor(
        val color: Int,
        val x: Float,
        val y: Float,
        val actionAt: Long,
        val chip: String
    )

    @Volatile private var cursors: List<Cursor> = emptyList()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = 0xF2FFFFFF.toInt()
    }
    private val chipText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 27f
        typeface = Typeface.MONOSPACE
    }
    private val chipBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val chipRect = RectF()

    fun update(list: List<Cursor>) {
        cursors = list
        postInvalidate()
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.elapsedRealtime()
        var animating = false
        for (c in cursors) {
            if (c.x < 0f || c.y < 0f) continue
            val dt = now - c.actionAt
            if (dt in 0..550) {
                val t = dt / 550f
                ripplePaint.color = withAlpha(c.color, ((1f - t) * 170f).toInt())
                canvas.drawCircle(c.x, c.y, 16f + 70f * t, ripplePaint)
                animating = true
            }
            drawArrow(canvas, c)
            if (c.chip.isNotEmpty()) {
                val tw = chipText.measureText(c.chip)
                chipRect.set(c.x + 22f, c.y + 20f, c.x + 36f + tw, c.y + 58f)
                chipBg.color = withAlpha(c.color, 215)
                canvas.drawRoundRect(chipRect, 10f, 10f, chipBg)
                chipText.color = 0xE606221E.toInt()
                canvas.drawText(c.chip, c.x + 29f, c.y + 46f, chipText)
            }
        }
        if (animating) postInvalidateDelayed(32)
    }

    private fun drawArrow(canvas: Canvas, c: Cursor) {
        val p = Path()
        p.moveTo(c.x, c.y)
        p.lineTo(c.x + 13f, c.y + 26f)
        p.lineTo(c.x + 17f, c.y + 17f)
        p.lineTo(c.x + 27f, c.y + 22f)
        p.lineTo(c.x + 30f, c.y + 16f)
        p.lineTo(c.x + 20f, c.y + 12f)
        p.lineTo(c.x + 27f, c.y + 6f)
        p.close()
        fill.color = c.color
        canvas.drawPath(p, fill)
        canvas.drawPath(p, outline)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha shl 24) or (color and 0xFFFFFF)
}
