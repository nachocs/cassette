/*
 * Cassette: letras de canciones.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.lyrics

/** Una línea de letra; [time] en milisegundos, -1 si la letra no está sincronizada. */
data class LyricLine(val time: Long, val text: String)

/**
 * Letra de una canción. Si [synced] es falso, las líneas no tienen tiempo y solo
 * se pueden mostrar enteras (sin seguir la canción).
 */
data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val source: String) {

    /** Índice de la línea que suena en [timeMs], o -1 si aún no ha empezado la primera. */
    fun lineAt(timeMs: Long): Int {
        if (!synced || lines.isEmpty()) return -1
        var lo = 0
        var hi = lines.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].time <= timeMs) {
                found = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        return found
    }

    /** Texto en formato LRC, para guardarlo en la caché. */
    fun toLrc(): String = buildString {
        for (l in lines) {
            if (synced) {
                val t = l.time.coerceAtLeast(0)
                append('[')
                append("%02d:%02d.%02d".format(t / 60_000, (t / 1000) % 60, (t % 1000) / 10))
                append(']')
            }
            append(l.text)
            append('\n')
        }
    }

    companion object {
        private val TIME_TAG = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
        private val OFFSET_TAG = Regex("""^\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
        private val META_TAG = Regex("""^\[[a-zA-Z#]+:.*]$""")

        /**
         * Lee texto LRC. Admite varias marcas de tiempo por línea, `[offset:±ms]` y
         * marcas de palabra `<mm:ss.xx>` (se quitan). Si no hay ninguna marca de tiempo,
         * se devuelve como letra sin sincronizar. Devuelve null si no hay texto útil.
         */
        fun parse(text: String, source: String): Lyrics? {
            var offset = 0L
            val timed = ArrayList<LyricLine>()
            val plain = ArrayList<LyricLine>()
            for (raw in text.lineSequence()) {
                val line = raw.trim().removePrefix("﻿")
                if (line.isEmpty()) {
                    plain.add(LyricLine(-1, ""))
                    continue
                }
                val offsetMatch = OFFSET_TAG.find(line)
                if (offsetMatch != null) {
                    offset = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                    continue
                }
                val tags = ArrayList<Long>()
                var rest = line
                while (true) {
                    val m = TIME_TAG.find(rest) ?: break
                    if (m.range.first != 0) break
                    val min = m.groupValues[1].toLong()
                    val sec = m.groupValues[2].toLong()
                    val frac = m.groupValues[3]
                    val ms = when (frac.length) {
                        0 -> 0L
                        1 -> frac.toLong() * 100
                        2 -> frac.toLong() * 10
                        else -> frac.take(3).toLong()
                    }
                    tags.add(min * 60_000 + sec * 1000 + ms)
                    rest = rest.substring(m.range.last + 1)
                }
                val lyric = rest.replace(Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>"""), "").trim()
                if (tags.isEmpty()) {
                    if (!META_TAG.matches(line)) plain.add(LyricLine(-1, lyric))
                } else {
                    for (t in tags) timed.add(LyricLine(t, lyric))
                }
            }
            if (timed.isNotEmpty()) {
                // El offset positivo adelanta la letra (formato LRC)
                val lines = timed.map { it.copy(time = (it.time - offset).coerceAtLeast(0)) }.sortedBy { it.time }
                if (lines.none { it.text.isNotEmpty() }) return null
                return Lyrics(lines, true, source)
            }
            val lines = plain.dropWhile { it.text.isEmpty() }.dropLastWhile { it.text.isEmpty() }
            if (lines.isEmpty()) return null
            return Lyrics(lines, false, source)
        }
    }
}
