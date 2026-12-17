package com.slawa99.pockettv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Chronometer
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** Keep the progress bar quantitative. Motion in this card only means we are busy. */
internal class VideoWaitBanner(context: Context) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private fun dp(value: Int) = (value * d).roundToInt()
    private val small = resources.configuration.screenWidthDp < 900

    private fun line(size: Int, bold: Boolean, color: Int) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size.toFloat())
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(color)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val headline = line(if (small) 16 else 18, true, PocketColors.ink)
    private val hint = line(if (small) 12 else 14, false, Color.rgb(195, 223, 225))
    private val ring = PlayRing(context)
    // Chronometer is monotonic. Its own tick does not trigger a screen redraw,
    // a service poll or a write to the saved video run.
    private val elapsed = Chronometer(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (small) 18f else 21f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "'tnum'"
        setTextColor(PocketColors.mint)
        includeFontPadding = false
        gravity = Gravity.CENTER
    }

    init {
        visibility = GONE
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        setPadding(dp(13), dp(8), dp(12), dp(8))
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(
            Color.rgb(18, 68, 64), Color.rgb(17, 44, 53), Color.rgb(15, 32, 45))).apply {
            cornerRadius = 14f * d
            setStroke(dp(1), Color.argb(100, 91, 233, 198))
        }
        val size = dp(if (small) 33 else 38)
        addView(ring, LayoutParams(size, size))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(headline, LayoutParams(-1, -2))
            addView(hint, LayoutParams(-1, -2).apply { topMargin = dp(2) })
        }, LayoutParams(0, -2, 1f).apply { leftMargin = dp(12); rightMargin = dp(6) })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = 9f * d
                setColor(Color.argb(82, 0, 10, 20))
            }
            addView(line(11, false, PocketColors.muted).apply { text = "Прошло" })
            addView(elapsed, LayoutParams(-2, -2))
        }, LayoutParams(-2, -2))
    }

    fun bind(step: VideoWaitStep?, since: Long) {
        if (step == null) {
            visibility = GONE
            pause()
            return
        }
        if (headline.text != step.title) headline.text = step.title
        if (hint.text != step.hint) hint.text = step.hint
        if (elapsed.base != since) elapsed.base = since
        visibility = VISIBLE
        elapsed.start()
        ring.active = true
    }

    fun pause() {
        elapsed.stop()
        ring.active = false
    }

    private class PlayRing(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private val bounds = RectF()
        private val play = Path()
        var active = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val stroke = w * .087f
            paint.strokeWidth = stroke
            bounds.set(stroke, stroke, w - stroke, h - stroke)
            play.rewind()
            play.moveTo(w * .41f, h * .33f)
            play.lineTo(w * .67f, h * .5f)
            play.lineTo(w * .41f, h * .67f)
            play.close()
        }
        override fun onDraw(canvas: Canvas) {
            val move = active && isShown && windowVisibility == VISIBLE && ValueAnimator.areAnimatorsEnabled()
            val angle = if (move) (SystemClock.uptimeMillis() % 1200L) * .3f else -90f
            paint.style = Paint.Style.STROKE
            paint.color = Color.argb(62, 96, 238, 199)
            canvas.drawOval(bounds, paint)
            paint.color = PocketColors.mint
            canvas.drawArc(bounds, angle, 115f, false, paint)
            paint.style = Paint.Style.FILL
            canvas.drawPath(play, paint)
            if (move) postInvalidateDelayed(33L)
        }
    }
}
