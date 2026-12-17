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
        // La clave incluye título y artista: al abrir un fichero suelto las etiquetas llegan
        // un poco después, y entonces hay que volver a buscar
        val key = media?.let { "${it.uri}|${it.title}|${it.artistName}" }
        if (!force && key == currentKey) return
        job?.cancel()
        currentKey = key
        currentMedia = media
        _currentLine.value = -1
        if (media == null || key == null || media.type == MediaWrapper.TYPE_VIDEO) {
            _state.value = State.None
            return
        }
        val settings = Settings.getInstance(context)
        _offset.value = settings.getLong(KEY_OFFSET_PREFIX + hash(media.uri.toString()), 0L)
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
    /** Máximo de caracteres que caben en la línea de subtítulo de Android Auto. */
    private const val CAR_CHUNK_CHARS = 26
    @Volatile private var currentChunk = 0

    /**
     * Actualiza la línea actual y, para Android Auto, el trozo del verso que toca.
     * Devuelve true si ha cambiado la línea o el trozo (hay que volver a publicar los metadatos).
     */
    fun onTime(timeMs: Long): Boolean {
        val lyrics = (_state.value as? State.Loaded)?.lyrics ?: return false
        val t = timeMs + _offset.value
        val line = lyrics.lineAt(t)
        var chunk = 0
        lyrics.lines.getOrNull(line)?.let { l ->
            val parts = splitForCar(l.text).size
            if (parts > 1) {
                // El verso dura hasta el siguiente (entre 1,5 y 10 s); se reparte a partes iguales
                val next = lyrics.lines.getOrNull(line + 1)?.time ?: (l.time + 5000)
                val duration = (next - l.time).coerceIn(1500, 10_000)
                chunk = (((t - l.time).coerceAtLeast(0) * parts) / duration).toInt().coerceIn(0, parts - 1)
            }
        }
        if (line == _currentLine.value && chunk == currentChunk) return false
        currentChunk = chunk
        _currentLine.value = line
        return true
    }

    /** Verso entero que suena, o null. */
    fun currentLineText(): String? {
        val lyrics = (_state.value as? State.Loaded)?.lyrics ?: return null
        if (!lyrics.synced) return null
        return lyrics.lines.getOrNull(_currentLine.value)?.text?.takeIf { it.isNotBlank() }
    }

    /** Trozo del verso que suena, corto para que quepa en el subtítulo de Android Auto. */
    fun currentCarText(): String? {
        val text = currentLineText() ?: return null
        val parts = splitForCar(text)
        return parts.getOrNull(currentChunk) ?: parts.last()
    }

    /** Parte un verso por palabras en trozos de como mucho [CAR_CHUNK_CHARS] caracteres. */
    internal fun splitForCar(text: String): List<String> {
        if (text.length <= CAR_CHUNK_CHARS) return listOf(text)
        val parts = ArrayList<String>()
        val current = StringBuilder()
        for (word in text.split(' ').filter { it.isNotEmpty() }) {
            if (current.isNotEmpty() && current.length + 1 + word.length > CAR_CHUNK_CHARS) {
                parts.add(current.toString())
                current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
        }
        if (current.isNotEmpty()) parts.add(current.toString())
        // Un último trozo de una o dos palabras queda raro solo: se junta con el anterior si cabe algo
        if (parts.size > 1 && parts.last().length < 8 && parts[parts.size - 2].length + 1 + parts.last().length <= CAR_CHUNK_CHARS + 2) {
            parts[parts.size - 2] = parts[parts.size - 2] + " " + parts.removeAt(parts.size - 1)
        }
        return parts.mapIndexed { i, p -> if (i < parts.size - 1) "$p…" else p }
    }

    fun adjustOffset(context: Context, deltaMs: Long) {
        val key = currentMedia?.uri?.toString() ?: return
        _offset.value += deltaMs
        Settings.getInstance(context).putSingle(KEY_OFFSET_PREFIX + hash(key), _offset.value)
    }

    fun resetOffset(context: Context) {
        val key = currentMedia?.uri?.toString() ?: return
        _offset.value = 0L
        Settings.getInstance(context).edit().remove(KEY_OFFSET_PREFIX + hash(key)).apply()
    }

    // ------------------------------------------------------------------ búsqueda

    private fun find(context: Context, media: MediaWrapper, retryOnline: Boolean): Lyrics? {
        fromSidecar(media)?.let { return it }
        val title = titleForSearch(media.title?.trim().orEmpty())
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
        Log.i(TAG, "Buscando en LRCLIB: «$title» de $artist ($album, ${durationSec}s)")
        val found = try {
            fromLrclib(title, artist, album, durationSec)
        } catch (e: java.io.IOException) {
            // Sin red o LRCLIB caído: no se marca como «no encontrada», se reintenta en la próxima
            Log.w(TAG, "LRCLIB no responde: ${e.message}")
            return null
        }
        Log.i(TAG, if (found == null) "Sin letra" else "Letra: ${found.source}, ${found.lines.size} líneas, sincronizada=${found.synced}")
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
        val candidates = ArrayList<JSONObject>()
        // 1) Búsqueda exacta (necesita álbum y duración)
        if (album.isNotEmpty() && durationSec > 0) {
            val url = "https://lrclib.net/api/get?track_name=${enc(title)}&artist_name=${enc(artist)}" +
                    "&album_name=${enc(album)}&duration=$durationSec"
            httpGet(url)?.let { candidates.add(JSONObject(it)) }
            pickSynced(candidates, durationSec)?.let { return it }
        }
        // 2) Por título y artista; luego con el título limpio («(Remastered 2011)», etc.)
        for (t in listOf(title, cleanTitle(title)).distinct()) {
            val url = "https://lrclib.net/api/search?track_name=${enc(t)}&artist_name=${enc(artist)}"
            val body = httpGet(url) ?: continue
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) candidates.add(arr.getJSONObject(i))
            pickSynced(candidates, durationSec)?.let { return it }
        }
        // 3) Si ninguna sincronizada encaja, la letra sin sincronizar (mejor que una mal sincronizada)
        return pickPlain(candidates, durationSec)
    }

    private fun durationOk(o: JSONObject, durationSec: Long): Boolean {
        if (durationSec <= 0) return true
        val d = o.optDouble("duration", -1.0)
        return d < 0 || abs(d - durationSec) <= 3
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    /** Letra sincronizada de una versión con la misma duración (±3 s). */
    private fun pickSynced(items: List<JSONObject>, durationSec: Long): Lyrics? {
        for (o in items) {
            if (o.optBoolean("instrumental", false) || !durationOk(o, durationSec)) continue
            val synced = o.text("syncedLyrics") ?: continue
            Lyrics.parse(synced, "LRCLIB")?.takeIf { it.synced }?.let { return it }
        }
        return null
    }

    private fun pickPlain(items: List<JSONObject>, durationSec: Long): Lyrics? {
        val ordered = items.filter { durationOk(it, durationSec) } + items
        for (o in ordered) {
            if (o.optBoolean("instrumental", false)) continue
            val plain = o.text("plainLyrics") ?: continue
            Lyrics.parse(plain, "LRCLIB (sin sincronizar)")?.let { l ->
                return l.copy(lines = l.lines.map { it.copy(time = -1) }, synced = false)
            }
        }
        return null
    }

    /**
     * Si no hay etiqueta de título, VLC usa el nombre del fichero («01 - Friend Or Foe.mp3»):
     * se quitan la extensión y el número de pista. Solo en ese caso, para no tocar títulos
     * que empiezan de verdad por un número («99 Luftballons»).
     */
    internal fun titleForSearch(raw: String): String {
        val ext = Regex("""\.(mp3|flac|m4a|mp4|aac|ogg|oga|opus|wav|wma|ape|alac|aiff?)$""", RegexOption.IGNORE_CASE)
        if (!ext.containsMatchIn(raw)) return raw
        return raw.replace(ext, "")
                .replace(Regex("""^\s*(\d{1,2}[-.]?)?\d{1,3}\s*[-._)]+\s*"""), "")
                .replace('_', ' ')
                .trim()
                .ifEmpty { raw }
    }

    private fun cleanTitle(title: String) = title
            .replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "")
            .replace(Regex("""\s+-\s+.*(remaster|live|version|mix|edit|mono|stereo).*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { title }

    /** null si LRCLIB contesta que no la tiene (404); lanza IOException si no hay red o falla el servidor. */
    @Throws(java.io.IOException::class)
    private fun httpGet(url: String): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            when (val code = conn.responseCode) {
                200 -> conn.inputStream.bufferedReader().use { it.readText() }
                in 400..499 -> null
                else -> throw java.io.IOException("HTTP $code")
            }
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
