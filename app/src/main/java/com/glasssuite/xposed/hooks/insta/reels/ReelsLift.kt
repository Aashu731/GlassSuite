package com.glasssuite.xposed.hooks.insta.reels

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.ImageView
import android.widget.TextView
import com.glasssuite.xposed.core.settings.GlassParams
import com.glasssuite.xposed.hooks.insta.IgIds
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * High-performance full-bleed Reels enhancer:
 * 1. Extends single-video `9:16` Reels (both video player and sibling thumbnail card) full-screen
 *    into the top status bar (`Y = 0`) while NEVER touching views outside `clips_viewer_view_pager`,
 *    keeping `+ | Reels | Friends` 100% visible in its native spot below the status bar & punch hole.
 * 2. Detects multi-video ad grids (e.g. 2x2 "Suggested for you · Ads" 4-tile pages) in O(1) and
 *    steps aside cleanly with zero recursive scans and restored ancestor clipping for 120 FPS scrolling.
 * 3. Caches per-page media & top-gradient scrim lookups so steady-state frames perform zero tree
 *    allocations and zero JNI `getResourceEntryName` lookups.
 * 4. Seamlessly yields to Instagram's rounded Comments mini-card when Comments opens, and smoothly
 *    re-expands on close.
 * 5. Symmetrically aligns and rounds the Reels playback progress bar (`scrubber`) inside the dock.
 */
internal class ReelsLift(private val bar: View) {

    private var pager: View? = null
    private val loc = IntArray(2)
    private val touched = WeakHashMap<View, Unit>()

    private data class SavedShadeState(
        val visibility: Int,
        val alpha: Float,
    )

    private data class CachedPageScan(
        val videoWidth: Int,
        val videoHeight: Int,
        val childCount: Int,
        val mediaRoot: View,
        val mediaViews: List<View>,
        val topShades: List<View>,
        val topOverlayHosts: List<View>,
        val surfaceOrTextureCount: Int,
    )

    private val pageScanCache = WeakHashMap<View, CachedPageScan>()
    private val savedVideoWrapperClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
    private val savedAncestorClips = WeakHashMap<ViewGroup, Pair<Boolean, Boolean>>()
    private val savedMediaClipOutlines = WeakHashMap<View, Boolean>()
    private val savedTopShadeStates = WeakHashMap<View, SavedShadeState>()
    private val savedTopShadeBackgrounds = WeakHashMap<View, Drawable?>()
    private val shadeKnockoutViews = WeakHashMap<View, Unit>()
    private val topShadeKnockoutEffect: RenderEffect by lazy {
        val shader = RuntimeShader(TOP_SHADE_KNOCKOUT_AGSL).apply {
            setFloatUniform("maxShadeY", 260f * bar.resources.displayMetrics.density)
        }
        RenderEffect.createRuntimeShaderEffect(shader, "content")
    }
    private var lastHeaderShadeScanMs = 0L
    private var lastCollectMs = 0L
    private var lastPagerChildHash = 0
    private var cachedTargets = ArrayList<View>(4)
    private var cachedScrubbers = ArrayList<View>(2)
    private var cachedVideos = ArrayList<View>(4)
    private var cachedGradients = ArrayList<View>(2)
    private var cachedExplicitTopShades = ArrayList<View>(2)
    private var cachedBottomSheetShowing = false
    private var lastBottomSheetCheckMs = 0L

    var multiVideoGridActive: Boolean = false
        private set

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
    private val dragHandleId by lazy { IgIds.id(bar, "bottom_sheet_drag_handle") }

    fun update(capsuleWindow: RectF) {
        val pager = pager?.takeIf { it.isAttachedToWindow }
            ?: IgIds.find(bar.rootView, "clips_viewer_view_pager")?.also { pager = it }
        if (pager == null || !pager.isAttachedToWindow || !pager.isShown) {
            this.pager = null
            reset()
            return
        }

        val capsuleTop = capsuleWindow.top
        pager.getLocationInWindow(loc)
        val pagerWinTop = loc[1]
        val pagerH = pager.height
        val pageBottom = pagerWinTop + pagerH
        val lift = (pageBottom - capsuleTop + GlassParams.REELS_UI_GAP_DP * bar.resources.displayMetrics.density)
            .coerceAtLeast(0f)

        val now = SystemClock.uptimeMillis()
        val pagerHash = computePagerLayoutSignature(pager)
        if (pagerHash != lastPagerChildHash || now - lastCollectMs >= 90L) {
            lastPagerChildHash = pagerHash
            lastCollectMs = now
            cachedTargets.clear()
            cachedScrubbers.clear()
            cachedVideos.clear()
            cachedGradients.clear()
            cachedExplicitTopShades.clear()
            collect(
                view = pager,
                pagerRoot = pager,
                out = cachedTargets,
                scrubbers = cachedScrubbers,
                videos = cachedVideos,
                gradients = cachedGradients,
                topShades = cachedExplicitTopShades,
            )
            // Never scroll-lift a page container or any ancestor of clips_video_container!
            cachedTargets.removeAll { t ->
                t === pager ||
                    cachedVideos.any { v -> v === t || IgIds.isAncestor(t, v) } ||
                    cachedTargets.any { o -> o !== t && IgIds.isAncestor(o, t) }
            }
        }
        val targets = cachedTargets
        val scrubbers = cachedScrubbers
        val videos = cachedVideos
        val gradients = cachedGradients
        val explicitTopShades = cachedExplicitTopShades

        val excludedHud = HashSet<View>(targets.size + scrubbers.size + gradients.size).apply {
            addAll(targets)
            addAll(scrubbers)
            addAll(gradients)
        }

        if (now - lastBottomSheetCheckMs >= 110L) {
            lastBottomSheetCheckMs = now
            cachedBottomSheetShowing = isBottomSheetShowing()
        }

        val activeMediaViews = HashSet<View>()
        var anyMiniPlayer = cachedBottomSheetShowing
        val singleVideoGroups = ArrayList<Triple<View, View, CachedPageScan>>(2)
        var visibleMultiGrid = hasVisibleMultiTileAdPage(pager, videos)

        if (GlassParams.REELS_FILL_VIDEO && videos.isNotEmpty() && !visibleMultiGrid) {
            val videosByPage = LinkedHashMap<View, MutableList<View>>(4)
            for (v in videos) {
                val page = resolveReelPage(v) ?: continue
                if (!isPageOnScreen(pager, page)) continue
                videosByPage.getOrPut(page) { ArrayList(2) }.add(v)
            }

            for ((page, pageVideos) in videosByPage) {
                if (pageVideos.size != 1) {
                    visibleMultiGrid = true
                    continue
                }
                val video = pageVideos[0]
                if (!isFullWidthSingleReel(page, video)) {
                    visibleMultiGrid = true
                    continue
                }
                val scan = getOrScanPage(page, video, excludedHud)
                if (scan.surfaceOrTextureCount >= 2) {
                    visibleMultiGrid = true
                    continue
                }
                singleVideoGroups += Triple(page, video, scan)
                for (shade in scan.topShades) {
                    suppressTopShade(shade)
                }
                for (host in scan.topOverlayHosts) {
                    applyShadeKnockout(host)
                }
                if (!anyMiniPlayer && isPageInMiniPlayer(pager, page, video, scan.mediaViews)) {
                    anyMiniPlayer = true
                }
            }
        }
        multiVideoGridActive = visibleMultiGrid

        if (!multiVideoGridActive && !anyMiniPlayer) {
            for (shade in explicitTopShades) {
                suppressTopShade(shade)
            }
            if (GlassParams.REELS_FILL_VIDEO) {
                suppressHeaderTopShade(pager)
            }
        } else if (anyMiniPlayer) {
            clearAllShadeKnockouts()
        }

        if (!GlassParams.REELS_FILL_VIDEO || multiVideoGridActive || singleVideoGroups.isEmpty()) {
            // Restore ancestor clipping immediately when a 2x2 4-ad grid is visible so HWUI quickReject culls fast!
            restoreVideoWrapperClips()
            restoreAncestorClips()
        } else if (anyMiniPlayer) {
            wasMiniPlayerActive = true
            restoreVideoWrapperClips()
            for ((_, video, scan) in singleVideoGroups) {
                releaseForMiniPlayer(video)
                for (mv in scan.mediaViews) {
                    releaseForMiniPlayer(mv)
                }
            }
        } else {
            prepareTransparentStatusBar(pager)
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

            for ((page, video, scan) in singleVideoGroups) {
                if (video !== scan.mediaRoot && video.clipToOutline) {
                    if (video !in savedMediaClipOutlines) savedMediaClipOutlines[video] = true
                    video.clipToOutline = false
                }
                fillPageMedia(page, scan.mediaViews, reExpandBlend, activeMediaViews)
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

        for (scrubber in scrubbers) {
            touched[scrubber] = Unit
            fitScrubberToCapsule(scrubber, capsuleWindow)
        }

        gradients.forEach {
            touched[it] = Unit
            stretchGradient(it, lift)
        }
    }

    private fun computePagerLayoutSignature(pager: View): Int {
        val rv = (pager as? ViewGroup)?.getChildAt(0) as? ViewGroup ?: (pager as? ViewGroup) ?: return pager.hashCode()
        var h = rv.childCount * 31 + pager.width * 17 + pager.height
        for (i in 0 until rv.childCount) {
            val c = rv.getChildAt(i) ?: continue
            h = h * 31 + System.identityHashCode(c)
        }
        return h
    }

    private fun isPageOnScreen(pager: View, page: View): Boolean {
        if (!page.isShown || page.height <= 0 || pager.height <= 0) return false
        pager.getLocationOnScreen(loc)
        val pTop = loc[1]
        val pBot = pTop + pager.height
        page.getLocationOnScreen(loc)
        val top = loc[1]
        val bot = top + page.height
        return bot > pTop + 8 && top < pBot - 8
    }

    /**
     * Detects 2x2 "Suggested for you · Ads" 4-tile grid pages even while an adjacent single-video
     * Reel is still attached in `ViewPager2`, and even when the 4 ad tiles don't use `@id/clips_video_container`!
     */
    private fun hasVisibleMultiTileAdPage(pager: View, videos: List<View>): Boolean {
        val rv = (pager as? ViewGroup)?.getChildAt(0) as? ViewGroup ?: (pager as? ViewGroup) ?: return false
        if (pager.height <= 0) return false
        pager.getLocationOnScreen(loc)
        val pTop = loc[1]
        val pBot = pTop + pager.height
        val minVisibleOverlap = (pager.height * 0.14f).roundToInt().coerceAtLeast(24)

        for (i in 0 until rv.childCount) {
            val page = rv.getChildAt(i) ?: continue
            if (!page.isShown || page.width <= 0 || page.height <= 0) continue
            page.getLocationOnScreen(loc)
            val overlap = minOf(pBot, loc[1] + page.height) - maxOf(pTop, loc[1])
            if (overlap < minVisibleOverlap) continue

            var pageVideoContainers = 0
            var narrowContainer = false
            for (v in videos) {
                if (v === page || IgIds.isAncestor(page, v)) {
                    pageVideoContainers++
                    if (!isFullWidthSingleReel(page, v)) narrowContainer = true
                }
            }
            if (pageVideoContainers >= 2 || narrowContainer) return true

            // Also count actual TextureView / SurfaceView instances inside the visible page (for Bloks/Litho 4-ad grids
            // that mount 4 TextureViews without R.id.clips_video_container!).
            if (pageVideoContainers == 0 && countMediaSurfaces(page, page.width, 0) >= 2) {
                return true
            }
        }
        return false
    }

    private fun countMediaSurfaces(v: View, pageWidth: Int, depth: Int): Int {
        if (depth > 14 || !v.isShown || v.width <= 0 || v.height <= 0) return 0
        if (v is TextureView || v is SurfaceView) {
            // A half-width (< 0.72 * pageWidth) video surface inside Reels is immediately a multi-ad tile!
            return if (pageWidth > 0 && v.width < pageWidth * 0.72f) 2 else 1
        }
        if (v is ViewGroup) {
            var total = 0
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                total += countMediaSurfaces(c, pageWidth, depth + 1)
                if (total >= 2) return total
            }
            return total
        }
        return 0
    }

    private fun isFullWidthSingleReel(page: View, video: View): Boolean {
        val pw = page.width
        val vw = video.width
        if (pw <= 0 || vw <= 0) return true
        // When Comments mini-player shrinks the single video centered horizontally, width can be < 0.72*pw,
        // so check horizontal centering AND reject off-center 2x2 tiles!
        val (ox, _) = offsetInAncestor(page, video)
        val videoCenterX = ox + vw * 0.5f
        val tolPx = (28f * bar.resources.displayMetrics.density).coerceAtLeast(12f)
        return abs(videoCenterX - pw * 0.5f) <= tolPx
    }

    private fun applyShadeKnockout(v: View) {
        val bg = v.background
        if (bg != null) {
            if (v !in savedTopShadeBackgrounds) savedTopShadeBackgrounds[v] = bg
            v.background = null
        }
        if (v !in shadeKnockoutViews) {
            shadeKnockoutViews[v] = Unit
            v.setRenderEffect(topShadeKnockoutEffect)
        }
    }

    private fun clearAllShadeKnockouts() {
        if (shadeKnockoutViews.isEmpty()) return
        for (v in shadeKnockoutViews.keys) {
            runCatching { v.setRenderEffect(null) }
        }
        shadeKnockoutViews.clear()
    }

    private fun containsMediaSurface(v: View, depth: Int = 0): Boolean {
        if (depth > 8) return false
        if (v is SurfaceView || v is TextureView || v.id == videoContainerId) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i) ?: continue
                if (containsMediaSurface(c, depth + 1)) return true
            }
        }
        return false
    }

    private fun suppressTopShade(v: View) {
        if (v is ViewGroup) {
            applyShadeKnockout(v)
            return
        }
        if (v !in savedTopShadeStates) {
            savedTopShadeStates[v] = SavedShadeState(v.visibility, v.alpha)
        }
        if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE
        if (v.alpha != 0f) v.alpha = 0f
    }

    /**
     * Eliminates the top black shade completely while keeping `+`, `Reels`, `Friends`, and friend
     * avatars 100% intact in their exact native position!
     *
     * Instagram's Reels header renders its dark top legibility gradient as an internal Litho mounted
     * drawable inside the top `LithoView` (`ComponentHost` ViewGroup with `background == null`).
     * Attaching [topShadeKnockoutEffect] strips the dark neutral scrim to `alpha = 0` on the GPU
     * on every frame (including during slight vertical drag/bounce) while preserving white text/icons
     * and opaque circular friend avatars untouched.
     */
    private fun suppressHeaderTopShade(pager: View) {
        val pagerBg = pager.background
        if (pagerBg != null) {
            if (pager !in savedTopShadeBackgrounds) savedTopShadeBackgrounds[pager] = pagerBg
            pager.background = null
        }
        for (vg in savedTopShadeBackgrounds.keys) {
            if (vg.isAttachedToWindow && vg.background != null) {
                vg.background = null
            }
        }
        for (v in savedTopShadeStates.keys) {
            if (v.isAttachedToWindow) {
                if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE
                if (v.alpha != 0f) v.alpha = 0f
            }
        }

        val now = SystemClock.uptimeMillis()
        if (now - lastHeaderShadeScanMs < 280L) return
        lastHeaderShadeScanMs = now

        val root = bar.rootView ?: return
        val rootW = root.width
        if (rootW <= 0) return
        val density = bar.resources.displayMetrics.density
        val minW = (rootW * 0.80f).roundToInt()
        val minH = (16f * density).roundToInt()
        val maxH = (340f * density).roundToInt()
        val maxTop = (104f * density).roundToInt()

        fun inspectHeaderSibling(v: View, depth: Int) {
            if (depth > 7 || !v.isShown || v === bar || v === pager || v.id == videoContainerId) return
            if (IgIds.isAncestor(v, pager) || IgIds.isAncestor(v, bar)) {
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) {
                        v.getChildAt(i)?.let { inspectHeaderSibling(it, depth + 1) }
                    }
                }
                return
            }
            if (v.id != View.NO_ID && v.id in bottomSheetIds) return

            val w = v.width
            val h = v.height
            val isChildlessLitho = v.javaClass.name == LITHO_VIEW && (v as? ViewGroup)?.childCount == 0
            if (w >= minW && (h in minH..maxH || (isChildlessLitho && h > minH))) {
                v.getLocationOnScreen(loc)
                val topY = loc[1]
                if (topY in -4..maxTop && !containsMediaSurface(v)) {
                    if (v is ViewGroup) {
                        // Apply hardware black-scrim knockout shader without hiding the ViewGroup,
                        // keeping "+ | Reels | Friends" + avatars razor-sharp and 100% visible!
                        applyShadeKnockout(v)
                        return
                    } else if (v !is TextView) {
                        val isPureScrim = (v.id != View.NO_ID && v.id in topGradientIds) ||
                            v.background is GradientDrawable ||
                            (v is ImageView && v.drawable is GradientDrawable) ||
                            (v.javaClass == View::class.java && v.background != null)
                        if (isPureScrim) {
                            suppressTopShade(v)
                        } else {
                            applyShadeKnockout(v)
                        }
                        return
                    }
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    v.getChildAt(i)?.let { inspectHeaderSibling(it, depth + 1) }
                }
            }
        }

        var anc: Any? = pager.parent
        var hops = 0
        while (anc is ViewGroup && anc !== root && hops < 5) {
            for (i in 0 until anc.childCount) {
                val child = anc.getChildAt(i) ?: continue
                if (child !== pager && child !== bar) {
                    inspectHeaderSibling(child, 0)
                }
            }
            anc = anc.parent
            hops++
        }
    }

    private fun getOrScanPage(
        page: View,
        video: View,
        excludedHud: Set<View>,
    ): CachedPageScan {
        val vw = video.width
        val vh = video.height
        val pgCount = (page as? ViewGroup)?.childCount ?: 0
        pageScanCache[page]?.let { cached ->
            if (cached.videoWidth == vw &&
                cached.videoHeight == vh &&
                cached.childCount == pgCount &&
                cached.mediaRoot.isAttachedToWindow
            ) {
                return cached
            }
        }

        val mediaRoot = promoteToMediaRoot(video, page, excludedHud)
        val mediaViews = ArrayList<View>(2)
        mediaViews += mediaRoot
        val topShades = ArrayList<View>(1)
        val topOverlayHosts = ArrayList<View>(2)
        scanPageMediaAndTopScrims(page, mediaRoot, video, excludedHud, mediaViews, topShades, topOverlayHosts)
        val surfaceCount = countMediaSurfaces(page, page.width, 0)

        return CachedPageScan(
            videoWidth = vw,
            videoHeight = vh,
            childCount = pgCount,
            mediaRoot = mediaRoot,
            mediaViews = mediaViews,
            topShades = topShades,
            topOverlayHosts = topOverlayHosts,
            surfaceOrTextureCount = surfaceCount,
        ).also { pageScanCache[page] = it }
    }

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

    /**
     * One-time cached scan INSIDE [page] (never outside `pager`, so `+ | Reels | Friends` is never touched!)
     * to locate:
     * 1. Sibling `9:16` thumbnail cards matching [mediaRoot]'s bounds.
     * 2. Un-ID'd top-of-page pure gradient scrim views (`GradientDrawable` or bare `android.view.View` scrims).
     */
    private fun scanPageMediaAndTopScrims(
        page: View,
        mediaRoot: View,
        rawVideo: View,
        excludedHud: Set<View>,
        mediaOut: MutableList<View>,
        shadeOut: MutableList<View>,
        topOverlayOut: MutableList<View>,
    ) {
        val vw = mediaRoot.width
        val vh = mediaRoot.height
        val pw = page.width
        if (vw <= 0 || vh <= 0 || pw <= 0 || page !is ViewGroup) return

        val density = bar.resources.displayMetrics.density
        val tolPx = (24f * density).roundToInt().coerceAtLeast(8)
        val minShadeW = (pw * 0.82f).roundToInt()
        val minShadeH = (16f * density).roundToInt()
        val maxShadeH = (340f * density).roundToInt()
        val maxShadeTop = (72f * density).roundToInt()
        val (rootOx, rootOy) = offsetInAncestor(page, mediaRoot)

        fun scan(node: View, depth: Int) {
            if (depth > 8 || node === mediaRoot || node === rawVideo || node in excludedHud) return
            if (IgIds.isAncestor(mediaRoot, node)) return
            if (excludedHud.any { hud -> IgIds.isAncestor(hud, node) }) return

            if (node.id != View.NO_ID && node.id in topGradientIds) {
                if (node !in shadeOut) shadeOut += node
                return
            }

            val wrapsMedia = IgIds.isAncestor(node, mediaRoot) || IgIds.isAncestor(node, rawVideo)
            val wrapsHud = excludedHud.any { hud -> IgIds.isAncestor(node, hud) }

            if (!wrapsMedia && !wrapsHud && node.width > 0 && node.height > 0) {
                val (ox, oy) = offsetInAncestor(page, node)
                val sameSize = abs(node.width - vw) <= tolPx && abs(node.height - vh) <= tolPx
                val samePos = abs(ox - rootOx) <= tolPx && abs(oy - rootOy) <= tolPx
                if (sameSize && samePos && !containsMediaSurface(node)) {
                    if (node !in mediaOut) mediaOut += node
                    return
                }

                // Top-anchored scrim check inside the Reel page: catches BOTH leaf Views AND LithoView/ComponentHost
                // top gradient overlays (which extend ViewGroup with background == null!).
                if (node.width >= minShadeW && oy in 0..maxShadeTop && !containsMediaSurface(node)) {
                    if (node !is ViewGroup && node.height in minShadeH..maxShadeH) {
                        val isPureScrim = node.background is GradientDrawable ||
                            (node is ImageView && node.drawable is GradientDrawable) ||
                            (node.javaClass == View::class.java && node.background != null)
                        if (isPureScrim) {
                            if (node !in shadeOut) shadeOut += node
                            return
                        }
                    }
                    if (node.height in minShadeH..maxShadeH || node.javaClass.name == LITHO_VIEW) {
                        if (node !in topOverlayOut) topOverlayOut += node
                        return
                    }
                }
            }

            if (node is ViewGroup) {
                for (i in 0 until node.childCount) {
                    node.getChildAt(i)?.let { scan(it, depth + 1) }
                }
            }
        }

        for (i in 0 until page.childCount) {
            page.getChildAt(i)?.let { scan(it, 0) }
        }
    }

    private fun isBottomSheetShowing(): Boolean {
        val root = bar.rootView ?: return false
        val rootH = root.height
        if (rootH <= 0) return false
        val density = bar.resources.displayMetrics.density
        val minSheetH = (64f * density).roundToInt()
        val visibleMargin = (28f * density).roundToInt()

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

        // Centered single-video mini-card check when Comments shrinks layout width/height
        if (refW > 0f && video.width > 0 && video.width < refW * 0.94f) {
            return true
        }
        if (refH > 0f && page.height > 0 && page.height < refH * 0.72f) {
            return true
        }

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
        if (scrubber.pivotX != 0f) scrubber.pivotX = 0f
        scrubber.getLocationInWindow(loc)
        val rawViewLeft = loc[0] - scrubber.translationX

        val padL = scrubber.paddingLeft.toFloat()
        val padR = scrubber.paddingRight.toFloat()
        val trackW = (sw - padL - padR).takeIf { it > sw * 0.5f } ?: sw.toFloat()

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

        // Make status bar transparent WITHOUT ever mutating `window.attributes.layoutInDisplayCutoutMode`!
        // Mutating `layoutInDisplayCutoutMode` mid-session caused WindowManager to jump `DecorView`
        // (and `+ | Reels | Friends`) upwards by `statusBarHeight` into the punch hole / status bar.
        findActivity(bar)?.window?.let { win ->
            if (configuredWindow !== win) {
                val statusBg = root.findViewById<View>(android.R.id.statusBarBackground)
                savedWindowState = SavedWindowState(
                    statusBarColor = win.statusBarColor,
                    statusBgAlpha = statusBg?.alpha,
                )
                configuredWindow = win
                win.statusBarColor = Color.TRANSPARENT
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
                if (vg.clipChildren != clips.first) vg.clipChildren = clips.first
                if (vg.clipToPadding != clips.second) vg.clipToPadding = clips.second
            }
            savedVideoWrapperClips.clear()
        }
    }

    private fun restoreAncestorClips() {
        if (savedAncestorClips.isNotEmpty()) {
            for ((vg, clips) in savedAncestorClips) {
                if (vg.clipChildren != clips.first) vg.clipChildren = clips.first
                if (vg.clipToPadding != clips.second) vg.clipToPadding = clips.second
            }
            savedAncestorClips.clear()
        }
    }

    @Suppress("DEPRECATION")
    fun reset() {
        LithoVisibleArea.clear()
        if (touched.isNotEmpty()) {
            touched.keys.toList().forEach(::restore)
        }
        pageScanCache.clear()
        appliedMedia.clear()
        multiVideoGridActive = false
        lastHeaderShadeScanMs = 0L
        lastCollectMs = 0L
        lastPagerChildHash = 0
        lastBottomSheetCheckMs = 0L
        cachedBottomSheetShowing = false
        cachedTargets.clear()
        cachedScrubbers.clear()
        cachedVideos.clear()
        cachedGradients.clear()
        cachedExplicitTopShades.clear()
        wasMiniPlayerActive = false
        miniPlayerExitAtMs = 0L
        scrubberTrackBounds.clear()
        clearAllShadeKnockouts()

        for ((v, origClip) in savedMediaClipOutlines) {
            if (v.clipToOutline != origClip) v.clipToOutline = origClip
        }
        savedMediaClipOutlines.clear()

        for ((v, origState) in savedTopShadeStates) {
            if (v.visibility != origState.visibility) v.visibility = origState.visibility
            if (v.alpha != origState.alpha) v.alpha = origState.alpha
        }
        savedTopShadeStates.clear()

        for ((vg, origBg) in savedTopShadeBackgrounds) {
            if (vg.background !== origBg) vg.background = origBg
        }
        savedTopShadeBackgrounds.clear()

        restoreVideoWrapperClips()
        restoreAncestorClips()

        val win = configuredWindow
        val winState = savedWindowState
        if (win != null && winState != null) {
            win.statusBarColor = winState.statusBarColor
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

            if (mv.clipToOutline) {
                if (mv !in savedMediaClipOutlines) {
                    savedMediaClipOutlines[mv] = true
                }
                mv.clipToOutline = false
            }

            val effectiveScale = 1f + (fullScale - 1f) * blend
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
        pagerRoot: View,
        out: MutableList<View>,
        scrubbers: MutableList<View>,
        videos: MutableList<View>,
        gradients: MutableList<View>,
        topShades: MutableList<View>,
    ) {
        val vid = view.id
        if (vid != View.NO_ID) {
            if (vid == videoContainerId) {
                videos += view
                return
            }
            if (vid == gradientId) {
                gradients += view
                return
            }
            if (vid in topGradientIds) {
                topShades += view
                return
            }
            if (vid == scrubberId) {
                scrubbers += view
            }
            val up = liftIds[vid]
            if (up != null) {
                var target: View = view
                repeat(up) {
                    val parent = target.parent as? View ?: return@repeat
                    // Never walk up into the ViewPager2, its internal RecyclerView, or the Reel page root!
                    val grand = parent.parent as? View
                    val isPagerOrRv = parent === pagerRoot ||
                        (grand === pagerRoot && parent.javaClass.name.contains("RecyclerView"))
                    val isPageRoot = grand != null &&
                        grand.parent === pagerRoot &&
                        grand.javaClass.name.contains("RecyclerView")
                    if (!isPagerOrRv && !isPageRoot) {
                        target = parent
                    }
                }
                if (target !in out) out += target
                return
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                view.getChildAt(i)?.let { collect(it, pagerRoot, out, scrubbers, videos, gradients, topShades) }
            }
        }
    }

    private companion object {
        const val LITHO_VIEW = "com.facebook.litho.LithoView"
        const val REEXPAND_DURATION_MS = 180L

        /**
         * Hardware AGSL shader that removes semi-transparent dark top legibility scrims
         * (`RGB ≈ 0..0.06, alpha < 0.85`) drawn inside Instagram's Reels header `LithoView`
         * while preserving white text/icons (`+`, `Reels`, `Friends`) and opaque circular
         * friend avatars (`alpha >= 0.88`) or colored badges with pixel-perfect edges.
         */
        const val TOP_SHADE_KNOCKOUT_AGSL = """
            uniform shader content;
            uniform float maxShadeY;
            half4 main(float2 coord) {
                half4 c = content.eval(coord);
                if (coord.y > maxShadeY || c.a <= 0.004) return c;
                float maxRgb = float(max(c.r, max(c.g, c.b)));
                float minRgb = float(min(c.r, min(c.g, c.b)));
                float chroma = maxRgb - minRgb;
                float fg = smoothstep(0.045, 0.135, maxRgb) * maxRgb;
                float keepOpaque = max(smoothstep(0.80, 0.91, float(c.a)), smoothstep(0.05, 0.16, chroma));
                float cleanAlpha = clamp(mix(fg, float(c.a), keepOpaque), 0.0, float(c.a));
                half3 cleanRgb = min(c.rgb, half3(half(cleanAlpha)));
                return half4(cleanRgb, half(cleanAlpha));
            }
        """
    }
}
