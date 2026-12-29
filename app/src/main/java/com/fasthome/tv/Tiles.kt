package com.fasthome.tv

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/** Set to false on a slow TV: removes tilt, shine and shadows. Everything else stays. */
const val FANCY = true
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

data class AppEntry(
    val key: String,
    val label: String,
    val pkg: String,
    val intent: Intent,
    val info: ResolveInfo,
    val banner: Boolean
)

class Art(val bitmap: Bitmap, val accent: Int)

/**
 * Loads banners/icons off the UI thread, pre-renders each tile into ONE small bitmap
 * (so a tile is a single ImageView at runtime) and keeps them in a size-capped cache.
 */
object ArtLoader {
    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r).apply { priority = Thread.NORM_PRIORITY - 2 }
    }
    private val cache = object : LruCache<String, Art>(
        minOf(Runtime.getRuntime().maxMemory() / 8, 32L * 1024 * 1024).toInt()
    ) {
        override fun sizeOf(key: String, value: Art): Int = value.bitmap.byteCount
    }
    private val fallback = 0xFF4A5F8C.toInt()

    fun peek(key: String): Art? = cache.get(key)

    fun load(pm: PackageManager, e: AppEntry, w: Int, h: Int, done: (Art) -> Unit) {
        pool.execute {
            try {
                val art = build(pm, e, w, h)
                cache.put(e.key + "@" + w, art)
                ui.post { done(art) }
            } catch (t: Throwable) {
                // keep the placeholder tile
            }
        }
    }

    private fun build(pm: PackageManager, e: AppEntry, w: Int, h: Int): Art {
        if (e.banner) {
            val b = e.info.activityInfo.loadBanner(pm)
            if (b != null) {
                val bmp = draw(b, w, h, true)
                return Art(bmp, accentOf(bmp))
            }
        }
        // No TV banner: put the icon on a tinted tile.
        val size = (h * 0.56f).toInt()
        val icon = draw(e.info.loadIcon(pm), size, size, false)
        val accent = accentOf(icon)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            shade(accent, 0.65f), shade(accent, 0.3f), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        c.drawBitmap(icon, (w - size) / 2f, (h - size) / 2f, null)
        icon.recycle()
        return Art(bmp, accent)
    }

    private fun draw(d: Drawable, w: Int, h: Int, crop: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val iw = d.intrinsicWidth
        val ih = d.intrinsicHeight
        if (crop && iw > 0 && ih > 0) {
            val s = maxOf(w / iw.toFloat(), h / ih.toFloat())
            val dw = (iw * s).toInt()
            val dh = (ih * s).toInt()
            val l = (w - dw) / 2
            val t = (h - dh) / 2
            d.setBounds(l, t, l + dw, t + dh)
        } else {
            d.setBounds(0, 0, w, h)
        }
        d.draw(c)
        return bmp
    }

    private fun shade(color: Int, f: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] = hsv[2] * f
        return Color.HSVToColor(hsv)
    }

    /** Dominant vivid colour of a bitmap (cheap: 16x9 sample, saturated pixels weigh more). */
    private fun accentOf(src: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(src, 16, 9, true)
        val hsv = FloatArray(3)
        var r = 0f
        var g = 0f
        var b = 0f
        var sum = 0f
        for (y in 0 until 9) {
            for (x in 0 until 16) {
                val p = s.getPixel(x, y)
                if (Color.alpha(p) < 100) continue
                Color.colorToHSV(p, hsv)
                val wt = hsv[1] * hsv[2] + 0.02f
                r += Color.red(p) * wt
                g += Color.green(p) * wt
                b += Color.blue(p) * wt
                sum += wt
            }
        }
        if (s !== src) s.recycle()
        if (sum <= 0f) return fallback
        Color.colorToHSV(Color.rgb((r / sum).toInt(), (g / sum).toInt(), (b / sum).toInt()), hsv)
        if (hsv[1] < 0.15f) return fallback
        hsv[1] = hsv[1].coerceIn(0.5f, 0.95f)
        hsv[2] = hsv[2].coerceIn(0.6f, 0.95f)
        return Color.HSVToColor(hsv)
    }
}

interface TileHost {
    fun onFocused(t: TileView)
    fun onOpen(t: TileView)
    fun onMenu(t: TileView)
}

class TileHolder(val tile: TileView) : RecyclerView.ViewHolder(tile)

class TileAdapter(
    private val u: Float,
    private val tw: Int,
    private val th: Int,
    private val zone: Int,
    private val gap: Int,
    private val rowIndex: Int,
    private val host: TileHost
) : RecyclerView.Adapter<TileHolder>() {

    var items: List<AppEntry> = emptyList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TileHolder {
        val t = TileView(parent.context, u, tw, th, zone)
        val lp = RecyclerView.LayoutParams(tw, th + zone)
        lp.rightMargin = gap
        t.layoutParams = lp
        t.onFocused = { host.onFocused(it) }
        t.setOnClickListener { host.onOpen(t) }
        t.setOnLongClickListener {
            host.onMenu(t)
            true
        }
        return TileHolder(t)
    }

    override fun onBindViewHolder(holder: TileHolder, position: Int) {
        holder.tile.bind(items[position], rowIndex)
    }

    override fun getItemCount(): Int = items.size
}

/**
 * One app tile: a rounded card (banner or icon) + name label that appears underneath on focus.
 * Focus effect: pop-up scale, soft tinted shadow, small tilt toward the direction of travel
 * and a diagonal shine sweeping across the card.
 */
class TileView(
    ctx: Context,
    private val u: Float,
    private val tw: Int,
    private val th: Int,
    zone: Int
) : FrameLayout(ctx) {

    var entry: AppEntry? = null
    var art: Art? = null
    var row = 0
    var onFocused: ((TileView) -> Unit)? = null

    val card = FrameLayout(ctx)
    private val image = ImageView(ctx)
    private val sheen = View(ctx)
    private val label = TextView(ctx)
    private var key = ""

    init {
        clipChildren = false
        clipToPadding = false
        isFocusable = true
        isClickable = true
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        defaultFocusHighlightEnabled = false

        val radius = 16f * u
        card.setBackgroundColor(0xFF1B1B22.toInt())
        card.clipToOutline = true
        card.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        card.cameraDistance = tw * 12f
        image.scaleType = ImageView.ScaleType.FIT_XY
        card.addView(image, FrameLayout.LayoutParams(tw, th))
        if (FANCY) {
            sheen.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0x00FFFFFF, 0x45FFFFFF, 0x00FFFFFF)
            )
            sheen.alpha = 0f
            card.addView(sheen, FrameLayout.LayoutParams(tw, th))
        }
        addView(card, FrameLayout.LayoutParams(tw, th))

        label.setTextColor(Color.WHITE)
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, 27f * u)
        label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        label.gravity = Gravity.CENTER_HORIZONTAL
        label.maxLines = 1
        label.ellipsize = TextUtils.TruncateAt.END
        label.alpha = 0f
        val gapTop = (16f * u).toInt()
        val lp = FrameLayout.LayoutParams(tw, zone - gapTop)
        lp.topMargin = th + gapTop
        addView(label, lp)
    }

    fun bind(e: AppEntry, rowIndex: Int) {
        entry = e
        row = rowIndex
        label.text = e.label
        val k = e.key + "@" + tw
        key = k
        snapVisuals()
        val cached = ArtLoader.peek(k)
        if (cached != null) {
            showArt(cached)
        } else {
            art = null
            image.setImageDrawable(null)
            ArtLoader.load(context.packageManager, e, tw, th) { a ->
                if (key == k) showArt(a)
            }
        }
        if (isFocused) animateFocus(true, View.FOCUS_FORWARD)
    }

    private fun showArt(a: Art) {
        art = a
        image.setImageBitmap(a.bitmap)
        if (FANCY && Build.VERSION.SDK_INT >= 28) card.outlineSpotShadowColor = a.accent
        if (isFocused) onFocused?.invoke(this)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        animateFocus(gainFocus, direction)
        if (gainFocus) onFocused?.invoke(this)
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        if (isFocused) {
            val s = if (pressed) 1.04f else 1.1f
            card.animate().scaleX(s).scaleY(s).setDuration(110L).start()
        }
    }

    private fun animateFocus(on: Boolean, dir: Int) {
        val s = if (on) 1.1f else 1f
        val ip: TimeInterpolator = if (on) OvershootInterpolator(1.2f) else DecelerateInterpolator()
        card.animate().cancel()
        if (on && FANCY) {
            card.rotationY = when (dir) {
                View.FOCUS_RIGHT -> -6f
                View.FOCUS_LEFT -> 6f
                else -> 0f
            }
        }
        card.animate()
            .scaleX(s)
            .scaleY(s)
            .rotationY(0f)
            .translationZ(if (on && FANCY) 24f * u else 0f)
            .setDuration(if (on) 320L else 200L)
            .setInterpolator(ip)
            .withLayer()
            .start()

        label.animate().cancel()
        label.animate()
            .alpha(if (on) 1f else 0f)
            .translationY(if (on) th * 0.06f else 0f)
            .setDuration(220L)
            .start()

        if (on && FANCY) {
            sheen.animate().cancel()
            sheen.translationX = -tw.toFloat()
            sheen.alpha = 1f
            sheen.animate()
                .translationX(tw.toFloat())
                .setDuration(800L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { sheen.alpha = 0f }
                .start()
        }
    }

    private fun snapVisuals() {
        card.animate().cancel()
        label.animate().cancel()
        sheen.animate().cancel()
        card.scaleX = 1f
        card.scaleY = 1f
        card.rotationY = 0f
        card.translationZ = 0f
        label.alpha = 0f
        label.translationY = 0f
        sheen.alpha = 0f
    }
}

/** A horizontal row. Alpha is applied per child (cheaper than an offscreen layer). */
class RowView(ctx: Context) : RecyclerView(ctx) {
    override fun hasOverlappingRendering(): Boolean = false
}

/** Keeps the focused tile centred while scrolling, with a smooth deceleration. */
class CenterLayoutManager(ctx: Context) : LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false) {

    private fun center(parent: RecyclerView, child: View, immediate: Boolean): Boolean {
        val mid = (paddingLeft + width - paddingRight) / 2
        val dx = (getDecoratedLeft(child) + getDecoratedRight(child)) / 2 - mid
        if (dx != 0) {
            if (immediate) parent.scrollBy(dx, 0)
            else parent.smoothScrollBy(dx, 0, DecelerateInterpolator(1.5f), 300)
        }
        return true
    }

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView, child: View, rect: Rect, immediate: Boolean
    ): Boolean = center(parent, child, immediate)

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean
    ): Boolean = center(parent, child, immediate)
}

/**
 * Full-screen ambient background: dark base + a soft glow tinted with the focused app's colour
 * + a fade to black at the bottom. No blur, no bitmaps: one cheap draw per frame.
 */
class GlowView(ctx: Context) : View(ctx) {
    private val glow = Paint()
    private val scrim = Paint()
    private var color = 0xFF2B3A67.toInt()
    private var anim: ValueAnimator? = null

    init {
        glow.isDither = true
        scrim.isDither = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        glow.shader = RadialGradient(
            w * 0.70f, h * 0.10f, w * 0.80f,
            intArrayOf(0xD0FFFFFF.toInt(), 0x00FFFFFF),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        scrim.shader = LinearGradient(
            0f, h * 0.12f, 0f, h * 0.66f,
            0x00060609, 0xF0060609.toInt(), Shader.TileMode.CLAMP
        )
    }

    fun tint(to: Int) {
        if (to == color) return
        anim?.cancel()
        val a = ValueAnimator.ofArgb(color, to)
        a.duration = 550L
        a.addUpdateListener {
            color = it.animatedValue as Int
            invalidate()
        }
        a.start()
        anim = a
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFF08080C.toInt())
        glow.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), glow)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)
    }
}

/** Gear glyph drawn in code (no icon resources). */
class GearView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var tint: Int = Color.WHITE
        set(v) {
            field = v
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        p.color = tint
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f
        p.style = Paint.Style.FILL
        for (i in 0 until 8) {
            c.save()
            c.rotate(i * 45f, cx, cy)
            c.drawRoundRect(cx - r * 0.12f, cy - r, cx + r * 0.12f, cy - r * 0.55f, r * 0.06f, r * 0.06f, p)
            c.restore()
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = r * 0.36f
        c.drawCircle(cx, cy, r * 0.56f, p)
    }
}

/** Round settings button for the top-right corner. */
class GearButton(ctx: Context, u: Float) : FrameLayout(ctx) {
    private val disc = GradientDrawable()
    private val gear = GearView(ctx)

    init {
        disc.shape = GradientDrawable.OVAL
        disc.setColor(0x33FFFFFF)
        background = disc
        isFocusable = true
        isClickable = true
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        defaultFocusHighlightEnabled = false
        val g = (38f * u).toInt()
        addView(gear, FrameLayout.LayoutParams(g, g, Gravity.CENTER))
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        disc.setColor(if (gainFocus) 0xF2FFFFFF.toInt() else 0x33FFFFFF)
        gear.tint = if (gainFocus) 0xFF15151A.toInt() else Color.WHITE
        val s = if (gainFocus) 1.18f else 1f
        animate().scaleX(s).scaleY(s).setDuration(200L).start()
    }
}
