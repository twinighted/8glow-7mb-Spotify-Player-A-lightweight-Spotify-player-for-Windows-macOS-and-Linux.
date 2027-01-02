package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.graphics.Typeface
import android.view.View
import android.widget.FrameLayout

/** Shared geometry filled by the full player and the mini player for one morph frame. */
internal class MorphState {
    var bitmap: Bitmap? = null
    var accent: Int = Color.WHITE
    var baseX = 0f
    var baseY = 0f
    var coverW = 0
    var coverH = 0
    var scale = 1f
    var tx = 0f
    var ty = 0f
    var insetDp = 0f
    var cornerDp = 0f
    var fullTitleX = 0f
    var fullTitleY = 0f
    var fullTitleSize = 0f
    var fullArtistY = 0f
    var fullArtistSize = 0f
    var fullMaxW = 0f
    var miniTitleX = 0f
    var miniTitleY = 0f
    var miniArtistY = 0f
    var miniTitleSize = 0f
    var miniArtistSize = 0f
    var miniMaxW = 0f
    var title = ""
    var artist = ""
    var hasFull = false
    var hasMini = false
}

/**
 * One lightweight overlay used only during the open/close cover morph. It draws
 * the real cover bitmap in one ArtView and the moving title/artist text on the
 * same canvas, above both the full player and the mini pill, so the two static
 * covers can stay hidden while the shared cover travels between them.
 */
class PlayerMorphOverlay(context: Context) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val state = MorphState()
    private val loc = IntArray(2)
    private val art = ArtView(context).apply {
        cornerDp = 26f
        insetDp = 8f
        pulseGlow = true
        visibility = INVISIBLE
    }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        color = Color.WHITE
    }
    private val titleBoldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Ui.font(context), Typeface.BOLD)
        color = Color.WHITE
    }
    private val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        color = Ui.withAlpha(Color.WHITE, 0.72f)
    }
    private var progress = 1f

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        clipChildren = false
        clipToPadding = false
        addView(art, LayoutParams(1, 1))
        visibility = View.GONE
    }

    fun show(player: FullPlayer, mini: MiniPlayerBar, p: Float) {
        progress = p.coerceIn(0f, 1f)
        state.bitmap = null
        state.hasFull = false
        state.hasMini = false
        player.fillMorphState(state)
        mini.fillMorphState(state)
        if (!state.hasFull || !state.hasMini || state.coverW <= 0 || state.coverH <= 0) {
            hide()
            return
        }
        val bmp = (state.bitmap ?: mini.currentBitmap())?.takeIf { !it.isRecycled }
        // A null bitmap still draws ArtView's normal placeholder, so a missing or
        // still-loading cover never leaves a blank square while both statics hide.
        art.setMorphBitmap(bmp, state.accent)
        art.visibility = View.VISIBLE
        if (visibility != View.VISIBLE) visibility = View.VISIBLE
        getLocationInWindow(loc)
        val w = (state.coverW + 0.5f).toInt()
        val h = (state.coverH + 0.5f).toInt()
        val lp = art.layoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            art.layoutParams = lp
        }
        art.x = state.baseX - loc[0] + state.tx
        art.y = state.baseY - loc[1] + state.ty
        art.pivotX = w / 2f
        art.pivotY = h / 2f
        art.scaleX = state.scale
        art.scaleY = state.scale
        art.insetDp = state.insetDp
        art.cornerDp = state.cornerDp
        art.accent = state.accent
        invalidate()
    }

    fun hide() {
        if (visibility == View.GONE) return
        visibility = View.GONE
        art.visibility = View.INVISIBLE
        art.setMorphBitmap(null, Color.WHITE)
        state.bitmap = null
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (visibility != View.VISIBLE || !state.hasFull || !state.hasMini) return
        val p = progress
        val x = lerp(state.fullTitleX, state.miniTitleX, p)
        val titleY = lerp(state.fullTitleY, state.miniTitleY, p)
        val artistY = lerp(state.fullArtistY, state.miniArtistY, p)
        val maxW = lerp(state.fullMaxW, state.miniMaxW, p).coerceAtLeast(10f)
        val titleSize = lerp(state.fullTitleSize, state.miniTitleSize, p).coerceAtLeast(8f)
        val artistSize = lerp(state.fullArtistSize, state.miniArtistSize, p).coerceAtLeast(8f)
        titlePaint.textSize = titleSize
        titleBoldPaint.textSize = titleSize
        val fullAlpha = ((1f - p) * 255f).toInt().coerceIn(0, 255)
        val miniAlpha = (p * 255f).toInt().coerceIn(0, 255)
        titlePaint.alpha = fullAlpha
        titleBoldPaint.alpha = miniAlpha
        val titleText = TextUtils.ellipsize(state.title, titlePaint, maxW, TextUtils.TruncateAt.END).toString()
        if (fullAlpha > 0) canvas.drawText(titleText, x, titleY, titlePaint)
        if (miniAlpha > 0) canvas.drawText(titleText, x, titleY, titleBoldPaint)
        if (state.artist.isNotEmpty()) {
            artistPaint.textSize = artistSize
            artistPaint.color = Ui.withAlpha(Color.WHITE, lerp(0.78f, 0.68f, p))
            val artistText = TextUtils.ellipsize(state.artist, artistPaint, maxW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(artistText, x, artistY, artistPaint)
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
