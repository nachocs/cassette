/*
 * Cassette: busca y sigue la letra de la canción que suena.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.lyrics

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Orden de búsqueda de la letra:
 *  1. Un fichero .lrc junto a la canción (mismo nombre).
 *  2. La caché de Cassette (letras ya descargadas).
 *  3. LRCLIB (lrclib.net), si está activada la búsqueda en internet. Se exige que la duración
 *     coincida (±3 s) para no coger la letra sincronizada de otra versión de la canción.
 * Cada canción puede llevar un ajuste fino de sincronización (offset) que se guarda.
 */
object LyricsManager {
    private const val TAG = "Cassette/Lyrics"
    const val KEY_ONLINE = "cassette_lyrics_online"
    const val KEY_ANDROID_AUTO = "cassette_lyrics_android_auto"
    private const val KEY_OFFSET_PREFIX = "cassette_lyrics_offset_"
    private const val NOT_FOUND_RETRY_MS = 3L * 24 * 3600 * 1000
    private const val USER_AGENT = "Cassette/1.0 (reproductor personal basado en VLC for Android)"

    sealed class State {
        object None : State()
        object Loading : State()
        object NotFound : State()
        data class Loaded(val lyrics: Lyrics) : State()
    }

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state
    private val _currentLine = MutableStateFlow(-1)
    val currentLine: StateFlow<Int> = _currentLine
    private val _offset = MutableStateFlow(0L)
    /** Milisegundos que se adelanta (positivo) o retrasa (negativo) la letra. */
    val offset: StateFlow<Long> = _offset

    @Volatile private var currentKey: String? = null
    private var currentMedia: MediaWrapper? = null
    private var job: Job? = null

    /** Llamar cuando cambia la canción. No hace nada si es la misma. */
    fun onMedia(context: Context, media: MediaWrapper?, scope: CoroutineScope, force: Boolean = false) {
        val key = media?.uri?.toString()
        if (!force && key == currentKey) return
        job?.cancel()
        currentKey = key
        currentMedia = media
        _currentLine.value = -1
        if (media == null || key == null || media.type != MediaWrapper.TYPE_AUDIO) {
            _state.value = State.None
            return
        }
        val settings = Settings.getInstance(context)
        _offset.value = settings.getLong(KEY_OFFSET_PREFIX + hash(key), 0L)
        _state.value = State.Loading
        val appContext = context.applicationContext
        job = scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { find(appContext, media, retryOnline = force) }
            } catch (e: Exception) {
                Log.w(TAG, "Error buscando la letra", e)
                null
            }
            if (currentKey == key) _state.value = result?.let { State.Loaded(it) } ?: State.NotFound
        }
    }

    /** Vuelve a buscar la canción actual, saltándose la marca de «no encontrada». */
    fun retry(context: Context, scope: CoroutineScope) {
        currentMedia?.let { onMedia(context, it, scope, force = true) }
    }

    /** Actualiza la línea actual; devuelve true si ha cambiado. */
    fun onTime(timeMs: Long): Boolean {
        val lyrics = (_state.value as? State.Loaded)?.lyrics ?: return false
        val line = lyrics.lineAt(timeMs + _offset.value)
        if (line == _currentLine.value) return false
        _currentLine.value = line
        return true
    }

    /** Texto de la línea que suena, o null. */
    fun currentLineText(): String? {
        val lyrics = (_state.value as? State.Loaded)?.lyrics ?: return null
        if (!lyrics.synced) return null
        return lyrics.lines.getOrNull(_currentLine.value)?.text?.takeIf { it.isNotBlank() }
    }

    fun adjustOffset(context: Context, deltaMs: Long) {
        val key = currentKey ?: return
        _offset.value += deltaMs
        Settings.getInstance(context).putSingle(KEY_OFFSET_PREFIX + hash(key), _offset.value)
    }

    fun resetOffset(context: Context) {
        val key = currentKey ?: return
        _offset.value = 0L
        Settings.getInstance(context).edit().remove(KEY_OFFSET_PREFIX + hash(key)).apply()
    }

    // ------------------------------------------------------------------ búsqueda

    private fun find(context: Context, media: MediaWrapper, retryOnline: Boolean): Lyrics? {
        fromSidecar(media)?.let { return it }
        val title = media.title?.trim().orEmpty()
        val artist = (media.artistName ?: media.albumArtistName)?.trim().orEmpty()
        val album = media.albumName?.trim().orEmpty()
        val durationSec = media.length / 1000
        val cacheDir = File(context.filesDir, "lyrics").apply { mkdirs() }
        val cacheKey = hash("${artist.lowercase()}|${title.lowercase()}|${album.lowercase()}|$durationSec")
        val cached = File(cacheDir, "$cacheKey.lrc")
        if (cached.exists()) Lyrics.parse(cached.readText(), "caché")?.let { return it }
        val notFound = File(cacheDir, "$cacheKey.none")
        if (!retryOnline && notFound.exists() && System.currentTimeMillis() - notFound.lastModified() < NOT_FOUND_RETRY_MS) return null
        if (!Settings.getInstance(context).getBoolean(KEY_ONLINE, true)) return null
        if (title.isEmpty() || artist.isEmpty()) return null
        val found = fromLrclib(title, artist, album, durationSec)
        if (found != null) {
            cached.writeText(found.toLrc())
            notFound.delete()
        } else notFound.writeText("")
        return found
    }

    private fun fromSidecar(media: MediaWrapper): Lyrics? {
        val uri = media.uri ?: return null
        if (uri.scheme != "file") return null
        val file = File(uri.path ?: return null)
        val base = file.nameWithoutExtension
        val dir = file.parentFile ?: return null
        for (name in listOf("$base.lrc", "$base.LRC", "$base.txt")) {
            val f = File(dir, name)
            if (f.canRead()) Lyrics.parse(f.readText(), "fichero ${f.name}")?.let { return it }
        }
        return null
    }

    private fun fromLrclib(title: String, artist: String, album: String, durationSec: Long): Lyrics? {
        // 1) Búsqueda exacta (necesita álbum y duración)
        if (album.isNotEmpty() && durationSec > 0) {
            val url = "https://lrclib.net/api/get?track_name=${enc(title)}&artist_name=${enc(artist)}" +
                    "&album_name=${enc(album)}&duration=$durationSec"
            httpGet(url)?.let { body -> pick(listOf(JSONObject(body)), durationSec)?.let { return it } }
        }
        // 2) Búsqueda por título y artista; luego con el título limpio («(Remastered 2011)», etc.)
        for (t in listOf(title, cleanTitle(title)).distinct()) {
            val url = "https://lrclib.net/api/search?track_name=${enc(t)}&artist_name=${enc(artist)}"
            val body = httpGet(url) ?: continue
            val arr = JSONArray(body)
            val items = (0 until arr.length()).map { arr.getJSONObject(it) }
            pick(items, durationSec)?.let { return it }
        }
        return null
    }

    /** Prefiere letra sincronizada de la misma duración; si no, letra sin sincronizar. */
    private fun pick(items: List<JSONObject>, durationSec: Long): Lyrics? {
        fun durationOk(o: JSONObject): Boolean {
            if (durationSec <= 0) return true
            val d = o.optDouble("duration", -1.0)
            return d < 0 || abs(d - durationSec) <= 3
        }
        val good = items.filter { !it.optBoolean("instrumental", false) && durationOk(it) }
        good.firstOrNull { it.optString("syncedLyrics").isNotBlank() && !it.isNull("syncedLyrics") }?.let {
            Lyrics.parse(it.getString("syncedLyrics"), "LRCLIB")?.let { l -> return l }
        }
        // Sin duración que encaje, mejor la letra sin sincronizar que una mal sincronizada
        (good + items).firstOrNull { it.optString("plainLyrics").isNotBlank() && !it.isNull("plainLyrics") }?.let {
            Lyrics.parse(it.getString("plainLyrics"), "LRCLIB (sin sincronizar)")?.let { l ->
                return l.copy(lines = l.lines.map { line -> line.copy(time = -1) }, synced = false)
            }
        }
        return null
    }

    private fun cleanTitle(title: String) = title
            .replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "")
            .replace(Regex("""\s+-\s+.*(remaster|live|version|mix|edit|mono|stereo).*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { title }

    private fun httpGet(url: String): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != 200) null else conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "LRCLIB no responde: ${e.message}")
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun hash(s: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }
}
