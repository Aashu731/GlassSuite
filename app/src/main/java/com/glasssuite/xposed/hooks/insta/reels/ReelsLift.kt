package com.glasssuite.xposed.hooks.insta.reels

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import com.glasssuite.xposed.core.settings.GlassParams
import com.glasssuite.xposed.hooks.insta.IgIds
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-bleed edge-to-edge Reels enhancer:
 * 1. Promotes each Reel's `clips_video_container` to its shared `9:16` Litho media host (and includes
 *    any sibling `9:16` thumbnail card) so BOTH the scrolling Reel thumbnail AND live video fill the
 *    entire screen (`Y = 0` status bar down behind the floating glass dock) in 1:1 lockstep without
 *    moving the `+ | Reels | Friends` top header bar.
 * 2. Automatically detects Comments / bottom-sheet mini-player mode (via shrunk layout dimensions,
 *    Instagram's `< 1.0f` mini-card scale, or visible bottom-sheet containers) and releases all
 *    full-screen overrides + wrapper unclips so the live video seamlessly becomes Instagram's rounded
 *    mini-card with pure black background and nothing playing behind it.
 * 3. Lifts Reels bottom overlay controls (`clips_ufi_component`, `scrubber`) cleanly above the
 *    floating liquid glass capsule.
 * 4. Symmetrically insets and aligns the Reels playback progress bar (`scrubber`) within the
 *    floating glass bar and rounds both ends into smooth pill caps.
 */
internal class ReelsLift(private val bar: View) {

    private var pager: View? = null
    private val loc = IntArray(2)
    private val touched = WeakHashMap<View, Unit>()
    private data class SavedShadeState(
        val visibility: Int,
        val alpha: Float,
    )

    private val savedVideoWrapperClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
    private val savedAncestorClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
    private val savedMediaClipOutlines = WeakHashMap<View, Boolean>()
    private val savedTopShadeStates = WeakHashMap<View, SavedShadeState>()
    private val savedTopShadeBackgrounds = WeakHashMap<View, android.graphics.drawable.Drawable?>()

    private data class AppliedMediaTransform(
        val scale: Float,
        val tx: Float,
        val ty: Float,
    )

    private val appliedMedia = WeakHashMap<View, AppliedMediaTransform>()
    private var wasMiniPlayerActive = false
    private var miniPlayerExitAtMs = 0L

    private data class SavedWindowState(
        val statusBarColor: Int,
        val cutoutMode: Int?,
        val statusBgAlpha: Float?,
    )

    private data class SavedOutlineState(
        val provider: ViewOutlineProvider?,
        val clipToOutline: Boolean,
    )

    private data class TrackVerticalBounds(
        val width: Int,
        val height: Int,
        val top: Int,
        val bottom: Int,
    )

    private class ScrubberPillOutlineProvider : ViewOutlineProvider() {
        var left = 0
        var top = 0
        var right = 0
        var bottom = 0

        fun update(l: Int, t: Int, r: Int, b: Int): Boolean {
            if (left == l && top == t && right == r && bottom == b) return false
            left = l
            top = t
            right = r
            bottom = b
            return true
        }

        override fun getOutline(view: View, outline: Outline) {
            val w = right - left
            val h = bottom - top
            if (w <= 0 || h <= 0) {
                outline.setRect(0, 0, view.width.coerceAtLeast(1), view.height.coerceAtLeast(1))
                return
            }
            // Compensate horizontal corner radius for scaleX so both caps render as true semicircles on screen.
            val sx = view.scaleX.coerceAtLeast(0.35f)
            val radius = (h * 0.5f) / sx
            outline.setRoundRect(left, top, right, bottom, radius)
        }
    }

    private val savedScrubberOutlines = WeakHashMap<View, SavedOutlineState>()
    private val scrubberTrackBounds = WeakHashMap<View, TrackVerticalBounds>()
    private var probingScrubber = false

    private var savedWindowState: SavedWindowState? = null
    private var configuredWindow: Window? = null

    private val liftIds by lazy {
        mapOf(
            IgIds.id(bar, "clips_ufi_component") to 1,
            IgIds.id(bar, "scrubber") to 2,
        ).filterKeys { it != 0 }
    }
    private val scrubberId by lazy { IgIds.id(bar, "scrubber") }
    private val videoContainerId by lazy { IgIds.id(bar, "clips_video_container") }
    private val gradientId by lazy { IgIds.id(bar, "clips_bottom_legibility_gradient_component") }
    private val topGradientIds by lazy {
        listOf(
            "clips_top_legibility_gradient_component",
            "clips_viewer_top_legibility_gradient",
            "top_legibility_gradient",
            "clips_top_gradient",
            "top_gradient",
            "action_bar_gradient",
            "clips_header_gradient",
            "header_gradient",
            "top_scrim",
            "clips_top_scrim",
        ).map { IgIds.id(bar, it) }.filter { it != 0 }.toSet()
    }

    private val bottomSheetIds by lazy {
        listOf(
            "bottom_sheet_container",
            "bottom_sheet_drag_handle",
            "bottom_sheet_content_view",
            "design_bottom_sheet",
            "comment_composer_parent",
            "layout_comment_thread_parent",
        ).map { IgIds.id(bar, it) }.filter { it != 0 }
    }

    fun update(capsuleWindow: RectF) {
        val pager = pager?.takeIf { it.isAttachedToWindow }
            ?: IgIds.find(bar.rootView, "clips_viewer_view_pager")?.also { pager = it }
        if (pager == null || !pager.isAttachedToWindow || !pager.isShown) {
            this.pager = null
            reset()
            return
        }

        // 1. Prepare transparent status bar and unclip ancestors WITHOUT moving any layout container,
        //    so `+ | Reels | Friends` stays in its exact native position below the status bar & punch hole.
        if (GlassParams.REELS_FILL_VIDEO) {
            prepareTransparentStatusBar(pager)
            hideTopStatusCutShade(pager)
        }

        val capsuleTop = capsuleWindow.top
        pager.getLocationInWindow(loc)
        val pageBottom = loc[1] + pager.height
        val lift = (pageBottom - capsuleTop + GlassParams.REELS_UI_GAP_DP * bar.resources.displayMetrics.density)
            .coerceAtLeast(0f)

        val targets = ArrayList<View>()
        val scrubbers = ArrayList<View>()
        val videos = ArrayList<View>()
        val gradients = ArrayList<View>()
        collect(pager, targets, scrubbers, videos, gradients)
        targets.removeAll { t -> targets.any { o -> o !== t && IgIds.isAncestor(o, t) } }

        val excludedHud = HashSet<View>(targets.size + scrubbers.size + gradients.size).apply {
            addAll(targets)
            addAll(scrubbers)
            addAll(gradients)
        }

        val activeMediaViews = HashSet<View>()
        var anyMiniPlayer = isBottomSheetShowing()

        val pageMediaGroups = ArrayList<Triple<View, View, List<View>>>(videos.size)
        if (GlassParams.REELS_FILL_VIDEO) {
            for (video in videos) {
                val page = resolveReelPage(video) ?: continue
                val mediaRoot = promoteToMediaRoot(video, page, excludedHud)
                val mediaViews = ArrayList<View>(3)
                mediaViews += mediaRoot
                collectPageMediaViews(page, mediaRoot, video, excludedHud, mediaViews)
                pageMediaGroups += Triple(page, video, mediaViews)
                if (!anyMiniPlayer && isPageInMiniPlayer(pager, page, video, mediaViews)) {
                    anyMiniPlayer = true
                }
            }
        }

        if (anyMiniPlayer) {
            wasMiniPlayerActive = true
            // Restore inner page wrapper clips and release full-screen overrides so Instagram's
            // rounded Comments mini-card renders cleanly with pure black background!
            restoreVideoWrapperClips()
            for ((_, video, mediaViews) in pageMediaGroups) {
                releaseForMiniPlayer(video)
                for (mv in mediaViews) {
                    releaseForMiniPlayer(mv)
                }
            }
        } else {
            val now = SystemClock.uptimeMillis()
            if (wasMiniPlayerActive) {
                wasMiniPlayerActive = false
                miniPlayerExitAtMs = now
            }
            val reExpandBlend = if (miniPlayerExitAtMs > 0L) {
                val elapsed = (now - miniPlayerExitAtMs).coerceAtLeast(0L)
                if (elapsed >= REEXPAND_DURATION_MS) {
                    miniPlayerExitAtMs = 0L
                    1f
                } else {
                    bar.postInvalidateOnAnimation()
                    val t = elapsed.toFloat() / REEXPAND_DURATION_MS.toFloat()
                    val inv = 1f - t
                    1f - inv * inv * inv
                }
            } else {
                1f
            }

            for ((page, video, mediaViews) in pageMediaGroups) {
                if (video !== mediaViews.firstOrNull() && video.clipToOutline) {
                    if (video !in savedMediaClipOutlines) savedMediaClipOutlines[video] = true
                    video.clipToOutline = false
                }
                fillPageMedia(page, mediaViews, reExpandBlend, activeMediaViews)
            }
        }

        touched.keys
            .filter { it !in targets && it !in gradients && it !in scrubbers && it !in activeMediaViews }
            .forEach(::restore)

        val scroll = lift.roundToInt()
        LithoVisibleArea.clear()
        for (view in targets) {
            touched[view] = Unit
            if (view.scrollY != scroll) view.scrollY = scroll
            lithoViewOf(view)?.let { LithoVisibleArea.set(it, scroll) }
        }

        // 2. Symmetrically fit the Reels playback progress bar (`scrubber`) within the floating glass bar
        //    and round its left and right edges into smooth pill caps.
        for (scrubber in scrubbers) {
            touched[scrubber] = Unit
            fitScrubberToCapsule(scrubber, capsuleWindow)
        }

        gradients.forEach {
            touched[it] = Unit
            stretchGradient(it, lift)
        }
    }

    /**
     * If `clips_video_container` sits inside a `9:16` Litho `ComponentHost` of the exact same media
     * dimensions (which also mounts the Reel's thumbnail `Drawable` or `ImageView` and wraps no HUD),
     * promote the target to that outer media host so video and thumbnail scale as a single unit.
     */
    private fun promoteToMediaRoot(
        video: View,
        page: View,
        excludedHud: Set<View>,
    ): View {
        val vw = video.width
        val vh = video.height
        if (vw <= 0 || vh <= 0) return video
        val tolPx = (24f * bar.resources.displayMetrics.density).roundToInt().coerceAtLeast(8)

        var rootMedia: View = video
        var p = video.parent
        while (p is ViewGroup && p !== page) {
            val sameMediaBox = abs(p.width - vw) <= tolPx && abs(p.height - vh) <= tolPx
            val containsHud = excludedHud.any { hud -> hud === p || IgIds.isAncestor(p, hud) }
            if (sameMediaBox && !containsHud) {
                rootMedia = p
                p = p.parent
            } else {
                break
            }
        }
        return rootMedia
    }

    private fun isBottomSheetShowing(): Boolean {
        val root = bar.rootView ?: return false
        val rootH = root.height
        if (rootH <= 0) return false
        val density = bar.resources.displayMetrics.density
        val minSheetH = (64f * density).roundToInt()
        val visibleMargin = (28f * density).roundToInt()
        val dragHandleId = IgIds.id(bar, "bottom_sheet_drag_handle")

        for (id in bottomSheetIds) {
            val sheet = root.findViewById<View>(id) ?: continue
            if (!sheet.isShown || (sheet.height < minSheetH && id != dragHandleId)) continue
            if (sheet.alpha <= 0.02f) continue
            sheet.getLocationOnScreen(loc)
            val screenTop = loc[1]
            if (screenTop in 1 until (rootH - visibleMargin)) {
                return true
            }
        }
        return false
    }

    private fun isPageInMiniPlayer(
        currentPager: View,
        page: View,
        video: View,
        mediaViews: List<View>,
    ): Boolean {
        val root = bar.rootView
        val refW = (root?.width?.takeIf { it > 0 } ?: page.width).toFloat()
        val refH = (root?.height?.takeIf { it > 0 } ?: page.height).toFloat()

        // 1. Layout-bounds shrink check: when Comments opens, Instagram shrinks `video.width` (< 94% screenW)
        //    and/or `video.height` (< 66% screenH) or `page.height` into the top mini-player card!
        if (refW > 0f && video.width > 0 && video.width < refW * 0.94f) {
            return true
        }
        if (refH > 0f && page.height > 0 && page.height < refH * 0.72f) {
            return true
        }
        // Note: a horizontal 16:9 letterboxed video still has `video.width == refW` (`1080`), whereas
        // Comments mini-card shrinks `video.width` (< 94% refW) OR shrinks `video.height` while `video.width < refW`.

        // 2. Transform shrink check (`scaleX` / `scaleY` < 0.995f on video, mediaViews, or ancestors)
        val density = bar.resources.displayMetrics.density
        val checkList = ArrayList<View>(mediaViews.size + 1).apply {
            addAll(mediaViews)
            if (video !in this) add(video)
        }
        for (v in checkList) {
            val sx = v.scaleX
            val sy = v.scaleY
            if (sx < 0.995f || sy < 0.995f) return true

            val applied = appliedMedia[v]
            if (applied != null) {
                val scaleOverwrittenByIg = abs(sx - applied.scale) > 0.015f || abs(sy - applied.scale) > 0.015f
                val tyOverwrittenByIg = abs(v.translationY - applied.ty) > 3f * density
                if (scaleOverwrittenByIg && (sx < 0.999f || abs(v.translationY) > 2f * density)) {
                    return true
                }
                if (tyOverwrittenByIg && sx <= 1.005f && abs(v.translationY) > 2f * density) {
                    return true
                }
            }

            var anc = v.parent
            while (anc is View && anc !== currentPager) {
                if (anc.scaleX < 0.995f || anc.scaleY < 0.995f) return true
                anc = anc.parent
            }
        }
        return false
    }

    /**
     * Releases any full-screen scale we previously applied to [v] and restores its original
     * `clipToOutline` without clobbering Instagram's own Comments mini-card transform.
     */
    private fun releaseForMiniPlayer(v: View) {
        touched.remove(v)
        savedMediaClipOutlines.remove(v)?.let { origClipOutline ->
            if (v.clipToOutline != origClipOutline) v.clipToOutline = origClipOutline
        }
        val applied = appliedMedia.remove(v) ?: return
        val stillOurs = abs(v.scaleX - applied.scale) < 0.008f && abs(v.scaleY - applied.scale) < 0.008f
        if (stillOurs) {
            if (v.scaleX != 1f) v.scaleX = 1f
            if (v.scaleY != 1f) v.scaleY = 1f
            if (v.translationX != 0f) v.translationX = 0f
            if (v.translationY != 0f) v.translationY = 0f
        } else if (abs(v.translationX - applied.tx) < 0.5f && applied.tx != 0f) {
            v.translationX = 0f
        }
    }

    /**
     * Finds sibling/cousin `9:16` media layers (such as a separate Reel cover thumbnail card shown
     * while scrolling) inside [page] that share [mediaRoot]'s media bounds, excluding HUD overlays
     * and avoiding double-scaling nested children.
     */
    private fun collectPageMediaViews(
        page: View,
        mediaRoot: View,
        rawVideo: View,
        excludedHud: Set<View>,
        out: MutableList<View>,
    ) {
        val vw = mediaRoot.width
        val vh = mediaRoot.height
        if (vw <= 0 || vh <= 0 || page !is ViewGroup) return
        val tolPx = (24f * bar.resources.displayMetrics.density).roundToInt().coerceAtLeast(8)
        val (rootOx, rootOy) = offsetInAncestor(page, mediaRoot)

        fun scan(node: View) {
            if (node === mediaRoot || node === rawVideo || node in excludedHud) return
            if (IgIds.isAncestor(mediaRoot, node)) return
            if (excludedHud.any { hud -> IgIds.isAncestor(hud, node) }) return

            val wrapsMediaOrHud = IgIds.isAncestor(node, mediaRoot) ||
                excludedHud.any { hud -> IgIds.isAncestor(node, hud) }

            if (!wrapsMediaOrHud && node.width > 0 && node.height > 0) {
                val (ox, oy) = offsetInAncestor(page, node)
                val sameSize = abs(node.width - vw) <= tolPx && abs(node.height - vh) <= tolPx
                val samePos = abs(ox - rootOx) <= tolPx && abs(oy - rootOy) <= tolPx
                if (sameSize && samePos) {
                    if (node !in out) out += node
                    // Do not recurse into children of a matched thumbnail container so nothing scales twice.
                    return
                }
            }

            if (node is ViewGroup) {
                for (i in 0 until node.childCount) {
                    node.getChildAt(i)?.let(::scan)
                }
            }
        }

        for (i in 0 until page.childCount) {
            page.getChildAt(i)?.let(::scan)
        }
    }

    private fun offsetInAncestor(ancestor: View, child: View): Pair<Int, Int> {
        var ox = 0
        var oy = 0
        var cur: View? = child
        while (cur != null && cur !== ancestor) {
            ox += cur.left
            oy += cur.top
            cur = cur.parent as? View
        }
        return ox to oy
    }

    private fun fitScrubberToCapsule(scrubber: View, capsuleWindow: RectF) {
        val sw = scrubber.width
        val sh = scrubber.height
        val capsuleWidth = capsuleWindow.width()
        if (sw <= 0 || sh <= 0 || capsuleWidth <= 0f) return

        val density = bar.resources.displayMetrics.density
        // Anchor pivotX at 0f BEFORE reading getLocationInWindow so loc[0] is strictly (rawViewLeft + translationX)
        // on every frame with zero scale-induced pivot drift!
        if (scrubber.pivotX != 0f) scrubber.pivotX = 0f
        scrubber.getLocationInWindow(loc)
        val rawViewLeft = loc[0] - scrubber.translationX

        val padL = scrubber.paddingLeft.toFloat()
        val padR = scrubber.paddingRight.toFloat()
        val trackW = (sw - padL - padR).takeIf { it > sw * 0.5f } ?: sw.toFloat()

        // Inset symmetrically inside the floating bar's curved top shoulders so the playback bar
        // starts and ends cleanly within the floating bar with 100% left/right symmetry.
        val inset = (capsuleWindow.height() * 0.30f).coerceAtLeast(12f * density)
        val targetLeft = capsuleWindow.left + inset
        val targetRight = (capsuleWindow.right - inset).coerceAtLeast(targetLeft + 24f * density)
        val targetWidth = targetRight - targetLeft

        val targetScaleX = (targetWidth / trackW).coerceIn(0.35f, 1.15f)
        val wantTx = targetLeft - rawViewLeft - padL * targetScaleX

        if (scrubber.scaleX != targetScaleX) scrubber.scaleX = targetScaleX
        if (scrubber.translationX != wantTx) scrubber.translationX = wantTx

        roundScrubberEdges(scrubber, sw, sh, padL, padR)
    }

    private fun roundScrubberEdges(
        scrubber: View,
        sw: Int,
        sh: Int,
        padL: Float,
        padR: Float,
    ) {
        if (scrubber !in savedScrubberOutlines) {
            savedScrubberOutlines[scrubber] = SavedOutlineState(
                provider = scrubber.outlineProvider,
                clipToOutline = scrubber.clipToOutline,
            )
        }

        // Pause outline clipping while the user actively presses/drags the scrubber so any expanded
        // seek thumb or scrubbing indicator renders unclipped.
        if (scrubber.isPressed) {
            if (scrubber.clipToOutline) scrubber.clipToOutline = false
            return
        }

        val cached = scrubberTrackBounds[scrubber]?.takeIf { it.width == sw && it.height == sh }
        val bounds = cached ?: detectTrackVerticalBounds(scrubber, sw, sh)?.also {
            scrubberTrackBounds[scrubber] = it
        }

        if (bounds == null) {
            if (scrubber.clipToOutline) scrubber.clipToOutline = false
            return
        }

        val l = padL.roundToInt().coerceIn(0, sw)
        val r = (sw - padR).roundToInt().coerceIn(l, sw)
        if (r <= l || bounds.bottom <= bounds.top) return

        val provider = (scrubber.outlineProvider as? ScrubberPillOutlineProvider)
            ?: ScrubberPillOutlineProvider().also { scrubber.outlineProvider = it }
        if (provider.update(l, bounds.top, r, bounds.bottom)) {
            scrubber.invalidateOutline()
        }
        if (!scrubber.clipToOutline) {
            scrubber.clipToOutline = true
        }
    }

    private fun detectTrackVerticalBounds(scrubber: View, sw: Int, sh: Int): TrackVerticalBounds? {
        if (probingScrubber) return null
        val density = bar.resources.displayMetrics.density
        val innerTop = scrubber.paddingTop
        val innerBottom = sh - scrubber.paddingBottom
        val innerH = innerBottom - innerTop
        if (innerH <= 0) return null

        val thinTrackMaxPx = (10f * density).roundToInt().coerceAtLeast(4)
        if (innerH <= thinTrackMaxPx) {
            return TrackVerticalBounds(sw, sh, innerTop, innerBottom)
        }

        // Probe a tiny 8px-wide center slice once to locate the exact drawn bar rows inside a tall touch container.
        probingScrubber = true
        var bmp: Bitmap? = null
        return try {
            val sliceW = 8
            val created = Bitmap.createBitmap(sliceW, sh, Bitmap.Config.ARGB_8888)
            bmp = created
            val canvas = Canvas(created)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.translate(-(sw * 0.5f - sliceW * 0.5f), 0f)
            scrubber.draw(canvas)

            var firstY = -1
            var lastY = -1
            for (y in 0 until sh) {
                var rowHasInk = false
                for (x in 0 until sliceW) {
                    if (Color.alpha(created.getPixel(x, y)) > 16) {
                        rowHasInk = true
                        break
                    }
                }
                if (rowHasInk) {
                    if (firstY < 0) firstY = y
                    lastY = y
                }
            }
            val detectedH = if (firstY >= 0) (lastY - firstY + 1) else 0
            val maxReasonableTrackPx = (18f * density).roundToInt().coerceAtLeast(8)
            if (firstY >= 0 && detectedH in 1..maxReasonableTrackPx) {
                TrackVerticalBounds(sw, sh, firstY, lastY + 1)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            bmp?.recycle()
            probingScrubber = false
        }
    }

    @Suppress("DEPRECATION")
    private fun prepareTransparentStatusBar(pager: View) {
        val root = bar.rootView ?: return
        root.getLocationOnScreen(loc)
        val rootScreenTop = loc[1]

        findActivity(bar)?.window?.let { win ->
            if (configuredWindow !== win) {
                val statusBg = root.findViewById<View>(android.R.id.statusBarBackground)
                val needCutoutExpand = rootScreenTop > 0 &&
                    win.attributes.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                savedWindowState = SavedWindowState(
                    statusBarColor = win.statusBarColor,
                    cutoutMode = if (needCutoutExpand) win.attributes.layoutInDisplayCutoutMode else null,
                    statusBgAlpha = statusBg?.alpha,
                )
                configuredWindow = win
                win.statusBarColor = Color.TRANSPARENT
                if (needCutoutExpand) {
                    val attrs = win.attributes
                    attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    win.attributes = attrs
                }
            }
            root.findViewById<View>(android.R.id.statusBarBackground)?.let { bg ->
                if (bg.alpha != 0f) bg.alpha = 0f
            }
        }

        // Unclip `pager` and ancestor ViewGroups up to DecorView WITHOUT altering any paddingTop or topMargin!
        var cur: Any? = pager
        while (cur is ViewGroup && cur !== root) {
            val isDecor = cur.javaClass.name.endsWith("DecorView")
            if (isDecor) break
            if (cur !in savedAncestorClips) {
                savedAncestorClips[cur] = cur.clipChildren to cur.clipToPadding
            }
            if (cur.clipChildren) cur.clipChildren = false
            if (cur.clipToPadding) cur.clipToPadding = false
            cur = cur.parent
        }
    }

    /**
     * Permanently suppresses the top Reels legibility shade (even when Instagram animates its alpha
     * or visibility during slight upward/downward Reel scroll bounces), while keeping `+ | Reels | Friends`
     * text and icons intact. Restored cleanly in [reset] when leaving Reels.
     */
    private fun hideTopStatusCutShade(pager: View) {
        val root = bar.rootView ?: return
        val rootW = root.width
        val rootH = root.height
        if (rootW <= 0 || rootH <= 0) return

        // Re-enforce on all previously discovered top shade views/containers regardless of scroll Y!
        for (v in savedTopShadeStates.keys) {
            if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE
            if (v.alpha != 0f) v.alpha = 0f
        }
        for (v in savedTopShadeBackgrounds.keys) {
            if (v.background != null) v.background = null
        }

        val density = bar.resources.displayMetrics.density
        val minW = (rootW * 0.90f).roundToInt()
        val minH = (16f * density).roundToInt()
        val maxH = (260f * density).roundToInt()
        val minTop = (-64f * density).roundToInt()
        val maxTop = (110f * density).roundToInt()

        fun hideShadeView(v: View) {
            if (v !in savedTopShadeStates) {
                savedTopShadeStates[v] = SavedShadeState(v.visibility, v.alpha)
            }
            if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE
            if (v.alpha != 0f) v.alpha = 0f
        }

        fun clearShadeBackground(v: View) {
            val bg = v.background ?: return
            if (v !in savedTopShadeBackgrounds) savedTopShadeBackgrounds[v] = bg
            v.background = null
        }

        fun inspect(v: View, depth: Int) {
            if (depth > 12 || v === bar || v.id == videoContainerId) return
            if (v.visibility == View.GONE) return
            val w = v.width
            val h = v.height

            val byId = v.id != View.NO_ID && (
                v.id in topGradientIds ||
                    runCatching { v.resources.getResourceEntryName(v.id).lowercase() }
                        .getOrDefault("")
                        .let { name ->
                            (name.contains("top") || name.contains("header") || name.contains("action_bar") || name.contains("clips_viewer")) &&
                                (name.contains("gradient") || name.contains("scrim") || name.contains("shade") || name.contains("shadow"))
                        }
                )

            if (byId) {
                if (v is ViewGroup && v.childCount > 0) {
                    clearShadeBackground(v)
                } else {
                    hideShadeView(v)
                    return
                }
            }

            if (w >= minW && h in minH..maxH) {
                v.getLocationOnScreen(loc)
                val topY = loc[1]
                if (topY in minTop..maxTop) {
                    if (v is ViewGroup) {
                        clearShadeBackground(v)
                    } else if (v !is android.widget.TextView &&
                        v !is android.view.SurfaceView &&
                        v !is android.view.TextureView
                    ) {
                        hideShadeView(v)
                        return
                    }
                }
            }

            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    v.getChildAt(i)?.let { inspect(it, depth + 1) }
                }
            }
        }

        // Inspect inside `pager` (per-page top legibility gradient) and up to 3 ancestor levels (Reels header overlay)
        inspect(pager, 0)
        var anc: Any? = pager.parent
        var hops = 0
        while (anc is ViewGroup && anc !== root && hops < 3) {
            for (i in 0 until anc.childCount) {
                val child = anc.getChildAt(i) ?: continue
                if (child !== pager && child !== bar) {
                    inspect(child, 0)
                }
            }
            anc = anc.parent
            hops++
        }
    }

    private fun findActivity(view: View): Activity? {
        var ctx = view.context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    private fun restoreVideoWrapperClips() {
        if (savedVideoWrapperClips.isNotEmpty()) {
            for ((vg, clips) in savedVideoWrapperClips) {
                vg.clipChildren = clips.first
                vg.clipToPadding = clips.second
            }
            savedVideoWrapperClips.clear()
        }
    }

    @Suppress("DEPRECATION")
    fun reset() {
        LithoVisibleArea.clear()
        if (touched.isNotEmpty()) {
            touched.keys.toList().forEach(::restore)
        }
        appliedMedia.clear()
        wasMiniPlayerActive = false
        miniPlayerExitAtMs = 0L
        scrubberTrackBounds.clear()

        for ((v, origClip) in savedMediaClipOutlines) {
            if (v.clipToOutline != origClip) v.clipToOutline = origClip
        }
        savedMediaClipOutlines.clear()

        for ((v, origState) in savedTopShadeStates) {
            if (v.visibility != origState.visibility) v.visibility = origState.visibility
            if (v.alpha != origState.alpha) v.alpha = origState.alpha
        }
        savedTopShadeStates.clear()

        for ((v, origBg) in savedTopShadeBackgrounds) {
            if (v.background !== origBg) v.background = origBg
        }
        savedTopShadeBackgrounds.clear()

        restoreVideoWrapperClips()
        if (savedAncestorClips.isNotEmpty()) {
            for ((vg, clips) in savedAncestorClips) {
                vg.clipChildren = clips.first
                vg.clipToPadding = clips.second
            }
            savedAncestorClips.clear()
        }

        val win = configuredWindow
        val winState = savedWindowState
        if (win != null && winState != null) {
            win.statusBarColor = winState.statusBarColor
            if (winState.cutoutMode != null) {
                val attrs = win.attributes
                if (attrs.layoutInDisplayCutoutMode != winState.cutoutMode) {
                    attrs.layoutInDisplayCutoutMode = winState.cutoutMode
                    win.attributes = attrs
                }
            }
            winState.statusBgAlpha?.let { origAlpha ->
                bar.rootView?.findViewById<View>(android.R.id.statusBarBackground)?.alpha = origAlpha
            }
        }
        configuredWindow = null
        savedWindowState = null
    }

    private fun restore(view: View) {
        touched.remove(view)
        appliedMedia.remove(view)
        if (view.scrollY != 0) view.scrollY = 0
        if (view.scaleY != 1f) view.scaleY = 1f
        if (view.scaleX != 1f) view.scaleX = 1f
        if (view.translationX != 0f) view.translationX = 0f
        if (view.translationY != 0f) view.translationY = 0f
        savedMediaClipOutlines.remove(view)?.let { origClip ->
            if (view.clipToOutline != origClip) view.clipToOutline = origClip
        }
        savedScrubberOutlines.remove(view)?.let { orig ->
            view.outlineProvider = orig.provider
            view.clipToOutline = orig.clipToOutline
        }
    }

    private fun lithoViewOf(view: View): View? {
        var p = view.parent
        while (p is View) {
            if (p.javaClass.name == LITHO_VIEW) return p
            p = p.parent
        }
        return null
    }

    private fun stretchGradient(view: View, lift: Float) {
        val h = view.height
        if (h <= 0) return
        val scale = (h + lift) / h
        if (view.translationY != 0f) view.translationY = 0f
        if (view.pivotY != h.toFloat()) view.pivotY = h.toFloat()
        if (view.scaleY != scale) view.scaleY = scale
    }

    private fun resolveReelPage(video: View): View? {
        val currentPager = pager ?: return video.parent as? View
        var candidate: View = video
        var p = video.parent
        while (p is View && p !== currentPager) {
            val isInternalRecycler = p.parent === currentPager && p.javaClass.name.contains("RecyclerView")
            if (isInternalRecycler) break
            candidate = p
            p = p.parent
        }
        return candidate.takeIf { it !== video } ?: (video.parent as? View)
    }

    private fun unclipGroupForVideo(vg: ViewGroup) {
        if (vg !in savedVideoWrapperClips) {
            savedVideoWrapperClips[vg] = vg.clipChildren to vg.clipToPadding
        }
        if (vg.clipChildren) vg.clipChildren = false
        if (vg.clipToPadding) vg.clipToPadding = false
    }

    private fun fillPageMedia(
        page: View,
        mediaViews: List<View>,
        blend: Float,
        activeOut: MutableSet<View>,
    ) {
        val currentPager = pager ?: return
        val primary = mediaViews.firstOrNull() ?: return
        val pw = page.width.toFloat()
        val ph = page.height.toFloat()
        if (pw <= 0f || ph <= 0f || primary.width <= 0 || primary.height <= 0) return

        val maxTopBandPx = (112f * bar.resources.displayMetrics.density).roundToInt()
        currentPager.getLocationOnScreen(loc)
        val pagerScreenTop = loc[1]
        val topStatusBand = pagerScreenTop.takeIf { it in 1..maxTopBandPx } ?: 0

        if (topStatusBand > 0) {
            (page as? ViewGroup)?.let(::unclipGroupForVideo)
            (page.parent as? ViewGroup)?.takeIf { it !== currentPager }?.let(::unclipGroupForVideo)
        }

        // Extend upward into the status bar only for the active visible Reel page; keep pre-bound
        // next/below pages unextended until they swipe up into the top third of the screen.
        page.getLocationOnScreen(loc)
        val pageScreenTop = loc[1]
        val distBelowRest = (pageScreenTop - pagerScreenTop).coerceAtLeast(0).toFloat()
        val fadeZone = (ph * 0.35f).coerceAtLeast(1f)
        val topExtensionFactor = (1f - distBelowRest / fadeZone).coerceIn(0f, 1f)

        val wantTop = -topStatusBand * topExtensionFactor
        val wantBottom = ph
        val wantH = wantBottom - wantTop
        val targetCx = pw * 0.5f
        val targetCy = (wantTop + wantBottom) * 0.5f

        for (mv in mediaViews) {
            val vw = mv.width.toFloat()
            val vh = mv.height.toFloat()
            if (vw <= 0f || vh <= 0f) continue

            // Unclip intermediate wrappers between `mv` and `page`
            var offsetX = 0f
            var offsetY = 0f
            var cur: View? = mv
            while (cur != null && cur !== page) {
                offsetX += cur.left
                offsetY += cur.top
                val parentVg = cur.parent as? ViewGroup
                if (parentVg != null && parentVg !== page) {
                    unclipGroupForVideo(parentVg)
                }
                cur = parentVg
            }

            val fullScale = maxOf(pw / vw, wantH / vh)
            if (fullScale <= 1.001f || fullScale > GlassParams.REELS_FILL_MAX_SCALE) {
                if (mv in touched) restore(mv)
                continue
            }

            // Disable rounded card outline clipping while full-screen so top corners never show cutouts
            if (mv.clipToOutline) {
                if (mv !in savedMediaClipOutlines) {
                    savedMediaClipOutlines[mv] = true
                }
                mv.clipToOutline = false
            }

            val effectiveScale = 1f + (fullScale - 1f) * blend
            // Preserve each view's native pivotX/pivotY so Instagram's Comments mini-player pivots stay intact!
            val px = mv.pivotX
            val py = mv.pivotY
            val fullTx = targetCx - offsetX - px - (vw * 0.5f - px) * fullScale
            val fullTy = targetCy - offsetY - py - (vh * 0.5f - py) * fullScale
            val wantTx = fullTx * blend
            val wantTy = fullTy * blend

            touched[mv] = Unit
            activeOut += mv
            appliedMedia[mv] = AppliedMediaTransform(effectiveScale, wantTx, wantTy)

            if (mv.scaleX != effectiveScale) mv.scaleX = effectiveScale
            if (mv.scaleY != effectiveScale) mv.scaleY = effectiveScale
            if (mv.translationX != wantTx) mv.translationX = wantTx
            if (mv.translationY != wantTy) mv.translationY = wantTy
        }
    }

    private fun collect(
        view: View,
        out: MutableList<View>,
        scrubbers: MutableList<View>,
        videos: MutableList<View>,
        gradients: MutableList<View>,
    ) {
        if (videoContainerId != 0 && view.id == videoContainerId) {
            videos += view
            return
        }
        if (gradientId != 0 && view.id == gradientId) {
            gradients += view
            return
        }
        if (scrubberId != 0 && view.id == scrubberId) {
            scrubbers += view
        }
        val up = liftIds[view.id]
        if (up != null) {
            var target: View = view
            repeat(up) { (target.parent as? View)?.let { target = it } }
            if (target !in out) out += target
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                view.getChildAt(i)?.let { collect(it, out, scrubbers, videos, gradients) }
            }
        }
    }

    private companion object {
        const val LITHO_VIEW = "com.facebook.litho.LithoView"
        const val REEXPAND_DURATION_MS = 180L
    }
}
