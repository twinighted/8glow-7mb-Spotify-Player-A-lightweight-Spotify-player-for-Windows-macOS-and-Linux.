package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import io.github.twinighted.rustifymobile.core.ImageLoader

/**
 * Frosted glass mini player pill that floats just above the bottom tab bar.
 *
 * Left: rounded cover thumb. Middle: bold title and artist. Right: play/pause and
 * next. A thin progress line runs along the bottom edge. The pill is tinted with
 * the song colour only as a soft glow from the artwork and blurs the content
 * behind it (captured half-size through [snapshotProvider]).
 *
 * During the full-player close/open motion the thumb is drawn by the player's
 * cover art overlay. MainActivity sets [thumbHidden] and [morphProgress] so the
 * glass pill forms around the arriving art instead of popping in.
 */
class MiniPlayerBar(context: Context) : View(context) {
    var onOpen: (() -> Unit)? = null
    var onPlayPause: (() -> Unit)? = null
    var onNext: (() -> Unit)? = null
    /** Optional double tap on the pill body when the setting is on. */
    var onDoubleTapNext: (() -> Unit)? = null
    /** Double tap on the small cover likes or unlikes the song without opening the player. */
    var onDoubleTapLike: (() -> Unit)? = null
    private var likeFlashLiked: Boolean? = null
    private val clearLikeFlash = Runnable { likeFlashLiked = null; invalidate() }

    /** Short cheap heart confirmation over the mini cover after a double tap. */
    fun flashLike(liked: Boolean) {
        likeFlashLiked = liked
        invalidate()
        tapHandler.removeCallbacks(clearLikeFlash)
        tapHandler.postDelayed(clearLikeFlash, 520L)
    }
    private val tapHandler = Handler(Looper.getMainLooper())
    private var pendingOpen: Runnable? = null
    private var lastBodyTapMs = 0L
    private var lastBodyTapX = 0f
    private var lastBodyTapY = 0f

    /** Captures the page strip behind the pill: (width, height, topInRootPx) -> bitmap. */
    var snapshotProvider: ((Int, Int, Int) -> Bitmap?)? = null

    var accent: Int = Color.WHITE
        private set
    var thumbHidden: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var morphProgress: Float = 1f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (field != v) {
                field = v
                invalidate()
            }
        }

    private val dm = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val art = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rail = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Ui.font(context), Typeface.BOLD)
        textSize = Ui.sp(context, 14.5f)
        color = Color.WHITE
    }
    private val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        textSize = Ui.sp(context, 12f)
        color = Ui.withAlpha(Color.WHITE, 0.68f)
    }

    private val pill = RectF()
    private val drawPill = RectF()
    private val thumb = RectF()
    private val progressRail = RectF()
    private val progressFill = RectF()
    private val playZone = RectF()
    private val nextZone = RectF()
    private val clip = Path()
    private val matrix = Matrix()
    private val loc = IntArray(2)
    private var fillPillShader: LinearGradient? = null
    private var sheenPillShader: LinearGradient? = null
    private var thumbShader: LinearGradient? = null
    private var cachedFillL = Float.NaN
    private var cachedFillT = Float.NaN
    private var cachedFillR = Float.NaN
    private var cachedFillB = Float.NaN
    private var cachedFillGlass = -1f
    private var cachedFillClear = false
    private var cachedSheenL = Float.NaN
    private var cachedSheenT = Float.NaN
    private var cachedSheenB = Float.NaN
    private var cachedThumbL = Float.NaN
    private var cachedThumbT = Float.NaN
    private var cachedThumbR = Float.NaN
    private var cachedThumbB = Float.NaN
    private var cachedThumbAccent = 0

    private var title: String = ""
    private var artist: String = ""
    private var artUrl: String = ""
    private var playing: Boolean = false
    private var positionMs: Long = 0L
    private var durationMs: Long = 0L
    private var bitmap: Bitmap? = null
    private var bitmapShader: BitmapShader? = null
    private var loadedUrl: String = ""
    private var requestedUrl: String = ""
    private var snapshot: Bitmap? = null
    private var snapshotTried: Boolean = false
    private var softBitmap: Bitmap? = null
    private var pressed: Boolean = false
    private var downZone: Int = 0

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Mini player"
    }

    fun update(newTitle: String, newArtist: String, newArtUrl: String, isPlaying: Boolean, newAccent: Int, posMs: Long, durMs: Long) {
        if (title != newTitle || artist != newArtist) {
            title = newTitle
            artist = newArtist
        }
        if (artUrl != newArtUrl) {
            artUrl = newArtUrl
            bitmap = null
            bitmapShader = null
            loadedUrl = ""
            requestedUrl = ""
            invalidateSnapshot()
        }
        accent = newAccent
        playing = isPlaying
        positionMs = posMs.coerceAtLeast(0L)
        durationMs = durMs.coerceAtLeast(0L)
        invalidate()
        contentDescription = when {
            title.isEmpty() -> "Mini player"
            else -> "Now playing: $title by $artist. ${if (playing) "Playing" else "Paused"}. Tap to open the player."
        }
        loadArtIfNeeded()
    }

    fun currentBitmap(): Bitmap? = bitmap

    /** Fills the mini title/artist geometry for the shared morph text. */
    internal fun fillMorphState(state: MorphState) {
        if (width <= 0 || height <= 0) return
        computeRects()
        getLocationInWindow(loc)
        val textLeft = thumb.right + 10f * dm
        val textRight = playZone.left - 6f * dm
        state.miniTitleX = loc[0] + textLeft
        state.miniTitleY = loc[1] + pill.centerY() - 2.5f * dm
        state.miniArtistY = loc[1] + pill.centerY() + 14f * dm
        state.miniTitleSize = titlePaint.textSize
        state.miniArtistSize = artistPaint.textSize
        state.miniMaxW = (textRight - textLeft).coerceAtLeast(10f)
        if (state.title.isEmpty()) state.title = title.ifEmpty { "Nothing playing" }
        if (state.artist.isEmpty()) state.artist = artist
        state.hasMini = true
    }

    /** Drops the cached blurred backdrop when the page behind changes. */
    fun invalidateSnapshot() {
        snapshot?.let { if (!it.isRecycled) it.recycle() }
        snapshot = null
        softBitmap?.let { if (!it.isRecycled) it.recycle() }
        softBitmap = null
        snapshotTried = false
        invalidate()
    }

    /** Thumb rectangle in window coordinates; used as the full-player cover morph target. */
    fun thumbRectInWindow(out: RectF): Boolean {
        computeRects()
        if (width <= 0 || height <= 0 || thumb.width() <= 0f) return false
        getLocationInWindow(loc)
        out.set(loc[0] + thumb.left, loc[1] + thumb.top, loc[0] + thumb.right, loc[1] + thumb.bottom)
        return true
    }

    private fun computeRects() {
        val w = width.toFloat()
        val h = height.toFloat()
        // 5 dp side margin leaves room for the 2 dp glow and the whole-pill beat
        // scale (1%) so the rim/glow is never clipped at the screen edges, even
        // on wide tablet-width views.
        pill.set(5f * dm, 4f * dm, w - 5f * dm, h - 4f * dm)
        val side = 44f * dm
        val left = pill.left + 10f * dm
        val top = pill.centerY() - side / 2f
        thumb.set(left, top, left + side, top + side)
        val iconSize = 44f * dm
        val nextCx = pill.right - 26f * dm
        val playCx = nextCx - 44f * dm
        val cy = pill.centerY()
        nextZone.set(nextCx - iconSize / 2f, cy - iconSize / 2f, nextCx + iconSize / 2f, cy + iconSize / 2f)
        playZone.set(playCx - iconSize / 2f, cy - iconSize / 2f, playCx + iconSize / 2f, cy + iconSize / 2f)
        progressRail.set(thumb.right + 10f * dm, pill.bottom - 10f * dm, playZone.left - 8f * dm, pill.bottom - 6f * dm)
    }

    private fun loadArtIfNeeded() {
        val url = artUrl
        if (url.isEmpty() || url == loadedUrl) return
        if (url == requestedUrl) return
        requestedUrl = url
        ImageLoader.get(url, 160) { bmp ->
            if (requestedUrl == url && artUrl == url) {
                bitmap = bmp
                bitmapShader = bmp?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
                invalidate()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (66f * dm).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateSnapshot()
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        computeRects()
        val s = AppState.settings
        val outline = Ui.outlineStrength(s.outlineOpacity)
        val outlineExtra = (outline - 1f).coerceIn(0f, 1f)
        val outlineWidth = Ui.outlineWidth(s.outlineOpacity)
        val glass = s.glassOpacity
        val p = if (thumbHidden) morphProgress else 1f
        // Keep the cover and play/next controls drawn at all times. During the
        // full-player open/close morph the pill shape still forms around the art,
        // but the thumb and controls never vanish for a frame.
        // Pulse is a fine rim/glow breath only; the pill never changes size or
        // turns on/off with the beat, so it stays calm and clean.
        val pillBeat = if (s.animations && s.bpmPulse) BpmPulse.value else 0f
        val pulseCol = BpmPulse.pulseColor(accent)
        val strong = s.strongerOutlines
        val rimAlpha = Ui.outlineRimAlpha(s.outlineOpacity, strong)

        // Pill forms around the thumb when p < 1: starts as a small rounded square
        // at the thumb and grows into the full pill rect (left/right/bottom edges
        // interpolate independently, so at p = 1 it matches the real pill exactly).
        val startL = thumb.left - 3f * dm
        val startT = thumb.top - 2f * dm
        val startR = thumb.right + 3f * dm
        val startB = thumb.bottom + 2f * dm
        drawPill.set(
            startL + (pill.left - startL) * p,
            startT + (pill.top - startT) * p,
            startR + (pill.right - startR) * p,
            startB + (pill.bottom - startB) * p
        )
        val fullH = pill.height()
        val r = 14f * dm + (fullH / 2f - 14f * dm) * p

        val fxAllowed = RenderGate.effectsAllowed(this)
        // 1) Fine song-colour glow close behind the pill.
        if (fxAllowed) {
            glow.color = Ui.withAlpha(accent, (0.10f + 0.06f * pillBeat + if (strong) 0.08f else 0f).coerceIn(0f, 0.24f))
            val pillGrow = (1.2f + 0.5f * pillBeat) * dm
            canvas.drawRoundRect(drawPill.left - pillGrow, drawPill.top - pillGrow, drawPill.right + pillGrow, drawPill.bottom + pillGrow, r + pillGrow, r + pillGrow, glow)
        }

        // 2) Blurred live backdrop clipped to the pill.
        var save = canvas.save()
        clip.reset()
        clip.addRoundRect(drawPill, r, r, Path.Direction.CW)
        canvas.clipPath(clip)
        if (fxAllowed && !snapshotTried) {
            snapshotTried = true
            getLocationInWindow(loc)
            snapshot = runCatching { snapshotProvider?.invoke(width, height, loc[1]) }.getOrNull()
            softBitmap?.let { if (!it.isRecycled) it.recycle() }
            softBitmap = null
        }
        val bmp = snapshot
        if (fxAllowed && bmp != null && !bmp.isRecycled) {
            // Cheap cached frosted backdrop: one tiny bilinear downsample drawn back
            // through the rounded clip. No RenderNode or RenderEffect, so beating
            // redraws never glitch the pill shape.
            val soft = softBitmap ?: runCatching {
                Bitmap.createScaledBitmap(bmp, maxOf(2, width / 22), maxOf(2, height / 22), true)
            }.getOrNull()?.also { softBitmap = it }
            if (soft != null && !soft.isRecycled) {
                matrix.reset()
                matrix.setScale(width / soft.width.toFloat(), height / soft.height.toFloat())
                shaderFill(soft, matrix)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
                fill.shader = null
            }
        }

        // 3) Neutral frosted glass fill (never green; song colour only as the glow/thumb/progress).
        val topAlpha = if (s.transparentGlass) (0.10f + glass * 0.34f).coerceIn(0.08f, 0.42f)
        else (0.30f + glass * 0.55f).coerceIn(0.22f, 0.66f)
        if (fillPillShader == null || cachedFillL != drawPill.left || cachedFillT != drawPill.top ||
            cachedFillR != drawPill.right || cachedFillB != drawPill.bottom ||
            cachedFillGlass != glass || cachedFillClear != s.transparentGlass) {
            cachedFillL = drawPill.left; cachedFillT = drawPill.top; cachedFillR = drawPill.right; cachedFillB = drawPill.bottom
            cachedFillGlass = glass; cachedFillClear = s.transparentGlass
            fillPillShader = LinearGradient(
                drawPill.left, drawPill.top, drawPill.right, drawPill.bottom,
                intArrayOf(
                    Ui.withAlpha(Color.WHITE, topAlpha),
                    Ui.withAlpha(Color.BLACK, (0.26f + glass * 0.22f).coerceIn(0.20f, 0.46f))
                ),
                null, Shader.TileMode.CLAMP
            )
        }
        if (sheenPillShader == null || cachedSheenL != drawPill.left || cachedSheenT != drawPill.top || cachedSheenB != drawPill.bottom) {
            cachedSheenL = drawPill.left; cachedSheenT = drawPill.top; cachedSheenB = drawPill.bottom
            sheenPillShader = LinearGradient(
                drawPill.left, drawPill.top, drawPill.left, drawPill.top + drawPill.height() * 0.5f,
                intArrayOf(Ui.withAlpha(Color.WHITE, 0.18f.coerceIn(0f, 0.2f)), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
        }
        fill.shader = fillPillShader
        fill.alpha = 255
        canvas.drawRoundRect(drawPill, r, r, fill)
        fill.shader = null
        fill.alpha = 255
        sheen.shader = sheenPillShader
        canvas.drawRoundRect(drawPill, r, r, sheen)
        sheen.shader = null
        canvas.restoreToCount(save)

        // 4) Art thumb. Hidden while the shared morph cover is on screen.
        if (!thumbHidden) run {
            val saveThumb = canvas.save()
            clip.reset()
            clip.addRoundRect(thumb, 12f * dm, 12f * dm, Path.Direction.CW)
            canvas.clipPath(clip)
            val b = bitmap
            val sh = bitmapShader
            if (b != null && sh != null && !b.isRecycled) {
                val scale = maxOf(thumb.width() / b.width, thumb.height() / b.height)
                matrix.reset()
                matrix.setScale(scale, scale)
                matrix.postTranslate(thumb.centerX() - b.width * scale / 2f, thumb.centerY() - b.height * scale / 2f)
                sh.setLocalMatrix(matrix)
                art.shader = sh
                canvas.drawRect(thumb, art)
                art.shader = null
            } else {
                if (thumbShader == null || cachedThumbL != thumb.left || cachedThumbT != thumb.top ||
                    cachedThumbR != thumb.right || cachedThumbB != thumb.bottom || cachedThumbAccent != accent) {
                    cachedThumbL = thumb.left; cachedThumbT = thumb.top; cachedThumbR = thumb.right; cachedThumbB = thumb.bottom; cachedThumbAccent = accent
                    thumbShader = LinearGradient(thumb.left, thumb.top, thumb.right, thumb.bottom, intArrayOf(Ui.lighten(accent, 0.3f), Ui.darken(accent, 0.4f)), null, Shader.TileMode.CLAMP)
                }
                fill.shader = thumbShader
                canvas.drawRect(thumb, fill)
                fill.shader = null
                iconPaint.color = Ui.withAlpha(Color.WHITE, 0.65f)
                Icons.draw(canvas, "music", thumb.centerX(), thumb.centerY(), thumb.width() * 0.42f, iconPaint)
            }
            canvas.restoreToCount(saveThumb)
            val playing = BpmPulse.isRunning
            val beat = if (playing && s.animations && s.bpmPulse && s.pulseThumbnail) BpmPulse.value else 0f
            val bass = if (playing && AppState.settings.glassVfxMode != "off" && s.vfxBassRim) BpmPulse.bass else 0f
            val energy = maxOf(beat * 0.55f, bass * 0.85f)
            if (RenderGate.effectsAllowed(this) && (energy > 0.001f || strong || BpmPulse.glowColor != 0)) {
                glow.style = android.graphics.Paint.Style.STROKE
                // Two soft layers: a wider faint halo and a tighter inner glow.
                val glowBoost = 1f + 0.35f * outlineExtra
                val baseGlow = ((0.14f + 0.24f * energy + if (strong) 0.07f else 0f + 0.06f * outlineExtra) * glowBoost).coerceIn(0f, 0.52f)
                glow.strokeWidth = ((2.6f + 0.8f * energy) * dm * outlineWidth).coerceAtMost(4.8f * dm)
                glow.color = Ui.withAlpha(pulseCol, baseGlow * 0.45f)
                val wide = (1.4f + 0.6f * energy) * dm * outlineWidth
                canvas.drawRoundRect(thumb.left - wide, thumb.top - wide, thumb.right + wide, thumb.bottom + wide, 12f * dm + wide, 12f * dm + wide, glow)
                glow.strokeWidth = ((1.4f + 0.6f * energy) * dm * outlineWidth).coerceAtMost(3.4f * dm)
                glow.color = Ui.withAlpha(pulseCol, baseGlow)
                val g = (0.8f + 0.4f * energy) * dm * outlineWidth
                canvas.drawRoundRect(thumb.left - g, thumb.top - g, thumb.right + g, thumb.bottom + g, 12f * dm + g, 12f * dm + g, glow)
                glow.style = android.graphics.Paint.Style.FILL
            }
            rim.strokeWidth = (((if (strong) 1.2f else 0.88f) * outlineWidth) + 0.08f * beat + 0.10f * bass) * dm
            rim.color = Ui.mix(Ui.withAlpha(Color.WHITE, rimAlpha), Ui.withAlpha(pulseCol, (0.52f + 0.14f * outlineExtra) * energy), 0.55f)
            canvas.drawRoundRect(thumb, 12f * dm, 12f * dm, rim)
        }

        // 5) Text and right-side controls stay visible while the pill forms.
        run {
            // Draw text and controls over the full pill bounds so the cover and
            // play/next buttons stay visible while the pill grows around the art.
            val saveContent = canvas.saveLayerAlpha(pill.left, pill.top, pill.right, pill.bottom, 255)
            val textLeft = thumb.right + 10f * dm
            val textRight = playZone.left - 6f * dm
            val maxW = (textRight - textLeft).coerceAtLeast(10f)
            val titleText = TextUtils.ellipsize(title.ifEmpty { "Nothing playing" }, titlePaint, maxW, TextUtils.TruncateAt.END)
            val artistText = TextUtils.ellipsize(artist, artistPaint, maxW, TextUtils.TruncateAt.END)
            val titleY = pill.centerY() - 2.5f * dm
            val artistY = pill.centerY() + 14f * dm
            val textBeat = if (s.animations && s.bpmPulse && s.pulseAllText) BpmPulse.value else 0f
            titlePaint.color = Ui.mix(Color.WHITE, accent, 0.22f * textBeat)
            artistPaint.color = Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.22f * textBeat), 0.68f + 0.22f * textBeat)
            if (!thumbHidden) {
                canvas.drawText(titleText.toString(), textLeft, titleY, titlePaint)
                if (artist.isNotEmpty()) canvas.drawText(artistText.toString(), textLeft, artistY, artistPaint)
            }

            // Play/pause and next icons.
            iconPaint.color = Color.WHITE
            Icons.draw(canvas, if (playing) "pause" else "play", playZone.centerX(), playZone.centerY(), 20f * dm, iconPaint)
            Icons.draw(canvas, "next", nextZone.centerX(), nextZone.centerY(), 20f * dm, iconPaint)

            // Clear thin progress bar along the bottom of the pill.
            val barR = 2f * dm
            rail.color = Ui.withAlpha(Color.WHITE, 0.28f)
            canvas.drawRoundRect(progressRail, barR, barR, rail)
            val frac = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
            if (frac > 0.002f) {
                rail.color = Ui.mix(accent, Color.WHITE, 0.18f)
                progressFill.set(progressRail.left, progressRail.top, progressRail.left + (progressRail.width() * frac).coerceAtLeast(4f * dm), progressRail.bottom)
                canvas.drawRoundRect(progressFill, barR, barR, rail)
            }
            canvas.restoreToCount(saveContent)
        }

        // Short heart confirmation over the mini cover after a double tap.
        likeFlashLiked?.let { liked ->
            iconPaint.color = if (liked) accent else Color.WHITE
            iconPaint.alpha = 235
            Icons.draw(canvas, "heart", thumb.centerX(), thumb.centerY(), 24f * dm, iconPaint)
            iconPaint.alpha = 255
        }

        // 6) One thin glass rim. Solid white when idle; the beat adds a smooth
        // song-colour glow on the same stroke.
        rim.strokeWidth = (((if (strong) 1.25f else 0.95f) * outlineWidth) + 0.06f * pillBeat) * dm
        rim.color = Ui.mix(Ui.withAlpha(Color.WHITE, rimAlpha), Ui.withAlpha(pulseCol, (0.56f + 0.14f * outlineExtra) * pillBeat), 0.55f)
        canvas.drawRoundRect(drawPill, r, r, rim)
        if (strong || outlineExtra > 0.01f) {
            rim.strokeWidth = (0.7f + 0.2f * outlineExtra) * dm
            rim.color = Ui.withAlpha(Ui.lighten(accent, 0.4f), (0.24f * (if (strong) 1f else outlineExtra)).coerceIn(0f, 0.45f))
            canvas.drawRoundRect(drawPill.left + 1.4f * dm, drawPill.top + 1.4f * dm, drawPill.right - 1.4f * dm, drawPill.bottom - 1.4f * dm, (r - 1.4f * dm).coerceAtLeast(0f), (r - 1.4f * dm).coerceAtLeast(0f), rim)
        }

        // Optional moving song-colour light along the mini player outline.
        if (pressed) {
            fill.color = Ui.withAlpha(Color.WHITE, 0.08f)
            canvas.drawRoundRect(drawPill, r, r, fill)
        }
    }

    private fun shaderFill(bmp: Bitmap, m: Matrix) {
        val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        sh.setLocalMatrix(m)
        fill.shader = sh
    }

    private fun zoneAt(x: Float, y: Float): Int {
        computeRects()
        return when {
            playZone.contains(x, y) -> 1
            nextZone.contains(x, y) -> 2
            pill.contains(x, y) -> 3
            else -> 0
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downZone = zoneAt(event.x, event.y)
                if (downZone != 0 && AppState.settings.hapticEverywhere && AppState.settings.animations) {
                    runCatching { BeatHaptic.tick() }
                }
                pressed = downZone != 0
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val inside = zoneAt(event.x, event.y) == downZone && downZone != 0
                if (pressed != inside) {
                    pressed = inside
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val zone = zoneAt(event.x, event.y)
                pressed = false
                invalidate()
                if (zone != 0 && zone == downZone) {
                    when (zone) {
                        1 -> { performClick(); onPlayPause?.invoke() }
                        2 -> { performClick(); onNext?.invoke() }
                        else -> handleBodyTap(event.x, event.y)
                    }
                }
                downZone = 0
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = false
                downZone = 0
                pendingOpen?.let { tapHandler.removeCallbacks(it) }
                pendingOpen = null
                invalidate()
                return true
            }
        }
        return true
    }

    /**
     * Single tap opens the full player. When "Double tap mini pill to skip" is on,
     * a second tap within 300 ms skips to the next song instead, so the first tap
     * waits 320 ms; a single tap still opens the player and never restarts the song.
     */
    private fun handleBodyTap(x: Float, y: Float) {
        computeRects()
        val now = SystemClock.uptimeMillis()
        // The cover thumb always uses double tap to like/unlike, with no skip and no seek.
        if (thumb.contains(x, y)) {
            val near = Math.abs(x - lastBodyTapX) < 60f * dm && Math.abs(y - lastBodyTapY) < 60f * dm
            if (now - lastBodyTapMs in 0..300L && near) {
                lastBodyTapMs = 0L
                pendingOpen?.let { tapHandler.removeCallbacks(it) }
                pendingOpen = null
                onDoubleTapLike?.invoke()
                return
            }
            lastBodyTapMs = now
            lastBodyTapX = x
            lastBodyTapY = y
            pendingOpen?.let { tapHandler.removeCallbacks(it) }
            val run = Runnable {
                pendingOpen = null
                performClick()
                onOpen?.invoke()
            }
            pendingOpen = run
            tapHandler.postDelayed(run, 320L)
            return
        }
        if (!AppState.settings.doubleTapMiniSkip) {
            performClick()
            onOpen?.invoke()
            return
        }
        val near = Math.abs(x - lastBodyTapX) < 48f * dm && Math.abs(y - lastBodyTapY) < 48f * dm
        if (now - lastBodyTapMs in 0..300L && near) {
            lastBodyTapMs = 0L
            pendingOpen?.let { tapHandler.removeCallbacks(it) }
            pendingOpen = null
            performClick()
            onDoubleTapNext?.invoke()
            return
        }
        lastBodyTapMs = now
        lastBodyTapX = x
        lastBodyTapY = y
        pendingOpen?.let { tapHandler.removeCallbacks(it) }
        val run = Runnable {
            pendingOpen = null
            performClick()
            onOpen?.invoke()
        }
        pendingOpen = run
        // Longer than the 300 ms double-tap window so the second tap always lands first.
        tapHandler.postDelayed(run, 320L)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.pulseAllText || AppState.settings.pulseThumbnail || AppState.settings.vfxBassRim }
        BpmPulse.registerLevel(this) { AppState.settings.pulseThumbnail || AppState.settings.vfxBassRim }
        EffectSurfaces.register(this)
    }

    override fun onDetachedFromWindow() {
        pendingOpen?.let { tapHandler.removeCallbacks(it) }
        pendingOpen = null
        BpmPulse.unregister(this)
        BpmPulse.unregisterGlow(this)
        EffectSurfaces.unregister(this)
        snapshot?.let { if (!it.isRecycled) it.recycle() }
        snapshot = null
        softBitmap?.let { if (!it.isRecycled) it.recycle() }
        softBitmap = null
        super.onDetachedFromWindow()
    }
}
