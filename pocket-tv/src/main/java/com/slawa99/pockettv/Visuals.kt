package com.slawa99.pockettv

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.core.graphics.ColorUtils
import kotlin.math.cos
import kotlin.math.sin

/** Colour contrast is designed for a TV at a distance, including inactive rail labels. */
internal object PocketColors {
    val background = Color.rgb(6, 11, 20)
    val rail = Color.rgb(10, 16, 28)
    val card = Color.rgb(19, 28, 43)
    val ink = Color.rgb(246, 250, 255)
    val muted = Color.rgb(185, 202, 220)
    val mint = Color.rgb(86, 245, 193)
    val blue = Color.rgb(103, 210, 255)
    val gold = Color.rgb(255, 215, 125)
    val violet = Color.rgb(193, 176, 255)
    val disabled = Color.rgb(135, 153, 175)
    val warning = Color.rgb(255, 192, 141)
}

internal class AmbientBackground : Drawable() {
    private val sky = Paint(Paint.DITHER_FLAG)
    private val reflection = Paint(Paint.DITHER_FLAG)
    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        val w = bounds.width().toFloat()
        sky.shader = RadialGradient(bounds.right - w * .13f, bounds.top.toFloat(), w * .76f,
            intArrayOf(Color.rgb(13, 51, 65), Color.rgb(10, 24, 42), PocketColors.background),
            floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP)
        reflection.shader = RadialGradient(bounds.left + w * .34f, bounds.bottom.toFloat(), w * .46f,
            Color.argb(58, 30, 65, 123), Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, sky)
        canvas.drawRect(bounds, reflection)
    }
    override fun setAlpha(alpha: Int) {
        sky.alpha = alpha
        reflection.alpha = alpha
        invalidateSelf()
    }
    override fun setColorFilter(filter: ColorFilter?) {
        sky.colorFilter = filter
        reflection.colorFilter = filter
        invalidateSelf()
    }
    @Deprecated("Deprecated in Android")
    override fun getOpacity() = if (sky.alpha == 255) PixelFormat.OPAQUE else PixelFormat.TRANSLUCENT
}

internal const val COVER_RADIUS_DP = 21f

/** Anchor the play mark to the right while keeping the left half readable on short displays. */
internal class HomeCover(context: Context) : Drawable() {
    private val bitmap = (context.getDrawable(R.drawable.pocket_glass) as BitmapDrawable).bitmap
    private val image = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val area = RectF()
    private val radius = COVER_RADIUS_DP * context.resources.displayMetrics.density
    private var fade: Shader? = null
    private var aura: Shader? = null

    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        area.set(bounds)
        val scale = minOf(area.height() / bitmap.height, area.width() * .66f / bitmap.width)
        val left = area.right - bitmap.width * scale
        val top = area.centerY() - bitmap.height * scale / 2
        image.setLocalMatrix(Matrix().apply {
            setScale(scale, scale)
            postTranslate(left, top)
        })
        fade = LinearGradient(area.left, area.top, left + bitmap.width * scale * .49f, area.top,
            intArrayOf(Color.rgb(13, 36, 52), Color.rgb(13, 25, 45),
                Color.argb(224, 10, 23, 43), Color.argb(0, 10, 23, 43)),
            floatArrayOf(0f, .46f, .72f, 1f), Shader.TileMode.CLAMP)
        aura = RadialGradient(area.left + area.width() * .08f, area.top, area.width() * .51f,
            Color.argb(64, 13, 143, 133), Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        paint.shader = image
        canvas.drawRoundRect(area, radius, radius, paint)
        paint.shader = fade
        canvas.drawRoundRect(area, radius, radius, paint)
        paint.shader = aura
        canvas.drawRoundRect(area, radius, radius, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * A white ring is the remote cursor. The mint tab marks the current page or running strategy.
 * ListView also sets state_selected while its cursor moves, so only navigation reads that bit.
 */
internal class PocketSurface(private val density: Float, private val hero: Boolean = false,
    private val navigation: Boolean = false, private val prominent: Boolean = false,
    private val tileAccent: Int? = null) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val detail = Paint(Paint.ANTI_ALIAS_FLAG)
    private val area = RectF()
    private val inner = RectF()
    private val radius = (if (hero || tileAccent != null) 16 else if (navigation) 13 else 11) * density
    private val stroke = 2.5f * density
    private var cursor = false
    private var active = false
    private var pressed = false
    private var enabled = true
    private var opacity = 255

    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        val available = state.contains(android.R.attr.state_enabled) || hero
        val down = available && state.contains(android.R.attr.state_pressed)
        val focused = available && (state.contains(android.R.attr.state_focused) || down)
        val current = state.contains(if (navigation) android.R.attr.state_selected else android.R.attr.state_activated)
        if (enabled == available && down == pressed && focused == cursor && current == active) return false
        enabled = available
        cursor = focused
        active = current
        pressed = down
        updatePaints()
        invalidateSelf()
        return true
    }
    override fun onBoundsChange(bounds: Rect) {
        area.set(bounds)
        area.inset(stroke / 2, stroke / 2)
        inner.set(area)
        inner.inset(stroke, stroke)
        updatePaints()
    }

    /** Shaders are only constructed when the bounds or the visible state changes. */
    private fun updatePaints() {
        if (area.isEmpty || (navigation && !active && !cursor)) return
        val accent = tileAccent ?: PocketColors.blue
        val first: Int
        val last: Int
        when {
            !enabled -> {
                first = Color.rgb(21, 31, 45)
                last = Color.rgb(16, 24, 37)
            }
            prominent -> {
                first = if (cursor) Color.rgb(161, 255, 224) else PocketColors.mint
                last = if (cursor) PocketColors.mint else Color.rgb(59, 219, 194)
            }
            active -> {
                first = if (cursor) Color.rgb(19, 82, 78) else Color.rgb(15, 69, 66)
                last = if (navigation) Color.rgb(11, 44, 49) else Color.rgb(13, 41, 52)
            }
            cursor -> {
                first = ColorUtils.blendARGB(PocketColors.card, accent, .24f)
                last = Color.rgb(24, 44, 65)
            }
            hero -> {
                first = Color.rgb(20, 49, 66)
                last = Color.rgb(14, 24, 43)
            }
            tileAccent != null -> {
                first = ColorUtils.blendARGB(PocketColors.card, accent, .105f)
                last = Color.rgb(16, 25, 43)
            }
            else -> {
                first = Color.rgb(23, 35, 51)
                last = PocketColors.card
            }
        }
        fill.shader = LinearGradient(area.left, area.top, area.right, area.bottom, first, last, Shader.TileMode.CLAMP)
        edge.strokeWidth = if (cursor) stroke else (.95f * density).coerceAtLeast(1f)
        edge.color = when {
            cursor -> Color.WHITE
            !enabled -> Color.argb(22, 163, 187, 220)
            prominent -> Color.argb(110, 229, 255, 249)
            active -> Color.argb(108, 91, 238, 197)
            hero -> Color.argb(65, 150, 214, 240)
            tileAccent != null -> ColorUtils.setAlphaComponent(accent, 49)
            else -> Color.argb(40, 156, 185, 223)
        }
        edge.alpha = Color.alpha(edge.color) * opacity / 255
        fill.alpha = if (enabled) opacity else opacity * 3 / 4
    }

    override fun draw(canvas: Canvas) {
        if (area.isEmpty || (navigation && !active && !cursor)) return
        canvas.drawRoundRect(area, radius, radius, fill)
        if (pressed) {
            detail.color = PocketColors.background
            detail.alpha = opacity / 6
            canvas.drawRoundRect(area, radius, radius, detail)
        }
        if (cursor && prominent && !inner.isEmpty) {
            // A dark keyline keeps a white focus ring legible against a light primary button.
            detail.style = Paint.Style.STROKE
            detail.strokeWidth = stroke
            detail.color = PocketColors.background
            detail.alpha = opacity
            canvas.drawRoundRect(inner, radius - stroke, radius - stroke, detail)
            detail.style = Paint.Style.FILL
        }
        canvas.drawRoundRect(area, radius, radius, edge)
        if (active && enabled && !prominent) {
            val x = area.left + 4f * density
            val h = minOf(13f * density, area.height() * .26f)
            detail.color = PocketColors.mint
            detail.alpha = opacity
            canvas.drawRoundRect(x, area.centerY() - h, x + 3f * density, area.centerY() + h,
                1.5f * density, 1.5f * density, detail)
        }
    }

    override fun setAlpha(alpha: Int) {
        if (opacity == alpha) return
        opacity = alpha
        updatePaints()
        invalidateSelf()
    }
    override fun setColorFilter(filter: ColorFilter?) {
        fill.colorFilter = filter
        edge.colorFilter = filter
        detail.colorFilter = filter
        invalidateSelf()
    }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal enum class PocketIcon { HOME, PROFILE, HELP, SETTINGS, YOUTUBE, SMARTTUBE, DOWNLOAD, REFRESH, POWER,
    CHEVRON, CHECK, CLOSE, LIST, SEARCH, LOG, INFO, COPY, SHARE, BACK, STOP, AUTO, TROPHY, PULSE, GLOBE, PLAY }

/** Geometry is shared and never rebuilt as a view gains focus or a row is recycled. */
private class PocketGlyph(kind: PocketIcon) {
    val stroke = Path()
    val solid = Path()
    private fun Path.line(vararg points: Float) {
        moveTo(points[0], points[1])
        var i = 2
        while (i < points.size) {
            lineTo(points[i], points[i + 1])
            i += 2
        }
    }

    init {
        with(stroke) {
            when (kind) {
                PocketIcon.HOME -> {
                    moveTo(3.5f, 10.1f)
                    lineTo(10.7f, 3.8f)
                    quadTo(12f, 2.7f, 13.3f, 3.8f)
                    lineTo(20.5f, 10.1f)
                    lineTo(20.5f, 19f)
                    quadTo(20.5f, 21f, 18.5f, 21f)
                    lineTo(14.5f, 21f)
                    lineTo(14.5f, 14f)
                    lineTo(9.5f, 14f)
                    lineTo(9.5f, 21f)
                    lineTo(5.5f, 21f)
                    quadTo(3.5f, 21f, 3.5f, 19f)
                    close()
                }
                PocketIcon.SETTINGS -> {
                    repeat(48) { i ->
                        val angle = (i - 2.5) * Math.PI / 24
                        val radius = if (i % 6 in 1..3) 10f else 8f
                        val x = 12 + radius * cos(angle).toFloat()
                        val y = 12 + radius * sin(angle).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                    addCircle(12f,12f,3.3f,Path.Direction.CW)
                }
                PocketIcon.TROPHY -> {
                    line(6f,3f,18f,3f,18f,8f)
                    cubicTo(18f,17.4f,6f,17.4f,6f,8f)
                    close()
                    line(6f,5f,2f,5f)
                    quadTo(2f,11.3f,7f,12f)
                    line(18f,5f,22f,5f)
                    quadTo(22f,11.3f,17f,12f)
                    line(12f,15f,12f,21f)
                    line(7.5f,21f,16.5f,21f)
                }
                PocketIcon.PULSE -> line(2f,12f,6f,12f,9f,4f,14f,20f,17f,12f,22f,12f)
                PocketIcon.GLOBE -> {
                    addCircle(12f,12f,9f,Path.Direction.CW)
                    addOval(8f,3f,16f,21f,Path.Direction.CW)
                    line(3f,12f,21f,12f)
                }
                PocketIcon.PLAY, PocketIcon.YOUTUBE, PocketIcon.SMARTTUBE -> {
                    when (kind) {
                        PocketIcon.PLAY -> addCircle(12f,12f,9.3f,Path.Direction.CW)
                        PocketIcon.YOUTUBE -> addRoundRect(1f,4f,23f,20f,4.4f,4.4f,Path.Direction.CW)
                        else -> {
                            addRoundRect(2f,4f,22f,19f,3f,3f,Path.Direction.CW)
                            line(9f,22f,15f,22f)
                        }
                    }
                    solid.line(9.9f,7.8f,16.5f,11.9f,9.9f,16f)
                    solid.close()
                }
                PocketIcon.PROFILE -> {
                    addCircle(12f,7.2f,4.2f,Path.Direction.CW)
                    moveTo(4f,20.8f)
                    cubicTo(4f,12.3f,20f,12.3f,20f,20.8f)
                    close()
                }
                PocketIcon.HELP -> {
                    addCircle(12f,12f,9f,Path.Direction.CW)
                    moveTo(9f,9f)
                    cubicTo(9f,5f,16f,5f,15f,10f)
                    cubicTo(14.7f,11.5f,12f,11.5f,12f,14f)
                    solid.addCircle(12f,17f,1.1f,Path.Direction.CW)
                }
                PocketIcon.INFO -> {
                    addCircle(12f,12f,9f,Path.Direction.CW)
                    line(12f,11f,12f,17f)
                    solid.addCircle(12f,7f,1.1f,Path.Direction.CW)
                }
                PocketIcon.DOWNLOAD -> {
                    line(12f,3f,12f,15f)
                    line(7f,10f,12f,15f,17f,10f)
                    line(3f,16f,3f,19f)
                    quadTo(3f,21f,5f,21f)
                    lineTo(19f,21f)
                    quadTo(21f,21f,21f,19f)
                    lineTo(21f,16f)
                }
                PocketIcon.POWER -> {
                    addArc(4f,4f,20f,20f,-45f,270f)
                    line(12f,2f,12f,12f)
                }
                PocketIcon.REFRESH -> {
                    addArc(4f,4f,20f,20f,32f,294f)
                    line(19f,3f,19f,8f,14f,8f)
                }
                PocketIcon.AUTO -> {
                    addArc(3.5f,3.5f,20.5f,20.5f,197f,140f)
                    addArc(3.5f,3.5f,20.5f,20.5f,17f,140f)
                    line(20f,3f,20f,9f,14f,9f)
                    line(4f,21f,4f,15f,10f,15f)
                }
                PocketIcon.CHEVRON -> line(9f,5f,16f,12f,9f,19f)
                PocketIcon.BACK -> {
                    line(10f,5f,3f,12f,10f,19f)
                    line(3f,12f,21f,12f)
                }
                PocketIcon.CHECK -> line(4f,12f,9f,17f,20f,6f)
                PocketIcon.CLOSE -> {
                    line(6f,6f,18f,18f)
                    line(6f,18f,18f,6f)
                }
                PocketIcon.STOP -> addRoundRect(5f,5f,19f,19f,2.4f,2.4f,Path.Direction.CW)
                PocketIcon.LIST -> repeat(3) { i ->
                    val y = 6f + i * 6f
                    solid.addCircle(3f,y,1.3f,Path.Direction.CW)
                    line(8f,y,21f,y)
                }
                PocketIcon.SEARCH -> {
                    addCircle(10f,10f,7f,Path.Direction.CW)
                    line(15f,15f,21.5f,21.5f)
                }
                PocketIcon.LOG -> {
                    addRoundRect(4f,2f,20f,22f,2.5f,2.5f,Path.Direction.CW)
                    line(8f,7f,16f,7f)
                    line(8f,12f,16f,12f)
                    line(8f,17f,13f,17f)
                }
                PocketIcon.COPY -> {
                    addRoundRect(8f,7f,21f,22f,2f,2f,Path.Direction.CW)
                    line(16f,3f,5f,3f)
                    quadTo(3f,3f,3f,5f)
                    lineTo(3f,17f)
                }
                PocketIcon.SHARE -> {
                    addCircle(18f,4f,2.5f,Path.Direction.CW)
                    addCircle(5f,12f,2.5f,Path.Direction.CW)
                    addCircle(18f,20f,2.5f,Path.Direction.CW)
                    line(7f,10.5f,15.5f,5.5f)
                    line(7f,13.5f,15.5f,18.5f)
                }
            }
        }
    }
}

internal class PocketIconDrawable(var kind: PocketIcon, var symbolColor: Int = PocketColors.ink) : Drawable() {
    private companion object {
        val shapes = PocketIcon.entries.map { PocketGlyph(it) }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.85f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var opacity = 255
    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val glyph = shapes[kind.ordinal]
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        val youtube = kind == PocketIcon.YOUTUBE
        paint.style = if (youtube) Paint.Style.FILL else Paint.Style.STROKE
        paint.color = if (youtube) Color.rgb(247, 25, 45) else symbolColor
        paint.alpha = opacity
        canvas.drawPath(glyph.stroke, paint)
        if (!glyph.solid.isEmpty) {
            paint.style = Paint.Style.FILL
            if (youtube) {
                paint.color = Color.WHITE
                paint.alpha = opacity
            }
            canvas.drawPath(glyph.solid, paint)
        }
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) {
        if (opacity == alpha) return
        opacity = alpha
        invalidateSelf()
    }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Keep the outline inside the row. Long rows move at most 3 dp per side. */
internal fun View.zoomForRemote(focused: Boolean, maxScale: Float) {
    val amount = minOf(maxScale, 6f * resources.displayMetrics.density / width.coerceAtLeast(1))
    val target = if (focused && isEnabled) 1f + amount else 1f
    if (!isLaidOut || !ValueAnimator.areAnimatorsEnabled()) {
        animate().cancel()
        scaleX = target
        scaleY = target
    } else {
        animate().scaleX(target).scaleY(target).setDuration(if (focused) 125L else 95L).start()
    }
}

internal class PocketButton(context: Context, icon: PocketIcon? = null,
    private val navigation: Boolean = false, private val prominent: Boolean = false,
    private val arrow: Boolean = false, private val tileAccent: Int? = null) : Button(context) {
    private val d = resources.displayMetrics.density
    private val symbol = PocketIconDrawable(icon ?: PocketIcon.INFO)
    private val chevron = PocketIconDrawable(PocketIcon.CHEVRON)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tile get() = tileAccent != null
    private val endInset = when { tile -> 12; arrow -> 36; else -> 16 }
    var iconKind: PocketIcon? = icon
        set(value) { if (field != value) { field = value; invalidate() } }
    var toggle: Boolean? = null
        set(value) {
            if (field == value) return
            field = value
            val end = if (value != null) 64 else endInset
            setPadding(paddingLeft, paddingTop, (end * d).toInt(), paddingBottom)
            invalidate()
        }
    init {
        isAllCaps = false
        includeFontPadding = false
        textSize = if (navigation) 15f else 16f
        letterSpacing = -.01f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = when {
            tile -> Gravity.BOTTOM or Gravity.START
            icon != null -> Gravity.CENTER_VERTICAL or Gravity.START
            else -> Gravity.CENTER
        }
        minimumHeight = (d * when { tile -> 96; navigation -> 45; else -> 49 }).toInt()
        minHeight = minimumHeight
        minWidth = 0
        minimumWidth = 0
        val start = when { tile -> 15; icon == null -> 12; navigation -> 44; else -> 48 }
        setPadding((d * start).toInt(), (d * if (tile) 53 else 9).toInt(), (d * endInset).toInt(),
            (d * if (tile) 14 else 9).toInt())
        val focusText = if (prominent) PocketColors.background else PocketColors.ink
        setTextColor(ColorStateList(arrayOf(
            intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_focused),
            intArrayOf(android.R.attr.state_pressed), intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(PocketColors.disabled, focusText, focusText,
                if (navigation) PocketColors.mint else focusText,
                if (navigation) PocketColors.muted else focusText)))
        background = PocketSurface(d, navigation = navigation, prominent = prominent, tileAccent = tileAccent)
        stateListAnimator = null
        elevation = 0f
        defaultFocusHighlightEnabled = false
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        toggle?.let {
            info.className = "android.widget.Switch"
            info.isCheckable = true
            info.isChecked = it
        }
    }
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        zoomForRemote(gainFocus, if (navigation) .021f else .017f)
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        iconKind?.let {
            val size = when { tile -> 26; prominent -> 23; navigation -> 21; else -> 20 }
            val left = (d * when { navigation -> 13; prominent -> 14; else -> 15 }).toInt()
            val top = if (tile) (15 * d).toInt() else ((height - size * d) / 2).toInt()
            symbol.kind = it
            symbol.symbolColor = when {
                !isEnabled -> PocketColors.disabled
                prominent -> currentTextColor
                navigation && isSelected -> PocketColors.mint
                navigation -> currentTextColor
                it == PocketIcon.SMARTTUBE -> PocketColors.blue
                else -> tileAccent ?: if (isFocused) PocketColors.mint else PocketColors.muted
            }
            symbol.alpha = if (isEnabled) 255 else 165
            symbol.setBounds(left, top, left + (size*d).toInt(), top + (size*d).toInt())
            symbol.draw(canvas)
        }
        if ((arrow || tile) && toggle == null) {
            chevron.symbolColor = if (isFocused || prominent) currentTextColor else PocketColors.muted
            chevron.alpha = if (isEnabled) 231 else 100
            val left = width - (30 * d).toInt()
            val top = if (tile) (19 * d).toInt() else height / 2 - (8 * d).toInt()
            chevron.setBounds(left, top, left + (16*d).toInt(), top + (16*d).toInt())
            chevron.draw(canvas)
        }
        toggle?.let { checked ->
            val x = width - 35*d
            val y = height / 2f
            paint.color = if (checked) PocketColors.mint else Color.rgb(77, 95, 119)
            paint.alpha = if (isEnabled) 255 else 140
            canvas.drawRoundRect(x-19*d, y-10.5f*d, x+19*d, y+10.5f*d, 11*d, 11*d, paint)
            paint.color = if (checked) PocketColors.background else PocketColors.ink
            paint.alpha = if (isEnabled) 255 else 160
            canvas.drawCircle(x + (if (checked) 8.5f else -8.5f)*d, y, 7.5f*d, paint)
        }
    }
}

internal class HeroEmblem(context: Context, initial: PocketIcon) : View(context) {
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1.15f
    }
    private val symbol = PocketIconDrawable(initial)
    var kind: PocketIcon = initial
        set(value) { if (field != value) { field = value; invalidate() } }
    var accent: Int = PocketColors.mint
        set(value) {
            if (field == value) return
            field = value
            updateGlass()
            invalidate()
        }
    init {
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = updateGlass()
    private fun updateGlass() {
        val size = minOf(width, height)
        if (size == 0) return
        val x = width / 2f
        val y = height / 2f
        glass.shader = RadialGradient(x, y, size * .5f,
            intArrayOf(ColorUtils.setAlphaComponent(accent, 47), ColorUtils.setAlphaComponent(accent, 26),
                Color.TRANSPARENT), floatArrayOf(0f, .66f, 1f), Shader.TileMode.CLAMP)
        rim.shader = LinearGradient(x - size * .3f, y - size * .3f, x + size * .3f, y + size * .3f,
            intArrayOf(ColorUtils.setAlphaComponent(accent, 210), ColorUtils.setAlphaComponent(accent, 30),
                ColorUtils.setAlphaComponent(accent, 115)), null, Shader.TileMode.CLAMP)
        val half = (size * .215f).toInt()
        symbol.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
    }
    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height)
        canvas.drawCircle(width / 2f, height / 2f, size * .5f, glass)
        canvas.drawCircle(width / 2f, height / 2f, size * .35f, rim)
        symbol.kind = kind
        symbol.symbolColor = accent
        symbol.draw(canvas)
    }
}
