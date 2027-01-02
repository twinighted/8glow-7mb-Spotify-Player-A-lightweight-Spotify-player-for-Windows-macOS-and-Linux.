package io.github.twinighted.rustifymobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic

/**
 * Rounded liquid-glass pill button with glow and a bright rim. Works as a round
 * icon button (circle) or a text pill.
 *
 * Motion (all controlled by Settings > Animations and stopped when off, paused,
 * hidden or screen off):
 * - press squish to 0.84, release overshoot to 1.08 then settle;
 * - glow burst peaking near half opacity;
 * - expanding, fading light ripple ring;
 * - play <-> pause icon morph with a glow burst;
 * - next/prev directional kick;
 * - like/star pop and pink active state;
 * - idle slow sheen sweep, gentle glow breathing and soft rim shimmer.
 */
class GlassButton(context: Context) : View(context), GlassMotion.MotionAware, GlassSurface {
    var iconName: String? = null
        set(value) {
            val old = field
            field = value
            if (old != value) {
                if ((old == "play" || old == "pause") && (value == "play" || value == "pause")) {
                    startIconMorph(old, value)
                } else {
                    morphT = 1f
                }
                invalidate()
            }
        }
    var text: String? = null
    var filled: Boolean = false
    var active: Boolean = false
        set(value) {
            val old = field
            field = value
            if (old != value) {
                if (value && isLikeIcon()) startPop()
                invalidate()
            }
        }
    var accent: Int = Ui.WHITE
    var glyphDp: Float = 22f
    var sizeDp: Float = 56f
    var textSp: Float = 15f
    var glowDp: Float = 5f
    var action: (() -> Unit)? = null
    /** Optional hold action (for hold-to-pick on the sleep timer button). */
    var onLongAction: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private var longPressFired = false
    private var downRawX = 0f
    private var downRawY = 0f
    private val longPressRunnable = Runnable {
        if (!isEnabled) return@Runnable
        longPressFired = true
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onLongAction?.invoke()
    }
    private val longPressSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var pressT = 0f
    private var burstT = 0f
    private var burstStrength = 1f
    private var burstPeak = 0f
    private var rippleT = 0f
    private var popT = 0f
    private var kickX = 0f
    private var morphT = 1f
    private var morphFrom: String? = null
    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedFilled = false
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false
    private var cachedStable = false
    private var cachedStrong = false
    /** Text-only chips always draw a stable rounded pill with no moving sheen. */
    private var stablePill = false
    private var bodyShader: LinearGradient? = null
    private var highlightShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private var sheenShader: LinearGradient? = null
    private val sheenMatrix = Matrix()
    private var cachedSheenW = 0
    private var cachedSheenH = 0
    private var cachedSheenAlpha = -1f
    private var pressAnimator: ValueAnimator? = null
    private var releaseAnimator: ValueAnimator? = null
    private var burstAnimator: ValueAnimator? = null
    private var rippleAnimator: ValueAnimator? = null
    private var popAnimator: ValueAnimator? = null
    private var kickAnimator: ValueAnimator? = null
    private var morphAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
    }

    fun configure(icon: String?, label: String?, size: Float, filled: Boolean = false, accent: Int = Ui.GREEN, glyph: Float = 22f) {
        this.iconName = icon
        this.text = label
        this.sizeDp = size
        this.filled = filled
        this.accent = accent
        this.glyphDp = glyph
        stablePill = icon == null && !label.isNullOrEmpty()
        requestLayout()
        invalidate()
    }

    fun setAccentColor(color: Int) {
        if (accent != color) {
            accent = color
            invalidate()
        }
    }

    fun setActiveState(on: Boolean) {
        if (active != on) active = on
    }

    private fun isLikeIcon(): Boolean = iconName == "heart" || iconName == "star"

    private fun effectiveAccent(): Int {
        if (active && isLikeIcon() && iconName != null) return PINK
        return accent
    }

    /** Directional kick used by next/prev; also public for any directional button. */
    fun kick(dir: Int) {
        if (!GlassMotion.skip() || dir == 0) return
        kickAnimator?.cancel()
        val distance = 5f * density * dir
        kickAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlassMotion.duration(240L)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                // Out fast, spring back with a small overshoot.
                kickX = if (t < 0.32f) {
                    distance * (t / 0.32f)
                } else {
                    val back = (t - 0.32f) / 0.68f
                    distance * (1f - back) + Math.sin(back * Math.PI).toFloat() * (-distance * 0.16f)
                }
                invalidate()
            }
            start()
        }
    }

    /** Like pop: quick 1 -> 1.22 -> 1 bounce. */
    private fun startPop() {
        if (!GlassMotion.press()) return
        popAnimator?.cancel()
        popAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlassMotion.duration(360L)
            addUpdateListener {
                popT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun startIconMorph(from: String, to: String) {
        morphFrom = from
        if (!GlassMotion.play()) {
            morphT = 1f
            return
        }
        morphAnimator?.cancel()
        morphT = 0f
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlassMotion.duration(260L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                morphT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        // The morph glow is part of glass press & glow, so it also respects that switch.
        startBurst(0.9f)
    }

    private fun startBurst(strength: Float = 1f) {
        if (!GlassMotion.press()) return
        startBurstCore(strength)
    }

    private fun startBurstCore(strength: Float) {
        burstAnimator?.cancel()
        burstStrength = strength
        burstAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlassMotion.duration(420L)
            addUpdateListener {
                burstT = it.animatedValue as Float
                burstPeak = Math.sin(burstT.coerceIn(0f, 1f) * Math.PI).toFloat() * 0.5f * burstStrength
                invalidate()
            }
            start()
        }
    }

    private fun startRipple() {
        if (!GlassMotion.ripple()) return
        rippleAnimator?.cancel()
        rippleT = 0f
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

    private fun startSquish() {
        pressAnimator?.cancel()
        releaseAnimator?.cancel()
        if (!GlassMotion.press()) {
            pressT = 1f
            scaleX = 1f
            scaleY = 1f
            return
        }
        pressAnimator = ValueAnimator.ofFloat(pressT, 1f).apply {
            duration = GlassMotion.duration(90L)
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pressT = it.animatedValue as Float
                val s = 1f - 0.16f * pressT
                scaleX = s
                scaleY = s
                invalidate()
            }
            start()
        }
    }

    private fun releaseSquish(overshoot: Boolean) {
        pressAnimator?.cancel()
        releaseAnimator?.cancel()
        if (!GlassMotion.press()) {
            pressT = 0f
            scaleX = 1f
            scaleY = 1f
            invalidate()
            return
        }
        releaseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GlassMotion.duration(280L)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                pressT = (1f - t).coerceAtLeast(0f)
                val start = 1f - 0.16f * pressT.coerceAtLeast(0f)
                val s = when {
                    !overshoot -> start + (1f - start) * t
                    t < 0.38f -> start + (1.08f - start) * (t / 0.38f)
                    else -> 1.08f + (1f - 1.08f) * ((t - 0.38f) / 0.62f)
                }
                scaleX = s
                scaleY = s
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dm = density
        val h = (sizeDp * dm).toInt() + paddingTop + paddingBottom
        val width: Int = if (text.isNullOrEmpty()) {
            h
        } else {
            textPaint.textSize = Ui.sp(context, textSp * Ui.textScale)
            val tw = textPaint.measureText(text) + (if (iconName != null) glyphDp * dm + 8f * dm else 0f)
            (tw + 44f * dm).toInt().coerceAtLeast(h)
        }
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val dm = density
        val glow = glowDp * dm
        val left = paddingLeft + glow
        val top = paddingTop + glow
        val right = width - paddingRight - glow
        val bottom = height - paddingBottom - glow
        if (right <= left || bottom <= top) return
        val radius = (bottom - top) / 2f
        val settings = AppState.settings
        val outline = Ui.outlineStrength(settings.outlineOpacity)
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = Ui.outlineWidth(settings.outlineOpacity)
        val strong = settings.strongerOutlines
        val rimAlpha = Ui.outlineRimAlpha(settings.outlineOpacity, strong)
        val glass = settings.glassOpacity
        val clear = settings.transparentGlass
        val pulse = if (settings.animations && settings.bpmPulse) BpmPulse.value else 0f
        val acc = effectiveAccent()
        // The beat rim and aura use the soft song-palette colour when known.
        val pulseCol = BpmPulse.pulseColor(acc)
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        // Pulse is a fine glow and thin rim breath only. Buttons never change size
        // or turn on/off with the beat, so the layout stays calm and clean.
        val popScale = (1f + 0.12f * Math.sin(popT.coerceIn(0f, 1f) * Math.PI).toFloat())
        val transformed = Math.abs(kickX) > 0.01f || Math.abs(popScale - 1f) > 0.001f
        if (transformed) {
            canvas.save()
            canvas.translate(width / 2f + kickX, height / 2f)
            canvas.scale(popScale, popScale)
            canvas.translate(-width / 2f, -height / 2f)
        }
        val maxOuter = (minOf(cx, cy) - 0.5f * dm) / popScale
        val maxGrow = (maxOuter - radius).coerceAtLeast(0f)
        val idleOn = GlassMotion.enabled()
        val breath = if (idleOn && GlassMotion.press()) 0.5f + 0.5f * kotlin.math.sin(GlassMotion.timeSec * 1.55f) else 0f
        val overlayScale = 0.45f + glass * 0.85f

        // ---- Soft glow/bloom: layered translucent rounded rects (cheap, no blur pass). ----
        // Glass VFX level: normal adds a richer glow, insane adds a much wider bloom,
        // off keeps only the bare button body.
        val vfxMode = settings.glassVfxMode
        val vfxBoost = when (vfxMode) {
            "insane" -> 1.85f
            "off" -> 0f
            else -> 1.18f
        }
        val burstGlow = if (burstT > 0.001f && burstT < 0.999f) burstPeak * overlayScale else 0f
        val breathGlow = breath * (if (filled || active) 0.24f else 0.12f) * overlayScale
        val glowBoost = (if (strong) 1.25f else 1f) * (1f + 0.30f * outlineExtra)
        val glowActive = RenderGate.effectsAllowed(this) && vfxBoost > 0f && (filled || active || pressT > 0.01f || pulse > 0.001f || burstGlow > 0.005f || breathGlow > 0.005f || strong)
        if (glowActive) {
            val strength = ((if (filled) 0.45f else 0.18f) + pressT * 0.40f + (if (active) 0.20f else 0f) +
                pulse * 0.34f + burstGlow + breathGlow * 0.7f) * vfxBoost * glowBoost
            val layers = if (vfxMode == "insane" || strong) 2 else 1
            for (i in layers downTo 1) {
                // Fine glow: a tight halo close to the rim, never a fat chunky ring.
                val grow = (glow * (0.20f + i * 0.24f) * (1f + pulse * 0.10f + burstT * 0.20f) * (if (vfxMode == "insane") 1.18f else 1f)).coerceAtMost(maxGrow)
                rect.set(left - grow, top - grow, right + grow, bottom + grow)
                val glowCol = if (pulse > 0.001f && !(filled || active)) pulseCol else acc
                glowPaint.color = Ui.withAlpha(glowCol, (0.12f * strength * (3 - i).coerceAtLeast(1) / 2f).coerceIn(0f, if (vfxMode == "insane") 0.52f else 0.40f))
                glowPaint.style = Paint.Style.FILL
                canvas.drawRoundRect(rect, radius + grow, radius + grow, glowPaint)
            }
        }

        if (bodyShader == null || cachedW != width || cachedH != height || cachedAccent != acc || cachedFilled != filled || cachedGlass != glass || cachedOutline != outline || cachedClear != clear || cachedStable != stablePill || cachedStrong != strong) {
            cachedW = width; cachedH = height; cachedAccent = acc; cachedFilled = filled; cachedGlass = glass; cachedOutline = outline; cachedClear = clear; cachedStable = stablePill; cachedStrong = strong
            val baseTop: Int
            val baseMid: Int
            val baseBottom: Int
            val topAlpha: Float
            val bottomAlpha: Float
            if (stablePill && !filled) {
                // Chips keep one clear rounded glass pill behind the label in every mode:
                // never see-through, never a moving tilted band or sliver.
                baseTop = Ui.mix(acc, Color.WHITE, 0.20f)
                baseMid = Ui.mix(acc, Color.BLACK, 0.22f)
                baseBottom = Ui.darken(acc, 0.38f)
                topAlpha = 0.66f
                bottomAlpha = 0.54f
            } else if (clear && !filled && !(active && isLikeIcon())) {
                // Clear glass: no song-colour tint or frost, only a faint white sheen and bright rim.
                baseTop = Color.WHITE
                baseMid = Ui.mix(Color.WHITE, acc, 0.05f)
                baseBottom = Color.WHITE
                topAlpha = (0.035f + glass * 0.30f).coerceIn(0.02f, 0.34f)
                bottomAlpha = (0.015f + glass * 0.14f).coerceIn(0.01f, 0.18f)
            } else {
                baseTop = if (filled) Ui.lighten(acc, 0.42f) else Ui.mix(acc, Color.WHITE, 0.10f)
                baseMid = if (filled) acc else Ui.mix(acc, Color.BLACK, 0.16f)
                baseBottom = if (filled) Ui.darken(acc, 0.28f) else Ui.darken(acc, 0.45f)
                topAlpha = if (filled) 0.96f else (0.30f + glass * 1.15f).coerceIn(0.12f, 0.86f)
                bottomAlpha = if (filled) 0.92f else (0.14f + glass * 0.9f).coerceIn(0.08f, 0.72f)
            }
            bodyShader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(Ui.withAlpha(baseTop, topAlpha), Ui.withAlpha(baseMid, (topAlpha + bottomAlpha) / 2f), Ui.withAlpha(baseBottom, bottomAlpha)),
                floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP
            )
            val highlightTop = when {
                filled -> 0.34f
                clear -> 0.24f + glass * 0.24f
                else -> 0.20f + glass * 0.3f
            }
            highlightShader = LinearGradient(
                left, top, left, top + (bottom - top) * 0.5f,
                intArrayOf(Ui.withAlpha(Color.WHITE, highlightTop), Ui.withAlpha(Color.WHITE, 0f)),
                null, Shader.TileMode.CLAMP
            )
            rimShader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(
                    Ui.withAlpha(Color.WHITE, rimAlpha),
                    Ui.withAlpha(Color.WHITE, (0.34f * rimAlpha).coerceIn(0f, 1f)),
                    Ui.withAlpha(if (clear && !filled) Color.WHITE else Ui.lighten(acc, 0.5f), (0.86f * rimAlpha).coerceIn(0f, 1f))
                ),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
            )
        }
        rect.set(left, top, right, bottom)
        // One soft glass fill. No inset second pill, circle or ring behind the button.
        fillPaint.shader = bodyShader
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        fillPaint.shader = null

        // ---- Idle slow sheen / light sweep across the glass. ----
        // A soft moving gradient inside the exact pill rect: no clip path and no
        // rotation, so rapid pulse redraws can never turn it into tilted shards.
        if (!stablePill && idleOn && GlassMotion.ripple() && width > 0) {
            val period = 5.5f
            val phase = ((GlassMotion.timeSec % period) / period).coerceIn(0.02f, 0.98f)
            val sheenAlpha = (0.085f + glass * 0.10f).coerceIn(0f, 0.22f)
            val faceW = right - left
            if (faceW > 0f) {
                if (sheenShader == null || cachedSheenW != width || cachedSheenH != height || cachedSheenAlpha != sheenAlpha) {
                    cachedSheenW = width; cachedSheenH = height; cachedSheenAlpha = sheenAlpha
                    sheenShader = LinearGradient(
                        0f, 0f, faceW, 0f,
                        intArrayOf(Color.TRANSPARENT, Ui.withAlpha(Color.WHITE, sheenAlpha), Color.TRANSPARENT),
                        floatArrayOf(0.34f, 0.5f, 0.66f), Shader.TileMode.CLAMP
                    )
                }
                // Move the fixed sheen band with a local matrix: no Gradient object per frame.
                sheenMatrix.setTranslate(left + (phase - 0.5f) * faceW, 0f)
                sheenShader?.setLocalMatrix(sheenMatrix)
                fillPaint.shader = sheenShader
                rect.set(left, top, right, bottom)
                canvas.drawRoundRect(rect, radius, radius, fillPaint)
                fillPaint.shader = null
            }
        }

        // One thin rim. The white glass gradient is always drawn first, then a
        // song-colour glow and tint sit on top with alpha tied to the beat. Nothing
        // switches shader at a threshold, so buttons never blink or pop on the beat.
        rect.set(left, top, right, bottom)
        val baseStroke = (if (strong) 1.25f else 0.95f) * dm * outlineWidth
        if (pulse > 0.001f) {
            // Tight aura just outside the edge; clamped inside the view padding.
            rimPaint.shader = null
            rimPaint.strokeWidth = (baseStroke + 1.1f * dm * outlineWidth).coerceAtMost(3.2f * dm)
            val auraRect = 0.55f * dm * outlineWidth
            rimPaint.color = Ui.withAlpha(pulseCol, ((0.34f + 0.12f * outlineExtra) * pulse).coerceIn(0f, 0.56f))
            canvas.drawRoundRect(left - auraRect, top - auraRect, right + auraRect, bottom + auraRect, radius + auraRect, radius + auraRect, rimPaint)
        }
        rimPaint.strokeWidth = baseStroke + 0.06f * pulse * dm
        rimPaint.shader = rimShader
        canvas.drawRoundRect(rect, radius, radius, rimPaint)
        rimPaint.shader = null
        if (pulse > 0.001f) {
            rimPaint.color = Ui.withAlpha(pulseCol, (0.58f * pulse).coerceIn(0f, 0.70f))
            canvas.drawRoundRect(rect, radius, radius, rimPaint)
        }
        rimPaint.color = Color.WHITE

        if (pressT > 0.01f) {
            fillPaint.color = Ui.withAlpha(Color.WHITE, 0.10f * pressT)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }

        // ---- One-shot ripple ring: thin light ring expanding and fading. ----
        if (rippleT > 0.001f && rippleT < 0.999f) {
            val t = rippleT.coerceIn(0f, 1f)
            val grow = ((glow * 1.1f + radius * 0.18f) * t).coerceAtMost(maxGrow)
            rect.set(left - grow, top - grow, right + grow, bottom + grow)
            rimPaint.color = Ui.withAlpha(Color.WHITE, (0.62f * (1f - t)).coerceIn(0f, 0.65f) * (0.55f + glass * 0.6f))
            rimPaint.strokeWidth = (0.9f * (1f - t * 0.55f) + 0.25f) * dm
            canvas.drawRoundRect(rect, radius + grow, radius + grow, rimPaint)
        }

        // ---- Foreground: icon and/or text. ----
        val iconColor = if (active && isLikeIcon()) PINK else if (filled) Ui.readableOn(acc) else Color.WHITE
        iconPaint.color = Ui.withAlpha(iconColor, if (isEnabled) 1f else 0.4f)
        iconPaint.shader = null
        val hasIcon = !iconName.isNullOrEmpty()
        val hasText = !text.isNullOrEmpty()
        val textPulse = if (AppState.settings.bpmPulse && AppState.settings.pulseAllText) pulse else 0f
        if (hasIcon && hasText) {
            textPaint.textSize = Ui.sp(context, textSp * Ui.textScale)
            textPaint.color = Ui.withAlpha(iconColor, if (isEnabled) 1f else 0.4f)
            val iconSize = glyphDp * dm
            val gap = 8f * dm
            val tw = textPaint.measureText(text)
            val total = iconSize + gap + tw
            val startX = cx - total / 2f
            drawIcon(canvas, startX + iconSize / 2f, cy, iconSize * 0.86f, iconPaint)
            val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
            if (textPulse > 0.01f) {
                val tx = startX + iconSize + gap + tw / 2f
                canvas.save()
                canvas.scale(1f + 0.028f * textPulse, 1f + 0.028f * textPulse, tx, cy)
                canvas.drawText(text!!, tx, baseline, textPaint)
                canvas.restore()
            } else {
                canvas.drawText(text!!, startX + iconSize + gap + tw / 2f, baseline, textPaint)
            }
        } else if (hasIcon) {
            drawIcon(canvas, cx, cy, glyphDp * dm, iconPaint)
        } else if (hasText) {
            textPaint.textSize = Ui.sp(context, textSp * Ui.textScale)
            textPaint.color = Ui.withAlpha(iconColor, if (isEnabled) 1f else 0.4f)
            val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
            if (textPulse > 0.01f) {
                canvas.save()
                canvas.scale(1f + 0.028f * textPulse, 1f + 0.028f * textPulse, cx, cy)
                canvas.drawText(text!!, cx, baseline, textPaint)
                canvas.restore()
            } else {
                canvas.drawText(text!!, cx, baseline, textPaint)
            }
        }
        if (transformed) canvas.restore()
    }

    /** Visible pill bounds for weather drops: the glass face, not the glow padding. */
    override fun surfaceBounds(out: RectF): Boolean {
        if (width <= 0 || height <= 0) return false
        val glow = glowDp * density
        val faceL = paddingLeft + glow
        val faceT = paddingTop + glow
        val faceR = width - paddingRight - glow
        val faceB = height - paddingBottom - glow
        if (faceR - faceL <= 2f || faceB - faceT <= 2f) return false
        // Match onDraw so sticky drops ride the button's kick and pop animations.
        val popScale = (1f + 0.12f * Math.sin(popT.coerceIn(0f, 1f) * Math.PI).toFloat())
        val cx = width / 2f
        val cy = height / 2f
        val sx = scaleX
        val sy = scaleY
        val left = cx + sx * (cx + kickX + popScale * (faceL - cx) - cx)
        val top = cy + sy * (cy + popScale * (faceT - cy) - cy)
        val right = cx + sx * (cx + kickX + popScale * (faceR - cx) - cx)
        val bottom = cy + sy * (cy + popScale * (faceB - cy) - cy)
        out.set(left, top, right, bottom)
        return out.width() > 2f && out.height() > 2f
    }

    private fun drawIcon(canvas: Canvas, cx: Float, cy: Float, size: Float, paint: Paint) {
        val current = iconName ?: return
        if (morphT >= 0.999f || morphFrom == null) {
            Icons.draw(canvas, current, cx, cy, size, paint, active)
            return
        }
        // Play <-> pause morph: old icon squashes away, new icon pops in with a soft overshoot.
        val t = morphT.coerceIn(0f, 1f)
        val from = morphFrom ?: current
        val save = canvas.save()
        if (t < 0.5f) {
            val p = t / 0.5f
            val sx = 1f - 0.45f * p
            val sy = 1f - 0.15f * p
            val oldAlpha = (paint.alpha * (1f - p)).toInt()
            canvas.scale(sx, sy, cx, cy)
            paint.alpha = oldAlpha.coerceIn(0, 255)
            Icons.draw(canvas, from, cx, cy, size, paint, active)
        } else {
            val p = (t - 0.5f) / 0.5f
            val over = 1f + 0.12f * Math.sin(p * Math.PI).toFloat()
            val sx = 0.6f + 0.4f * p
            val sy = 0.6f + 0.4f * p
            val newAlpha = (paint.alpha * p).toInt()
            canvas.scale(sx * over, sy * over, cx, cy)
            paint.alpha = newAlpha.coerceIn(0, 255)
            Icons.draw(canvas, current, cx, cy, size, paint, active)
        }
        canvas.restoreToCount(save)
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                longPressFired = false
                downRawX = event.rawX
                downRawY = event.rawY
                startSquish()
                if (onLongAction != null) {
                    removeCallbacks(longPressRunnable)
                    postDelayed(longPressRunnable, 450L)
                }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (onLongAction != null && Math.abs(event.rawX - downRawX) + Math.abs(event.rawY - downRawY) > longPressSlop) {
                    removeCallbacks(longPressRunnable)
                }
            }
            android.view.MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                val inside = event.x >= 0 && event.x <= width && event.y >= 0 && event.y <= height
                if (longPressFired) {
                    longPressFired = false
                    releaseSquish(overshoot = false)
                } else {
                    releaseSquish(overshoot = inside)
                    if (inside) performClick()
                }
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                longPressFired = false
                releaseSquish(overshoot = false)
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        val handled = super.performClick()
        if (AppState.settings.hapticEverywhere) runCatching { BeatHaptic.tick() }
        clickFeedback()
        action?.invoke()
        return handled || action != null
    }

    private fun clickFeedback() {
        startBurst(1f)
        startRipple()
        if (iconName == "next") kick(1) else if (iconName == "prev") kick(-1)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
        GlassMotion.register(this)
        EffectSurfaces.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        GlassMotion.unregister(this)
        EffectSurfaces.unregister(this)
        cancelAnimators()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) cancelAnimators()
    }

    private val visibleCheck = android.graphics.Rect()

    /** A button scrolled off-screen stops its one-shot motion at once. */
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (isAttachedToWindow && !getGlobalVisibleRect(visibleCheck)) cancelAnimators()
    }

    override fun onMotionStopped() {
        cancelAnimators()
        if (RenderGate.foreground) invalidate()
    }

    /** Idle sheen and breathing only draw when those effects are enabled. */
    override fun needsIdleFrame(): Boolean = GlassMotion.press() || GlassMotion.ripple()

    private fun cancelAnimators() {
        removeCallbacks(longPressRunnable)
        longPressFired = false
        pressAnimator?.cancel(); pressAnimator = null
        releaseAnimator?.cancel(); releaseAnimator = null
        burstAnimator?.cancel(); burstAnimator = null
        rippleAnimator?.cancel(); rippleAnimator = null
        popAnimator?.cancel(); popAnimator = null
        kickAnimator?.cancel(); kickAnimator = null
        morphAnimator?.cancel(); morphAnimator = null
        pressT = 0f
        burstT = 0f
        burstPeak = 0f
        rippleT = 0f
        popT = 0f
        kickX = 0f
        morphT = 1f
        scaleX = 1f
        scaleY = 1f
        translationX = 0f
        translationY = 0f
    }

    companion object {
        const val PINK = 0xFFFF5FA2.toInt()
    }
}
