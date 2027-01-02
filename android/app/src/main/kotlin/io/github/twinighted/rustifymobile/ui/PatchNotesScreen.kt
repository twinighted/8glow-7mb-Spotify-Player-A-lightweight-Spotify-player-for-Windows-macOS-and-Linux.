package io.github.twinighted.rustifymobile.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * In-app patch notes page. Lists every shipped version from 0.2.9.14 down to 0.2.3.
 * Each version shows four score tiles (UI, Stability, Interconnectivity and
 * Performance) with a 0 to 100 percent bar. Tapping a tile shows one short line
 * about what changed in that area. Builds platform views only.
 *
 * One entry list carries an edition field. The clean build filters to clean
 * entries only. A logging edition build can set [SHOW_LOGGING_EDITION] to true
 * to list both editions together.
 */
object PatchNotesScreen {
    private data class Metric(
        val key: String,
        val label: String,
        val icon: String,
        val percent: Int,
        val note: String
    )

    private enum class Edition { CLEAN, LOGGING }

    private data class Release(
        val version: String,
        val summary: String,
        val metrics: List<Metric>,
        val knownIssues: List<String> = emptyList(),
        val edition: Edition = Edition.CLEAN
    )

    /** Clean build shows clean entries only; a logging edition build includes both. */
    private const val SHOW_LOGGING_EDITION = false

    private fun m(key: String, percent: Int, note: String): Metric = when (key) {
        "ui" -> Metric(key, "UI", "globe", percent, note)
        "stability" -> Metric(key, "Stability", "check", percent, note)
        "interconnectivity" -> Metric(key, "Interconnectivity", "share", percent, note)
        else -> Metric("performance", "Performance", "star", percent, note)
    }

    private val allReleases: List<Release> = listOf(
        Release(
            version = "0.2.9.14",
            summary = "Performance and memory pass with the same design: the full-screen backgrounds are cached, drawing allocates less, hidden layers stop drawing, and the app is lighter on the CPU, GPU and memory while the glass, fog, glow, outlines, shaders, colours and effects stay in place. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "The screen looks the same. Glass, fog inside the dock pill, white rims, dock glow, song glow, outlines, weather effects, Insane mode, rain and shaders keep their colours, positions and animation settings. The Home background and the full-player backdrop keep the same gradients and artwork; at rest they are drawn from a cached image of the same picture. Rows still scroll under the clear glass, and every setting and toggle is still there."),
                m("stability", 98, "The pulse clock, beat map, 120 Hz timing, 40 ms attack, 180 ms release, 100 ms merge, resting floor, follower, haptics, redraw thresholds and all pulse switches stay as in 0.2.9.13. The pulse clock uses plain maps instead of weak maps for lighter lookups. Background, minimized and screen-off states still draw zero frames and resume quickly on return."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback, downloads, output handling, output-change pause, the silent watchdog or profiles. The app version is 0.2.9.14 with versionCode 20914."),
                m("performance", 97, "More work is cached and repeated work is removed. The song background now draws as one cached bitmap instead of up to five full-screen shader fills, and the full-player backdrop does the same in place of its full stack of layers. The hidden song background is no longer drawn under the open player, and frosted cards skip drawing it into their snapshot. Vector icon paths and helper paints are cached, mini player labels are not rebuilt on every pulse, art views reuse their clip path and image matrix, unused weather layers are removed from the view tree, and the pulse clock uses lighter maps. The artwork memory cache is smaller, and caches are released on memory pressure or when hidden. Real CPU, frame times, GPU, memory and the look of the cached backgrounds need a phone check.")
            ),
            knownIssues = listOf(
                "Frame times, GPU p99, CPU, memory and the look of the cached backgrounds need a check on a real phone. The host harness cannot run Android Views, RenderThread, SurfaceFlinger or the GPU. Cached visuals are expected to look the same but are not yet checked on a phone. Phone readings for 0.2.9.14 are not measured yet."
            )
        ),
        Release(
            version = "0.2.9.13",
            summary = "Performance, clean glass and a rebuilt pulse engine: the heavy bending lens and the dock and mini captures are removed, idle glass redraws are cut, the pulse uses merged events with soft eased edges, the full-screen fog patch is removed, and the player-to-Home ghost mix is gone. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "The dock and mini player use simple clear glass with a thin white rim, a soft top highlight and the same pill layout. The bending lens, ghost streaks and repeated text are gone. The mini player keeps its cover, title, artist, progress, play and next controls. Fog draws only inside the dock pill, with no rectangular fog patch outside the bars. The dock glow rim, white outlines, rain and shaders stay on. No black band or hard box sits behind either bar, and the Home-to-player close shows only Home, the moving cover and the mini pill."),
                m("stability", 98, "The pulse clock uses fixed beat-map hits from the song position. Hits closer than about 100 ms merge into one pulse with the stronger peak. Every pulse has a soft 40 ms attack, a slower 180 ms eased release and a continuous resting floor, then a critically damped follower smooths the 120 Hz samples. Soft linear pulses, lyric and outline pulses, all-text pulses and thumbnail pulses share the same easing, so fast songs up to 600 BPM do not flicker or snap to zero."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback, downloads, output handling, output-change pause, the silent watchdog or profiles. The app version is 0.2.9.13 with versionCode 20913."),
                m("performance", 97, "The AGSL lens shader, the mini and dock backdrop captures and the dock strip blur capture are removed, which cuts CPU, memory and GPU frame cost. Slow idle glass sheen now redraws at 30 Hz and weather redraws at up to 60 Hz while pulses and the display stay at 120 Hz; avatars and switches skip idle frames, and glass pills reuse one cached sweep shader. The full-screen weather fog pass is removed; the dock strip blur toggle now adds a light frost tint instead of a captured blur. A host model reports the workload cut, but real CPU, frame times, GPU and memory need a phone check.")
            ),
            knownIssues = listOf(
                "Frame times, GPU p99, CPU, memory and the look of the simplified glass need a check on a real phone. The host harness cannot run Android Views, RenderThread, SurfaceFlinger or the GPU."
            )
        ),
        Release(
            version = "0.2.9.12",
            summary = "Full-rate glass and heavy culling: effects, pulses, weather and glass motion run at the full display refresh rate while the app is on screen, every effect stops when the app is not on screen, the mini player and dock use true liquid glass that bends the content behind them, and playing CPU and memory work are cut. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "The 60 fps cap is gone, so pulses, weather and glass motion run at 120 Hz on a 120 Hz screen. The mini player and the dock now bend and magnify the page behind them like a glass lens, with a thin bright rim, a soft top highlight and no dark slab fill. The hard dark band above the mini player is removed and page rows scroll right up to and under the glass. The white rim outlines, the dock glow rim, the fog, rain and glass effects all stay on."),
                m("stability", 98, "When the app goes to the background, another app covers it or the screen turns off, every render clock, frame callback, animator, effect layer, glass capture and wakeup stops, so the app draws no frames while minimized and audio keeps playing. On return there is no splash and no shader warm-up, and the beat pulse rejoins the song position and beat map. Output change pause, the silent-playback watchdog, TikTok focus, the settings load fix, double tap like and the removed Quick startup all stay as they were."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback, downloads, output handling or profiles. The app version is 0.2.9.12 with versionCode 20912."),
                m("performance", 97, "Off-screen pulse targets now redraw only their small rim area instead of the whole view, and off-screen weather and glass work is skipped. Frosted cards and the dock strip reuse one small half-size capture and draw it with bilinear filtering instead of a RenderEffect RenderNode, which removes the large GPU scratch work behind long frames. Backdrop captures use the lighter RGB_565 format, the mini player text no longer builds a full layer every frame, and the glass lens reuses one shader, paint, path and matrix. A host harness reports foreground, background and minimized numbers as a model only; real phone frame times and memory still need a phone check.")
            ),
            knownIssues = listOf(
                "Liquid glass refraction, the removed scroll band, 120 Hz smoothness, quick resume, background zero-draw behavior, CPU and memory need a check on a real phone. The host harness cannot run the Android UI, RenderThread, SurfaceFlinger or GPU."
            )
        ),
        Release(
            version = "0.2.9.11",
            summary = "Output change pause and playing power fix: every audio output change now pauses the song, the app never resumes on the new output by itself, playing effects draw at about 60 fps on 120 Hz screens, and the host checks now include a 100 ms main-thread test and a playing CPU and memory harness. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "The look stays the same. The Pause when headphones unplug switch is removed because every output change now pauses: headset or Bluetooth plugged or unplugged, or a speaker switch. The player shows paused at the real position, and the lock screen, island and notification show paused too. The app never starts music again on the new output by itself."),
                m("stability", 98, "The silent-output watchdog from 0.2.9.10 stays: no audible sound for about one second opens the audio path again at the current position, and another second pauses at the real position and logs why. Output changes pause at once, so the app never shows playing with a silent output. Quick startup stays removed and old settings still load."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback, downloads or profiles. Output device changes are watched by the playback service, so they also pause music while the app screen is closed. The app version is 0.2.9.11 with versionCode 20911."),
                m("performance", 97, "Weather effects and the beat pulse now update at about 60 fps on 120 Hz screens instead of every display frame. The slow motion looks the same and the frame work is halved. Idle glass motion stays at about 16 updates per second. A committed host harness measures playing CPU and memory at the old and new rates.")
            ),
            knownIssues = listOf(
                "Frame rate, CPU, memory, output change pauses and the watchdog still need a check on a real phone. The host harness models the production frame schedule and work; it cannot run the Android UI or RenderThread."
            )
        ),
        Release(
            version = "0.2.9.10",
            summary = "Stability and battery fix round: paused screens no longer stall the main thread, effects stop drawing while paused, silent playback recovers or pauses, music keeps playing over TikTok, old settings load again, Quick startup is removed, and double tap on the cover likes or unlikes the song. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "The look stays the same. Double tap on the full player cover and on the mini player cover now likes or unlikes the song with a short heart confirmation, and a double tap never seeks. The Quick startup switch is removed from App & startup. Every other screen, button and effect keeps its existing design."),
                m("stability", 98, "Idle glass motion no longer redraws the app while playback is paused, and frosted glass capture no longer runs into itself or allocates a new bitmap each time. Audio device checks run off the main thread. When playing produces no audible progress for about one second, the audio path opens again at the current position, and if it stays silent the app pauses at the real position and writes the reason to the log. Audio focus now obeys only a permanent loss, so music keeps playing over TikTok and other short focus changes."),
                m("interconnectivity", 86, "Cold start settings load works again: settingsGet returns a proper reply and old settings files load even when a removed key or one wrong-typed field is present. Normalize no longer fails before the first song. The app version is 0.2.9.10 with versionCode 20910."),
                m("performance", 97, "Paused settings and player screens draw no idle frames and stop the frosted glass redraw loop that caused long freezes and heavy garbage collection. The shared frosted backdrop reuses one bitmap. Music keeps playing without a new setting, and the progress bar follows the real audio clock instead of running ahead when the output is silent.")
            ),
            knownIssues = listOf(
                "Frame rate, CPU, memory and the double tap like gesture on a phone need a check on real hardware. Host checks and the app build only cover the code paths."
            )
        ),
        Release(
            version = "0.2.9.9",
            summary = "Visual polish round: the full player cover and title morph into the mini player and back, the like star is removed from the player, the dock glow is one continuous rim around the whole dock, and small spacing fixes are included. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "The full player cover now glides and shrinks into the mini player cover on close and grows back out of it on open, using the real cover bitmap with matching position, size and corner radius motion. The two static covers and the title and artist text stay hidden while the shared cover and text travel, so nothing snaps or shows twice. The favourite star button beside the track title and the like state are gone from the full player and the lyrics sheet, while every other button stays. Dock glow is now one continuous rim around the whole dock outline, including the rounded ends, and its colours drift around the full rim. There is no glow on dock tabs, dock icons or the mini player, and the dock glow descriptions now describe the rim in plain words."),
                m("stability", 97, "Beat timing, playback, Discord, downloads and profiles stay as in 0.2.9.8. The shared cover morph runs on one overlay layer with the existing cached cover bitmap and no new decode. Dock glow keeps its pauses when the app is hidden, in the background or the screen is off, does not run without a song, and halves its speed under battery saver. Stored values for the Dock glow switch, speed and opacity stay the same."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback, downloads or profiles. Unused like state storage and like requests are removed with the star button. The app version is 0.2.9.9 with versionCode 20909."),
                m("performance", 96, "The cover morph draws one cover and one text pass per frame and reuses the existing cover bitmap. Dock glow now draws one rotating sweep rim on the dock only, so the removed mini player and icon glow passes reduce draw work. The mini player leaves more room above its shadow over Settings lists.")
            ),
            knownIssues = listOf(
                "The cover and text morph at 120 Hz, the new dock rim, the mini player clearance over Settings and the spacing fixes need a visual check on a phone screen. Phone frame-cost readings for 0.2.9.9 are not measured; host tests and app build checks only."
            )
        ),
        Release(
            version = "0.2.9.8",
            summary = "Performance and culling pass with a search shader fix: effects keep running while the search bar is active, hidden work is skipped, and unused legacy settings are removed. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "No layout, wording, animation, effect look or haptic change. Opening search no longer hides the weather and shader layers; the keyboard inset no longer pauses them, so effects keep running while typing and while results load. Every other hidden, background, screen-off and no-song pause stays the same."),
                m("stability", 98, "Every effect, palette wash, weather layer and list keeps the existing hidden, background and screen-off gates. Palette wash now also checks foreground and screen state, and the full player and Wrapped screens build on first open instead of at cold start. No effect look changed."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback, downloads or profiles. Legacy unused weather keys are dropped from saved settings; old settings files still load because missing keys fall back to defaults. The app version is 0.2.9.8 with versionCode 20908."),
                m("performance", 97, "Cold start avoids building the full player and Wrapped views until needed; the full-screen song background skips its offscreen layer at full opacity; palette colour conversion and weather gradients are cached; repeated searches reuse a short result cache; hidden and off-screen work is skipped. Unused legacy settings, an unused redirect constant and an unreferenced Rust reading module are removed.")
            ),
            knownIssues = listOf(
                "Phone frame-cost, cold-start, CPU and RAM readings for 0.2.9.8 still need a phone check; host measurements and build checks are reported separately. The search shader fix and culling gates need a visual check on a phone screen."
            )
        ),
        Release(
            version = "0.2.9.7",
            summary = "Soft linear pulse on by default with the old pulse style behind a switch, an optional moving cover-colour glow around the dock, mini player and dock icon outlines, and frosted glass cards on Settings and the player control panel. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "Adds a Soft linear pulse switch in Animations, on by default. The pulse rises and falls once per beat in a straight line with no bounce, spring or overshoot; off keeps the old curved every-other-beat style and the haptics stay the same. Adds a Dock glow switch in Glass VFX, off by default, with speed and opacity sliders; the glow follows the cover palette, crossfades on track change and shows a Low green impact label at the default speed, Medium orange at mid speed and High red at high speed. Settings groups and the player control panel now sit on quiet frosted glass cards with the tab-bar rim highlight and capped blur."),
                m("stability", 97, "Beat timing, the beat map, BPM data and haptics stay exactly as in 0.2.9.6. The moving glow pauses when the app is hidden, in the background or the screen is off, does not run when no song plays, and halves its speed while battery saver is on. Glass card blur stops when hidden and is capped to the card area only, with no full-screen blur. Settings layout, order and wording stay the same."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback or downloads. New settings save through the Rust settings JSON and follow named profiles. The app version is 0.2.9.7 with versionCode 20907."),
                m("performance", 95, "The soft linear pulse uses a straight-line ramp with no cosine or power step, so its tick cost is lower than the old wave in host tests. Frosted cards share one throttled window snapshot, and the moving glow caches its gradients per outline and adds no draw work when off. Glass cards reuse the existing glass shader, rim code and capped RenderNode blur path.")
            ),
            knownIssues = listOf(
                "Phone frame-cost, battery and visual readings for 0.2.9.7 are not checked yet; host benchmarks and app build checks only. Pulse feel at 600 BPM, the moving glow motion, battery saver speed and the frosted glass look still need a phone check on a 120 Hz screen."
            )
        ),
        Release(
            version = "0.2.9.6",
            summary = "Performance pass with a baseline profile, art memory limits, blur and glow limits and fewer redraws, plus a blur strength slider for the tab strip and named settings profiles. Clean edition only.",
            metrics = listOf(
                m("ui", 98, "Adds a 0 to 100 percent blur strength slider next to the bottom bar blur switch, with a low 30 percent default; the switch stays the master on/off. Adds a Settings profiles card to create, switch, rename and delete named profiles; Default cannot be deleted."),
                m("stability", 97, "Haptics and pulse feel stay as in 0.2.9.5. Cover bitmaps for songs that leave the queue are evicted, the art cache has a hard cap, and blur and glow layers pause when the app is hidden, in the background or the screen is off."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback or downloads. Profiles keep settings only and never touch downloads, logs or the Spotify login. The app version is 0.2.9.6 with versionCode 20906."),
                m("performance", 95, "The release APK now ships a baseline profile for startup and scroll paths, and the Rust release profile keeps link time optimisation with one codegen unit. Lyric pulse, visualizer and dock redraw only when the visible frame changes, and hidden animations stop.")
            ),
            knownIssues = listOf(
                "Phone frame-cost, battery and baseline-profile startup readings for 0.2.9.6 are not measured; host tests and app build checks only. Blur strength, profiles and pulse feel still need a phone check on a 120 Hz screen."
            )
        ),
        Release(
            version = "0.2.9.5",
            summary = "Engine and UI optimisation pass with no visible change, checked dead code cleanup, and outlines that now map to twice the old strength on the same 0 to 100 slider. Clean edition only.",
            metrics = listOf(
                m("ui", 97, "All screens look the same. The outlines slider keeps the same labels and default, but 50 now matches the old 100 and 100 reaches the old 200, with thicker rims and clamped glow. Saved values keep the slider number the user picked."),
                m("stability", 97, "Haptics and pulse feel stay as in 0.2.9.3. Beat estimation and timing map scans are faster, equaliser bypass is lighter, and pulse timing lookups use precomputed beat maths."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in, local playback or the settings layout. The app version is 0.2.9.5 with versionCode 20905."),
                m("performance", 92, "Beat estimator and timing scanner are about 3x and 2.4x faster in host tests, and no tempo estimate runs once a song timing map is ready. The UI builds fewer gradients, shaders and paths per frame and skips palette extraction for thumbnails and avatars.")
            ),
            knownIssues = listOf(
                "Phone frame-cost and battery readings for 0.2.9.5 are not measured; host tests and app build checks only. Outlines and pulse feel still need a phone check on a 120 Hz screen."
            )
        ),
        Release(
            version = "0.2.9.4 test edition",
            edition = Edition.LOGGING,
            summary = "Separate logging-only test edition of 0.2.9.3 for one tester. All 0.2.9.3 features and haptics stay the same. Adds continuous phone readings and plain-text logs in a 25 MB file.",
            metrics = listOf(
                m("ui", 90, "Adds a logs card in Settings with Export and Share. No other screen changes."),
                m("stability", 91, "Keeps the 0.2.9.3 playback and pulse behaviour and adds event, slowdown, error and crash logging."),
                m("interconnectivity", 84, "Keeps the same Discord card and Spotify connection as 0.2.9.3."),
                m("performance", 78, "Samples phone readings every 0.1 seconds while the app runs, so battery use is higher than the normal build.")
            )
        ),
        Release(
            version = "0.2.9.3",
            summary = "New pulse systems written from scratch, a Beat filler switch off by default, a soft song-palette glow around the thumbnail, steady dock and buttons, and fixes for the lyrics sheet opening and BitChord album art.",
            metrics = listOf(
                m("ui", 97, "A soft song-palette glow sits around the song thumbnail and drives the pulse outline colour. Dock icons stay still with no jump or flicker, and outlines glow clearly in the song colour while staying thin and clean."),
                m("stability", 96, "The 0.2.9.2 haptic engine stays the same. The normal pulse peaks on the real haptic beats; Beat filler adds lighter extra beats and a filler pulse on the musical grid. The lyrics sheet opens at its final height with a dark translucent wash, and BitChord always shows the full-bleed album art."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in or local playback. All pulse and haptic switches work as before, with Accurate pulses as the simple fallback path."),
                m("performance", 87, "The new pulse avoids shader switches and icon scaling on the beat. Map lookups are light and the haptic ticks stay short and clean on fast songs up to 600 BPM.")
            ),
            knownIssues = listOf(
                "Real phone frame-cost readings for 0.2.9.3 are not measured yet. The pulse-to-haptic sync, Beat filler switch, song-palette glow, lyrics sheet first frame and BitChord art still need a phone check on a 120 Hz AMOLED screen."
            )
        ),
        Release(
            version = "0.2.9.2",
            summary = "Pulse-only polish: no flicker, clean thin thumbnail rim glow, per-song timing map with beats, kicks, drops and quiet parts, and steady timing up to 600 BPM.",
            metrics = listOf(
                m("ui", 96, "Pulses breathe with a smooth rise and fall. The thumbnail rim is one thin soft glow with no fat halo. Settings row outlines stay solid clear white while nothing plays."),
                m("stability", 94, "Each song scans once on first play and saves a timing map of a few KB. Later plays load the map without a rescan. The beat clock follows the map and audio position after seeks, pause, track changes and long sessions."),
                m("interconnectivity", 86, "No change to Discord, Spotify sign-in or local playback. The Accurate pulses switch chooses between the saved map and the simpler live equaliser path."),
                m("performance", 86, "The scanner runs once in the background after the first play. The beat clock uses the map and live equaliser with low frame work on 120 Hz screens.")
            ),
            knownIssues = listOf(
                "Real phone frame-cost readings for 0.2.9.2 are not measured yet. The scanner and the pulse need a phone check on a 120 Hz AMOLED screen.",
                "Pulse feel on slow songs, fast breakcore and quiet parts still needs a phone check with headphones and the speaker."
            )
        ),
        Release(
            version = "0.2.9.1 test edition",
            edition = Edition.LOGGING,
            summary = "Separate logging-only test edition of 0.2.9 for one tester. All 0.2.9 features stay the same. Adds continuous phone readings and plain-text logs in a 25 MB file.",
            metrics = listOf(
                m("ui", 90, "Adds a logs card in Settings with Export and Share. No other screen changes."),
                m("stability", 91, "Keeps the 0.2.9 playback and pulse behaviour and adds event, slowdown, error and crash logging."),
                m("interconnectivity", 84, "Keeps the same Discord card and Spotify connection as 0.2.9."),
                m("performance", 78, "Samples phone readings every 0.1 seconds while the app runs, so battery use is higher than the normal build.")
            )
        ),
        Release(
            version = "0.2.9",
            summary = "Smooth pulse and haptics rework, Accurate pulses, 600 BPM tests, fine-glow normal player, full-bleed BitChord player, Home visualizer, Insane backgrounds and Discord member-list fix.",
            metrics = listOf(
                m("ui", 94, "Rebuilds the normal pulse with fine glow and thin rims, makes the BitChord player full-bleed with bottom blur and transparent lyrics, adds the Home header visualizer and per-effect switches."),
                m("stability", 91, "Uses the audio playback clock with anchored tempo changes, stops pulse and haptics when idle or screen-off, keeps the previous cover until the next loads, and clears Discord on pause or stop."),
                m("interconnectivity", 84, "Discord member list now shows Listening to <artist> with STATE display type while keeping the Listening card, Spotify name, Bearer token and scope."),
                m("performance", 82, "The beat estimator runs a rolling window and three light filters, all idle and hidden animations stop, and effects keep separate switches; phone measurements are still needed.")
            ),
            knownIssues = listOf(
                "Real phone CPU and RAM readings for 0.2.9 are not measured yet. The 0.2.7.8 baseline was 38 to 61 percent on-screen playback and 86 to 137 MB.",
                "Live Discord member-list display, launcher icon switch, BitChord visuals, sticky rain, pulse feel and haptics still need a phone check.",
                "The launcher icon picker keeps the unchanged default icon and the existing built-in vector glass icon; no new picture is used."
            )
        ),
        Release(
            version = "0.2.8.1",
            summary = "Local music Library, glass launcher icon picker, start page, Quick startup, sticky rain design, tab strip blur and fixes from the phone video.",
            metrics = listOf(
                m("ui", 90, "Adds crisp lyric lines, a state-matched translate pill, a status-bar fade on every list, the local Library section and the app icon picker."),
                m("stability", 88, "Keeps mini player art and controls during sheet motion, clears the Discord card when nothing plays, and keeps lyric controls clear of the volume row."),
                m("interconnectivity", 76, "Discord now shows the Listening card only while a song actually plays and clears on pause or stop; local files play without a Spotify session."),
                m("performance", 76, "Adds Quick startup, keeps local import light, blurs only the chosen bottom strip and keeps all existing hidden-animation stops.")
            ),
            knownIssues = listOf(
                "Real phone CPU and RAM readings for 0.2.8.1 are not measured yet. The 0.2.7.8 baseline was 38 to 61 percent on-screen playback and 86 to 137 MB.",
                "The live Discord card, the glass launcher icon switch, local file playback, sticky rain and lyric fixes still need a phone check.",
                "The launcher icon change may take a few seconds to show on the home screen; closing and reopening the home screen refresh helps on some launchers."
            )
        ),
        Release(
            version = "0.2.8",
            summary = "Official Spotify Listening card, Glass VFX modes, haptics up to 600 BPM, optional BitChord player style, patch notes page and UI fixes.",
            metrics = listOf(
                m("ui", 88, "Adds Glass VFX modes, the optional BitChord player style, centred lyrics, haptic strength controls and this patch notes page."),
                m("stability", 86, "Fixes the tab glass circle drag, the lyrics chip clipping during the pulse and clean pause and resume when audio output changes."),
                m("interconnectivity", 72, "Discord now shows the official Spotify Listening card with song title, artists, cover art and a moving time bar."),
                m("performance", 80, "Cuts cover decoding to display size, stops hidden animations and keeps blur to the bottom strip; phone measurements are still needed.")
            ),
            knownIssues = listOf(
                "Real phone CPU and RAM readings for 0.2.8 are not measured yet. The 0.2.7.8 baseline was 38 to 61 percent on-screen playback and 86 to 137 MB.",
                "The live Discord card, the BitChord player style and the audio output switch still need a phone check.",
                "Items moved to 0.2.8.1 are not working yet: local music Library, glass logo icon picker, start page picker, Quick startup, second rain design and strip blur behind the tab bar."
            )
        ),
        Release(
            version = "0.2.7.8",
            summary = "Discord gateway login fixed with OAuth2 PKCE and Bearer token, and the old native SDK path removed.",
            metrics = listOf(
                m("ui", 60, "Keeps the existing glass interface and updates Settings and diagnostics text for the OAuth flow."),
                m("stability", 90, "Fixes the Discord gateway 4004 login failure and removes the old native SDK path, jars, service and :discord process."),
                m("interconnectivity", 92, "Uses OAuth2 PKCE with scopes openid sdk.social_layer_presence, sends the token as a Bearer token on gateway v10, refreshes near expiry and retries once after a close code."),
                m("performance", 66, "Removes the old Discord SDK load and keeps all gateway network work on background daemon threads.")
            )
        ),
        Release(
            version = "0.2.7.7",
            summary = "Discord Rich Presence moved to a main-process Kotlin gateway WebSocket client.",
            metrics = listOf(
                m("ui", 58, "Renames Settings and diagnostics text for the gateway client; card content stays the same."),
                m("stability", 84, "Fixes the 0.2.7.6 freeze by removing the bound :discord service and transparent host Activity from the active path."),
                m("interconnectivity", 86, "Moves Rich Presence to a main-process Kotlin WebSocket client written from Discord's gateway protocol documentation, with heartbeats and backoff."),
                m("performance", 70, "Avoids starting any Discord work at app startup and runs only while sharing is on and a card is active.")
            )
        ),
        Release(
            version = "0.2.7.6",
            summary = "Discord card kept alive when the app moves to the background.",
            metrics = listOf(
                m("ui", 50, "No visual changes."),
                m("stability", 78, "Keeps the Discord card alive when the app moves to the background by binding from the application context and skipping clear and unbind on pause, stop and destroy."),
                m("interconnectivity", 75, "Stops the card vanishing after the app leaves the foreground; cover art is sent as the large image when it is a short HTTPS link."),
                m("performance", 55, "Removes unnecessary Discord disconnect work on every activity pause and stop.")
            )
        ),
        Release(
            version = "0.2.7.5",
            summary = "Discord Activity name call fixed for the isolated process.",
            metrics = listOf(
                m("ui", 45, "Adds a small saved last-step marker to diagnostics."),
                m("stability", 80, "Fixes the :discord process abort in 0.2.7.4 by passing the Activity name with the correct C ABI in Discord_Activity_SetName."),
                m("interconnectivity", 68, "Allows the SDK card send to complete instead of stopping before the card is sent; a single retry runs, never a loop."),
                m("performance", 45, "No change.")
            )
        ),
        Release(
            version = "0.2.7.4",
            summary = "Signed-in Discord SDK client made primary with extra send diagnostics.",
            metrics = listOf(
                m("ui", 40, "Adds send path, client status and activity field diagnostics."),
                m("stability", 48, "Makes the signed-in SDK client primary and local RPC only a fallback; a native abort still stops the card in this build."),
                m("interconnectivity", 62, "Waits for Status::Ready before sending and validates activity fields."),
                m("performance", 42, "No change.")
            )
        ),
        Release(
            version = "0.2.7.3",
            summary = "Discord card send path repaired with callback diagnostics.",
            metrics = listOf(
                m("ui", 40, "Adds callback result and error code diagnostics."),
                m("stability", 52, "Fixes the card send path; local RPC is tried first with the signed-in client as fallback."),
                m("interconnectivity", 58, "Sends Playing activity with Listening text, Android platform and Unix-second timestamps; raw cover URLs are omitted."),
                m("performance", 42, "No change.")
            )
        ),
        Release(
            version = "0.2.7.2",
            summary = "Discord SDK moved into a separate :discord process.",
            metrics = listOf(
                m("ui", 35, "Adds an honest status line when the isolated Discord process stops."),
                m("stability", 50, "Isolates the Discord SDK in its own :discord process so a crash there does not stop the music app."),
                m("interconnectivity", 48, "Starts the :discord process only from the Share playing song switch."),
                m("performance", 48, "No Discord SDK load at cold start.")
            )
        ),
        Release(
            version = "0.2.7.1",
            summary = "Launch crash fixed with lazy Discord SDK loading.",
            metrics = listOf(
                m("ui", 30, "No visual changes."),
                m("stability", 58, "Fixes the launch crash by lazy-loading the Discord SDK and bundling the WebRTC helper jar."),
                m("interconnectivity", 42, "Continues the first Discord Rich Presence path with the SDK loaded on demand."),
                m("performance", 40, "Delays native SDK load until sharing is requested.")
            )
        ),
        Release(
            version = "0.2.7",
            summary = "First Discord Rich Presence path, card customisation and player polish.",
            metrics = listOf(
                m("ui", 72, "Adds Discord card customisation, sleep timer moon, queue gestures, list improvements and clip fixes."),
                m("stability", 64, "Improves button pulses, lyrics pulse clipping and Wrapped counters."),
                m("interconnectivity", 60, "Adds the first real Discord Rich Presence path through the Discord Social SDK."),
                m("performance", 52, "Adds compact Wrapped storage and avoids timers while paused or stopped.")
            )
        ),
        Release(
            version = "0.2.6",
            summary = "Full-player backdrop, first settings round, Weather pack, Wrapped and many fixes.",
            metrics = listOf(
                m("ui", 78, "Adds full-player art backdrop, glass-circle choice, closing tabs, Weather pack, Wrapped, mini-player morph, translated lyrics, BPM outlines and clear glass."),
                m("stability", 70, "Fixes haptics, text clipping, dock bubble, weather chips and Android 16 service behaviour."),
                m("interconnectivity", 55, "Adds Spotify pairing login, catalog through Pathfinder, lyrics and a Discord connection card."),
                m("performance", 58, "Decodes cover art at display size, stops hidden animation and keeps blur to the bottom strip.")
            )
        ),
        Release(
            version = "0.2.5",
            summary = "Player and settings polish with better caching.",
            metrics = listOf(
                m("ui", 60, "Polishes the glass player, mini player, Settings cards and list layouts."),
                m("stability", 55, "Improves playback recovery after network errors and reduces repeated retry stalls."),
                m("interconnectivity", 48, "Caches Spotify catalog responses and lyrics to cut repeat requests."),
                m("performance", 46, "Adds an artwork memory cache and smaller downsampled cover bitmaps.")
            )
        ),
        Release(
            version = "0.2.4",
            summary = "Sign-in, playback and cache reliability round.",
            metrics = listOf(
                m("ui", 48, "Adds clearer Settings rows and a compact player layout."),
                m("stability", 50, "Fixes sign-in token refresh and on-device playback resume after interruptions."),
                m("interconnectivity", 44, "Improves token refresh and Spotify Web API request retries."),
                m("performance", 38, "Adds a disk cache for streamed songs and album art.")
            )
        ),
        Release(
            version = "0.2.3",
            summary = "First public Android build of Rustify Mobile.",
            metrics = listOf(
                m("ui", 42, "First Android build with the glass player, Home, Search, Library and Settings."),
                m("stability", 38, "Core on-device playback, Spotify sign-in and catalog browsing work; later builds harden network and service handling."),
                m("interconnectivity", 35, "Connects to Spotify with PKCE sign-in and the Web API."),
                m("performance", 30, "First Rust JNI core with playback and basic cache.")
            )
        )
    )

    private val releases: List<Release> = allReleases.filter {
        it.edition == Edition.CLEAN || SHOW_LOGGING_EDITION
    }

    /** Opens the patch notes as a full-screen in-app page. */
    fun show(context: Context, accent: Int) {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dm = context.resources.displayMetrics.density
        val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding((16f * dm).toInt(), (28f * dm).toInt(), (16f * dm).toInt(), (18f * dm).toInt())
        }
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (8f * dm).toInt())
        }
        val back = GlassButton(context).apply {
            configure("back", null, 42f, false, accent, 19f)
            contentDescription = "Close patch notes"
            action = { dialog.dismiss() }
        }
        head.addView(back)
        val headCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10f * dm).toInt(), 0, 0, 0)
        }
        headCol.addView(Ui.label(context, "Patch notes", 24f, Color.WHITE))
        headCol.addView(Ui.label(context, "Every shipped version, newest first", 12.5f, Color.WHITE, 0.66f))
        head.addView(headCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(head)

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (12f * dm).toInt())
        }
        for (release in releases) list.addView(releaseCard(context, accent, release), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (12f * dm).toInt() })
        scroll.addView(list)
        column.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun releaseCard(context: Context, accent: Int, release: Release): View {
        val dm = context.resources.displayMetrics.density
        val card = GlassCard(context).apply {
            cornerDp = 24f
            this.accent = accent
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (14f * dm).toInt()
            setPadding(p, (12f * dm).toInt(), p, (12f * dm).toInt())
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(Ui.label(context, "Version ${release.version}", 18f, Color.WHITE), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (release.version == releases.first().version) {
            val badge = TextView(context).apply {
                text = "Current"
                textSize = 10f * Ui.textScale
                setTextColor(Color.WHITE)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding((7f * dm).toInt(), (2f * dm).toInt(), (7f * dm).toInt(), (2f * dm).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 20f * dm
                    setColor(accent)
                }
            }
            titleRow.addView(badge)
        }
        col.addView(titleRow)
        col.addView(Ui.label(context, release.summary, 12.5f, Color.WHITE, 0.68f).apply {
            maxLines = 6
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
            setPadding(0, (2f * dm).toInt(), 0, (8f * dm).toInt())
        })

        val noteView = Ui.label(context, "Tap an icon to read what changed.", 12f, Color.WHITE, 0.72f).apply {
            maxLines = 5
            ellipsize = null
            setLineSpacing(1f * dm, 1f)
            setPadding((2f * dm).toInt(), (8f * dm).toInt(), (2f * dm).toInt(), 0)
        }

        val tiles = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (metric in release.metrics) {
            val tile = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val btn = GlassButton(context).apply {
                configure(metric.icon, null, 42f, false, accent, 18f)
                contentDescription = "${release.version} ${metric.label}: ${metric.percent} percent"
                action = {
                    noteView.text = "${metric.label} ${metric.percent}% · ${metric.note}"
                    noteView.setTextColor(Color.WHITE)
                }
            }
            tile.addView(btn, LinearLayout.LayoutParams((42f * dm).toInt(), (42f * dm).toInt()))
            tile.addView(Ui.label(context, metric.label, 9.5f, Color.WHITE, 0.78f).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(0, (3f * dm).toInt(), 0, (3f * dm).toInt())
            })
            val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = metric.percent.coerceIn(0, 100)
                progressTintList = ColorStateList.valueOf(accent)
                progressBackgroundTintList = ColorStateList.valueOf(Color.argb(48, 255, 255, 255))
                contentDescription = "${metric.label} score ${metric.percent} percent"
            }
            tile.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (5f * dm).toInt().coerceAtLeast(3)))
            tile.addView(Ui.label(context, "${metric.percent}%", 9f, Color.WHITE, 0.58f).apply {
                gravity = Gravity.CENTER
                setPadding(0, (1f * dm).toInt(), 0, 0)
            })
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins((2f * dm).toInt(), 0, (2f * dm).toInt(), 0)
            tiles.addView(tile, lp)
        }
        col.addView(tiles)
        col.addView(noteView)

        if (release.knownIssues.isNotEmpty()) {
            val issueCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val p = (10f * dm).toInt()
                setPadding(p, (8f * dm).toInt(), p, (8f * dm).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * dm
                    setColor(Color.argb(26, 239, 68, 68))
                    setStroke((1f * dm).toInt().coerceAtLeast(1), Color.argb(110, 239, 68, 68))
                }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (8f * dm).toInt()
            issueCol.addView(Ui.label(context, "Not working yet / known issues", 13.5f, Color.WHITE))
            for (issue in release.knownIssues) {
                issueCol.addView(Ui.label(context, "• $issue", 12f, Color.WHITE, 0.78f).apply {
                    maxLines = 8
                    ellipsize = null
                    setLineSpacing(1f * dm, 1f)
                    setPadding(0, (3f * dm).toInt(), 0, 0)
                })
            }
            col.addView(issueCol, lp)
        }
        card.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        return card
    }
}
