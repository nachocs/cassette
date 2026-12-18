/*
 * Cassette: la letra encima de la carátula, en el reproductor a pantalla completa.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.tools.Settings
import org.videolan.vlc.PlaybackService

/**
 * Capa con la letra que va dentro del recuadro de la carátula. Con letra sincronizada, el verso
 * que suena se resalta y se centra; sin sincronizar, el texto avanza con la canción.
 *
 * No atiende toques: los gestos (deslizar para cambiar de canción, tocar) siguen llegando a la
 * carátula. Tocar la carátula enseña u oculta la letra ([toggle]).
 */
@SuppressLint("ViewConstructor")
class LyricsCoverView(context: Context) : FrameLayout(context) {

    companion object {
        /** Enseñar la letra sobre la carátula (sí por defecto). */
        const val KEY_PLAYER = "cassette_lyrics_player"
    }

    private val scroll = object : ScrollView(context) {
        // Sin toques: el desplazamiento lo lleva la canción
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent?) = false
        override fun onInterceptTouchEvent(ev: MotionEvent?) = false
    }
    private val linesBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val lineViews = ArrayList<TextView>()
    private var shownLyrics: Lyrics? = null
    private var highlighted = -1
    private var scope: CoroutineScope? = null

    private val accent = Color.parseColor("#FF8800")
    private val dim = Color.parseColor("#B3FFFFFF")

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    init {
        setBackgroundColor(Color.parseColor("#C8101820"))
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        scroll.isVerticalScrollBarEnabled = false
        scroll.isVerticalFadingEdgeEnabled = true
        scroll.setFadingEdgeLength(dp(48))
        scroll.addView(linesBox, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        visibility = GONE
    }

    override fun dispatchTouchEvent(ev: MotionEvent?) = false

    private fun enabled() = Settings.getInstance(context).getBoolean(KEY_PLAYER, true)

    /** Enseña u oculta la letra. Devuelve false si no hay letra (no se cambia nada). */
    fun toggle(): Boolean {
        if (LyricsManager.state.value !is LyricsManager.State.Loaded) return false
        Settings.getInstance(context).edit().putBoolean(KEY_PLAYER, !enabled()).apply()
        render()
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scope?.cancel()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = s
        s.launch { LyricsManager.state.collect { render() } }
        s.launch { LyricsManager.currentLine.collect { highlight(it, smooth = true) } }
        s.launch { followUnsynced() }
        render()
    }

    override fun onDetachedFromWindow() {
        scope?.cancel()
        scope = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Medio recuadro libre arriba y abajo para que el primer y el último verso puedan centrarse
        linesBox.setPadding(dp(20), h / 2, dp(20), h / 2)
        val line = highlighted
        highlighted = -1
        post { highlight(line, smooth = false) }
    }

    private fun render() {
        val lyrics = (LyricsManager.state.value as? LyricsManager.State.Loaded)?.lyrics
        visibility = if (lyrics != null && enabled()) VISIBLE else GONE
        if (lyrics == shownLyrics) return
        shownLyrics = lyrics
        linesBox.removeAllViews()
        lineViews.clear()
        highlighted = -1
        if (lyrics == null) return
        for (line in lyrics.lines) {
            val tv = TextView(context).apply {
                text = line.text.ifEmpty { "♪" }
                gravity = Gravity.CENTER_HORIZONTAL
                textSize = if (lyrics.synced) 21f else 17f
                setTextColor(if (lyrics.synced) dim else Color.WHITE)
                setShadowLayer(4f, 0f, 1f, Color.BLACK)
                setPadding(0, dp(6), 0, dp(6))
            }
            linesBox.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            lineViews.add(tv)
        }
        scroll.scrollTo(0, 0)
        if (lyrics.synced) post { highlight(LyricsManager.currentLine.value, smooth = false) }
    }

    private fun highlight(index: Int, smooth: Boolean) {
        if (shownLyrics?.synced != true || index == highlighted) return
        lineViews.getOrNull(highlighted)?.apply {
            setTextColor(dim)
            setTypeface(null, Typeface.NORMAL)
        }
        highlighted = index
        val tv = lineViews.getOrNull(index) ?: return
        tv.setTextColor(accent)
        tv.setTypeface(null, Typeface.BOLD)
        tv.post {
            val y = (tv.top + tv.height / 2 - scroll.height / 2).coerceAtLeast(0)
            if (smooth) scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)
        }
    }

    /** Letra sin sincronizar: el texto avanza al ritmo de la canción. */
    private suspend fun followUnsynced() {
        while (true) {
            delay(500)
            if (shownLyrics?.synced != false || visibility != VISIBLE) continue
            val service = PlaybackService.instance ?: continue
            val length = service.length
            if (length <= 0) continue
            val box = linesBox.height - linesBox.paddingTop - linesBox.paddingBottom
            val fraction = (service.getTime().toFloat() / length).coerceIn(0f, 1f)
            scroll.smoothScrollTo(0, (box * fraction).toInt())
        }
    }
}
