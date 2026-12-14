package com.slawa99.pockettv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import kotlin.math.cos
import kotlin.math.sin

/** Native Android TV surfaces and icons, using the bundled artwork. */
internal object PocketColors {
    val background = Color.rgb(8, 13, 22)
    val rail = Color.rgb(10, 17, 28)
    val card = Color.rgb(20, 30, 44)
    val ink = Color.rgb(245, 247, 250)
    val muted = Color.rgb(177, 191, 212)
    val mint = Color.rgb(53, 242, 165)
    val blue = Color.rgb(72, 207, 255)
    val gold = Color.rgb(255, 209, 102)
    val violet = Color.rgb(188, 169, 255)
    val disabled = Color.rgb(121, 136, 158)
    val warning = Color.rgb(255, 199, 144)
}

internal class AmbientBackground : Drawable() {
    private val paint = Paint()
    private val edge = Paint()
    override fun onBoundsChange(bounds: Rect) {
        val w = bounds.width().coerceAtLeast(1).toFloat()
        paint.shader = RadialGradient(w*.84f, 0f, w*.72f,
            Color.rgb(14, 43, 58), PocketColors.background, Shader.TileMode.CLAMP)
        edge.shader = RadialGradient(w*.07f, bounds.bottom.toFloat(), w*.57f,
            Color.argb(46, 26, 83, 125), Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, paint)
        canvas.drawRect(bounds, edge)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.OPAQUE
}

/** Preserve the illustration's proportions at every TV density, including short viewports. */
internal class HomeCover(context: Context) : Drawable() {
    private val bitmap = (context.getDrawable(R.drawable.pocket_glass) as android.graphics.drawable.BitmapDrawable).bitmap
    private val image = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val area = RectF()
    private val density = context.resources.displayMetrics.density
    private val radius = 20 * density
    private val base = Color.rgb(12, 32, 45)
    private var fade: Shader? = null
    private var aura: Shader? = null
    override fun onBoundsChange(bounds: Rect) {
        if (bounds.isEmpty) return
        area.set(bounds)
        val scale = minOf(bounds.height() / bitmap.height.toFloat(), bounds.width() * .66f / bitmap.width)
        val left = bounds.right - bitmap.width * scale
        val top = bounds.exactCenterY() - bitmap.height * scale / 2
        image.setLocalMatrix(Matrix().apply {
            setScale(scale, scale)
            postTranslate(left, top)
        })
        fade = LinearGradient(left, 0f, left + bitmap.width * scale * .46f, 0f,
            base, Color.argb(0, 12, 32, 45), Shader.TileMode.CLAMP)
        aura = RadialGradient(area.left, area.top, area.width()*.57f,
            Color.argb(60, 12, 147, 130), Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    override fun draw(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.shader = image
        canvas.drawRoundRect(area, radius, radius, paint)
        paint.shader = fade
        canvas.drawRoundRect(area, radius, radius, paint)
        paint.shader = aura
        canvas.drawRoundRect(area, radius, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density * .8f
        paint.color = Color.argb(64, 164, 203, 255)
        canvas.drawRoundRect(area, radius, radius, paint)
        paint.color = Color.WHITE
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal class PocketSurface(private val density: Float, private val hero: Boolean = false,
    private val navigation: Boolean = false, private val prominent: Boolean = false,
    private val tileAccent: Int? = null) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val radius = (if (hero || tileAccent != null) 16 else 12) * density
    private var highlight = false
    private var selected = false
    private var enabled = true
    private var gradient: Shader? = null
    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        highlight = state.contains(android.R.attr.state_focused) || state.contains(android.R.attr.state_pressed)
        selected = state.contains(android.R.attr.state_selected) || state.contains(android.R.attr.state_activated)
        enabled = state.contains(android.R.attr.state_enabled)
        invalidateSelf()
        return true
    }
    override fun onBoundsChange(bounds: Rect) {
        val inset = density * 1.3f
        rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        val accent = tileAccent ?: PocketColors.blue
        val tinted = Color.rgb(16 + Color.red(accent) / 11, 23 + Color.green(accent) / 11, 38 + Color.blue(accent) / 11)
        gradient = LinearGradient(0f, 0f, bounds.width().coerceAtLeast(1).toFloat(), bounds.height().toFloat(),
            tinted, PocketColors.card, Shader.TileMode.CLAMP)
    }
    override fun draw(canvas: Canvas) {
        if (navigation && !selected && !highlight) return
        val focused = highlight && enabled
        paint.style = Paint.Style.FILL
        paint.color = when {
            focused && navigation -> PocketColors.mint
            focused && prominent -> PocketColors.ink
            prominent && enabled -> PocketColors.mint
            focused -> Color.rgb(27, 67, 83)
            selected -> Color.rgb(12, 58, 55)
            else -> PocketColors.card
        }
        if (!focused && !selected && (hero || tileAccent != null)) paint.shader = gradient
        paint.alpha = if (enabled || hero) 255 else 140
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (focused) 2.2f * density else .75f * density
        paint.color = when {
            focused && prominent -> PocketColors.mint
            focused -> PocketColors.ink
            selected -> Color.argb(102, 80, 233, 206)
            else -> Color.argb(42, 155, 181, 216)
        }
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (navigation && selected && !focused) {
            paint.style = Paint.Style.FILL
            paint.color = PocketColors.mint
            canvas.drawRoundRect(2*density,rect.height()*.28f,5*density,rect.height()*.78f,2*density,2*density,paint)
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal enum class PocketIcon { HOME, HELP, SETTINGS, YOUTUBE, SMARTTUBE, DOWNLOAD, REFRESH, POWER,
    CHEVRON, CHECK, CLOSE, LIST, SEARCH, LOG, INFO, COPY, SHARE, BACK, STOP, AUTO, TROPHY, PULSE, GLOBE, PLAY }

internal class PocketIconDrawable(var kind: PocketIcon, var symbolColor: Int = PocketColors.ink) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var opacity = 255
    private fun line(canvas: Canvas, vararg points: Float) {
        path.reset(); path.moveTo(points[0], points[1])
        var i = 2; while (i < points.size) { path.lineTo(points[i], points[i + 1]); i += 2 }
        canvas.drawPath(path, paint)
    }
    override fun draw(canvas: Canvas) {
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paint.color = symbolColor; paint.alpha = opacity; paint.shader = null
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.8f
        paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
        when (kind) {
            PocketIcon.HOME -> {
                line(canvas, 3f,10f,12f,3f,21f,10f)
                line(canvas, 5f,9f,5f,21f,10f,21f,10f,14f,14f,14f,14f,21f,19f,21f,19f,9f)
            }
            PocketIcon.SETTINGS -> {
                path.reset()
                for (i in 0..63) {
                    val angle = i * Math.PI / 32; val radius = if (i % 8 in 2..5) 10f else 8f
                    val x = 12 + radius * cos(angle).toFloat(); val y = 12 + radius * sin(angle).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close(); canvas.drawPath(path, paint); canvas.drawCircle(12f,12f,3.5f,paint)
            }
            PocketIcon.TROPHY -> {
                line(canvas,6f,3f,18f,3f,18f,8f,17f,12f,15f,14f,12f,15f,9f,14f,7f,12f,6f,8f,6f,3f)
                line(canvas,6f,5f,2f,5f,2f,8f,4f,11f,7f,12f)
                line(canvas,18f,5f,22f,5f,22f,8f,20f,11f,17f,12f)
                line(canvas,12f,15f,12f,20f); line(canvas,7f,21f,17f,21f)
            }
            PocketIcon.PULSE -> line(canvas,2f,12f,6f,12f,9f,4f,14f,20f,17f,12f,22f,12f)
            PocketIcon.GLOBE -> {
                canvas.drawCircle(12f,12f,9f,paint);canvas.drawOval(8f,3f,16f,21f,paint)
                line(canvas,3f,12f,21f,12f)
            }
            PocketIcon.PLAY -> {
                canvas.drawCircle(12f,12f,9f,paint)
                paint.style=Paint.Style.FILL
                line(canvas,10f,7.8f,16.3f,12f,10f,16.2f,10f,7.8f)
            }
            PocketIcon.HELP -> {
                canvas.drawCircle(12f,12f,9f,paint)
                path.reset(); path.moveTo(9f,9f); path.cubicTo(9f,5f,16f,5f,15f,10f)
                path.cubicTo(14.7f,11.5f,12f,11.5f,12f,14f); canvas.drawPath(path,paint)
                canvas.drawPoint(12f,17f,paint)
            }
            PocketIcon.INFO -> { canvas.drawCircle(12f,12f,9f,paint); line(canvas,12f,11f,12f,17f); canvas.drawPoint(12f,7f,paint) }
            PocketIcon.YOUTUBE, PocketIcon.SMARTTUBE -> {
                if (kind == PocketIcon.YOUTUBE) {
                    paint.style = Paint.Style.FILL; paint.color = Color.rgb(255, 47, 51); paint.alpha = opacity
                    canvas.drawRoundRect(1f,4f,23f,20f,4f,4f,paint); paint.color = Color.WHITE
                } else canvas.drawRoundRect(2f,4f,22f,19f,2f,2f,paint)
                paint.style = Paint.Style.FILL; path.reset(); path.moveTo(10f,8f); path.lineTo(16f,12f); path.lineTo(10f,16f); path.close(); canvas.drawPath(path,paint)
                if (kind == PocketIcon.SMARTTUBE) { paint.style = Paint.Style.STROKE; line(canvas,9f,22f,15f,22f) }
            }
            PocketIcon.DOWNLOAD -> { line(canvas,12f,3f,12f,15f); line(canvas,7f,10f,12f,15f,17f,10f); line(canvas,3f,16f,3f,21f,21f,21f,21f,16f) }
            PocketIcon.POWER -> { canvas.drawArc(4f,4f,20f,20f,-45f,270f,false,paint); line(canvas,12f,2f,12f,12f) }
            PocketIcon.REFRESH, PocketIcon.AUTO -> { canvas.drawArc(4f,4f,20f,20f,35f,290f,false,paint); line(canvas,16f,3f,20f,7f,15f,8f) }
            PocketIcon.CHEVRON -> line(canvas,9f,5f,16f,12f,9f,19f)
            PocketIcon.BACK -> { line(canvas,10f,5f,3f,12f,10f,19f); line(canvas,3f,12f,21f,12f) }
            PocketIcon.CHECK -> line(canvas,4f,12f,9f,17f,20f,6f)
            PocketIcon.CLOSE -> { line(canvas,6f,6f,18f,18f); line(canvas,6f,18f,18f,6f) }
            PocketIcon.STOP -> canvas.drawRoundRect(5f,5f,19f,19f,2f,2f,paint)
            PocketIcon.LIST -> { for (y in listOf(6f,12f,18f)) { canvas.drawPoint(3f,y,paint); line(canvas,8f,y,21f,y) } }
            PocketIcon.SEARCH -> { canvas.drawCircle(10f,10f,7f,paint); line(canvas,15f,15f,22f,22f) }
            PocketIcon.LOG -> { canvas.drawRoundRect(4f,2f,20f,22f,2f,2f,paint); for (y in listOf(7f,12f,17f)) line(canvas,8f,y,16f,y) }
            PocketIcon.COPY -> { canvas.drawRoundRect(8f,7f,21f,22f,2f,2f,paint); line(canvas,16f,3f,3f,3f,3f,17f) }
            PocketIcon.SHARE -> { canvas.drawCircle(18f,4f,2.5f,paint); canvas.drawCircle(5f,12f,2.5f,paint); canvas.drawCircle(18f,20f,2.5f,paint); line(canvas,7f,10.5f,15.5f,5.5f); line(canvas,7f,13.5f,15.5f,18.5f) }
        }
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal class PocketButton(context: Context, icon: PocketIcon? = null,
    private val navigation: Boolean = false, private val prominent: Boolean = false,
    private val arrow: Boolean = false, private val tileAccent: Int? = null) : Button(context) {
    private val d = resources.displayMetrics.density
    private val symbol = PocketIconDrawable(icon ?: PocketIcon.INFO)
    private val chevron = PocketIconDrawable(PocketIcon.CHEVRON)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tile get() = tileAccent != null
    var iconKind: PocketIcon? = icon
        set(value) { if (field != value) { field = value; invalidate() } }
    var toggle: Boolean? = null
        set(value) {
            if (field == value) return
            field = value
            setPadding(paddingLeft, paddingTop, (64 * d).toInt(), paddingBottom)
            invalidate()
        }
    init {
        isAllCaps = false
        includeFontPadding = false
        textSize = if (navigation) 15f else 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = when {
            tile -> Gravity.BOTTOM or Gravity.START
            icon != null -> Gravity.CENTER_VERTICAL or Gravity.START
            else -> Gravity.CENTER
        }
        minimumHeight = (d * when { tile -> 96; navigation -> 45; else -> 49 }).toInt()
        minHeight = minimumHeight
        minWidth = 0
        val start = when { tile -> 15; icon == null -> 12; navigation -> 44; else -> 48 }
        val end = when { tile -> 12; arrow -> 36; else -> 16 }
        setPadding((d * start).toInt(), (d * if (tile) 53 else 9).toInt(), (d * end).toInt(),
            (d * if (tile) 14 else 9).toInt())
        setTextColor(ColorStateList(arrayOf(
            intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_focused),
            intArrayOf(android.R.attr.state_pressed), intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(PocketColors.disabled,
                if (navigation || prominent) PocketColors.background else PocketColors.ink,
                if (navigation || prominent) PocketColors.background else PocketColors.ink,
                if (navigation) PocketColors.mint else PocketColors.ink,
                if (prominent) PocketColors.background else if (navigation) PocketColors.muted else PocketColors.ink)))
        background = PocketSurface(d, navigation = navigation, prominent = prominent, tileAccent = tileAccent)
        stateListAnimator = null
        elevation = 0f
        defaultFocusHighlightEnabled = false
        isFocusable = true
        isFocusableInTouchMode = true
    }
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        val factor = if (gainFocus) (if (navigation) 1.025f else 1.018f) else 1f
        animate().scaleX(factor).scaleY(factor).setDuration(145).start()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val tint = when {
            !isEnabled -> PocketColors.disabled
            navigation || prominent -> currentTextColor
            iconKind == PocketIcon.SMARTTUBE -> PocketColors.blue
            else -> tileAccent ?: if (isFocused) PocketColors.mint else PocketColors.muted
        }
        iconKind?.let {
            val size = when { tile -> 26; prominent -> 23; else -> 20 }
            val left = (d * if (navigation) 13 else 15).toInt()
            val top = if (tile) (15 * d).toInt() else ((height - size * d) / 2).toInt()
            symbol.kind = it
            symbol.symbolColor = tint
            symbol.alpha = if (isEnabled) 255 else 145
            symbol.setBounds(left, top, left + (size*d).toInt(), top + (size*d).toInt())
            symbol.draw(canvas)
        }
        if (arrow || tile) {
            chevron.symbolColor = if (isFocused) PocketColors.ink else PocketColors.muted
            chevron.alpha = if (isEnabled) 210 else 100
            val left = width - (30 * d).toInt()
            val top = if (tile) (19 * d).toInt() else height / 2 - (8 * d).toInt()
            chevron.setBounds(left, top, left + (16*d).toInt(), top + (16*d).toInt())
            chevron.draw(canvas)
        }
        toggle?.let { checked ->
            val x = width - 34*d
            val y = height / 2f
            paint.color = if (checked) PocketColors.mint else Color.rgb(81, 97, 122)
            canvas.drawRoundRect(x-18*d, y-10*d, x+18*d, y+10*d, 10*d, 10*d, paint)
            paint.color = if (checked) PocketColors.background else PocketColors.ink
            canvas.drawCircle(x + (if (checked) 8 else -8)*d, y, 7*d, paint)
        }
    }
}

internal class HeroEmblem(context: Context, initial: PocketIcon) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val symbol = PocketIconDrawable(initial)
    var kind: PocketIcon = initial
        set(value) { if (field != value) { field = value; invalidate() } }
    var accent: Int = PocketColors.mint
        set(value) { if (field != value) { field = value; invalidate() } }
    init { isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height)
        val x = width/2f
        val y = height/2f
        paint.color = accent
        paint.alpha = 24
        canvas.drawCircle(x, y, size*.46f, paint)
        paint.alpha = 32
        canvas.drawCircle(x, y, size*.36f, paint)
        symbol.kind = kind
        symbol.symbolColor = accent
        val half = (size*.22f).toInt()
        symbol.setBounds(x.toInt()-half, y.toInt()-half, x.toInt()+half, y.toInt()+half)
        symbol.draw(canvas)
    }
}
