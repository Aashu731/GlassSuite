package com.glasssuite.xposed.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import androidx.core.graphics.PathParser
import com.glasssuite.xposed.core.glass.BarTransform
import com.glasssuite.xposed.core.glass.CapsuleDrawable
import com.glasssuite.xposed.core.glass.DragLayer
import com.glasssuite.xposed.core.glass.Theme
import com.glasssuite.xposed.core.glass.pill.PillFollower
import com.glasssuite.xposed.core.glass.pill.PillHost
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.GlassParams
import com.glasssuite.xposed.core.settings.Settings
import com.glasssuite.xposed.core.settings.TargetApps
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class PreviewAppMode(val label: String) {
    INSTAGRAM("Instagram"),
    WHATSAPP("WhatsApp"),
    X("X"),
}

private const val PREVIEW_NAV_INSET_DP = 14f

/**
 * Interactive live glass preview powered by the module's real [CapsuleDrawable],
 * [BarTransform], [PillHost], [PillFollower], and [DragLayer].
 *
 * Supports switching live between:
 * - [PreviewAppMode.INSTAGRAM]: 5 equal-width icon tabs over an auto-scrolling vector social feed.
 * - [PreviewAppMode.WHATSAPP]: 5 labeled WhatsApp tabs (`Chats`, `Updates`, `Communities`, `Calls`, `You`)
 *   demonstrating adaptive per-tab pill widths and lifted `Ask Meta AI` / `New Chat` FABs over a
 *   scrolling WhatsApp chat list with native system emojis.
 */
@SuppressLint("ViewConstructor")
internal class PreviewBarView(context: Context) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).roundToInt()
    private fun dpF(v: Float) = v * density

    private val igBaseBottomDp = TargetApps.instagramBaseBottomOffsetDp(context)

    var light: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            setBackgroundColor(themeColor)
            refreshTabColors()
            content.invalidate()
            Settings.touch()
        }

    var mode: PreviewAppMode = PreviewAppMode.INSTAGRAM
        set(value) {
            if (field == value) return
            field = value
            rebuildBar()
            content.invalidate()
            Settings.touch()
        }

    var demoCompact: Boolean = false
        set(value) {
            field = value
            if (!value) transform.setCompact(false)
        }

    private val themeColor: Int
        get() = when (mode) {
            PreviewAppMode.INSTAGRAM -> if (light) Color.WHITE else 0xFF0C1014.toInt()
            PreviewAppMode.WHATSAPP -> if (light) Color.WHITE else 0xFF0B141A.toInt()
            PreviewAppMode.X -> if (light) Color.WHITE else Color.BLACK
        }

    private val iconColor: Int
        get() = if (light) 0xFF111B21.toInt() else 0xFFE9EDEF.toInt()

    private val content = SampleBackdropView(
        context = context,
        light = { light },
        mode = { mode },
        capsuleTopInPreview = { bar.top.toFloat() },
        onScrolled = ::onFeedScrolled,
    )

    private val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val tabs = ArrayList<View>(5)
    private val transform = BarTransform(bar, vertical = false, renderThread = GlassParams.RENDER_THREAD)
    private val capsule = CapsuleDrawable(bar, { listOf(content) }, { themeColor }, transform, ::capsuleShape)
    private val capsuleRect = RectF()

    private var pill: PillHost? = null
    private var follower: PillFollower? = null
    private var dragLayer: DragLayer? = null

    init {
        setBackgroundColor(themeColor)
        clipChildren = false
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(
            bar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(GlassParams.CAPSULE_HEIGHT_DP), Gravity.BOTTOM).apply {
                bottomMargin = computeBottomMarginPx()
            },
        )
        bar.background = capsule
        rebuildBar()
    }

    private fun computeBottomMarginPx(): Int {
        val base = if (mode == PreviewAppMode.INSTAGRAM) igBaseBottomDp * 0.4f else 6f
        return dp(PREVIEW_NAV_INSET_DP + (base + GlassParams.CAPSULE_MARGIN_BOTTOM_DP).coerceAtLeast(0f))
    }

    private fun rebuildBar() {
        pill?.detach()
        dragLayer?.let(::removeView)
        bar.removeAllViews()
        tabs.clear()

        when (mode) {
            PreviewAppMode.INSTAGRAM -> {
                IgGlyph.Kind.entries.forEachIndexed { i, kind ->
                    val tab = FrameLayout(context).apply {
                        isClickable = true
                        setOnClickListener { select(i) }
                        addView(
                            ImageView(context).apply { setImageDrawable(IgGlyph(kind, density) { iconColor }) },
                            LayoutParams(dp(24f), dp(24f), Gravity.CENTER),
                        )
                    }
                    bar.addView(tab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
                    tabs += tab
                }
            }
            PreviewAppMode.WHATSAPP -> {
                val waKinds = listOf(
                    WaGlyph.Kind.CHATS,
                    WaGlyph.Kind.UPDATES,
                    WaGlyph.Kind.COMMUNITIES,
                    WaGlyph.Kind.CALLS,
                    WaGlyph.Kind.YOU,
                )
                waKinds.forEachIndexed { i, glyphKind ->
                    val tab = FrameLayout(context).apply {
                        isClickable = true
                        setOnClickListener { select(i) }
                        addView(
                            ImageView(context).apply { setImageDrawable(WaGlyph(glyphKind, density) { iconColor }) },
                            LayoutParams(dp(23f), dp(23f), Gravity.CENTER),
                        )
                    }
                    bar.addView(tab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
                    tabs += tab
                }
            }
            PreviewAppMode.X -> {
                XGlyph.Kind.entries.forEachIndexed { i, glyphKind ->
                    val tab = FrameLayout(context).apply {
                        isClickable = true
                        setOnClickListener { select(i) }
                        addView(
                            ImageView(context).apply { setImageDrawable(XGlyph(glyphKind, density) { iconColor }) },
                            LayoutParams(dp(23f), dp(23f), Gravity.CENTER),
                        )
                    }
                    bar.addView(tab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
                    tabs += tab
                }
            }
        }

        select(0)

        val host = PillHost(
            bar = bar,
            tabs = tabs,
            vertical = false,
            initialIndex = 0,
            renderThread = GlassParams.RENDER_THREAD,
            capsule = ::capsuleShape,
            contentWidthMeasurer = null,
        )
        host.attach()
        pill = host
        follower = PillFollower(bar, host.motion, ::selectedIndex) { "preview_tab_$it" }

        dragLayer = DragLayer(
            context = context,
            bar = bar,
            tabs = tabs,
            motion = host.motion,
            press = transform,
            capsule = ::capsuleShape,
        ).also {
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    private fun refreshTabColors() {
        for (t in tabs) {
            if (t is FrameLayout && t.childCount > 0) {
                t.getChildAt(0).invalidate()
            }
        }
    }

    private fun previewCapsuleHeightPx(): Int = dp(GlassParams.CAPSULE_HEIGHT_DP)

    private fun previewMarginHPx(): Float = dpF(GlassParams.CAPSULE_MARGIN_H_DP)

    private fun previewSidePaddingPx(): Int =
        dp(GlassParams.CAPSULE_MARGIN_H_DP + GlassParams.CAPSULE_PADDING_H_DP)

    private fun capsuleShape(out: RectF): Boolean {
        val margin = previewMarginHPx()
        out.set(margin, 0f, bar.width - margin, bar.height.toFloat())
        return out.width() > 0f && out.height() > 0f
    }

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        safe("preview frame") { onPreDraw() }
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        transform.reset()
        pill?.motion?.stop()
        super.onDetachedFromWindow()
    }

    private fun onPreDraw() {
        val lp = bar.layoutParams as LayoutParams
        val h = previewCapsuleHeightPx()
        val bottom = computeBottomMarginPx()
        if (lp.height != h || lp.bottomMargin != bottom) {
            lp.height = h
            lp.bottomMargin = bottom
            bar.layoutParams = lp
        }
        val padH = previewSidePaddingPx()
        if (bar.paddingLeft != padH || bar.paddingRight != padH) bar.setPadding(padH, 0, padH, 0)
        if (capsuleShape(capsuleRect)) transform.setFrame(capsuleRect, 0f)
        pill?.let { p ->
            p.refresh()
            p.view.color = Theme.pillFill(themeColor, GlassParams.TINT_ALPHA, GlassParams.TINT_ALPHA_LIGHT)
        }
        follower?.update()
        capsule.updateBackdrop()
        capsule.invalidateSelf()
    }

    private var scrollAccum = 0f

    private fun onFeedScrolled(dy: Float) {
        if (!demoCompact) return
        if ((dy > 0) != (scrollAccum > 0)) scrollAccum = 0f
        scrollAccum += dy
        if (scrollAccum > dpF(GlassParams.COMPACT_TRIGGER_DP)) {
            transform.setCompact(true)
        } else if (scrollAccum < -dpF(GlassParams.EXPAND_TRIGGER_DP)) {
            transform.setCompact(false)
        }
    }

    private fun select(index: Int) {
        tabs.forEachIndexed { i, tab -> tab.isSelected = i == index }
    }

    private fun selectedIndex(): Int? = tabs.indexOfFirst { it.isSelected }.takeIf { it >= 0 }

    /**
     * Clean-room MIT Canvas backdrop drawing either a vivid Instagram vector feed
     * or a realistic WhatsApp chat list with lifted Meta AI + New Chat mini-FABs.
     */
    private class SampleBackdropView(
        context: Context,
        private val light: () -> Boolean,
        private val mode: () -> PreviewAppMode,
        private val capsuleTopInPreview: () -> Float,
        private val onScrolled: (Float) -> Unit,
    ) : View(context) {

        private val density = resources.displayMetrics.density
        private fun dp(v: Float) = v * density

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val rect = RectF()
        private val path = Path()

        private var scroll = 0f
        private var autoScroll = true
        private var lastFrame = SystemClock.uptimeMillis()
        private val scroller = OverScroller(context)
        private var tracker: VelocityTracker? = null
        private var lastY = 0f
        private var downY = 0f
        private var dragging = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop

        private val igGradients = listOf(
            intArrayOf(0xFF0F2027.toInt(), 0xFF2C5364.toInt(), 0xFF00B4DB.toInt()),
            intArrayOf(0xFF833AB4.toInt(), 0xFFFD1D1D.toInt(), 0xFFFCAF45.toInt()),
            intArrayOf(0xFF134E5E.toInt(), 0xFF71B280.toInt(), 0xFFA8E063.toInt()),
        )
        private val storyRing = intArrayOf(
            0xFFFEDA75.toInt(),
            0xFFFA7E1E.toInt(),
            0xFFD62976.toInt(),
            0xFF962FBF.toInt(),
        )

        private data class ChatSample(
            val name: String,
            val snippet: String,
            val time: String,
            val unread: Int,
            val avatarColor: Int,
        )

        private val waChats = listOf(
            ChatSample("Design Studio", "Liquid glass shaders look crisp ✨🔥", "14:42", 3, 0xFF00897B.toInt()),
            ChatSample("Aarav Sharma", "System emojis work natively now 🚀🇮🇳", "13:18", 1, 0xFF1E88E5.toInt()),
            ChatSample("Weekend Crew", "Meeting at 7pm near the waterfront 🌊🍕", "11:05", 0, 0xFF8E24AA.toInt()),
            ChatSample("Product Launch", "Adaptive pill fits Communities cleanly ✅", "Yesterday", 5, 0xFFF4511E.toInt()),
            ChatSample("Maya Lin", "Sent a voice note · 0:24 🎙️🎶", "Yesterday", 0, 0xFF43A047.toInt()),
        )

        private val heartHits = ArrayList<Pair<RectF, Int>>()
        private val liked = HashMap<Int, Long>()
        private val heartPath: Path = PathParser.createPathFromPathData(
            "M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09" +
                "C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z",
        )
        private val heartMatrix = android.graphics.Matrix()

        override fun onDraw(canvas: Canvas) {
            when (mode()) {
                PreviewAppMode.INSTAGRAM -> drawInstagramFeed(canvas)
                PreviewAppMode.WHATSAPP -> drawWhatsAppChats(canvas)
                PreviewAppMode.X -> drawXTimeline(canvas)
            }
            postInvalidateOnAnimation()
        }

        private fun advance() {
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastFrame).coerceAtMost(100) / 1000f
            lastFrame = now
            when {
                scroller.computeScrollOffset() -> {
                    val next = scroller.currY.toFloat()
                    scrollBy(next - scroll)
                }
                autoScroll -> scrollBy(dp(24f) * dt)
            }
        }

        private fun scrollBy(dy: Float) {
            if (dy == 0f) return
            scroll += dy
            onScrolled(dy)
        }

        private fun drawInstagramFeed(canvas: Canvas) {
            val posts = igGradients.size
            val header = dp(48f)
            val photo = width * 0.62f
            val actions = dp(40f)
            val postH = header + photo + actions + dp(8f)
            val cycle = postH * posts
            advance()
            val offset = ((scroll % cycle) + cycle) % cycle
            val fg = if (light()) Color.BLACK else Color.WHITE
            heartHits.clear()
            var y = -offset
            var i = 0
            while (y < height + postH) {
                drawIgPost(canvas, y, header, photo, i % posts, fg)
                y += postH
                i++
            }
        }

        private fun drawIgPost(canvas: Canvas, top: Float, header: Float, photo: Float, index: Int, fg: Int) {
            val w = width.toFloat()
            val cx = dp(28f)
            val cy = top + header / 2f
            paint.shader = SweepGradient(cx, cy, storyRing, null)
            canvas.drawCircle(cx, cy, dp(15f), paint)
            paint.shader = null
            paint.color = if (light()) Color.WHITE else 0xFF0C1014.toInt()
            canvas.drawCircle(cx, cy, dp(13f), paint)
            val c = igGradients[index]
            paint.shader = LinearGradient(cx - dp(11f), cy - dp(11f), cx + dp(11f), cy + dp(11f), c[0], c[2], Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, dp(11f), paint)
            paint.shader = null

            titlePaint.color = fg
            titlePaint.textSize = dp(13.5f)
            val handle = listOf("glasssuite.studio", "liquid.shaders", "android.motion")[index]
            canvas.drawText(handle, dp(52f), cy + dp(4.5f), titlePaint)

            val pTop = top + header
            rect.set(dp(10f), pTop, w - dp(10f), pTop + photo)
            paint.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, c, null, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(rect, dp(16f), dp(16f), paint)
            paint.shader = null

            // Decorative translucent orbs inside artwork so refraction lens bending is extra visible
            paint.color = 0x38FFFFFF
            canvas.drawCircle(rect.left + rect.width() * 0.72f, rect.top + rect.height() * 0.34f, dp(36f), paint)
            paint.color = 0x26FFFFFF
            canvas.drawCircle(rect.left + rect.width() * 0.28f, rect.top + rect.height() * 0.68f, dp(48f), paint)

            val ay = pTop + photo + dp(20f)
            val s = dp(20f)
            stroke.color = fg
            stroke.strokeWidth = dp(2f)
            likedHeart(canvas, index, dp(16f), ay - s / 2f, s)
            canvas.drawCircle(dp(52f) + s / 2f, ay, s * 0.42f, stroke)
        }

        private fun likedHeart(c: Canvas, post: Int, x: Float, y: Float, s: Float) {
            heartHits += RectF(x - dp(10f), y - dp(10f), x + s + dp(10f), y + s + dp(10f)) to post
            val since = liked[post]
            if (since == null) {
                drawHeartPath(c, x, y, s)
                return
            }
            val t = ((SystemClock.uptimeMillis() - since) / 350f).coerceIn(0f, 1f)
            val pop = 1f + 0.28f * sin(t * Math.PI.toFloat())
            c.save()
            c.scale(pop, pop, x + s / 2f, y + s / 2f)
            val orig = stroke.color
            stroke.color = 0xFFFF3040.toInt()
            stroke.style = Paint.Style.FILL_AND_STROKE
            drawHeartPath(c, x, y, s)
            stroke.style = Paint.Style.STROKE
            stroke.color = orig
            c.restore()
        }

        private fun drawHeartPath(c: Canvas, x: Float, y: Float, s: Float) {
            val k = s / 20f
            heartMatrix.setTranslate(-2f, -3f)
            heartMatrix.postScale(k, k)
            heartMatrix.postTranslate(x, y + s * 0.04f)
            path.rewind()
            heartPath.transform(heartMatrix, path)
            c.drawPath(path, stroke)
        }

        private fun drawWhatsAppChats(canvas: Canvas) {
            val rowH = dp(66f)
            val cycle = rowH * waChats.size
            advance()
            val offset = ((scroll % cycle) + cycle) % cycle
            val isLight = light()
            val fg = if (isLight) 0xFF111B21.toInt() else 0xFFE9EDEF.toInt()
            val sub = if (isLight) 0xFF667781.toInt() else 0xFF8696A0.toInt()
            val waGreen = 0xFF25D366.toInt()

            var y = -offset
            var idx = 0
            while (y < height + rowH) {
                val chat = waChats[idx % waChats.size]
                val cy = y + rowH / 2f
                val avatarX = dp(34f)
                paint.color = chat.avatarColor
                canvas.drawCircle(avatarX, cy, dp(21f), paint)

                titlePaint.color = Color.WHITE
                titlePaint.textSize = dp(15f)
                val initial = chat.name.first().toString()
                canvas.drawText(initial, avatarX - titlePaint.measureText(initial) / 2f, cy + dp(5.5f), titlePaint)

                titlePaint.color = fg
                titlePaint.textSize = dp(15f)
                canvas.drawText(chat.name, dp(68f), cy - dp(4f), titlePaint)

                subPaint.color = sub
                subPaint.textSize = dp(12.5f)
                canvas.drawText(chat.snippet, dp(68f), cy + dp(14f), subPaint)

                subPaint.color = if (chat.unread > 0) waGreen else sub
                subPaint.textSize = dp(11f)
                val tw = subPaint.measureText(chat.time)
                canvas.drawText(chat.time, width - dp(16f) - tw, cy - dp(6f), subPaint)

                if (chat.unread > 0) {
                    val bx = width - dp(25f)
                    val by = cy + dp(10f)
                    paint.color = waGreen
                    canvas.drawCircle(bx, by, dp(9.5f), paint)
                    titlePaint.color = 0xFF0B141A.toInt()
                    titlePaint.textSize = dp(10.5f)
                    val bt = chat.unread.toString()
                    canvas.drawText(bt, bx - titlePaint.measureText(bt) / 2f, by + dp(3.8f), titlePaint)
                }

                y += rowH
                idx++
            }

            // Draw lifted WhatsApp `extended_mini_fab` (Meta AI ring) + `fab` (New Chat) above capsuleTop!
            val capTop = capsuleTopInPreview().takeIf { it > 0f } ?: (height - dp(76f))
            val fabSize = dp(42f)
            val miniSize = dp(32f)
            val fabRight = width - dp(18f)
            val fabBottom = capTop - dp(10f)
            rect.set(fabRight - fabSize, fabBottom - fabSize, fabRight, fabBottom)
            paint.color = waGreen
            canvas.drawRoundRect(rect, dp(13f), dp(13f), paint)
            // Plus icon inside New Chat FAB
            stroke.color = 0xFF0B141A.toInt()
            stroke.strokeWidth = dp(2.2f)
            val fcx = rect.centerX()
            val fcy = rect.centerY()
            canvas.drawLine(fcx - dp(7f), fcy, fcx + dp(7f), fcy, stroke)
            canvas.drawLine(fcx, fcy - dp(7f), fcx, fcy + dp(7f), stroke)

            // Meta AI mini FAB lifted uniformly above primary FAB
            val miniBottom = rect.top - dp(8f)
            val mcx = fcx
            val mcy = miniBottom - miniSize / 2f
            paint.color = if (isLight) 0xFFF0F2F5.toInt() else 0xFF202C33.toInt()
            canvas.drawCircle(mcx, mcy, miniSize / 2f, paint)
            stroke.shader = SweepGradient(
                mcx,
                mcy,
                intArrayOf(0xFF00D2FF.toInt(), 0xFF7B2FF7.toInt(), 0xFFF107A3.toInt(), 0xFF00D2FF.toInt()),
                null,
            )
            stroke.strokeWidth = dp(2.3f)
            canvas.drawCircle(mcx, mcy, dp(8f), stroke)
            stroke.shader = null
        }

        private data class XPostSample(
            val author: String,
            val handle: String,
            val text: String,
            val accent: Int,
        )

        private val xPosts = listOf(
            XPostSample("GlassSuite", "@Aashu731 · 2m", "Liquid Glass dock is now live on X with Lights Out refraction & lifted Compose FAB.", 0xFF1D9BF0.toInt()),
            XPostSample("Android Motion", "@renderthread · 18m", "60/120Hz off-thread spring physics keep tab scrubbing fluid even while timelines load.", 0xFF7856FF.toInt()),
            XPostSample("Shader Lab", "@agsl_fx · 1h", "Real-time SDF lens refraction + subtle chromatic prism dispersion over dark timelines.", 0xFF00BA7C.toInt()),
            XPostSample("Material You", "@monet_ui · 3h", "Independent per-app Glass Studio tuning profiles for Instagram, WhatsApp & X.", 0xFFF91880.toInt()),
        )

        private fun drawXTimeline(canvas: Canvas) {
            val rowH = dp(86f)
            val cycle = rowH * xPosts.size
            advance()
            val offset = ((scroll % cycle) + cycle) % cycle
            val isLight = light()
            val fg = if (isLight) 0xFF0F1419.toInt() else 0xFFE7E9EA.toInt()
            val sub = if (isLight) 0xFF536471.toInt() else 0xFF71767B.toInt()
            val divider = if (isLight) 0xFFEFF3F4.toInt() else 0xFF2F3336.toInt()
            val xBlue = 0xFF1D9BF0.toInt()

            var y = -offset
            var idx = 0
            while (y < height + rowH) {
                val post = xPosts[idx % xPosts.size]
                val avatarX = dp(30f)
                val avatarY = y + dp(28f)
                paint.color = post.accent
                canvas.drawCircle(avatarX, avatarY, dp(17f), paint)

                titlePaint.color = Color.WHITE
                titlePaint.textSize = dp(13.5f)
                val initial = post.author.first().toString()
                canvas.drawText(initial, avatarX - titlePaint.measureText(initial) / 2f, avatarY + dp(4.8f), titlePaint)

                titlePaint.color = fg
                titlePaint.textSize = dp(13.5f)
                canvas.drawText(post.author, dp(58f), y + dp(23f), titlePaint)
                val nameW = titlePaint.measureText(post.author)

                subPaint.color = sub
                subPaint.textSize = dp(12f)
                canvas.drawText(post.handle, dp(64f) + nameW, y + dp(23f), subPaint)

                subPaint.color = fg
                subPaint.textSize = dp(12.2f)
                val line1 = post.text.take(44)
                val line2 = post.text.drop(44).trimStart()
                canvas.drawText(line1, dp(58f), y + dp(42f), subPaint)
                if (line2.isNotEmpty()) {
                    canvas.drawText(line2, dp(58f), y + dp(58f), subPaint)
                }

                // Subtle colorful media card strip on even posts so glass refraction shines
                if (idx % 2 == 0) {
                    rect.set(dp(58f), y + dp(64f), width - dp(24f), y + dp(78f))
                    paint.color = (post.accent and 0x00FFFFFF) or 0x55000000
                    canvas.drawRoundRect(rect, dp(7f), dp(7f), paint)
                }

                paint.color = divider
                canvas.drawRect(0f, y + rowH - dp(0.8f), width.toFloat(), y + rowH, paint)

                y += rowH
                idx++
            }

            // Lifted X `+` Compose circular FAB above capsuleTop
            val capTop = capsuleTopInPreview().takeIf { it > 0f } ?: (height - dp(76f))
            val fabRadius = dp(21f)
            val fcx = width - dp(38f)
            val fcy = capTop - dp(10f) - fabRadius
            paint.color = xBlue
            canvas.drawCircle(fcx, fcy, fabRadius, paint)
            stroke.color = Color.WHITE
            stroke.strokeWidth = dp(2.2f)
            canvas.drawLine(fcx - dp(7f), fcy, fcx + dp(7f), fcy, stroke)
            canvas.drawLine(fcx, fcy - dp(7f), fcx, fcy + dp(7f), stroke)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    autoScroll = false
                    scroller.forceFinished(true)
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain()
                    lastY = event.y
                    downY = event.y
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(event.y - downY) > slop) dragging = true
                    if (dragging) scrollBy(lastY - event.y)
                    lastY = event.y
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        tracker?.let { t ->
                            t.addMovement(event)
                            t.computeCurrentVelocity(1000)
                            scroller.fling(0, scroll.toInt(), 0, (-t.yVelocity).toInt(), 0, 0, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2)
                        }
                    } else if (mode() == PreviewAppMode.INSTAGRAM) {
                        heartHits.firstOrNull { it.first.contains(event.x, event.y) }?.second?.let { post ->
                            if (liked.remove(post) == null) {
                                liked[post] = SystemClock.uptimeMillis()
                                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            }
                        }
                    }
                    tracker?.recycle()
                    tracker = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    tracker?.recycle()
                    tracker = null
                }
            }
            tracker?.addMovement(event)
            return true
        }
    }

    /** Clean vector tab glyphs for WhatsApp's 5 tabs. */
    private class WaGlyph(
        private val kind: Kind,
        private val density: Float,
        private val color: () -> Int,
    ) : Drawable() {
        enum class Kind { CHATS, UPDATES, COMMUNITIES, CALLS, YOU }

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()

        override fun isStateful() = true
        override fun onStateChange(state: IntArray): Boolean = true.also { invalidateSelf() }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = b.width().toFloat()
            val selected = state.contains(android.R.attr.state_selected)
            val c = color()
            stroke.color = c
            stroke.strokeWidth = (if (selected) 2.2f else 1.8f) * density
            fill.color = c
            canvas.save()
            canvas.translate(b.left.toFloat(), b.top.toFloat())
            when (kind) {
                Kind.CHATS -> {
                    rect.set(s * 0.12f, s * 0.16f, s * 0.88f, s * 0.78f)
                    canvas.drawRoundRect(rect, s * 0.24f, s * 0.24f, if (selected) fill else stroke)
                }
                Kind.UPDATES -> {
                    canvas.drawCircle(s * 0.5f, s * 0.5f, s * 0.36f, stroke)
                    canvas.drawCircle(s * 0.5f, s * 0.5f, s * 0.16f, fill)
                }
                Kind.COMMUNITIES -> {
                    canvas.drawCircle(s * 0.35f, s * 0.38f, s * 0.15f, stroke)
                    canvas.drawCircle(s * 0.67f, s * 0.38f, s * 0.15f, stroke)
                    rect.set(s * 0.14f, s * 0.58f, s * 0.86f, s * 0.84f)
                    canvas.drawArc(rect, 180f, 180f, false, stroke)
                }
                Kind.CALLS -> {
                    rect.set(s * 0.18f, s * 0.18f, s * 0.82f, s * 0.82f)
                    canvas.drawArc(rect, 35f, 195f, false, stroke)
                }
                Kind.YOU -> {
                    canvas.drawCircle(s * 0.5f, s * 0.36f, s * 0.18f, if (selected) fill else stroke)
                    rect.set(s * 0.20f, s * 0.60f, s * 0.80f, s * 0.92f)
                    canvas.drawArc(rect, 180f, 180f, false, stroke)
                }
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Clean vector tab glyphs for X's 5 bottom tabs (Home, Search, Grok, Notifications, Messages). */
    private class XGlyph(
        private val kind: Kind,
        private val density: Float,
        private val color: () -> Int,
    ) : Drawable() {
        enum class Kind { HOME, SEARCH, GROK, NOTIFICATIONS, MESSAGES }

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val path = Path()
        private val rect = RectF()

        override fun isStateful() = true
        override fun onStateChange(state: IntArray): Boolean = true.also { invalidateSelf() }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = b.width().toFloat()
            val selected = state.contains(android.R.attr.state_selected)
            val c = color()
            stroke.color = c
            stroke.strokeWidth = (if (selected) 2.3f else 1.85f) * density
            fill.color = c
            canvas.save()
            canvas.translate(b.left.toFloat(), b.top.toFloat())
            when (kind) {
                Kind.HOME -> {
                    path.rewind()
                    path.moveTo(s * 0.5f, s * 0.12f)
                    path.lineTo(s * 0.90f, s * 0.44f)
                    path.lineTo(s * 0.82f, s * 0.44f)
                    path.lineTo(s * 0.82f, s * 0.88f)
                    path.lineTo(s * 0.18f, s * 0.88f)
                    path.lineTo(s * 0.18f, s * 0.44f)
                    path.lineTo(s * 0.10f, s * 0.44f)
                    path.close()
                    if (selected) canvas.drawPath(path, fill)
                    canvas.drawPath(path, stroke)
                }
                Kind.SEARCH -> {
                    canvas.drawCircle(s * 0.44f, s * 0.44f, s * 0.31f, stroke)
                    canvas.drawLine(s * 0.67f, s * 0.67f, s * 0.90f, s * 0.90f, stroke)
                }
                Kind.GROK -> {
                    canvas.drawCircle(s * 0.5f, s * 0.5f, s * 0.35f, stroke)
                    canvas.drawLine(s * 0.24f, s * 0.76f, s * 0.76f, s * 0.24f, stroke)
                }
                Kind.NOTIFICATIONS -> {
                    rect.set(s * 0.24f, s * 0.18f, s * 0.76f, s * 0.72f)
                    canvas.drawArc(rect, 180f, 180f, false, stroke)
                    canvas.drawLine(s * 0.24f, s * 0.45f, s * 0.20f, s * 0.72f, stroke)
                    canvas.drawLine(s * 0.76f, s * 0.45f, s * 0.80f, s * 0.72f, stroke)
                    canvas.drawLine(s * 0.16f, s * 0.72f, s * 0.84f, s * 0.72f, stroke)
                    canvas.drawCircle(s * 0.5f, s * 0.83f, s * 0.06f, fill)
                }
                Kind.MESSAGES -> {
                    rect.set(s * 0.14f, s * 0.22f, s * 0.86f, s * 0.78f)
                    canvas.drawRoundRect(rect, s * 0.10f, s * 0.10f, stroke)
                    canvas.drawLine(s * 0.16f, s * 0.26f, s * 0.50f, s * 0.54f, stroke)
                    canvas.drawLine(s * 0.84f, s * 0.26f, s * 0.50f, s * 0.54f, stroke)
                }
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Clean vector tab glyphs for Instagram's 5 tabs. */
    private class IgGlyph(
        private val kind: Kind,
        private val density: Float,
        private val color: () -> Int,
    ) : Drawable() {
        enum class Kind { HOME, REELS, SEND, SEARCH, PROFILE }

        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val path = Path()
        private val r = RectF()

        override fun isStateful() = true
        override fun onStateChange(state: IntArray): Boolean = true.also { invalidateSelf() }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = b.width().toFloat()
            val selected = state.contains(android.R.attr.state_selected)
            val c = color()
            val sw = 2.1f * density
            stroke.color = c
            stroke.strokeWidth = sw
            fill.color = c
            canvas.save()
            canvas.translate(b.left.toFloat(), b.top.toFloat())
            val layer = canvas.saveLayer(0f, 0f, s, s, null)
            fun p(x: Float, y: Float) = s * x to s * y
            when (kind) {
                Kind.HOME -> {
                    path.rewind()
                    val pts = listOf(
                        p(0.5f, 0.08f), p(0.92f, 0.42f), p(0.92f, 0.92f), p(0.64f, 0.92f),
                        p(0.64f, 0.66f), p(0.36f, 0.66f), p(0.36f, 0.92f), p(0.08f, 0.92f), p(0.08f, 0.42f),
                    )
                    path.moveTo(pts[0].first, pts[0].second)
                    pts.drop(1).forEach { path.lineTo(it.first, it.second) }
                    path.close()
                    if (selected) canvas.drawPath(path, fill)
                    canvas.drawPath(path, stroke)
                }
                Kind.REELS -> {
                    val inset = sw / 2 + s * 0.04f
                    r.set(inset, inset, s - inset, s - inset)
                    path.rewind()
                    path.moveTo(s * 0.41f, s * 0.33f)
                    path.lineTo(s * 0.70f, s * 0.5f)
                    path.lineTo(s * 0.41f, s * 0.67f)
                    path.close()
                    if (selected) {
                        canvas.drawRoundRect(r, s * 0.28f, s * 0.28f, fill)
                        canvas.drawPath(path, clear)
                    } else {
                        canvas.drawRoundRect(r, s * 0.28f, s * 0.28f, stroke)
                        canvas.drawPath(path, stroke)
                    }
                }
                Kind.SEND -> {
                    path.rewind()
                    path.moveTo(s * 0.47f, s * 0.65f)
                    path.lineTo(s * 0.67f, s * 0.90f)
                    path.lineTo(s * 0.92f, s * 0.10f)
                    path.lineTo(s * 0.08f, s * 0.34f)
                    path.lineTo(s * 0.41f, s * 0.58f)
                    path.lineTo(s * 0.59f, s * 0.41f)
                    canvas.drawPath(path, stroke)
                }
                Kind.SEARCH -> {
                    if (selected) stroke.strokeWidth = sw * 1.35f
                    canvas.drawCircle(s * 0.44f, s * 0.44f, s * 0.33f, stroke)
                    canvas.drawLine(s * 0.69f, s * 0.69f, s * 0.92f, s * 0.92f, stroke)
                }
                Kind.PROFILE -> {
                    val rad = if (selected) s * 0.36f else s * 0.44f
                    fill.shader = LinearGradient(0f, 0f, s, s, 0xFF8E8E93.toInt(), 0xFF3A3A3C.toInt(), Shader.TileMode.CLAMP)
                    canvas.drawCircle(s / 2f, s / 2f, rad, fill)
                    fill.shader = null
                    if (selected) canvas.drawCircle(s / 2f, s / 2f, s * 0.46f, stroke)
                }
            }
            canvas.restoreToCount(layer)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
