/*
 * Cassette: pantalla de letras del reproductor de audio.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.lyrics

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import java.util.Locale

/** Letra a pantalla completa: el verso que suena se resalta y se centra; tocar un verso salta a él. */
class LyricsDialog : DialogFragment() {

    private lateinit var scroll: ScrollView
    private lateinit var linesBox: LinearLayout
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var retry: Button
    private lateinit var offsetLabel: TextView
    private lateinit var syncRow: LinearLayout
    private val lineViews = ArrayList<TextView>()
    private var shownLyrics: Lyrics? = null
    private var highlighted = -1

    private val accent = Color.parseColor("#FF8800")
    private val bgColor = Color.parseColor("#1E2A38")
    private val dim = Color.parseColor("#99FFFFFF")

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = Dialog(requireContext(), android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(buildView())
        return dialog
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun buildView(): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
        }
        // Cabecera: título y cerrar
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(8), dp(8))
        }
        header.addView(TextView(ctx).apply {
            text = getString(R.string.cassette_lyrics)
            setTextColor(accent)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
            text = "✕"
            textSize = 20f
            setTextColor(Color.WHITE)
            setOnClickListener { dismiss() }
        })
        root.addView(header)

        // Zona central: letra, o estado (buscando / no encontrada)
        val center = FrameLayout(ctx)
        scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        linesBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(160), dp(24), dp(240))
        }
        scroll.addView(linesBox)
        center.addView(scroll)
        val statusBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        progress = ProgressBar(ctx)
        status = TextView(ctx).apply {
            setTextColor(dim)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(12))
        }
        retry = Button(ctx).apply {
            text = getString(R.string.cassette_lyrics_retry)
            setOnClickListener { LyricsManager.retry(ctx, viewLifecycleScope()) }
        }
        statusBox.addView(progress)
        statusBox.addView(status)
        statusBox.addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        center.addView(statusBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(center, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Pie: ajuste fino de la sincronización
        syncRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(16))
        }
        fun syncButton(label: String, action: () -> Unit) = Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
            text = label
            setTextColor(Color.WHITE)
            setOnClickListener { action() }
        }
        syncRow.addView(syncButton("−0,5 s") { LyricsManager.adjustOffset(ctx, -500) })
        offsetLabel = TextView(ctx).apply {
            setTextColor(dim)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnLongClickListener { LyricsManager.resetOffset(ctx); true }
        }
        syncRow.addView(offsetLabel)
        syncRow.addView(syncButton("+0,5 s") { LyricsManager.adjustOffset(ctx, 500) })
        root.addView(syncRow)
        return root
    }

    private fun viewLifecycleScope() = lifecycleScope

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    LyricsManager.state.collect { render(it) }
                }
                launch {
                    combine(LyricsManager.currentLine, LyricsManager.offset) { line, off -> line to off }.collect { (line, off) ->
                        highlight(line)
                        offsetLabel.text = getString(R.string.cassette_lyrics_offset,
                                String.format(Locale.getDefault(), "%+.1f", off / 1000f))
                    }
                }
            }
        }
    }

    private fun render(state: LyricsManager.State) {
        val loaded = state as? LyricsManager.State.Loaded
        progress.visibility = if (state is LyricsManager.State.Loading) View.VISIBLE else View.GONE
        retry.visibility = if (state is LyricsManager.State.NotFound) View.VISIBLE else View.GONE
        status.visibility = if (loaded == null) View.VISIBLE else View.GONE
        status.text = when (state) {
            is LyricsManager.State.Loading -> getString(R.string.cassette_lyrics_loading)
            is LyricsManager.State.None -> getString(R.string.cassette_lyrics_nothing_playing)
            else -> getString(R.string.cassette_lyrics_not_found)
        }
        scroll.visibility = if (loaded != null) View.VISIBLE else View.GONE
        syncRow.visibility = if (loaded?.lyrics?.synced == true) View.VISIBLE else View.GONE
        val lyrics = loaded?.lyrics
        if (lyrics == shownLyrics) return
        shownLyrics = lyrics
        linesBox.removeAllViews()
        lineViews.clear()
        highlighted = -1
        if (lyrics == null) return
        val ctx = requireContext()
        if (!lyrics.synced) linesBox.addView(TextView(ctx).apply {
            text = "${getString(R.string.cassette_lyrics_unsynced)} · ${lyrics.source}"
            setTextColor(dim)
            textSize = 13f
            setPadding(0, 0, 0, dp(16))
        })
        for (line in lyrics.lines) {
            val tv = TextView(ctx).apply {
                text = line.text.ifEmpty { "♪" }
                textSize = if (lyrics.synced) 22f else 18f
                setTextColor(if (lyrics.synced) dim else Color.WHITE)
                setPadding(0, dp(8), 0, dp(8))
                if (lyrics.synced && line.time >= 0) setOnClickListener {
                    PlaybackService.instance?.seek((line.time - LyricsManager.offset.value).coerceAtLeast(0), fromUser = true)
                }
            }
            linesBox.addView(tv)
            lineViews.add(tv)
        }
        if (lyrics.synced) highlight(LyricsManager.currentLine.value)
    }

    private fun highlight(index: Int) {
        if (shownLyrics?.synced != true || index == highlighted) return
        lineViews.getOrNull(highlighted)?.apply {
            setTextColor(dim)
            setTypeface(null, Typeface.NORMAL)
        }
        highlighted = index
        val tv = lineViews.getOrNull(index) ?: return
        tv.setTextColor(accent)
        tv.setTypeface(null, Typeface.BOLD)
        tv.post { scroll.smoothScrollTo(0, (tv.top + linesBox.top + tv.height / 2 - scroll.height / 2).coerceAtLeast(0)) }
    }
}
