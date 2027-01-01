package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.twinighted.rustifymobile.MainActivity
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.Track
import io.github.twinighted.rustifymobile.core.WrappedDay
import io.github.twinighted.rustifymobile.core.WrappedSnapshot
import io.github.twinighted.rustifymobile.core.WrappedSong
import io.github.twinighted.rustifymobile.core.WrappedStats
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Local listening stats overlay ("Wrapped"). It reads WrappedStats on a
 * background thread only when shown or when the period changes. There are no
 * timers or frame callbacks while it is open or hidden.
 */
class WrappedScreen(context: Context, private val activity: MainActivity) : FrameLayout(context) {
    private val dm = resources.displayMetrics.density
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val backdrop = WrappedBackdropView(context)
    private val card: GlassCard
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val periodButtons = LinkedHashMap<String, GlassButton>()
    private val periods = listOf("week" to "Week", "month" to "Month", "year" to "Year", "all" to "All")

    private var period = "week"
    private var generation = 0
    private var confirmClear = false
    private var lastSnapshot: WrappedSnapshot? = null
    private var topInset = 0
    private var bottomInset = 0

    init {
        visibility = View.GONE
        // Opaque AMOLED black page backdrop: nothing behind Wrapped can show through.
        setBackgroundColor(0xFF000000.toInt())
        isClickable = true
        setOnClickListener { }
        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        card = GlassCard(context).apply {
            cornerDp = 28f
            accent = accentColor()
            glowStrength = 0.85f
            isClickable = true
            setOnClickListener { }
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val h = (16f * dm).toInt()
            setPadding(h, (16f * dm).toInt(), h, (12f * dm).toInt())
        }
        val headRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(Ui.label(context, "Wrapped", 25f, Color.WHITE))
        titleCol.addView(Ui.label(context, "Your local listening stats on this phone only", 12f, Color.WHITE, 0.68f).apply {
            maxLines = 2
            ellipsize = null
        })
        headRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val close = GlassButton(context).apply {
            configure("chevron_down", null, 38f, false, accentColor(), 17f)
            contentDescription = "Close Wrapped"
            action = { hide() }
        }
        headRow.addView(close)
        column.addView(headRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val chipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            val v = (3f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        for ((key, label) in periods) {
            val chip = GlassButton(context).apply {
                configure(null, label, 38f, key == period, accentColor())
                textSp = 12.5f
                contentDescription = "Show $label stats"
                active = key == period
                action = { selectPeriod(key) }
            }
            periodButtons[key] = chip
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = (5f * dm).toInt()
            chipsRow.addView(chip, lp)
        }
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipsRow)
        }
        val lpChips = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpChips.topMargin = (10f * dm).toInt()
        lpChips.bottomMargin = (4f * dm).toInt()
        column.addView(chipScroll, lpChips)

        val scroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            clipToPadding = true
            addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        column.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        card.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            topInset = bars.top
            bottomInset = bars.bottom
            applyCardMargins()
            insets
        }
        applyCardMargins()
    }

    private fun accentColor(): Int = AppState.settings.accentColor(Ui.WHITE)

    private fun applyCardMargins() {
        val lp = card.layoutParams as? FrameLayout.LayoutParams ?: return
        val side = (12f * dm).toInt()
        lp.setMargins(side, topInset + (12f * dm).toInt(), side, bottomInset + (12f * dm).toInt())
        card.layoutParams = lp
    }

    /** MainActivity adds this view to its root and calls show(). */
    fun show() {
        confirmClear = false
        lastSnapshot = null
        selectChips()
        card.applyAccent(accentColor())
        backdrop.accent = accentColor()
        backdrop.invalidate()
        applyCardMargins()
        visibility = View.VISIBLE
        bringToFront()
        requestApplyInsets()
        render()
    }

    fun hide() {
        visibility = View.GONE
        generation++
    }

    fun isShowing(): Boolean = visibility == View.VISIBLE

    private fun selectPeriod(key: String) {
        if (period == key) return
        period = key
        confirmClear = false
        selectChips()
        render()
    }

    private fun selectChips() {
        val accent = accentColor()
        backdrop.accent = accent
        backdrop.invalidate()
        for ((key, chip) in periodButtons) {
            val on = key == period
            chip.accent = accent
            chip.filled = on
            chip.active = on
            chip.invalidate()
        }
    }

    private fun render() {
        val gen = ++generation
        val p = period
        content.removeAllViews()
        content.addView(Ui.label(context, "Loading your stats…", 14f, Color.WHITE, 0.74f).apply {
            val v = (10f * dm).toInt()
            setPadding(v, v, v, v)
        })
        Repo.bg {
            val snapshot = WrappedStats.snapshot(p)
            main.post {
                if (gen != generation || visibility != View.VISIBLE || p != period) return@post
                lastSnapshot = snapshot
                renderSnapshot(snapshot)
            }
        }
    }

    private fun renderSnapshot(snapshot: WrappedSnapshot) {
        content.removeAllViews()
        val accent = accentColor()

        // ---- Overview ----
        val overview = section("OVERVIEW", accent)
        overview.addView(statRow("Total listening time", formatMinutes(snapshot.totalMinutes), "Real playing time, counted only while audio is playing.", true))
        overview.addView(statRow("Plays", "${snapshot.totalPlays}", "Number of songs that started playing in this period.", true))
        overview.addView(statRow("Unique songs", "${snapshot.uniqueSongs}", "Different songs heard in this period.", true))
        overview.addView(statRow("Unique artists", "${snapshot.uniqueArtists}", "Different artists heard in this period.", true))
        overview.addView(statRow(
            "Average phone media volume",
            if (snapshot.totalPlays > 0) "${snapshot.averageSystemVolumePercent}%" else "—",
            "Android system media volume while songs played (not the in-app slider).",
            true
        ))

        if (snapshot.totalPlays == 0 && snapshot.totalMinutes < 0.01) {
            content.addView(messageCardView(context, accent, "Nothing listened yet. Play a song and come back."))
        } else {
            // ---- Graph ----
            val graphTitle = when (period) {
                "week", "month" -> "MINUTES PER DAY"
                "year" -> "MINUTES PER MONTH"
                else -> "MINUTES PER YEAR"
            }
            val graphCard = section(graphTitle, accent)
            val graph = WrappedGraphView(context).apply {
                this.days = snapshot.days
                this.accent = accent
                contentDescription = "Listening graph for the selected period"
            }
            graphCard.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (156f * dm).toInt()))
            graphCard.addView(Ui.label(context, graphCaption(), 11.5f, Color.WHITE, 0.58f).apply {
                maxLines = 2
                ellipsize = null
            })
            if (period == "all") {
                graphCard.addView(Ui.label(
                    context,
                    "All-time minutes and plays are exact. Months older than three years are saved as totals plus the top archived songs, so unique counts and top lists use those saved archive songs.",
                    11.5f, Color.WHITE, 0.58f
                ).apply {
                    maxLines = 4
                    ellipsize = null
                })
            }
            content.addView(graphCard.parent as View, cardLp())

            // ---- Top songs ----
            val songs = section("TOP SONGS", accent)
            if (snapshot.topSongs.isEmpty()) {
                songs.addView(Ui.label(context, "No songs in this period yet.", 13f, Color.WHITE, 0.66f))
            } else {
                for (song in snapshot.topSongs.take(10)) songs.addView(songRow(song, accent))
            }
            content.addView(songs.parent as View, cardLp())

            // ---- Top artists ----
            val artists = section("TOP ARTISTS", accent)
            if (snapshot.topArtists.isEmpty()) {
                artists.addView(Ui.label(context, "No artists in this period yet.", 13f, Color.WHITE, 0.66f))
            } else {
                for ((i, artist) in snapshot.topArtists.take(10).withIndex()) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        val v = (6f * dm).toInt()
                        setPadding(0, v, 0, v)
                    }
                    row.addView(Ui.label(context, "${i + 1}", 13f, Color.WHITE, 0.55f), LinearLayout.LayoutParams((26f * dm).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
                    val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(Ui.label(context, artist.name, 14.5f, Color.WHITE).apply { maxLines = 1 })
                    col.addView(Ui.label(context, "${artist.plays} ${if (artist.plays == 1) "play" else "plays"}", 11.5f, Color.WHITE, 0.58f))
                    row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(Ui.label(context, formatMinutes(artist.minutes), 12.5f, Color.WHITE, 0.8f))
                    artists.addView(row)
                }
            }
            content.addView(artists.parent as View, cardLp())
        }

        // ---- Clear stats with confirm ----
        val clearCard = section("CLEAR STATS", accent)
        clearCard.addView(Ui.label(
            context,
            "Deletes every local listening stat on this phone. This cannot be undone. No data is uploaded anywhere.",
            12.5f, Color.WHITE, 0.64f
        ).apply {
            maxLines = 4
            ellipsize = null
            val v = (4f * dm).toInt()
            setPadding(0, v, 0, v)
        })
        if (!confirmClear) {
            val clearBtn = GlassButton(context).apply {
                configure("trash", "Clear stats", 42f, false, accent, 16f)
                textSp = 13f
                contentDescription = "Clear all local listening stats"
                action = {
                    confirmClear = true
                    lastSnapshot?.let { renderSnapshot(it) }
                }
            }
            clearCard.addView(clearBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        } else {
            clearCard.addView(Ui.label(context, "Clear all local listening stats? This cannot be undone.", 13.5f, Color.WHITE, 0.86f).apply {
                maxLines = 3
                ellipsize = null
            })
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val cancel = GlassButton(context).apply {
                configure(null, "Cancel", 38f, false, accent)
                textSp = 12.5f
                contentDescription = "Cancel clearing stats"
                action = {
                    confirmClear = false
                    lastSnapshot?.let { renderSnapshot(it) }
                }
            }
            row.addView(cancel)
            val confirm = GlassButton(context).apply {
                configure("trash", "Clear", 38f, true, accent, 15f)
                textSp = 12.5f
                contentDescription = "Confirm clearing stats"
                action = {
                    confirmClear = false
                    val gen = ++generation
                    Repo.bg {
                        WrappedStats.clear()
                        main.post {
                            if (gen != generation || visibility != View.VISIBLE) return@post
                            activity.toast("Wrapped stats cleared")
                            render()
                        }
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = (6f * dm).toInt()
            row.addView(confirm, lp)
            val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lpRow.topMargin = (4f * dm).toInt()
            clearCard.addView(row, lpRow)
        }
        content.addView(clearCard.parent as View, cardLp())
        content.addView(View(context), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (10f * dm).toInt()))
    }

    private fun graphCaption(): String = when (period) {
        "week" -> "Minutes heard on each of the last 7 days."
        "month" -> "Minutes heard per day over the last 30 days."
        "year" -> "Minutes heard per month over the last 12 months."
        else -> "Minutes heard per year across all saved history on this phone."
    }

    private fun statRow(title: String, value: String, subtitle: String, show: Boolean): View {
        if (!show) return View(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val v = (5f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(Ui.label(context, title, 14.5f, Color.WHITE), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Ui.label(context, value, 18f, Color.WHITE))
        col.addView(row)
        col.addView(Ui.label(context, subtitle, 11.5f, Color.WHITE, 0.56f).apply {
            maxLines = 3
            ellipsize = null
        })
        return col
    }

    private fun songRow(song: WrappedSong, accent: Int): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val v = (5f * dm).toInt()
            setPadding(0, v, 0, v)
        }
        val art = ArtView(context).apply {
            cornerDp = 12f
            insetDp = 2f
            this.accent = accent
            contentDescription = "Cover art for ${song.title}"
            setTrack(
                Track(
                    id = song.id.ifEmpty { song.title },
                    uri = if (song.id.startsWith("spotify:")) song.id else if (song.id.isNotEmpty()) "spotify:track:${song.id}" else "",
                    title = song.title, artist = song.artist, artistId = "",
                    album = "", albumId = "", artUrl = song.artUrl, durationMs = 0L
                ),
                accent
            )
        }
        row.addView(art, LinearLayout.LayoutParams((46f * dm).toInt(), (46f * dm).toInt()))
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val left = (10f * dm).toInt()
            setPadding(left, 0, 0, 0)
        }
        col.addView(Ui.label(context, song.title, 14.5f, Color.WHITE).apply { maxLines = 1 })
        col.addView(Ui.label(context, song.artist, 12f, Color.WHITE, 0.64f).apply { maxLines = 1 })
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        right.addView(Ui.label(context, formatMinutes(song.minutes), 12.5f, Color.WHITE, 0.84f).apply { gravity = Gravity.END })
        right.addView(Ui.label(context, "${song.plays} ${if (song.plays == 1) "play" else "plays"}", 11f, Color.WHITE, 0.56f).apply { gravity = Gravity.END })
        row.addView(right)
        return row
    }

    private fun section(title: String, accent: Int): LinearLayout {
        val c = GlassCard(context).apply {
            cornerDp = 20f
            this.accent = accent
            glowStrength = 0.35f
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val h = (12f * dm).toInt()
            setPadding(h, (10f * dm).toInt(), h, (10f * dm).toInt())
        }
        col.addView(Ui.label(context, title, 11f, Color.WHITE, 0.62f).apply { letterSpacing = 0.14f })
        c.addView(col)
        return col
    }

    private fun cardLp(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = (9f * dm).toInt()
    }

    private fun formatMinutes(minutes: Double): String {
        if (!minutes.isFinite() || minutes <= 0.0) return "0 min"
        if (minutes < 1.0) return "<1 min"
        val total = minutes.roundToInt()
        if (total < 60) return "$total min"
        val h = total / 60
        val m = total % 60
        return if (m == 0) "$h h" else "$h h $m min"
    }
}

/** Opaque AMOLED black page with a soft song-colour glow behind the sheet. */
private class WrappedBackdropView(context: Context) : View(context) {
    var accent: Int = Color.WHITE
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shader: Shader? = null
    private var cachedAccent = 0
    private var cachedW = 0
    private var cachedH = 0

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF000000.toInt())
        if (width <= 0 || height <= 0) return
        if (shader == null || cachedAccent != accent || cachedW != width || cachedH != height) {
            cachedAccent = accent
            cachedW = width
            cachedH = height
            shader = RadialGradient(
                width / 2f, height * 0.12f, maxOf(width, height) * 0.86f,
                intArrayOf(
                    Ui.withAlpha(accent, 0.22f),
                    Ui.withAlpha(accent, 0.07f),
                    0x00000000
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        paint.shader = shader
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
    }
}

/** Simple cheap bar graph for the Wrapped period. Draws only when invalidated. */
private class WrappedGraphView(context: Context) : View(context) {
    var days: List<WrappedDay> = emptyList()
    var accent: Int = Color.WHITE

    private val dm = resources.displayMetrics.density
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        textAlign = Paint.Align.CENTER
        textSize = Ui.sp(context, 9.5f)
        color = Ui.withAlpha(Color.WHITE, 0.58f)
    }
    private val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Ui.font(context)
        textAlign = Paint.Align.CENTER
        textSize = Ui.sp(context, 12f)
        color = Ui.withAlpha(Color.WHITE, 0.58f)
    }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            resolveSize((156f * dm).toInt(), heightMeasureSpec)
        )
    }


    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        BpmPulse.register(this) { AppState.settings.pulseAllText }
    }

    override fun onDetachedFromWindow() {
        BpmPulse.unregister(this)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val list = days
        val left = 4f * dm
        val right = width - 4f * dm
        val top = 8f * dm
        val bottom = height - 24f * dm
        if (right <= left || bottom <= top) return
        val s = AppState.settings
        val textBeat = if (s.animations && s.bpmPulse && s.pulseAllText) BpmPulse.value else 0f
        textPaint.color = Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.4f * textBeat), 0.58f + 0.35f * textBeat)
        emptyPaint.color = Ui.withAlpha(Ui.mix(Color.WHITE, accent, 0.4f * textBeat), 0.58f + 0.35f * textBeat)
        val maxValue = list.maxOfOrNull { it.minutes } ?: 0.0
        if (list.isEmpty() || maxValue <= 0.0) {
            val saveEmpty = if (textBeat > 0.01f) canvas.save().also {
                val k = 1f + 0.04f * textBeat
                canvas.scale(k, k, width / 2f, height / 2f)
            } else 0
            canvas.drawText("No listening time in this period yet.", width / 2f, height / 2f, emptyPaint)
            if (saveEmpty != 0) canvas.restoreToCount(saveEmpty)
            return
        }
        val n = list.size
        val step = (right - left) / n
        val barW = minOf(step * 0.62f, 18f * dm).coerceAtLeast(2f * dm)
        val plotH = bottom - top
        for (i in 0 until n) {
            val day = list[i]
            val frac = (day.minutes / maxValue).toFloat().coerceIn(0f, 1f)
            val cx = left + step * (i + 0.5f)
            rect.set(cx - barW / 2f, bottom, cx + barW / 2f, bottom - plotH * maxOf(frac, 0.015f))
            barPaint.color = if (day.minutes > 0.0) Ui.withAlpha(accent, 0.88f) else Ui.withAlpha(Color.WHITE, 0.16f)
            val r = minOf(barW / 2f, 4f * dm)
            canvas.drawRoundRect(rect, r, r, barPaint)
        }
        // Sparse labels under the bars so they never overlap.
        val maxLabels = 7
        val labelStep = ceil(n / maxLabels.toDouble()).toInt().coerceAtLeast(1)
        for (i in 0 until n step labelStep) {
            val cx = left + step * (i + 0.5f)
            val label = list[i].dayOfYearOrLabel
            val half = textPaint.measureText(label) / 2f
            val x = cx.coerceIn(left + half, right - half)
            val baseline = height - 6f * dm
            if (textBeat > 0.01f) {
                val saveLabel = canvas.save()
                val k = 1f + 0.04f * textBeat
                canvas.scale(k, k, x, baseline - 4f * dm)
                canvas.drawText(label, x, baseline, textPaint)
                canvas.restoreToCount(saveLabel)
            } else {
                canvas.drawText(label, x, baseline, textPaint)
            }
        }
    }
}
