package io.github.twinighted.rustifymobile.ui
import android.text.TextPaint

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import io.github.twinighted.rustifymobile.core.AppState

/**
 * Connected glass bottom tab bar with a sliding bubble.
 * Hold or drag: the bubble follows the finger, stretches (refraction) and the
 * strip behind the bar is blurred. The blur exists only while a finger is down.
 */
class GlassTabBar(context: Context) : View(context), GlassMotion.MotionAware {
    private val allLabels = arrayOf("Home", "Search", "Library", "Settings")
    private val allIcons = arrayOf("home", "search", "library", "settings")
    /** Screen indices shown, in order: 0 Home, 1 Search, 2 Library, 3 Settings (always on). */
    private var screens: List<Int> = listOf(0, 1, 2, 3)
    private val labels: List<String> get() = screens.map { allLabels[it] }
    private val icons: List<String> get() = screens.map { allIcons[it] }
    private var hideLabels = false
    private val dm = resources.displayMetrics.density

    /** Selected position in the visible tab list. */
    var selected: Int = 0
        private set
    /** Selected screen index (0..3). */
    var selectedScreen: Int = 0
        private set
    var accent: Int = Ui.WHITE
    var onSelect: ((Int) -> Unit)? = null
    /** Returns a snapshot of the content strip behind this bar (same pixel size). */
    var snapshotProvider: ((Int, Int) -> Bitmap?)? = null
    var bottomInsetPx: Int = 0

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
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
    private val blurRect = RectF()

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
    private var blurAnimator: ValueAnimator? = null
    private var blurStrength = 0f
    private var snapshot: Bitmap? = null
    private var blurNode: RenderNode? = null
    private var blurNodeDirty = true
    private val clipPath = android.graphics.Path()
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false
    private var bodyShader: LinearGradient? = null
    private var highlightShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private var bubblePaintShader: LinearGradient? = null
    private var bubbleRimShader: LinearGradient? = null
    private var cachedBubbleLeft = Float.NaN
    private var cachedBubbleRight = Float.NaN
    private var cachedBubbleAccent = 0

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
    fun setSelected(index: Int, animate: Boolean) = setSelectedScreen(index, animate)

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
        snapshot?.recycle()
        snapshot = null
        blurNode = null
        bodyShader = null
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
        val outline = AppState.settings.outlineOpacity
        val glass = AppState.settings.glassOpacity
        val clear = AppState.settings.transparentGlass
        val bubbleHidden = AppState.settings.tabBubbleTransparent
        val pulse = if (AppState.settings.bpmPulse) BpmPulse.value else 0f
        val innerLeft = barRect.left + 4f * dm
        val cw = cellWidth()

        // 1) Blurred live backdrop, only while touching.
        val bmp = snapshot
        if (touching && bmp != null && blurStrength > 0.01f) {
            val save = canvas.save()
            canvas.clipPath(clipPath)
            val offset = ((bubbleCenterX - bubbleTargetX) * 0.12f).coerceIn(-18f * dm, 18f * dm)
            blurRect.set(barRect.left + offset, barRect.top, barRect.right + offset, barRect.bottom)
            if (canvas.isHardwareAccelerated) {
                val node = blurNode ?: RenderNode("tabbar-blur").also { blurNode = it }
                if (blurNodeDirty || node.width != width || node.height != height) {
                    node.setPosition(0, 0, width, height)
                    val rec = node.beginRecording(width, height)
                    // The snapshot is captured at half size to save memory; scale it to the bar size.
                    rec.scale(width / bmp.width.toFloat(), height / bmp.height.toFloat())
                    rec.drawBitmap(bmp, 0f, 0f, null)
                    node.endRecording()
                    blurNodeDirty = false
                }
                val radius = (3f + 20f * blurStrength) * dm
                node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
                canvas.drawRenderNode(node)
            } else {
                fill.alpha = (170 * blurStrength).toInt()
                canvas.drawBitmap(bmp, null, blurRect, fill)
                fill.alpha = 255
            }
            canvas.restoreToCount(save)
        }

        // 2) Glass body. The static shaders and clip path are rebuilt only when size, accent or glass changes.
        if (bodyShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedGlass != glass || cachedOutline != outline || cachedClear != clear) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedGlass = glass; cachedOutline = outline; cachedClear = clear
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
                        Ui.withAlpha(Color.WHITE, 0.9f * outline),
                        Ui.withAlpha(Color.WHITE, 0.22f * outline),
                        Ui.withAlpha(Color.WHITE, 0.75f * outline)
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            } else {
                val topAlpha = (0.16f + glass * 0.95f).coerceIn(0.12f, 0.68f)
                bodyShader = LinearGradient(
                    0f, barRect.top, 0f, barRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.18f), topAlpha),
                        Ui.withAlpha(Ui.mix(Ui.darken(accent, 0.6f), Color.BLACK, 0.35f), topAlpha * 0.82f)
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
                        Ui.withAlpha(Color.WHITE, 0.9f * outline),
                        Ui.withAlpha(Color.WHITE, 0.20f * outline),
                        Ui.withAlpha(Ui.lighten(accent, 0.5f), 0.75f * outline)
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            }
            clipPath.reset()
            clipPath.addRoundRect(barRect, r, r, android.graphics.Path.Direction.CW)
        }
        fill.shader = bodyShader
        canvas.drawRoundRect(barRect, r, r, fill)
        fill.shader = null
        if (pulse > 0.01f) {
            glowPaint.color = Ui.withAlpha(accent, (0.22f * pulse).coerceIn(0f, 0.30f))
            val grow = (2f + 2.5f * pulse) * dm
            bubbleRect.set(barRect.left - grow, barRect.top - grow, barRect.right + grow, barRect.bottom + grow)
            canvas.drawRoundRect(bubbleRect, r + grow, r + grow, glowPaint)
        }
        // One clean bar rim; the BPM pulse only strengthens this same rim.
        rim.strokeWidth = (1.6f + 0.8f * pulse) * dm
        if (pulse > 0.01f) {
            rim.shader = null
            rim.color = Ui.mix(
                Ui.withAlpha(Color.WHITE, (0.85f * outline).coerceIn(0f, 0.9f)),
                Ui.withAlpha(accent, (0.65f * pulse * (0.35f + 0.65f * outline)).coerceIn(0f, 0.78f)),
                0.62f
            )
        } else {
            rim.shader = rimShader
        }
        canvas.drawRoundRect(barRect, r, r, rim)
        rim.shader = null
        rim.color = Color.WHITE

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
        if (!bubbleHidden) {
            glowPaint.color = Ui.withAlpha(accent, (0.22f + 0.12f * blurStrength + 0.24f * pulse + 0.12f * breath * (0.4f + glass)).coerceIn(0f, 0.60f))
            canvas.drawRoundRect(bx - bw / 2f - 3f * dm, bubbleRect.top - 3f * dm, bx + bw / 2f + 3f * dm, bubbleRect.bottom + 3f * dm, br + 3f * dm, br + 3f * dm, glowPaint)
            if (bubblePaintShader == null || cachedBubbleAccent != accent || cachedBubbleLeft != bubbleRect.left || cachedBubbleRight != bubbleRect.right) {
                cachedBubbleAccent = accent
                cachedBubbleLeft = bubbleRect.left
                cachedBubbleRight = bubbleRect.right
                bubblePaintShader = LinearGradient(
                    bubbleRect.left, bubbleRect.top, bubbleRect.right, bubbleRect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Ui.lighten(accent, 0.42f), 0.92f),
                        Ui.withAlpha(accent, 0.88f),
                        Ui.withAlpha(Ui.darken(accent, 0.22f), 0.90f)
                    ),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
                bubbleRimShader = LinearGradient(
                    bubbleRect.left, bubbleRect.top, bubbleRect.right, bubbleRect.bottom,
                    intArrayOf(Ui.withAlpha(Color.WHITE, 0.95f), Ui.withAlpha(Color.WHITE, 0.25f), Ui.withAlpha(Color.WHITE, 0.75f)),
                    null, Shader.TileMode.CLAMP
                )
            }
            bubblePaint.shader = bubblePaintShader
            canvas.drawRoundRect(bubbleRect, br, br, bubblePaint)
            bubblePaint.shader = null
        }
        // Idle slow sheen inside the active bubble (clipped to it).
        if (!bubbleHidden && idleOn && GlassMotion.ripple()) {
            val saveBubble = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(bubbleRect, br, br, android.graphics.Path.Direction.CW)
            canvas.clipPath(clipPath)
            val period = 5.2f
            val phase = (idleT % period) / period
            val sweep = bubbleRect.left - 16f * dm + (bubbleRect.width() + 32f * dm) * phase
            val band = 9f * dm
            glowPaint.color = Ui.withAlpha(Color.WHITE, (0.14f + glass * 0.16f).coerceIn(0f, 0.28f))
            canvas.save()
            canvas.rotate(-18f, bubbleRect.centerX(), bubbleRect.centerY())
            canvas.drawRect(sweep - band, bubbleRect.top - 12f * dm, sweep, bubbleRect.bottom + 12f * dm, glowPaint)
            glowPaint.color = Ui.withAlpha(Color.WHITE, (0.05f + glass * 0.06f).coerceIn(0f, 0.11f))
            canvas.drawRect(sweep - band * 2f, bubbleRect.top - 12f * dm, sweep - band, bubbleRect.bottom + 12f * dm, glowPaint)
            canvas.restore()
            canvas.restoreToCount(saveBubble)
            clipPath.reset()
            clipPath.addRoundRect(barRect, r, r, android.graphics.Path.Direction.CW)
        }
        // One clean bubble rim (no second ring or inner shimmer circle).
        if (!bubbleHidden) {
            bubbleRim.strokeWidth = (1.5f + 0.6f * pulse) * dm
            if (pulse > 0.01f) {
                bubbleRim.shader = null
                bubbleRim.color = Ui.mix(
                    Ui.withAlpha(Color.WHITE, (0.88f * outline).coerceIn(0f, 0.9f)),
                    Ui.withAlpha(accent, (0.55f * pulse).coerceIn(0f, 0.65f)),
                    0.5f
                )
            } else {
                bubbleRim.shader = bubbleRimShader
            }
            canvas.drawRoundRect(bubbleRect, br, br, bubbleRim)
            bubbleRim.shader = null
            bubbleRim.color = Color.WHITE
        }
        // Expanding light ripple from the touched tab.
        if (rippleT > 0.001f && rippleT < 0.999f) {
            val rt = rippleT.coerceIn(0f, 1f)
            val maxR = Math.max(cw, bubbleH) * 0.62f
            val rr = (10f * dm) + maxR * rt
            glowPaint.style = Paint.Style.STROKE
            glowPaint.strokeWidth = (1.8f * (1f - rt * 0.5f) + 0.4f) * dm
            glowPaint.color = Ui.withAlpha(Color.WHITE, (0.6f * (1f - rt)).coerceIn(0f, 0.62f) * (0.55f + glass * 0.6f))
            canvas.drawCircle(rippleX, rippleY, rr, glowPaint)
            glowPaint.style = Paint.Style.FILL
        }
        // Moving specular streak inside the bubble while dragging.
        if (touching && blurStrength > 0.02f) {
            val streakX = bubbleRect.left + bubbleRect.width() * 0.3f + (bubbleRect.width() * 0.4f) * blurStrength
            glowPaint.color = Ui.withAlpha(Color.WHITE, 0.20f * blurStrength)
            canvas.drawRoundRect(streakX - 10f * dm, bubbleRect.top + 4f * dm, streakX + 10f * dm, bubbleRect.bottom - 4f * dm, 10f * dm, 10f * dm, glowPaint)
        }

        // 4) Tabs. Icons and labels use the configured visible screen list.
        for (i in screens.indices) {
            val cx = innerLeft + cw * (i + 0.5f)
            val cy = barRect.centerY()
            val isSelected = i == selected
            // With the glass circle hidden, the active icon and label carry the accent
            // colour plus a soft glow, so the selected tab stays clearly readable.
            val selectedInk = if (bubbleHidden) Ui.mix(accent, Color.WHITE, 0.45f) else Color.WHITE
            val iconColor = if (isSelected) selectedInk else Ui.withAlpha(Color.WHITE, 0.72f)
            val iconY = if (hideLabels) cy else cy - 9f * dm
            if (bubbleHidden && isSelected) {
                glowPaint.color = Ui.withAlpha(accent, (0.30f + 0.12f * pulse).coerceIn(0f, 0.42f))
                canvas.drawCircle(cx, iconY, 21f * dm, glowPaint)
            }
            iconPaint.color = iconColor
            Icons.draw(canvas, icons[i], cx, iconY, 21f * dm, iconPaint)
            if (!hideLabels) {
                val selectedLabelColor = if (bubbleHidden) selectedInk else Color.WHITE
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        updateBarRect()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                touchStartX = event.x
                lastTouchX = event.x
                bubbleAnimator?.cancel()
                startBlur()
                startPressFeedback(event.x, event.y)
                moveBubble(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (touching) {
                val dx = event.x - lastTouchX
                bubbleStretch = (1f + Math.min(0.24f, Math.abs(dx) / (110f * dm))).coerceIn(1f, 1.24f)
                lastTouchX = event.x
                moveBubble(event.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (touching) {
                touching = false
                bubbleStretch = 1f
                endPressFeedback()
                endBlur()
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

    private fun startBlur() {
        val w = width
        val h = height
        if (w > 0 && h > 0 && snapshot == null) {
            snapshot = snapshotProvider?.invoke(w, h)
            blurNodeDirty = true
        }
        if (snapshot == null) return
        blurAnimator?.cancel()
        blurAnimator = ValueAnimator.ofFloat(blurStrength, 1f).apply {
            duration = GlassMotion.duration(170L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                blurStrength = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun endBlur() {
        blurAnimator?.cancel()
        blurAnimator = ValueAnimator.ofFloat(blurStrength, 0f).apply {
            duration = GlassMotion.duration(150L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                blurStrength = it.animatedValue as Float
                if (blurStrength <= 0.01f) releaseSnapshot()
                invalidate()
            }
            start()
        }
    }

    private fun releaseSnapshot() {
        snapshot?.let { if (!it.isRecycled) it.recycle() }
        snapshot = null
        blurNode = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
        GlassMotion.register(this)
        EffectSurfaces.register(this)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) cancelOneShotAnimators()
    }

    override fun onMotionStopped() {
        cancelOneShotAnimators()
        invalidate()
    }

    private fun cancelOneShotAnimators() {
        bubbleAnimator?.cancel(); bubbleAnimator = null
        pressAnimator?.cancel(); pressAnimator = null
        rippleAnimator?.cancel(); rippleAnimator = null
        blurAnimator?.cancel(); blurAnimator = null
        pressT = 0f
        rippleT = 0f
        blurStrength = 0f
        bubbleStretch = 1f
        touching = false
        releaseSnapshot()
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        GlassMotion.unregister(this)
        EffectSurfaces.unregister(this)
        cancelOneShotAnimators()
        super.onDetachedFromWindow()
    }
}
