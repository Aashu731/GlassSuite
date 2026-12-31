package com.glasssuite.xposed.hooks.whatsapp

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.HookSupport
import com.glasssuite.xposed.core.safe
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min

/**
 * Feature C — Clean-Room Native Android System Emojis for WhatsApp & WhatsApp Business.
 *
 * Covers BOTH multi-emoji / inline text messages AND single jumbo emoji messages safely:
 * 1. Multi-emoji & inline text (`SpannableStringBuilder`, `SpannableString`, `TextView`, `StaticLayout.Builder`):
 *    drops/strips WhatsApp's custom `ReplacementSpan`s on pure emoji substrings.
 * 2. Single jumbo emoji messages (`ImageView.onDraw` & custom leaf `View.draw`):
 *    Renders the crisp native Android system emoji (`NotoColorEmoji` / COLRv1) directly onto the
 *    `Canvas` during `onDraw` **without replacing `ImageView.mDrawable`**. Keeping WhatsApp's
 *    original `Drawable` / `LottieDrawable` / `BitmapDrawable` attached prevents `ClassCastException`
 *    and `NullPointerException` during WhatsApp's outgoing send-pop animation when sending a single emoji.
 */
internal object WaEmojiHook {

    @Volatile
    private var active = false

    @Volatile
    private var moduleRef: XposedModule? = null

    @Volatile
    private var customLeafDrawHooked = false

    private val loggedFirstSpanIntercept = AtomicBoolean(false)
    private val loggedFirstJumboIntercept = AtomicBoolean(false)

    // Thread-safe caches for zero per-frame allocations during onDraw
    private val spriteCheckCache = Collections.synchronizedMap(WeakHashMap<Drawable, Boolean>())
    private val customLeafEmojiViews = Collections.synchronizedMap(WeakHashMap<View, String>())

    // Main-thread TextPaint used inside ImageView.onDraw / View.draw
    private val jumboEmojiPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.CENTER
    }

    private val cloningGuard = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    fun install(module: XposedModule) {
        if (active) return
        active = true
        moduleRef = module
        safe("WhatsApp SpannableStringBuilder hooks") { hookSpannableStringBuilder(module) }
        safe("WhatsApp SpannableString hooks") { hookSpannableString(module) }
        safe("WhatsApp TextView hooks") { hookTextView(module) }
        safe("WhatsApp StaticLayout.Builder hook") { hookStaticLayoutBuilder(module) }
        safe("WhatsApp Jumbo Single-Emoji onDraw hooks") { hookJumboEmojiOnDraw(module) }
        GlassLog.i("WaEmojiHook installed (non-mutating onDraw single/jumbo + inline emoji renderer)")
    }

    private fun shouldDropSpan(text: CharSequence?, what: Any?, start: Int, end: Int): Boolean {
        if (what !is ReplacementSpan || text == null) return false
        val drop = EmojiDetector.isPureEmojiSequence(text, start, end)
        if (drop && loggedFirstSpanIntercept.compareAndSet(false, true)) {
            GlassLog.i("WaEmojiHook active: intercepted WhatsApp text emoji span (${what.javaClass.name})")
        }
        return drop
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun hookSpannableStringBuilder(module: XposedModule) {
        val intType = Int::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!

        val publicSetSpan = SpannableStringBuilder::class.java.getDeclaredMethod(
            "setSpan",
            Any::class.java,
            intType,
            intType,
            intType,
        )
        runCatching { module.deoptimize(publicSetSpan) }
        HookSupport.hookIntercept(module, publicSetSpan, "wa_emoji_ssb_setSpan4") { chain ->
            if (cloningGuard.get() != true) {
                val what = chain.args.getOrNull(0)
                val start = chain.args.getOrNull(1) as? Int ?: -1
                val end = chain.args.getOrNull(2) as? Int ?: -1
                if (shouldDropSpan(chain.thisObject as? CharSequence, what, start, end)) {
                    return@hookIntercept null
                }
            }
            chain.proceed()
        }

        runCatching {
            val copyCtor = SpannableStringBuilder::class.java.getDeclaredConstructor(
                CharSequence::class.java,
                intType,
                intType,
            )
            HookSupport.hookAfter(module, copyCtor, "wa_emoji_ssb_ctor") { chain, _ ->
                if (cloningGuard.get() != true && chain.args.getOrNull(0) is Spanned) {
                    (chain.thisObject as? Spannable)?.let(::stripInPlace)
                }
            }
        }

        runCatching {
            val replaceMethod = SpannableStringBuilder::class.java.getDeclaredMethod(
                "replace",
                intType,
                intType,
                CharSequence::class.java,
                intType,
                intType,
            )
            HookSupport.hookAfter(module, replaceMethod, "wa_emoji_ssb_replace") { chain, _ ->
                if (cloningGuard.get() != true && chain.args.getOrNull(2) is Spanned) {
                    (chain.thisObject as? Spannable)?.let(::stripInPlace)
                }
            }
        }

        runCatching {
            val privateSetSpan = SpannableStringBuilder::class.java.getDeclaredMethod(
                "setSpan",
                boolType,
                Any::class.java,
                intType,
                intType,
                intType,
                boolType,
            )
            HookSupport.hookIntercept(module, privateSetSpan, "wa_emoji_ssb_setSpan6") { chain ->
                if (cloningGuard.get() != true) {
                    val what = chain.args.getOrNull(1)
                    val start = chain.args.getOrNull(2) as? Int ?: -1
                    val end = chain.args.getOrNull(3) as? Int ?: -1
                    if (shouldDropSpan(chain.thisObject as? CharSequence, what, start, end)) {
                        return@hookIntercept null
                    }
                }
                chain.proceed()
            }
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun hookSpannableString(module: XposedModule) {
        val intType = Int::class.javaPrimitiveType!!

        val ssSetSpan = SpannableString::class.java.getDeclaredMethod(
            "setSpan",
            Any::class.java,
            intType,
            intType,
            intType,
        )
        runCatching { module.deoptimize(ssSetSpan) }
        HookSupport.hookIntercept(module, ssSetSpan, "wa_emoji_ss_setSpan4") { chain ->
            if (cloningGuard.get() != true) {
                val what = chain.args.getOrNull(0)
                val start = chain.args.getOrNull(1) as? Int ?: -1
                val end = chain.args.getOrNull(2) as? Int ?: -1
                if (shouldDropSpan(chain.thisObject as? CharSequence, what, start, end)) {
                    return@hookIntercept null
                }
            }
            chain.proceed()
        }

        runCatching {
            val ssCtor = SpannableString::class.java.getDeclaredConstructor(CharSequence::class.java)
            HookSupport.hookAfter(module, ssCtor, "wa_emoji_ss_ctor") { chain, _ ->
                if (cloningGuard.get() != true && chain.args.getOrNull(0) is Spanned) {
                    (chain.thisObject as? Spannable)?.let(::stripInPlace)
                }
            }
        }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun hookTextView(module: XposedModule) {
        val intType = Int::class.javaPrimitiveType!!

        val setText1 = TextView::class.java.getDeclaredMethod("setText", CharSequence::class.java)
        runCatching { module.deoptimize(setText1) }
        HookSupport.hookIntercept(module, setText1, "wa_emoji_tv_setText1") { chain ->
            val raw = chain.args.getOrNull(0) as? CharSequence
            if (raw is Spanned && raw.isNotEmpty() && cloningGuard.get() != true) {
                val cleaned = stripEmojiReplacementSpans(raw)
                if (cleaned !== raw) {
                    return@hookIntercept chain.proceed(arrayOf<Any?>(cleaned))
                }
            }
            chain.proceed()
        }

        val setText2 = TextView::class.java.getDeclaredMethod(
            "setText",
            CharSequence::class.java,
            TextView.BufferType::class.java,
        )
        runCatching { module.deoptimize(setText2) }
        HookSupport.hookIntercept(module, setText2, "wa_emoji_tv_setText2") { chain ->
            val raw = chain.args.getOrNull(0) as? CharSequence
            if (raw is Spanned && raw.isNotEmpty() && cloningGuard.get() != true) {
                val cleaned = stripEmojiReplacementSpans(raw)
                if (cleaned !== raw) {
                    return@hookIntercept chain.proceed(arrayOf(cleaned, chain.args.getOrNull(1)))
                }
            }
            chain.proceed()
        }

        runCatching {
            val appendMethod = TextView::class.java.getDeclaredMethod(
                "append",
                CharSequence::class.java,
                intType,
                intType,
            )
            HookSupport.hookIntercept(module, appendMethod, "wa_emoji_tv_append") { chain ->
                val raw = chain.args.getOrNull(0) as? CharSequence
                if (raw is Spanned && raw.isNotEmpty() && cloningGuard.get() != true) {
                    val cleaned = stripEmojiReplacementSpans(raw)
                    if (cleaned !== raw) {
                        return@hookIntercept chain.proceed(
                            arrayOf(cleaned, chain.args.getOrNull(1), chain.args.getOrNull(2)),
                        )
                    }
                }
                chain.proceed()
            }
        }

        runCatching {
            val boolType = Boolean::class.javaPrimitiveType!!
            val setText4 = TextView::class.java.getDeclaredMethod(
                "setText",
                CharSequence::class.java,
                TextView.BufferType::class.java,
                boolType,
                intType,
            )
            HookSupport.hookIntercept(module, setText4, "wa_emoji_tv_setText4") { chain ->
                val raw = chain.args.getOrNull(0) as? CharSequence
                if (raw is Spanned && raw.isNotEmpty() && cloningGuard.get() != true) {
                    val cleaned = stripEmojiReplacementSpans(raw)
                    if (cleaned !== raw) {
                        return@hookIntercept chain.proceed(
                            arrayOf(
                                cleaned,
                                chain.args.getOrNull(1),
                                chain.args.getOrNull(2),
                                chain.args.getOrNull(3),
                            ),
                        )
                    }
                }
                chain.proceed()
            }
        }
    }

    private fun hookStaticLayoutBuilder(module: XposedModule) {
        val intType = Int::class.javaPrimitiveType!!
        val obtain = StaticLayout.Builder::class.java.getDeclaredMethod(
            "obtain",
            CharSequence::class.java,
            intType,
            intType,
            TextPaint::class.java,
            intType,
        )
        HookSupport.hookIntercept(module, obtain, "wa_emoji_staticlayout_obtain") { chain ->
            val raw = chain.args.getOrNull(0) as? CharSequence
            if (raw is Spanned && raw.isNotEmpty() && cloningGuard.get() != true) {
                val cleaned = stripEmojiReplacementSpans(raw)
                if (cleaned !== raw) {
                    return@hookIntercept chain.proceed(
                        arrayOf(
                            cleaned,
                            chain.args.getOrNull(1),
                            chain.args.getOrNull(2),
                            chain.args.getOrNull(3),
                            chain.args.getOrNull(4),
                        ),
                    )
                }
            }
            chain.proceed()
        }
    }

    /**
     * Non-mutating render-time override for single STATIC (non-animated) jumbo emojis:
     * - If the emoji HAS a WhatsApp animation (`Animatable` / Lottie / animated sticker stage),
     *   we let WhatsApp's real animated emoji draw untouched!
     * - If the emoji does NOT have an animation (static `BitmapDrawable` from `emojis.oba`),
     *   we draw Android's crisp native `NotoColorEmoji` capped cleanly to single-emoji size (`64dp`).
     */
    private fun hookJumboEmojiOnDraw(module: XposedModule) {
        val ivOnDraw = ImageView::class.java.getDeclaredMethod("onDraw", Canvas::class.java)
        HookSupport.hookIntercept(module, ivOnDraw, "wa_emoji_iv_onDraw") { chain ->
            val iv = chain.thisObject as? ImageView ?: return@hookIntercept chain.proceed()
            val canvas = chain.args.getOrNull(0) as? Canvas ?: return@hookIntercept chain.proceed()
            val currentDrawable = iv.drawable ?: return@hookIntercept chain.proceed()

            // Preserve real WhatsApp animated single emojis (Lottie / Animatable / oversized animation stage)!
            if (isAnimatedSingleEmoji(iv, currentDrawable)) {
                return@hookIntercept chain.proceed()
            }

            if (!isAvatarOrPhotoView(iv)) {
                val emoji = findPureEmojiDescription(iv)
                if (emoji != null && isStaticEmojiSpriteCached(currentDrawable)) {
                    logFirstJumbo(iv, emoji)
                    val maxBoxPx = 56f * iv.resources.displayMetrics.density
                    drawSystemEmojiInView(
                        canvas = canvas,
                        emoji = emoji,
                        left = iv.paddingLeft.toFloat(),
                        top = iv.paddingTop.toFloat(),
                        right = (iv.width - iv.paddingRight).toFloat(),
                        bottom = (iv.height - iv.paddingBottom).toFloat(),
                        maxBoxPx = maxBoxPx,
                        alpha = iv.imageAlpha.coerceIn(0, 255),
                    )
                    return@hookIntercept null
                }
            }
            chain.proceed()
        }

        // Refresh recycled rows when contentDescription updates, and detect non-ImageView custom leaf emoji Views
        val setContentDesc = View::class.java.getDeclaredMethod("setContentDescription", CharSequence::class.java)
        HookSupport.hookAfter(module, setContentDesc, "wa_emoji_view_setContentDesc") { chain, _ ->
            val view = chain.thisObject as? View ?: return@hookAfter
            val cs = chain.args.getOrNull(0) as? CharSequence
            val emoji = EmojiDetector.extractPureEmoji(cs)

            if (emoji == null) {
                if (customLeafEmojiViews.remove(view) != null) {
                    view.invalidate()
                }
                return@hookAfter
            }

            when {
                view is TextView -> Unit
                view is ImageView -> view.invalidate()
                view is ViewGroup -> view.invalidate()
                view.javaClass != View::class.java && !isAvatarOrPhotoView(view) && !isAnimatedViewClass(view) -> {
                    customLeafEmojiViews[view] = emoji
                    ensureCustomLeafDrawHook()
                    logFirstJumbo(view, emoji)
                    view.invalidate()
                }
            }
        }
    }

    private fun ensureCustomLeafDrawHook() {
        val module = moduleRef ?: return
        if (customLeafDrawHooked) return
        customLeafDrawHooked = true
        safe("WhatsApp custom leaf emoji View.onDraw hook") {
            val drawMethod = View::class.java.getDeclaredMethod("draw", Canvas::class.java)
            HookSupport.hookIntercept(module, drawMethod, "wa_emoji_leaf_view_draw") { chain ->
                if (customLeafEmojiViews.isEmpty()) return@hookIntercept chain.proceed()
                val view = chain.thisObject as? View ?: return@hookIntercept chain.proceed()
                val emoji = customLeafEmojiViews[view] ?: return@hookIntercept chain.proceed()
                val canvas = chain.args.getOrNull(0) as? Canvas ?: return@hookIntercept chain.proceed()

                view.background?.let { bg ->
                    bg.setBounds(0, 0, view.width, view.height)
                    bg.draw(canvas)
                }
                val maxBoxPx = 56f * view.resources.displayMetrics.density
                drawSystemEmojiInView(
                    canvas = canvas,
                    emoji = emoji,
                    left = view.paddingLeft.toFloat(),
                    top = view.paddingTop.toFloat(),
                    right = (view.width - view.paddingRight).toFloat(),
                    bottom = (view.height - view.paddingBottom).toFloat(),
                    maxBoxPx = maxBoxPx,
                    alpha = 255,
                )
                null
            }
        }
    }

    private fun drawSystemEmojiInView(
        canvas: Canvas,
        emoji: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        maxBoxPx: Float,
        alpha: Int,
    ) {
        val w = right - left
        val h = bottom - top
        if (w <= 0f || h <= 0f || alpha <= 0) return

        val paint = jumboEmojiPaint
        paint.color = Color.WHITE
        paint.alpha = alpha
        val box = min(min(w, h), maxBoxPx)
        paint.textSize = box * 0.80f
        val measuredW = paint.measureText(emoji)
        val allowedW = min(w, maxBoxPx) * 0.94f
        if (measuredW > allowedW && measuredW > 0f) {
            paint.textSize *= allowedW / measuredW
        }
        val fm = paint.fontMetrics
        val cx = (left + right) * 0.5f
        val baselineY = (top + bottom) * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(emoji, cx, baselineY, paint)
    }

    private fun findPureEmojiDescription(view: View): String? {
        EmojiDetector.extractPureEmoji(view.contentDescription)?.let { return it }
        var parent = view.parent
        var hops = 0
        while (parent is ViewGroup && hops < 2) {
            if (parent.childCount <= 4) {
                EmojiDetector.extractPureEmoji(parent.contentDescription)?.let { return it }
            }
            parent = parent.parent
            hops++
        }
        return null
    }

    private fun isAvatarOrPhotoView(view: View): Boolean {
        val name = runCatching {
            if (view.id != View.NO_ID) view.resources.getResourceEntryName(view.id) else ""
        }.getOrDefault("")
        if (name.isEmpty()) return false
        val lower = name.lowercase()
        return lower.contains("avatar") ||
            lower.contains("contact_photo") ||
            lower.contains("profile") ||
            lower.contains("picture") ||
            lower.contains("thumb") ||
            lower.contains("wallpaper")
    }

    private fun isAnimatedViewClass(view: View): Boolean {
        val cls = view.javaClass.name.lowercase()
        if (cls.contains("lottie") || cls.contains("animat") || cls.contains("sticker")) return true
        val idName = runCatching {
            if (view.id != View.NO_ID) view.resources.getResourceEntryName(view.id).lowercase() else ""
        }.getOrDefault("")
        return idName.contains("lottie") || idName.contains("anim") || idName.contains("sticker")
    }

    /**
     * Detects WhatsApp's animated single-emoji views/drawables so real WhatsApp animations play untouched.
     * Animated single emojis use `Animatable` drawables (e.g. `LottieDrawable`, animated WebP) inside
     * an oversized `~140-164dp` stage `ImageView`, whereas non-animated single emojis use a static
     * `BitmapDrawable` inside a `~56-76dp` `ImageView`.
     */
    private fun isAnimatedSingleEmoji(iv: ImageView, drawable: Drawable): Boolean {
        if (drawable is Animatable) return true
        if (isAnimatedViewClass(iv)) return true
        val dCls = drawable.javaClass.name.lowercase()
        if (dCls.contains("lottie") || dCls.contains("animat") || dCls.contains("webp") || dCls.contains("sticker")) {
            return true
        }
        val density = iv.resources.displayMetrics.density
        val contentW = (iv.width - iv.paddingLeft - iv.paddingRight).coerceAtLeast(0)
        val contentH = (iv.height - iv.paddingTop - iv.paddingBottom).coerceAtLeast(0)
        val maxStageSide = maxOf(contentW, contentH)
        // WhatsApp's animated emoji Lottie stage is ~140-164dp (>96dp); even during its 1-frame static
        // placeholder before Lottie loads, skip overriding so the transition into animation is seamless!
        if (maxStageSide > (96f * density)) return true
        return false
    }

    private fun isStaticEmojiSpriteCached(drawable: Drawable): Boolean {
        spriteCheckCache[drawable]?.let { return it }
        val result = looksLikeStaticEmojiSprite(drawable)
        spriteCheckCache[drawable] = result
        return result
    }

    private fun looksLikeStaticEmojiSprite(drawable: Drawable): Boolean {
        if (drawable is Animatable) return false
        val bmp: Bitmap? = (drawable as? BitmapDrawable)?.bitmap
        if (bmp != null) {
            if (bmp.isRecycled) return false
            val w = bmp.width
            val h = bmp.height
            if (w <= 0 || h <= 0) return false
            if (abs(w - h) > (maxOf(w, h) * 0.25f)) return false
            if (!bmp.hasAlpha()) return false
            if (bmp.config != Bitmap.Config.HARDWARE) {
                val cornerAlpha = runCatching { Color.alpha(bmp.getPixel(0, 0)) }.getOrDefault(0)
                if (cornerAlpha == 255) return false
            }
            return true
        }
        // Only treat non-BitmapDrawable as static emoji if its intrinsic size is standard static-emoji scale (<= 96dp)
        val iw = drawable.intrinsicWidth
        val ih = drawable.intrinsicHeight
        if (iw <= 0 || ih <= 0) return false
        if (abs(iw - ih) > (maxOf(iw, ih) * 0.25f)) return false
        return maxOf(iw, ih) <= 288
    }

    private fun logFirstJumbo(view: View, emoji: String) {
        if (loggedFirstJumboIntercept.compareAndSet(false, true)) {
            GlassLog.i("WaEmojiHook active: rendered single/jumbo emoji '$emoji' via non-mutating onDraw on ${view.javaClass.simpleName}")
        }
    }

    private fun stripInPlace(spannable: Spannable) {
        val spans = spannable.getSpans(0, spannable.length, ReplacementSpan::class.java)
        if (spans.isNullOrEmpty()) return
        for (span in spans) {
            val s = spannable.getSpanStart(span)
            val e = spannable.getSpanEnd(span)
            if (s >= 0 && e > s && shouldDropSpan(spannable, span, s, e)) {
                runCatching { spannable.removeSpan(span) }
            }
        }
    }

    private fun stripEmojiReplacementSpans(spanned: Spanned): CharSequence {
        val spans = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java)
        if (spans.isNullOrEmpty()) return spanned

        var hasMatch = false
        for (span in spans) {
            val s = spanned.getSpanStart(span)
            val e = spanned.getSpanEnd(span)
            if (s >= 0 && e > s && shouldDropSpan(spanned, span, s, e)) {
                hasMatch = true
                break
            }
        }
        if (!hasMatch) return spanned

        // Always return a clean copy instead of mutating caller's shared Spanned/Editable mid-flight
        cloningGuard.set(true)
        return try {
            val copy = SpannableStringBuilder(spanned)
            val copySpans = copy.getSpans(0, copy.length, ReplacementSpan::class.java)
            if (!copySpans.isNullOrEmpty()) {
                for (span in copySpans) {
                    val s = copy.getSpanStart(span)
                    val e = copy.getSpanEnd(span)
                    if (s >= 0 && e > s && EmojiDetector.isPureEmojiSequence(copy, s, e)) {
                        copy.removeSpan(span)
                    }
                }
            }
            copy
        } finally {
            cloningGuard.set(false)
        }
    }
}
