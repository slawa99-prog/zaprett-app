package com.slawa99.pockettv

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.core.graphics.ColorUtils
import kotlin.math.min

/** One focusable, accessible target. Decorative elements cannot intercept a remote key. */
internal class ActionCard(context: Context, icon: PocketIcon, private val accent: Int,
    private val large: Boolean = false) : Button(context) {
    private val d = resources.displayMetrics.density
    private val small = resources.configuration.screenWidthDp < 850 || resources.configuration.screenHeightDp < 445
    private val symbol = PocketIconDrawable(icon, accent)
    private val arrow = PocketIconDrawable(PocketIcon.CHEVRON)
    private val hasDetail = large || !small
    private val leftInset = if (large) 18 else if (small) 35 else 49
    private val rightInset = if (large) 16 else 8
    private val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        val sp = if (small) 12f else 13.5f
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        letterSpacing = -.005f
    }
    private val badge = RectF()
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d.coerceAtLeast(1f)
        color = accent
    }
    private val rounding = d * if (large) 12f else if (small) 8f else 10f
    private var note = ""
    var detail = ""
        set(value) {
            if (value == field) return
            field = value
            fitNote()
            invalidate()
        }

    init {
        isAllCaps = false
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = when { large && !small -> 19f; large -> 16f; small -> 13f; else -> 15f }
        letterSpacing = -.012f
        gravity = Gravity.START or (if (large) Gravity.BOTTOM else Gravity.CENTER_VERTICAL)
        includeFontPadding = false
        isFocusable = true
        isFocusableInTouchMode = true
        minWidth = 0
        minimumWidth = 0
        minHeight = (d * (if (large) (if (small) 99 else 118) else if (small) 48 else 62)).toInt()
        minimumHeight = minHeight
        val topInset = when { !large -> 6; small -> 44; else -> 53 }
        val textReserve = if (hasDetail) notePaint.textSize + d * if (large) 20f else 11f else d * 6f
        setPadding((leftInset*d).toInt(), (topInset*d).toInt(), (rightInset*d).toInt(), textReserve.toInt())
        maxLines = if (large || !small) 1 else 2
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(PocketColors.disabled, PocketColors.ink)))
        background = PocketSurface(d, tileAccent = accent)
        elevation = 0f
        stateListAnimator = null
        defaultFocusHighlightEnabled = false
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (detail.isNotBlank()) info.contentDescription = "$text. $detail"
    }
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        zoomForRemote(gainFocus, if (large) .024f else .018f)
    }
    private fun fitNote() {
        val available = width - paddingLeft - paddingRight
        note = if (hasDetail && available > 0) TextUtils.ellipsize(
            detail, notePaint, available.toFloat(), TextUtils.TruncateAt.END).toString() else ""
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitNote()
        val r = d * when { large && !small -> 19f; large -> 16f; small -> 12f; else -> 16f }
        val x = d * when { large -> 17f; small -> 7f; else -> 9f } + r
        val y = if (large) r + (if (small) 10f else 12f)*d else h * .5f
        badge.set(x - r, y - r, x + r, y + r)
        badgePaint.shader = LinearGradient(badge.left, badge.top, badge.right, badge.bottom,
            ColorUtils.setAlphaComponent(accent, 54), ColorUtils.setAlphaComponent(accent, 13),
            Shader.TileMode.CLAMP)
        val half = d * when { large && !small -> 13f; large -> 11f; small -> 8.5f; else -> 11f }
        symbol.setBounds((x - half).toInt(), (y - half).toInt(), (x + half).toInt(), (y + half).toInt())
        arrow.setBounds(w - (37 * d).toInt(), (y - 9*d).toInt(), w - (19 * d).toInt(), (y + 9*d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        badgePaint.alpha = if (isEnabled) 255 else 90
        border.alpha = when { !isEnabled -> 20; isFocused -> 105; else -> 55 }
        canvas.drawRoundRect(badge, rounding, rounding, badgePaint)
        canvas.drawRoundRect(badge, rounding, rounding, border)
        symbol.alpha = if (isEnabled) 255 else 108
        symbol.draw(canvas)
        if (large) {
            arrow.symbolColor = if (isFocused) accent else PocketColors.muted
            arrow.alpha = if (isEnabled) 255 else 85
            arrow.draw(canvas)
        }
        if (note.isNotEmpty()) {
            notePaint.color = when {
                !isEnabled -> PocketColors.disabled
                isFocused -> PocketColors.ink
                else -> PocketColors.muted
            }
            val baseline = height - (if (large) 14 else 11)*d
            canvas.drawText(note, paddingLeft.toFloat(), baseline, notePaint)
        }
        super.onDraw(canvas)
    }
}

/** Fixed specular rim. The home screen needs no animation callback when the remote is idle. */
internal class HeroGlow(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d.coerceAtLeast(1f)
    }
    private val area = RectF()
    private val radius = COVER_RADIUS_DP * d - rim.strokeWidth / 2
    init {
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        area.set(0f, 0f, w.toFloat(), h.toFloat())
        area.inset(rim.strokeWidth / 2, rim.strokeWidth / 2)
        rim.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(
            Color.argb(127, 144, 255, 227), Color.argb(34, 123, 194, 237),
            Color.argb(52, 126, 158, 255), Color.argb(155, 112, 218, 255), Color.argb(38, 133, 174, 255)),
            floatArrayOf(0f, .34f, .63f, .8f, 1f), Shader.TileMode.CLAMP)
    }
    override fun onDraw(canvas: Canvas) = canvas.drawRoundRect(area, radius, radius, rim)
}

internal class PlaybackDial(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val rect = RectF()
    private var progress: Shader? = null
    private var digits = "0"
    private var fill = 0f
    private val animator = ValueAnimator().apply {
        duration = 220
        addUpdateListener {
            fill = it.animatedValue as Float
            invalidate()
        }
    }

    var seconds = 0
        set(value) {
            val current = value.coerceIn(0, 20)
            if (field == current) return
            val forward = current > field
            field = current
            digits = current.toString()
            contentDescription = "$current из 20 секунд"
            animator.cancel()
            val target = current / 20f
            if (forward && current < 20 && isShown && ValueAnimator.areAnimatorsEnabled()) {
                animator.setFloatValues(fill, target)
                animator.start()
            } else {
                fill = target
                invalidate()
            }
        }

    init {
        isFocusable = false
        contentDescription = "0 из 20 секунд"
    }
    override fun onDetachedFromWindow() {
        animator.cancel()
        fill = seconds / 20f
        super.onDetachedFromWindow()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val x = w / 2f
        val y = h / 2f
        val radius = (min(w, h) * .5f - 4.5f*d).coerceAtLeast(1f)
        rect.set(x - radius, y - radius, x + radius, y + radius)
        ring.strokeWidth = min(5f*d, radius * .12f)
        progress = LinearGradient(rect.left, rect.bottom, rect.right, rect.top,
            PocketColors.blue, PocketColors.mint, Shader.TileMode.CLAMP)
    }
    override fun onDraw(canvas: Canvas) {
        val x = rect.centerX()
        val y = rect.centerY()
        val r = rect.width() / 2
        ring.shader = null
        ring.color = Color.rgb(53, 78, 101)
        canvas.drawOval(rect, ring)
        if (fill > 0f) {
            ring.shader = progress
            canvas.drawArc(rect, -90f, 360f * fill, false, ring)
        }
        number.textSize = r * .78f
        number.color = if (seconds == 20) PocketColors.mint else PocketColors.ink
        canvas.drawText(digits, x, y + r * .10f, number)
        number.textSize = r * .31f
        number.color = PocketColors.muted
        canvas.drawText("из 20 с", x, y + r * .55f, number)
    }
}
