/*
 * Cassette: búsqueda de datos de discos en MusicBrainz.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer

/** Un disco de MusicBrainz, tal como sale en la lista para elegir. */
data class MbRelease(
        val id: String,
        val title: String,
        val artist: String,
        val year: String,
        val country: String,
        val format: String,
        val trackCount: Int,
        /** Solo en búsquedas por canción: dónde está esa canción en este disco. */
        val disc: Int = 0,
        val track: Int = 0,
        val recordingTitle: String = "",
        val recordingArtist: String = ""
) {
    fun label() = buildString {
        append(title)
        if (artist.isNotEmpty()) append(" — ").append(artist)
        val extra = listOf(year, format, country, if (trackCount > 0) "$trackCount pistas" else "").filter { it.isNotEmpty() }
        if (extra.isNotEmpty()) append("\n").append(extra.joinToString(" · "))
        if (track > 0) append(if (extra.isEmpty()) "\n" else " · ").append("pista ").append(if (disc > 1) "$disc-$track" else "$track")
    }
}

data class MbTrack(val disc: Int, val position: Int, val title: String, val artist: String)

data class MbReleaseDetail(val release: MbRelease, val tracks: List<MbTrack>)

object MusicBrainz {
    private const val BASE = "https://musicbrainz.org/ws/2/"
    private const val UA = "Cassette/1.0 (reproductor personal basado en VLC for Android)"
    private var lastCall = 0L

    /** Discos que contienen una canción (título + artista). */
    fun searchRecording(title: String, artist: String): List<MbRelease> {
        val q = buildString {
            append("recording:\"").append(esc(title)).append('"')
            if (artist.isNotBlank()) append(" AND artist:\"").append(esc(artist)).append('"')
        }
        val json = get("recording?fmt=json&limit=10&query=" + enc(q)) ?: return emptyList()
        val out = ArrayList<MbRelease>()
        val recs = json.optJSONArray("recordings") ?: return out
        for (i in 0 until recs.length()) {
            val r = recs.getJSONObject(i)
            val recArtist = credit(r.optJSONArray("artist-credit"))
            val rels = r.optJSONArray("releases") ?: continue
            for (j in 0 until rels.length()) {
                val rel = rels.getJSONObject(j)
                val media = rel.optJSONArray("media")?.optJSONObject(0)
                val trackNo = media?.optJSONArray("track")?.optJSONObject(0)?.optString("number")?.toIntOrNull() ?: 0
                out.add(MbRelease(
                        id = rel.getString("id"),
                        title = rel.optString("title"),
                        artist = credit(rel.optJSONArray("artist-credit")).ifEmpty { recArtist },
                        year = rel.optString("date").take(4),
                        country = rel.optString("country"),
                        format = media?.optString("format").orEmpty(),
                        trackCount = rel.optInt("track-count"),
                        disc = media?.optInt("position", 1) ?: 1,
                        track = trackNo,
                        recordingTitle = r.optString("title"),
                        recordingArtist = recArtist))
            }
        }
        // Primero los discos oficiales más antiguos (suele ser el original)
        return out.distinctBy { it.id }.sortedWith(compareBy({ it.year.isEmpty() }, { it.year })).take(25)
    }

    /** Discos por título y artista. */
    fun searchRelease(album: String, artist: String): List<MbRelease> {
        val q = buildString {
            append("release:\"").append(esc(album)).append('"')
            if (artist.isNotBlank()) append(" AND artist:\"").append(esc(artist)).append('"')
        }
        val json = get("release?fmt=json&limit=25&query=" + enc(q)) ?: return emptyList()
        val rels = json.optJSONArray("releases") ?: return emptyList()
        return (0 until rels.length()).map { i ->
            val rel = rels.getJSONObject(i)
            val media = rel.optJSONArray("media")
            val formats = (0 until (media?.length() ?: 0)).mapNotNull { media!!.getJSONObject(it).optString("format").takeIf { f -> f.isNotEmpty() } }
            MbRelease(rel.getString("id"), rel.optString("title"), credit(rel.optJSONArray("artist-credit")),
                    rel.optString("date").take(4), rel.optString("country"),
                    if (formats.size > 1) "${formats.size}×${formats.first()}" else formats.firstOrNull().orEmpty(),
                    rel.optInt("track-count"))
        }
    }

    /** Lista de pistas de un disco. */
    fun release(id: String): MbReleaseDetail? {
        val rel = get("release/$id?fmt=json&inc=recordings+artist-credits") ?: return null
        val albumArtist = credit(rel.optJSONArray("artist-credit"))
        val tracks = ArrayList<MbTrack>()
        val media = rel.optJSONArray("media") ?: JSONArray()
        for (m in 0 until media.length()) {
            val medium = media.getJSONObject(m)
            val disc = medium.optInt("position", m + 1)
            val ts = medium.optJSONArray("tracks") ?: continue
            for (t in 0 until ts.length()) {
                val tr = ts.getJSONObject(t)
                tracks.add(MbTrack(disc, tr.optInt("position", t + 1), tr.optString("title"),
                        credit(tr.optJSONArray("artist-credit")).ifEmpty { albumArtist }))
            }
        }
        val r = MbRelease(id, rel.optString("title"), albumArtist, rel.optString("date").take(4),
                rel.optString("country"), "", tracks.size)
        return MbReleaseDetail(r, tracks)
    }

    private fun credit(arr: JSONArray?): String {
        if (arr == null) return ""
        return buildString {
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                append(c.optString("name").ifEmpty { c.optJSONObject("artist")?.optString("name").orEmpty() })
                append(c.optString("joinphrase"))
            }
        }.trim()
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** MusicBrainz responde 503 cuando va cargado o se le pregunta muy seguido: se reintenta con espera. */
    private fun get(path: String): JSONObject? {
        var last: IOException? = null
        for (attempt in 0 until 4) {
            try {
                return getOnce(path)
            } catch (e: Busy) {
                last = e
                Thread.sleep(1500L * (attempt + 1))
            }
        }
        throw last ?: IOException("MusicBrainz no responde")
    }

    private class Busy(code: Int) : IOException("MusicBrainz está saturado ($code); prueba en un rato")

    @Synchronized
    private fun getOnce(path: String): JSONObject? {
        // MusicBrainz pide como mucho una petición por segundo
        val wait = 1100 - (System.currentTimeMillis() - lastCall)
        if (wait > 0) Thread.sleep(wait)
        lastCall = System.currentTimeMillis()
        val conn = URL(BASE + path).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json")
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        try {
            val code = conn.responseCode
            if (code == 404) return null
            if (code == 503 || code == 429) throw Busy(code)
            if (code !in 200..299) throw IOException("MusicBrainz respondió $code")
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    /** Para comparar títulos sin mayúsculas, acentos ni signos. */
    fun normalize(s: String): String = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("\\(.*?\\)|\\[.*?]"), " ")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
}
