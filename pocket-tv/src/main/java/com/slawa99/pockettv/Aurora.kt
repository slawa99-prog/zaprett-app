package com.slawa99.pockettv

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import kotlin.math.min

/** The system button keeps its text, remote-key behavior and accessibility role.
 * Detail and symbol are decorative and never participate in focus search. */
internal class ActionCard(context: Context, icon: PocketIcon, private val accent: Int,
    private val large: Boolean = false) : Button(context) {
    private val d = resources.displayMetrics.density
    private val small = resources.configuration.screenWidthDp < 850 || resources.configuration.screenHeightDp < 445
    private val symbol = PocketIconDrawable(icon,accent)
    private val arrow = PocketIconDrawable(PocketIcon.CHEVRON)
    private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val hasDetail = large || !small
    private val left = if (large) 18 else if (small) 33 else 46
    private val right = if (large) 16 else 8
    private val detailSize = if (small) 12f else 13f
    var detail = ""
        set(value) {
            if (value == field) return
            field = value
            contentDescription = if (value.isBlank()) text else "$text. $value"
            invalidate()
        }
    init {
        isAllCaps = false
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = when { large && !small -> 19f; large -> 16f; small -> 13f; else -> 15f }
        gravity = Gravity.START or (if (large) Gravity.BOTTOM else Gravity.CENTER_VERTICAL)
        includeFontPadding = false
        isFocusable = true
        isFocusableInTouchMode = true
        minWidth = 0
        minimumWidth = 0
        minHeight = (d * (if (large) (if (small) 99 else 118) else if (small) 48 else 62)).toInt()
        minimumHeight = minHeight
        setPadding((left*d).toInt(), (d * if (large) 41 else 6).toInt(), (right*d).toInt(),
            (d * if (large) 34 else if (small) 6 else 24).toInt())
        maxLines = if (large || !small) 1 else 2
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(PocketColors.disabled, PocketColors.ink)))
        background = PocketSurface(d,tileAccent = accent)
        stateListAnimator = null
        defaultFocusHighlightEnabled = false
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus,direction,previouslyFocusedRect)
        val s = if (gainFocus) (if (large) 1.032f else 1.025f) else 1f
        animate().scaleX(s).scaleY(s).setDuration(155).start()
    }

    override fun onDraw(canvas: Canvas) {
        val x = d * if (large) 33f else if (small) 18f else 23f
        val y = if (large) (if (small) 23 else 29)*d else height*.5f
        val half = ((if (large) 13 else if (small) 9 else 11)*d).toInt()
        paint.color = accent
        paint.alpha = if (isEnabled) 35 else 12
        val r = if (large) 19*d else if (small) 13*d else 16*d
        canvas.drawRoundRect(x-r,y-r,x+r,y+r,r*.7f,r*.7f,paint)
        symbol.alpha = if (isEnabled) 255 else 96
        symbol.setBounds(x.toInt()-half,y.toInt()-half,x.toInt()+half,y.toInt()+half)
        symbol.draw(canvas)
        if (large) {
            arrow.symbolColor = if (isFocused) accent else PocketColors.muted
            arrow.setBounds(width-(36*d).toInt(), (y-9*d).toInt(),width-(18*d).toInt(),(y+9*d).toInt())
            arrow.draw(canvas)
        }
        if (hasDetail) {
            paint.textSize = d * detailSize
            paint.color = if (!isEnabled) PocketColors.disabled else if (isFocused) PocketColors.ink else PocketColors.muted
            val note = TextUtils.ellipsize(detail,paint,(width-(left+right)*d).coerceAtLeast(0f), TextUtils.TruncateAt.END)
            canvas.drawText(note.toString(),left*d,height-(if (large) 14 else 12)*d,paint)
        }
        super.onDraw(canvas)
    }
}

/** Only animate a translucent layer. The artwork is decoded once and stays still. */
internal class HeroGlow(context: Context) : View(context) {
    private val light = Paint()
    private var running = false
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        light.shader = RadialGradient(w*.79f,h*.43f,h.coerceAtLeast(1)*.52f,
            intArrayOf(0x0035f2a5,0x2935f2a5,0x0048cfff),floatArrayOf(0f,.52f,1f),Shader.TileMode.CLAMP)
    }
    override fun onDraw(c: Canvas) { c.drawRect(0f,0f,width.toFloat(),height.toFloat(),light) }
    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus && !running && ValueAnimator.areAnimatorsEnabled()) {
            running = true
            alpha = .12f
            shimmer(1f)
        } else if (!focus) stopGlow()
    }
    private fun shimmer(value: Float) {
        if (!running || !isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return
        animate().alpha(value).setDuration(3200).withEndAction { shimmer(if (value == 1f) .12f else 1f) }.start()
    }
    private fun stopGlow() { running=false; animate().cancel() }
    override fun onDetachedFromWindow() { stopGlow(); super.onDetachedFromWindow() }
}

internal class PlaybackDial(context: Context) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density
    private val rect = RectF()
    private var fill = 0f
    private var animator: ValueAnimator? = null
    var seconds = 0
        set(value) {
            if (field == value) return
            field = value
            contentDescription = "$value из 20 секунд"
            animator?.cancel()
            animator = ValueAnimator.ofFloat(fill, value / 20f).apply {
                duration = 310
                addUpdateListener { fill = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    override fun onDetachedFromWindow() { animator?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width,height)*.5f - 5*d
        rect.set(cx-radius,cy-radius,cx+radius,cy+radius)
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = d*5
        pen.strokeCap = Paint.Cap.ROUND
        pen.color = Color.rgb(51,72,93)
        c.drawOval(rect,pen)
        pen.color = PocketColors.mint
        c.drawArc(rect,-90f,360f*fill,false,pen)
        pen.style = Paint.Style.FILL
        pen.textAlign = Paint.Align.CENTER
        pen.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        pen.textSize = radius*.76f
        pen.color = PocketColors.ink
        c.drawText(seconds.toString(),cx,cy+radius*.12f,pen)
        pen.textSize = radius*.29f
        pen.color = PocketColors.muted
        c.drawText("из 20 с",cx,cy+radius*.54f,pen)
    }
}
