package io.github.twinighted.rustifymobile.ui
import android.text.TextPaint

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import kotlin.math.sin

/**
 * Connected glass bottom tab bar with a sliding bubble.
 * Hold or drag: one clean bubble follows the finger and glides to the selected tab.
 * No snapshot blur is captured while dragging.
 */
class GlassTabBar(context: Context) : View(context), GlassMotion.MotionAware, GlassSurface, PulseDirtyTarget {
    private val allLabels = arrayOf("Home", "Search", "Library", "Settings")
    private val allIcons = arrayOf("home", "search", "library", "settings")
    /** Screen indices shown, in order: 0 Home, 1 Search, 2 Library, 3 Settings (always on). */
    private var screens: List<Int> = listOf(0, 1, 2, 3)
    // Cached visible label and icon arrays. Rebuilt only when the tab list changes,
    // so onDraw never allocates a list on every frame.
    private var labels: Array<String> = allLabels
    private var icons: Array<String> = allIcons
    private var hideLabels = false
    private val dm = resources.displayMetrics.density

    /** Optional capture of the strip behind the dock: (w, h, left, top) in window pixels. */
    var snapshotProvider: ((Int, Int, Int, Int) -> Bitmap?)? = null

    private var stripSnapshot: Bitmap? = null
    private var stripSnapshotDirty = true
    private var stripSnapshotPending = false
    private val loc = IntArray(2)
    private var softBitmap: Bitmap? = null
    private var softSource: Bitmap? = null
    private var softDirty = true
    private var softStrength = -1f
    private val stripRefresh = Runnable {
        stripSnapshotPending = false
        stripSnapshotDirty = true
        if (RenderGate.foreground) invalidate()
    }
    private val scrollListener = ViewTreeObserver.OnScrollChangedListener {
        if (stripSnapshotPending) return@OnScrollChangedListener
        if (!AppState.settings.tabStripBlur) return@OnScrollChangedListener
        if (!RenderGate.effectsAllowed(this@GlassTabBar)) return@OnScrollChangedListener
        stripSnapshotPending = true
        postDelayed(stripRefresh, 140L)
    }

    /** Selected position in the visible tab list. */
    var selected: Int = 0
        private set
    /** Selected screen index (0..3). */
    var selectedScreen: Int = 0
        private set
    var accent: Int = Ui.WHITE
    var onSelect: ((Int) -> Unit)? = null
    var bottomInsetPx: Int = 0
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val softPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fogRect = RectF()
    private var fogShader: LinearGradient? = null
    private var fogCacheTop = Float.NaN
    private var fogCacheBottom = Float.NaN
    private var fogCacheOpacity = -1f
    private var wetShader: LinearGradient? = null
    private var wetCacheLeft = Float.NaN
    private var wetCacheTop = Float.NaN
    private var wetCacheRight = Float.NaN
    private var wetCacheBottom = Float.NaN
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        textAlign = Paint.Align.CENTER
        textSize = Ui.sp(context, 10.5f)
    }
    private val barRect = RectF()
    private val bubbleRect = RectF()

    private var bubbleCenterX = Float.NaN
    private var bubbleTargetX = Float.NaN
    private var bubbleReady = false
    private var bubbleStretch = 1f
    private var touching = false
    private var touchStartX = 0f
    private var lastTouchX = 0f

    private var bubbleAnimator: ValueAnimator? = null
    private var pressAnimator: ValueAnimator? = null
    private var rippleAnimator: ValueAnimator? = null
    private var pressT = 0f
    private var rippleT = 0f
    private var rippleX = 0f
    private var rippleY = 0f
    private val clipPath = android.graphics.Path()
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false
    private var cachedStrong = false
    private var bodyShader: LinearGradient? = null
    private var highlightShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private var bubblePaintShader: LinearGradient? = null
    private var bubbleRimShader: LinearGradient? = null
    private var bubbleSheenShader: LinearGradient? = null
    private val bubbleSheenMatrix = Matrix()
    private var cachedSheenW = 0
    private var cachedSheenBubbleW = 0f
    private var cachedSheenAlpha = -1f
    private var cachedBubbleLeft = Float.NaN
    private var cachedBubbleRight = Float.NaN
    private var cachedBubbleAccent = 0
    private var cachedSeeThrough = false

    init {
        isClickable = true
    }

    fun applyAccent(color: Int) {
        if (accent != color) {
            accent = color
            bodyShader = null
        }
        invalidate()
    }

    /**
     * Applies the bottom-bar controls and label setting. Settings (screen 3) always stays;
     * at least one of Home/Search/Library is kept. `onSelect` receives the screen index.
     */
    fun setTabConfig(home: Boolean, search: Boolean, library: Boolean, hideLabelsNow: Boolean, selectedScreenIndex: Int, animate: Boolean) {
        val next = ArrayList<Int>(4)
        if (home) next.add(0)
        if (search) next.add(1)
        if (library) next.add(2)
        next.add(3)
        val changed = next != screens
        val prevSelected = selected
        val prevScreen = selectedScreen
        screens = next
        if (changed) {
            labels = Array(next.size) { allLabels[next[it]] }
            icons = Array(next.size) { allIcons[next[it]] }
        }
        hideLabels = hideLabelsNow
        selectedScreen = selectedScreenIndex.coerceIn(0, 3)
        selected = positionForScreen(selectedScreen)
        if (changed) requestLayout()
        val selectionChanged = changed || selected != prevSelected || selectedScreen != prevScreen
        syncBubble(animate && selectionChanged)
    }

    /** Position in the visible list for a screen index; hidden screens fall back to Library, then Settings only. */
    private fun positionForScreen(screenIndex: Int): Int {
        val direct = screens.indexOf(screenIndex)
        if (direct >= 0) return direct
        val fallbacks = if (screenIndex == 2) listOf(3) else listOf(2, 3)
        for (f in fallbacks) {
            val p = screens.indexOf(f)
            if (p >= 0) return p
        }
        return screens.lastIndex.coerceAtLeast(0)
    }

    /** Selects the visible tab for a screen index (0..3). */
    fun setSelectedScreen(screenIndex: Int, animate: Boolean) {
        val prevScreen = selectedScreen
        val prevSelected = selected
        selectedScreen = screenIndex.coerceIn(0, 3)
        selected = positionForScreen(selectedScreen)
        val selectionChanged = selectedScreen != prevScreen || selected != prevSelected
        if (!selectionChanged && bubbleReady && !bubbleTargetX.isNaN() && Math.abs(bubbleTargetX - cellCenter(selected)) < 0.5f) {
            return
        }
        syncBubble(animate && selectionChanged)
    }

    /**
     * Single source of truth for the bubble position. It always aims at the
     * centre of the currently selected visible tab and keeps that spot when the
     * bar is resized or the visible tab list changes.
     */
    private fun syncBubble(animate: Boolean) {
        if (width <= 0) {
            bubbleAnimator?.cancel()
            bubbleAnimator = null
            bubbleTargetX = Float.NaN
            bubbleCenterX = Float.NaN
            bubbleReady = false
            bubbleStretch = 1f
            invalidate()
            return
        }
        updateBarRect()
        selected = positionForScreen(selectedScreen)
        val target = cellCenter(selected)
        val hadPosition = bubbleReady && !bubbleCenterX.isNaN() && !bubbleTargetX.isNaN()
        if (!hadPosition) {
            bubbleAnimator?.cancel()
            bubbleAnimator = null
            bubbleTargetX = target
            bubbleCenterX = target
            bubbleReady = true
            bubbleStretch = 1f
            invalidate()
            return
        }
        if (animate && GlassMotion.transitions() && Math.abs(bubbleCenterX - target) > 0.5f) {
            animateBubbleTo(target)
        } else if (bubbleAnimator?.isRunning == true && Math.abs(bubbleTargetX - target) < 0.5f) {
            // An animation to the same target is already running (setTabConfig then setSelectedScreen).
            invalidate()
        } else {
            bubbleAnimator?.cancel()
            bubbleAnimator = null
            bubbleTargetX = target
            bubbleCenterX = target
            bubbleStretch = 1f
            invalidate()
        }
    }

    /** Kept for existing callers: index is the screen index. */

    private val nodeProvider = object : android.view.accessibility.AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): android.view.accessibility.AccessibilityNodeInfo {
            val host = android.view.accessibility.AccessibilityNodeInfo(this@GlassTabBar)
            if (virtualViewId == android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID) {
                host.className = "android.view.ViewGroup"
                host.contentDescription = "Tabs"
                host.isEnabled = true
                for (i in labels.indices) host.addChild(this@GlassTabBar, i)
                return host
            }
            if (virtualViewId !in labels.indices) return host
            updateBarRect()
            val left = (barRect.left + 4f * dm + cellWidth() * virtualViewId).toInt()
            val top = barRect.top.toInt()
            val right = (left + cellWidth()).toInt().coerceAtLeast(left + 1)
            val bottom = barRect.bottom.toInt().coerceAtLeast(top + 1)
            val node = android.view.accessibility.AccessibilityNodeInfo()
            node.setSource(this@GlassTabBar, virtualViewId)
            node.setParent(this@GlassTabBar)
            node.packageName = this@GlassTabBar.context.packageName
            node.className = "android.widget.Button"
            node.text = labels[virtualViewId]
            node.contentDescription = labels[virtualViewId] + if (virtualViewId == selected) ", selected tab" else ", tab"
            node.isEnabled = true
            node.isClickable = true
            node.isSelected = virtualViewId == selected
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            node.setBoundsInScreen(android.graphics.Rect(loc[0] + left, loc[1] + top, loc[0] + right, loc[1] + bottom))
            node.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            return node
        }

        override fun performAction(virtualViewId: Int, action: Int, args: android.os.Bundle?): Boolean {
            if (virtualViewId in labels.indices && action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) {
                selectTabFromAccessibility(virtualViewId)
                return true
            }
            return false
        }
    }

    override fun getAccessibilityNodeProvider(): android.view.accessibility.AccessibilityNodeProvider = nodeProvider

    private fun selectTabFromAccessibility(position: Int) {
        if (position !in screens.indices) return
        val wantedScreen = screens[position]
        onSelect?.invoke(wantedScreen)
        if (selectedScreen != wantedScreen) {
            selectedScreen = wantedScreen
            selected = positionForScreen(wantedScreen)
        }
        updateBarRect()
        if (bubbleAnimator?.isRunning != true) animateBubbleTo(cellCenter(selected))
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (78f * dm).toInt() + bottomInsetPx
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        stripSnapshot = null
        stripSnapshotDirty = true
        softBitmap?.let { if (!it.isRecycled) it.recycle() }
        softBitmap = null
        softSource = null
        softDirty = true
        bodyShader = null
        fogShader = null
        wetShader = null
        bubbleReady = false
        bubbleTargetX = Float.NaN
        bubbleCenterX = Float.NaN
        bubbleAnimator?.cancel()
        bubbleAnimator = null
        updateBarRect()
        selected = positionForScreen(selectedScreen)
        syncBubble(false)
    }

    /** Keeps the bubble inside the bar and under the active tab before every draw. */
    private fun ensureBubble() {
        if (width <= 0 || height <= 0) return
        updateBarRect()
        val pos = positionForScreen(selectedScreen)
        if (pos != selected) {
            selected = pos
            syncBubble(false)
            return
        }
        val target = cellCenter(pos)
        val cw = cellWidth()
        val minX = barRect.left + 4f * dm + cw / 2f
        val maxX = barRect.right - 4f * dm - cw / 2f
        if (!bubbleReady || bubbleCenterX.isNaN() || bubbleTargetX.isNaN() || bubbleCenterX <= 0f || bubbleCenterX.isInfinite()) {
            // First layout, stale value or a zero-width pass: place the bubble under the active tab.
            bubbleAnimator?.cancel()
            bubbleAnimator = null
            bubbleTargetX = target
            bubbleCenterX = target
            bubbleReady = true
            bubbleStretch = 1f
            return
        }
        if (maxX > minX) {
            bubbleTargetX = bubbleTargetX.coerceIn(minX, maxX)
            if (!touching && bubbleAnimator?.isRunning != true) {
                bubbleCenterX = bubbleCenterX.coerceIn(minX, maxX)
                // No animation is running: the resting bubble must sit exactly on the target.
                if (Math.abs(bubbleCenterX - bubbleTargetX) > 0.5f) bubbleCenterX = bubbleTargetX
            }
        }
    }

    private fun updateBarRect() {
        val margin = 14f * dm
        barRect.set(margin, 6f * dm, width - margin, height - bottomInsetPx - 6f * dm)
    }

    private fun cellWidth(): Float = (barRect.width() - 8f * dm) / labels.size

    private fun cellCenter(index: Int): Float = barRect.left + 4f * dm + cellWidth() * (index + 0.5f)

    private fun tabIndexAt(x: Float): Int {
        if (barRect.width() <= 0) return 0
        val rel = ((x - barRect.left - 4f * dm) / cellWidth()).toInt()
        return rel.coerceIn(0, labels.size - 1)
    }

    private fun animateBubbleTo(target: Float) {
        if (width <= 0) return
        if (bubbleAnimator?.isRunning == true && !bubbleTargetX.isNaN() && Math.abs(bubbleTargetX - target) < 0.5f) {
            // Already sliding to this exact tab: let the running motion finish.
            return
        }
        bubbleAnimator?.cancel()
        bubbleAnimator = null
        bubbleTargetX = target
        if (bubbleCenterX.isNaN() || !bubbleReady) {
            bubbleCenterX = target
            bubbleReady = true
        }
        bubbleStretch = 1f
        if (!GlassMotion.transitions() || Math.abs(bubbleCenterX - target) < 0.5f) {
            // Screen transitions are off (or Animations is off): move the bubble at once.
            bubbleCenterX = target
            invalidate()
            return
        }
        val anim = ValueAnimator.ofFloat(bubbleCenterX, target).apply {
            duration = GlassMotion.duration(300L)
            interpolator = OvershootInterpolator(0.9f)
            addUpdateListener {
                bubbleCenterX = it.animatedValue as Float
                bubbleStretch = 1f
                invalidate()
            }
            start()
        }
        bubbleAnimator = anim
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        ensureBubble()
        updateBarRect()
        val r = barRect.height() / 2f
        val outline = Ui.outlineStrength(AppState.settings.outlineOpacity)
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = Ui.outlineWidth(AppState.settings.outlineOpacity)
        val strong = AppState.settings.strongerOutlines
        val rimAlpha = Ui.outlineRimAlpha(AppState.settings.outlineOpacity, strong)
        val glass = AppState.settings.glassOpacity
        val clear = AppState.settings.transparentGlass
        val seeThrough = AppState.settings.tabBubbleTransparent
        val vfxOn = AppState.settings.animations && AppState.settings.bpmPulse && AppState.settings.glassVfxMode != "off"
        val pulse = if (vfxOn) BpmPulse.value else 0f
        val pulseCol = BpmPulse.pulseColor(accent)
        val innerLeft = barRect.left + 4f * dm
        val cw = cellWidth()

        // 2) Glass body. The old drag-time snapshot blur is gone: it drew a pale
        // rectangle behind the moving bubble and made the circle look split.
        // The bar now keeps one clean bubble that glides with the finger. The static shaders and clip path are rebuilt only when size, accent or glass changes.
        if (bodyShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedGlass != glass || cachedOutline != outline || cachedClear != clear || cachedStrong != strong) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedGlass = glass; cachedOutline = outline; cachedClear = clear; cachedStrong = strong
            if (clear) {
                val topAlpha = (0.03f + glass * 0.34f).coerceIn(0.02f, 0.36f)
                bodyShader = LinearGradient(
                    0f, barRect.top, 0f, barRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, topAlpha),
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.04f), (topAlpha * 0.55f).coerceAtLeast(0.012f))
                    ),
                    null, Shader.TileMode.CLAMP
                )
                highlightShader = LinearGradient(
                    0f, barRect.top, 0f, barRect.top + barRect.height() * 0.5f,
                    intArrayOf(Ui.withAlpha(Color.WHITE, 0.22f + glass * 0.12f), Ui.withAlpha(Color.WHITE, 0f)),
                    null, Shader.TileMode.CLAMP
                )
                rimShader = LinearGradient(
                    barRect.left, barRect.top, barRect.right, barRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, rimAlpha),
                        Ui.withAlpha(Color.WHITE, (0.36f * rimAlpha).coerceIn(0f, 1f)),
                        Ui.withAlpha(Color.WHITE, (0.88f * rimAlpha).coerceIn(0f, 1f))
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            } else {
                val topAlpha = (0.14f + glass * 0.34f).coerceIn(0.10f, 0.40f)
                bodyShader = LinearGradient(
                    0f, barRect.top, 0f, barRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.18f), topAlpha),
                        Ui.withAlpha(Ui.mix(Ui.lighten(accent, 0.25f), Color.WHITE, 0.10f), topAlpha * 0.72f)
                    ),
                    null, Shader.TileMode.CLAMP
                )
                highlightShader = LinearGradient(
                    0f, barRect.top, 0f, barRect.top + barRect.height() * 0.5f,
                    intArrayOf(Ui.withAlpha(Color.WHITE, 0.20f), Ui.withAlpha(Color.WHITE, 0f)),
                    null, Shader.TileMode.CLAMP
                )
                rimShader = LinearGradient(
                    barRect.left, barRect.top, barRect.right, barRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, rimAlpha),
                        Ui.withAlpha(Color.WHITE, (0.34f * rimAlpha).coerceIn(0f, 1f)),
                        Ui.withAlpha(Ui.lighten(accent, 0.5f), (0.86f * rimAlpha).coerceIn(0f, 1f))
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            }
            clipPath.reset()
            clipPath.addRoundRect(barRect, r, r, android.graphics.Path.Direction.CW)
        }
        // AB glass: one cached light translucent gradient and one cached soft top
        // edge, drawn straight into the rounded bar. No liquid lens, no RenderEffect
        // and no dark box behind the bar. The optional "Blur strip behind tab bar"
        // switch (off by default) adds one tiny cached frosted backdrop clipped to
        // the pill; when it is off, no capture or blur work runs at all.
        val fxAllowed = RenderGate.effectsAllowed(this)
        val blurStrength = AppState.settings.tabBlurStrength.coerceIn(0f, 1f)
        val stripBlur = AppState.settings.tabStripBlur && blurStrength > 0.001f && snapshotProvider != null
        if (!stripBlur) {
            stripSnapshot = null
            softBitmap?.let { if (!it.isRecycled) it.recycle() }
            softBitmap = null
            softSource = null
            stripSnapshotDirty = true
            softDirty = true
        }
        if (stripBlur && fxAllowed) {
            if ((stripSnapshot == null || stripSnapshotDirty || stripSnapshot?.isRecycled == true)) {
                getLocationInWindow(loc)
                val bw = barRect.width().toInt().coerceAtLeast(1)
                val bh = barRect.height().toInt().coerceAtLeast(1)
                val fresh = runCatching {
                    snapshotProvider?.invoke(bw, bh, loc[0] + barRect.left.toInt(), loc[1] + barRect.top.toInt())
                }.getOrNull()
                stripSnapshotDirty = false
                if (fresh != null) {
                    stripSnapshot = fresh
                    softDirty = true
                }
            }
            val snap = stripSnapshot
            if (snap != null && !snap.isRecycled) {
                if (softDirty || softSource !== snap || softStrength != blurStrength || softBitmap?.isRecycled == true) {
                    softDirty = false
                    softSource = snap
                    softStrength = blurStrength
                    softBitmap?.let { if (!it.isRecycled) it.recycle() }
                    val div = 1f + 6f * blurStrength
                    val tw = maxOf(8, (snap.width / div).toInt())
                    val th = maxOf(4, (snap.height / div).toInt())
                    softBitmap = runCatching { Bitmap.createScaledBitmap(snap, tw, th, true) }.getOrNull()
                }
                val soft = softBitmap
                if (soft != null && !soft.isRecycled) {
                    val saveFrost = canvas.save()
                    canvas.clipPath(clipPath)
                    softPaint.alpha = 255
                    canvas.drawBitmap(soft, null, barRect, softPaint)
                    canvas.restoreToCount(saveFrost)
                }
            }
        }
        fill.shader = bodyShader
        canvas.drawRoundRect(barRect, r, r, fill)
        fill.shader = highlightShader
        canvas.drawRoundRect(barRect, r, r, fill)
        fill.shader = null
        // Fog and wet-glass sheen live only inside the dock pill: clipped to the
        // rounded bar, so nothing rectangular shows outside the pill.
        drawPillFog(canvas, r)
        drawPillWetGlass(canvas, r)
        if (fxAllowed && (pulse > 0.01f || strong)) {
            glowPaint.color = Ui.withAlpha(if (pulse > 0.001f) pulseCol else accent, (0.10f * pulse + if (strong) 0.10f else 0f).coerceIn(0f, 0.24f))
            val grow = (1.5f + 1.0f * pulse) * dm
            bubbleRect.set(barRect.left - grow, barRect.top - grow, barRect.right + grow, barRect.bottom + grow)
            canvas.drawRoundRect(bubbleRect, r + grow, r + grow, glowPaint)
        }
        // One thin clean bar rim. The white glass gradient always stays underneath;
        // the beat adds a smooth song-colour glow and tint on top. No shader switch
        // at a threshold, so the dock bar never blinks between frames.
        val barStroke = (if (strong) 1.3f else 0.95f) * dm * outlineWidth
        if (fxAllowed && pulse > 0.001f) {
            rim.shader = null
            rim.strokeWidth = (barStroke + 1.0f * dm * outlineWidth).coerceAtMost(3.2f * dm)
            val aura = 0.55f * dm * outlineWidth
            rim.color = Ui.withAlpha(pulseCol, ((0.32f + 0.12f * outlineExtra) * pulse).coerceIn(0f, 0.56f))
            canvas.drawRoundRect(barRect.left - aura, barRect.top - aura, barRect.right + aura, barRect.bottom + aura, r + aura, r + aura, rim)
        }
        rim.strokeWidth = barStroke + 0.05f * pulse * dm
        rim.shader = rimShader
        canvas.drawRoundRect(barRect, r, r, rim)
        rim.shader = null
        if (fxAllowed && pulse > 0.001f) {
            rim.color = Ui.withAlpha(pulseCol, (0.56f * pulse).coerceIn(0f, 0.68f))
            canvas.drawRoundRect(barRect, r, r, rim)
        }
        rim.color = Color.WHITE

        // Optional full-rim song-colour glow around the dock outline only.
        DockGlow.draw(canvas, barRect, r, dm, accent, this)

        // 3) Sliding bubble (accent glass) under the active tab.
        val idleOn = GlassMotion.enabled()
        val idleT = GlassMotion.timeSec
        val breath = if (idleOn && GlassMotion.press()) 0.5f + 0.5f * Math.sin((idleT * 1.55f).toDouble()).toFloat() else 0f
        val bubbleW = cw - 8f * dm
        val bubbleH = barRect.height() - 12f * dm
        val bx = bubbleCenterX
        val bw = bubbleW * bubbleStretch * (1f - 0.06f * pressT)
        val bh = bubbleH * (1f - 0.10f * pressT)
        val bcy = barRect.top + 6f * dm + bubbleH / 2f
        bubbleRect.set(bx - bw / 2f, bcy - bh / 2f, bx + bw / 2f, bcy + bh / 2f)
        val br = bh / 2f
        // The optional dock effect is a soft beat glow on the active bubble only.
        // Icons and bubble size never move on the beat, so the dock stays steady.
        val dockBeat = if (AppState.settings.vfxDockBounce) pulse else 0f
        val glowAlpha = if (seeThrough) (0.06f + 0.05f * dockBeat).coerceIn(0f, 0.14f)
        else (0.16f + 0.14f * dockBeat + 0.06f * breath * (0.4f + glass)).coerceIn(0f, 0.40f)
        if (fxAllowed) {
            glowPaint.color = Ui.withAlpha(if (dockBeat > 0.001f) pulseCol else accent, glowAlpha)
            canvas.drawRoundRect(bx - bw / 2f - 1.5f * dm, bubbleRect.top - 1.5f * dm, bx + bw / 2f + 1.5f * dm, bubbleRect.bottom + 1.5f * dm, br + 1.5f * dm, br + 1.5f * dm, glowPaint)
        }
        if (bubblePaintShader == null || cachedBubbleAccent != accent || cachedBubbleLeft != bubbleRect.left || cachedBubbleRight != bubbleRect.right || cachedSeeThrough != seeThrough) {
            cachedBubbleAccent = accent
            cachedBubbleLeft = bubbleRect.left
            cachedBubbleRight = bubbleRect.right
            cachedSeeThrough = seeThrough
            bubblePaintShader = if (seeThrough) {
                // Transparent mode: a see-through glass circle, never an opaque disc.
                LinearGradient(
                    bubbleRect.left, bubbleRect.top, bubbleRect.right, bubbleRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, 0.14f),
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.25f), 0.08f),
                        Ui.withAlpha(Color.WHITE, 0.05f)
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    bubbleRect.left, bubbleRect.top, bubbleRect.right, bubbleRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Ui.lighten(accent, 0.42f), 0.92f),
                        Ui.withAlpha(accent, 0.88f),
                        Ui.withAlpha(Ui.darken(accent, 0.22f), 0.90f)
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            }
            bubbleRimShader = LinearGradient(
                bubbleRect.left, bubbleRect.top, bubbleRect.right, bubbleRect.bottom,
                intArrayOf(
                    Ui.withAlpha(Color.WHITE, if (seeThrough) 0.62f else 0.95f),
                    Ui.withAlpha(Color.WHITE, if (seeThrough) 0.14f else 0.25f),
                    Ui.withAlpha(if (seeThrough) Ui.lighten(accent, 0.4f) else Color.WHITE, if (seeThrough) 0.48f else 0.75f)
                ),
                null, Shader.TileMode.CLAMP
            )
        }
        bubblePaint.shader = bubblePaintShader
        canvas.drawRoundRect(bubbleRect, br, br, bubblePaint)
        bubblePaint.shader = null
        // Idle slow sheen inside the active bubble: a soft moving gradient drawn
        // directly in the rounded bubble rect (no clip path, no rotation).
        if (!seeThrough && idleOn && GlassMotion.ripple() && bubbleRect.width() > 0f) {
            val period = 5.2f
            val phase = ((idleT % period) / period).coerceIn(0.02f, 0.98f)
            val sheenAlpha = (0.14f + glass * 0.16f).coerceIn(0f, 0.28f)
            val bwFull = bubbleRect.width()
            if (bubbleSheenShader == null || cachedSheenW != width || cachedSheenBubbleW != bwFull || cachedSheenAlpha != sheenAlpha) {
                cachedSheenW = width; cachedSheenBubbleW = bwFull; cachedSheenAlpha = sheenAlpha
                bubbleSheenShader = LinearGradient(
                    0f, 0f, bwFull, 0f,
                    intArrayOf(Color.TRANSPARENT, Ui.withAlpha(Color.WHITE, sheenAlpha), Color.TRANSPARENT),
                    floatArrayOf(0.34f, 0.5f, 0.66f), Shader.TileMode.CLAMP
                )
            }
            bubbleSheenMatrix.setTranslate(bubbleRect.left + (phase - 0.5f) * bwFull, 0f)
            bubbleSheenShader?.setLocalMatrix(bubbleSheenMatrix)
            glowPaint.shader = bubbleSheenShader
            canvas.drawRoundRect(bubbleRect, br, br, glowPaint)
            glowPaint.shader = null
        }
        // One thin bubble rim (no second ring or inner shimmer circle). Same stable
        // layering as the bar rim: gradient first, song-colour breath on top.
        val bubbleStroke = (if (strong) 1.15f else 0.9f) * dm * outlineWidth
        bubbleRim.strokeWidth = bubbleStroke + 0.05f * pulse * dm
        bubbleRim.shader = bubbleRimShader
        canvas.drawRoundRect(bubbleRect, br, br, bubbleRim)
        bubbleRim.shader = null
        if (fxAllowed && pulse > 0.001f) {
            bubbleRim.color = Ui.withAlpha(pulseCol, (0.56f * pulse).coerceIn(0f, 0.68f))
            canvas.drawRoundRect(bubbleRect, br, br, bubbleRim)
        }
        bubbleRim.color = Color.WHITE
        // Expanding light ripple from the touched tab.
        if (!seeThrough && rippleT > 0.001f && rippleT < 0.999f) {
            val rt = rippleT.coerceIn(0f, 1f)
            val maxR = Math.max(cw, bubbleH) * 0.62f
            val rr = (10f * dm) + maxR * rt
            glowPaint.style = Paint.Style.STROKE
            glowPaint.strokeWidth = (1.8f * (1f - rt * 0.5f) + 0.4f) * dm
            glowPaint.color = Ui.withAlpha(Color.WHITE, (0.6f * (1f - rt)).coerceIn(0f, 0.62f) * (0.55f + glass * 0.6f))
            canvas.drawCircle(rippleX, rippleY, rr, glowPaint)
            glowPaint.style = Paint.Style.FILL
        }
        // 4) Tabs. Icons and labels use the configured visible screen list.
        for (i in screens.indices) {
            val cx = innerLeft + cw * (i + 0.5f)
            val cy = barRect.centerY()
            val isSelected = i == selected
            // Transparent mode keeps a see-through circle, so the active tab uses
            // lighter ink for readability without any solid disc or radial blob.
            val selectedInk = if (seeThrough) Ui.mix(accent, Color.WHITE, 0.45f) else Color.WHITE
            val iconColor = if (isSelected) selectedInk else Ui.withAlpha(Color.WHITE, 0.72f)
            val iconY = if (hideLabels) cy else cy - 9f * dm
            iconPaint.color = iconColor
            // Dock icons stay perfectly still: no scale, lift or beat redraw, so
            // they can never look like a flicker glitch.
            Icons.draw(canvas, icons[i], cx, iconY, 21f * dm, iconPaint)
            if (!hideLabels) {
                val selectedLabelColor = if (seeThrough) selectedInk else Color.WHITE
                val base = if (isSelected) selectedLabelColor else Ui.withAlpha(Color.WHITE, 0.68f)
                val s = AppState.settings
                val pulse = if (s.animations && s.bpmPulse && s.pulseAllText) BpmPulse.value else 0f
                textPaint.color = if (pulse > 0.01f) Ui.mix(base, Color.WHITE, 0.38f * pulse) else base
                val baseline = cy + 19f * dm
                if (pulse > 0.01f) {
                    val save = canvas.save()
                    val k = 1f + 0.028f * pulse
                    canvas.scale(k, k, cx, baseline - 6f * dm)
                    canvas.drawText(labels[i], cx, baseline, textPaint)
                    canvas.restoreToCount(save)
                } else {
                    canvas.drawText(labels[i], cx, baseline, textPaint)
                }
            }
        }
    }

    /** Soft fog and slow wisps drawn only inside the rounded dock pill. */
    private fun drawPillFog(canvas: Canvas, r: Float) {
        if (!DockFog.enabled || barRect.width() <= 1f || barRect.height() <= 1f) return
        val opacity = DockFog.opacity.coerceIn(0f, 1f)
        if (opacity <= 0.001f) return
        if (fogShader == null || fogCacheTop != barRect.top || fogCacheBottom != barRect.bottom || fogCacheOpacity != opacity) {
            fogCacheTop = barRect.top
            fogCacheBottom = barRect.bottom
            fogCacheOpacity = opacity
            fogShader = LinearGradient(
                0f, barRect.top, 0f, barRect.bottom,
                intArrayOf(
                    Ui.withAlpha(0xFFEAF3FA.toInt(), 0f),
                    Ui.withAlpha(0xFFEAF3FA.toInt(), 0.10f * opacity),
                    Ui.withAlpha(0xFFEAF3FA.toInt(), 0.18f * opacity)
                ),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
        }
        val save = canvas.save()
        canvas.clipPath(clipPath)
        fogPaint.shader = fogShader
        canvas.drawRect(barRect, fogPaint)
        fogPaint.shader = null
        // Slow drifting wisps, kept inside the same rounded clip.
        val t = DockFog.timeSec
        for (i in 0 until 3) {
            val phase = (t * (0.045f + i * 0.012f) + i * 0.37f) % 1f
            val cx = barRect.left - 80f * dm + phase * (barRect.width() + 160f * dm)
            val cy = barRect.bottom - (12f + i * 9f) * dm
            val rx = (120f + i * 36f) * dm
            val ry = (14f + i * 4f) * dm
            fogPaint.color = Ui.withAlpha(0xFFEAF4FF.toInt(), (0.055f * opacity * (0.55f + 0.45f * sin(phase * 6.2832f))).coerceIn(0f, 1f))
            fogRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
            canvas.drawOval(fogRect, fogPaint)
        }
        canvas.restoreToCount(save)
    }

    /** Soft wet-glass reflection drawn only inside the rounded dock pill. */
    private fun drawPillWetGlass(canvas: Canvas, r: Float) {
        if (!DockFog.wet || barRect.width() <= 1f || barRect.height() <= 1f) return
        if (wetShader == null || wetCacheLeft != barRect.left || wetCacheTop != barRect.top ||
            wetCacheRight != barRect.right || wetCacheBottom != barRect.bottom) {
            wetCacheLeft = barRect.left; wetCacheTop = barRect.top; wetCacheRight = barRect.right; wetCacheBottom = barRect.bottom
            wetShader = LinearGradient(
                barRect.left, barRect.top, barRect.right, barRect.bottom,
                intArrayOf(
                    Ui.withAlpha(0xFFEAF7FF.toInt(), 0f),
                    Ui.withAlpha(0xFFEAF7FF.toInt(), 0.10f),
                    Ui.withAlpha(0xFFEAF7FF.toInt(), 0f),
                    Ui.withAlpha(0xFFDCEEFF.toInt(), 0.05f)
                ),
                floatArrayOf(0f, 0.34f, 0.72f, 1f), Shader.TileMode.CLAMP
            )
        }
        val save = canvas.save()
        canvas.clipPath(clipPath)
        fill.shader = wetShader
        canvas.drawRoundRect(barRect, r, r, fill)
        fill.shader = null
        canvas.restoreToCount(save)
    }

    /** Visible glass bar bounds for weather drops (excludes bottom inset). */
    override fun surfaceBounds(out: RectF): Boolean {
        if (width <= 0 || height <= 0) return false
        updateBarRect()
        out.set(barRect)
        return out.width() > 2f && out.height() > 2f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        updateBarRect()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                touchStartX = event.x
                lastTouchX = event.x
                bubbleAnimator?.cancel()
                if (AppState.settings.hapticEverywhere) {
                    runCatching { BeatHaptic.tick() }
                }
                startPressFeedback(event.x, event.y)
                moveBubble(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (touching) {
                lastTouchX = event.x
                // Keep one clean bubble: no stretch, no split, no snapshot blob.
                bubbleStretch = 1f
                moveBubble(event.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (touching) {
                touching = false
                bubbleStretch = 1f
                endPressFeedback()
                val target = if (event.actionMasked == MotionEvent.ACTION_UP) tabIndexAt(event.x) else selected
                val wasTap = Math.abs(event.x - touchStartX) < 12f * dm
                if (target != selected && target in screens.indices && (wasTap || Math.abs(event.x - touchStartX) > 24f * dm)) {
                    // Let the host switch tabs first with animate=true; it moves the
                    // bubble from where it is now. Only fall back when no host answered.
                    val wantedScreen = screens[target]
                    onSelect?.invoke(wantedScreen)
                    if (selectedScreen != wantedScreen) {
                        selectedScreen = wantedScreen
                        selected = positionForScreen(wantedScreen)
                    }
                }
                if (bubbleAnimator?.isRunning != true) animateBubbleTo(cellCenter(selected))
            }
        }
        return true
    }

    private fun startPressFeedback(x: Float, y: Float) {
        pressAnimator?.cancel()
        if (GlassMotion.press()) {
            pressAnimator = ValueAnimator.ofFloat(pressT, 1f).apply {
                duration = GlassMotion.duration(90L)
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    pressT = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            pressT = 0f
        }
        if (GlassMotion.ripple()) {
            rippleAnimator?.cancel()
            rippleX = x
            rippleY = y
            rippleT = 0.001f
            rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = GlassMotion.duration(460L)
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    rippleT = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    private fun endPressFeedback() {
        pressAnimator?.cancel()
        if (!GlassMotion.press()) {
            pressT = 0f
            invalidate()
            return
        }
        pressAnimator = ValueAnimator.ofFloat(pressT, 0f).apply {
            duration = GlassMotion.duration(170L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pressT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun moveBubble(x: Float) {
        val cw = cellWidth()
        if (cw <= 0f) return
        val minX = barRect.left + 4f * dm + cw / 2f
        val maxX = barRect.right - 4f * dm - cw / 2f
        bubbleCenterX = x.coerceIn(minX, maxX)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) {
            val s = AppState.settings
            s.animations && s.bpmPulse && (s.glassVfxMode != "off" || s.pulseAllText)
        }
        BpmPulse.registerGlow(this) { AppState.settings.animations && AppState.settings.dockGlow }
        GlassMotion.register(this)
        EffectSurfaces.register(this)
        viewTreeObserver.addOnScrollChangedListener(scrollListener)
        stripSnapshotDirty = true
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) cancelOneShotAnimators() else stripSnapshotDirty = true
    }

    /** Marks the optional frosted strip behind the dock for one fresh capture. */
    fun invalidateSnapshot() {
        stripSnapshotDirty = true
        if (RenderGate.foreground) invalidate()
    }

    override fun onMotionStopped() {
        removeCallbacks(stripRefresh)
        stripSnapshotPending = false
        cancelOneShotAnimators()
        if (RenderGate.foreground) invalidate()
    }

    /** The beat pulse changes only the dock bar rim and bubble glow. */
    override fun pulseDirtyRect(out: android.graphics.Rect): Boolean {
        if (width <= 0 || height <= 0) return false
        updateBarRect()
        val pad = (8f * dm).toInt()
        val top = maxOf(0, barRect.top.toInt() - pad)
        val bottom = minOf(height, barRect.bottom.toInt() + pad)
        out.set(0, top, width, bottom)
        return bottom > top
    }

    /** The dock idle frame only changes while breathing or bubble sheen is enabled. */
    override fun needsIdleFrame(): Boolean = GlassMotion.press() || GlassMotion.ripple()

    private fun cancelOneShotAnimators() {
        bubbleAnimator?.cancel(); bubbleAnimator = null
        pressAnimator?.cancel(); pressAnimator = null
        rippleAnimator?.cancel(); rippleAnimator = null
        pressT = 0f
        rippleT = 0f
        bubbleStretch = 1f
        touching = false
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        BpmPulse.unregisterGlow(this)
        GlassMotion.unregister(this)
        EffectSurfaces.unregister(this)
        cancelOneShotAnimators()
        removeCallbacks(stripRefresh)
        stripSnapshotPending = false
        runCatching { viewTreeObserver.removeOnScrollChangedListener(scrollListener) }
        stripSnapshot = null
        softBitmap?.let { if (!it.isRecycled) it.recycle() }
        softBitmap = null
        super.onDetachedFromWindow()
    }
}
