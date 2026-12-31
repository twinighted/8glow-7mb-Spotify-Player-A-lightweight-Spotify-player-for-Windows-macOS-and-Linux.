package io.github.twinighted.rustifymobile.ui
import io.github.twinighted.rustifymobile.core.Ui_Color

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.PlayerController
import io.github.twinighted.rustifymobile.core.Track

/** Compact glass mini player. Tapping it opens the full song player. */
class MiniPlayer(context: Context, private val controller: PlayerController, private val onOpen: () -> Unit) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private var accent = Ui.GREEN
    private var fraction = 0f
    private var track: Track? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val art = ArtView(context).apply {
        cornerDp = 15f
    }
    private val titleView = Ui.label(context, "", 15f, Color.WHITE)
    private val artistView = Ui.label(context, "", 12f, Color.WHITE, 0.72f)
    private val playButton = GlassButton(context)
    private val nextButton = GlassButton(context)

    init {
        setWillNotDraw(false)
        clipToPadding = false
        visibility = View.GONE
        isClickable = true
        contentDescription = "Open the full song player"

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = (10f * dm).toInt()
            setPadding(p, p, p, p)
        }
        val lpArt = LayoutParams((50f * dm).toInt(), (50f * dm).toInt()).apply { gravity = Gravity.CENTER_VERTICAL }
        art.layoutParams = lpArt
        art.setOnClickListener { onOpen() }
        row.addView(art)

        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        texts.addView(titleView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        texts.addView(artistView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val lpTexts = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpTexts.setMargins((10f * dm).toInt(), 0, (6f * dm).toInt(), 0)
        row.addView(texts, lpTexts)
        texts.setOnClickListener { onOpen() }

        playButton.configure("play", null, 44f, false, accent, 19f)
        playButton.contentDescription = "Play or pause"
        playButton.action = {
            controller.togglePlay()
            updatePlayback()
        }
        row.addView(playButton)
        nextButton.configure("next", null, 42f, false, accent, 18f)
        nextButton.contentDescription = "Next song"
        nextButton.action = { controller.next() }
        row.addView(nextButton)

        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setOnClickListener { onOpen() }
    }

    fun bind() {
        val state = controller.state
        val t = state.track
        track = t
        if (t == null) {
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        accent = if (AppState.settings.pulseMode == "custom") Ui_Color.parse(AppState.settings.customColor)?.let { Ui_Color.normalize(it) } ?: Ui.GREEN else ImageLoader.accentFor(t)
        titleView.text = t.title
        artistView.text = t.artist
        art.accent = accent
        art.setTrack(t, accent)
        playButton.setAccentColor(accent)
        nextButton.setAccentColor(accent)
        updatePlayback()
        onProgress()
        invalidate()
    }

    fun updatePlayback() {
        val playing = controller.state.isPlaying
        playButton.iconName = if (playing) "pause" else "play"
        playButton.invalidate()
    }

    fun onProgress() {
        val t = track ?: return
        val dur = t.durationMs
        val pos = controller.positionMs()
        val next = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
        if (Math.abs(next - fraction) > 0.001f) {
            fraction = next
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Measure the children too: skipping super left the row at zero size, so the
        // glass pill showed no title, artist, art or buttons.
        val w = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY)
        val h = MeasureSpec.makeMeasureSpec((66f * dm).toInt(), MeasureSpec.EXACTLY)
        super.onMeasure(w, h)
    }

    private var cachedW = 0
    private var cachedH = 0
    private var cachedAccent = 0
    private var cachedGlass = -1f
    private var cachedOutline = -1f
    private var cachedClear = false
    private var fillShader: LinearGradient? = null
    private var rimShader: LinearGradient? = null
    private var progressShader: LinearGradient? = null

    override fun onDraw(canvas: Canvas) {
        val inset = 3f * dm
        rect.set(inset, inset, width - inset, height - inset)
        if (rect.width() <= 0) return
        val r = (rect.height()) / 2f
        val outline = AppState.settings.outlineOpacity
        val glass = AppState.settings.glassOpacity
        val clear = AppState.settings.transparentGlass
        val pulse = if (AppState.settings.bpmPulse) BpmPulse.value else 0f
        if (fillShader == null || cachedW != width || cachedH != height || cachedAccent != accent || cachedGlass != glass || cachedOutline != outline || cachedClear != clear) {
            cachedW = width; cachedH = height; cachedAccent = accent; cachedGlass = glass; cachedOutline = outline; cachedClear = clear
            if (clear) {
                fillShader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Color.WHITE, (0.035f + glass * 0.34f).coerceIn(0.02f, 0.36f)),
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.04f), (0.015f + glass * 0.15f).coerceIn(0.01f, 0.17f))
                    ),
                    null, Shader.TileMode.CLAMP
                )
                rimShader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(Ui.withAlpha(Color.WHITE, 0.85f * outline), Ui.withAlpha(Color.WHITE, 0.16f * outline), Ui.withAlpha(Color.WHITE, 0.7f * outline)),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            } else {
                fillShader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(
                        Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.22f), (0.16f + glass).coerceIn(0.12f, 0.66f)),
                        Ui.withAlpha(Ui.mix(Ui.darken(accent, 0.68f), Color.BLACK, 0.45f), (0.22f + glass * 0.8f).coerceIn(0.14f, 0.7f))
                    ),
                    null, Shader.TileMode.CLAMP
                )
                rimShader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(Ui.withAlpha(Color.WHITE, 0.85f * outline), Ui.withAlpha(Color.WHITE, 0.16f * outline), Ui.withAlpha(Ui.lighten(accent, 0.5f), 0.7f * outline)),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
                )
            }
            progressShader = LinearGradient(rect.left, 0f, rect.right, 0f, intArrayOf(accent, Ui.lighten(accent, 0.55f)), null, Shader.TileMode.CLAMP)
        }
        glow.color = Ui.withAlpha(accent, (0.10f + 0.08f * fraction + 0.20f * pulse).coerceIn(0f, 0.42f))
        canvas.drawRoundRect(rect.left + 2f * dm, rect.top + 2f * dm, rect.right - 2f * dm, rect.bottom - 2f * dm, r, r, glow)
        fill.shader = fillShader
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null
        // Progress line just inside the pill, starting after the artwork on the left.
        val leftInset = 68f * dm
        val rightInset = 18f * dm
        val lineLeft = rect.left + leftInset
        val lineRight = rect.right - rightInset
        val ly = rect.bottom - 5f * dm
        bgPaint.color = Ui.withAlpha(Color.WHITE, 0.14f)
        canvas.drawRoundRect(lineLeft, ly, lineRight, ly + 2.6f * dm, 1.3f * dm, 1.3f * dm, bgPaint)
        val lx = lineLeft + (lineRight - lineLeft) * fraction
        progressPaint.shader = progressShader
        if (fraction > 0.002f) {
            canvas.drawRoundRect(lineLeft, ly, lx.coerceAtLeast(lineLeft + 2f * dm), ly + 2.6f * dm, 1.3f * dm, 1.3f * dm, progressPaint)
        }
        progressPaint.shader = null
        rim.strokeWidth = 1.4f * dm
        rim.shader = rimShader
        canvas.drawRoundRect(rect, r, r, rim)
        rim.shader = null
        if (pulse > 0.01f) {
            rim.color = Ui.withAlpha(accent, (0.55f * pulse * (0.35f + 0.65f * outline)).coerceIn(0f, 0.72f))
            rim.strokeWidth = (1.4f + 1.0f * pulse) * dm
            canvas.drawRoundRect(rect, r, r, rim)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this)
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }
}
