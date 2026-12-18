/*
 * Cassette: lectura y escritura de etiquetas de los ficheros de música.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import org.videolan.vlc.tags.CoverGuard
import android.content.Context
import android.net.Uri
import android.util.Log
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.json.JSONArray
import org.json.JSONObject
import org.videolan.medialibrary.interfaces.Medialibrary
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.logging.Level
import java.util.logging.Logger

/** Los campos que Cassette sabe editar. */
enum class TagField(val key: FieldKey) {
    TITLE(FieldKey.TITLE),
    ARTIST(FieldKey.ARTIST),
    ALBUM_ARTIST(FieldKey.ALBUM_ARTIST),
    ALBUM(FieldKey.ALBUM),
    TRACK(FieldKey.TRACK),
    DISC(FieldKey.DISC_NO),
    YEAR(FieldKey.YEAR),
    GENRE(FieldKey.GENRE)
}

/** Etiquetas de un fichero: campo → valor (vacío si no lo tiene). */
typealias Tags = Map<TagField, String>

/** Un cambio pendiente: el fichero y los campos nuevos (null = borrar el campo). */
data class TagChange(val file: File, val values: Map<TagField, String?>)

/**
 * Lee y escribe etiquetas con jaudiotagger. Antes de escribir guarda los valores antiguos
 * en `files/tag_backups/` para poder deshacer el último cambio.
 */
object TagEngine {
    private const val TAG = "Cassette/Tags"
    private val AUDIO_EXT = setOf("mp3", "flac", "m4a", "mp4", "aac", "ogg", "oga", "opus", "wav", "wma", "aif", "aiff", "dsf")

    init {
        // jaudiotagger escribe muchísimo en el log
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
        org.jaudiotagger.tag.TagOptionSingleton.getInstance().isAndroid = true
    }

    fun fileOf(uri: Uri?): File? {
        if (uri == null || uri.scheme != "file") return null
        val f = File(uri.path ?: return null)
        return if (f.extension.lowercase() in AUDIO_EXT) f else null
    }

    fun canEdit(file: File?) = file != null && file.isFile && file.canWrite()

    /** Lee las etiquetas; devuelve null si el formato no se puede leer. */
    fun read(file: File): Tags? = try {
        val tag = AudioFileIO.read(file).tag
        TagField.values().associateWith { f -> tag?.let { t -> runCatching { t.getFirst(f.key) }.getOrNull() }.orEmpty().trim() }
    } catch (e: Exception) {
        Log.w(TAG, "No se pueden leer las etiquetas de ${file.name}: ${e.message}")
        null
    }

    /**
     * Aplica los cambios y guarda una copia de los valores anteriores. Devuelve cuántos
     * ficheros se han escrito y la lista de los que fallaron.
     */
    fun write(context: Context, changes: List<TagChange>, description: String): Pair<Int, List<String>> {
        val backup = JSONArray()
        var ok = 0
        val failed = ArrayList<String>()
        for (change in changes) {
            try {
                val audio = AudioFileIO.read(change.file)
                val tag = audio.tagOrCreateAndSetDefault
                val before = JSONObject()
                for (field in change.values.keys) before.put(field.name, runCatching { tag.getFirst(field.key) }.getOrNull().orEmpty())
                for ((field, value) in change.values) {
                    if (value.isNullOrBlank()) runCatching { tag.deleteField(field.key) }
                    else tag.setField(field.key, value.trim())
                }
                audio.commit()
                backup.put(JSONObject().put("path", change.file.absolutePath).put("before", before))
                ok++
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo escribir ${change.file.name}", e)
                failed.add(change.file.name)
            }
        }
        if (backup.length() > 0) {
            val dir = backupDir(context)
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            File(dir, "$name.json").writeText(JSONObject()
                    .put("description", description)
                    .put("date", System.currentTimeMillis())
                    .put("files", backup).toString())
        }
        CoverGuard.clear()
        reloadLibrary(changes.map { it.file })
        return ok to failed
    }

    /** Descripción del último cambio que se puede deshacer, o null si no hay ninguno. */
    fun lastBackup(context: Context): Pair<File, String>? {
        val last = backupDir(context).listFiles { f -> f.extension == "json" }?.maxByOrNull { it.name } ?: return null
        val desc = runCatching { JSONObject(last.readText()).optString("description") }.getOrDefault("")
        return last to desc
    }

    /** Deshace el último cambio guardado. Devuelve cuántos ficheros ha restaurado. */
    fun undoLast(context: Context): Int {
        val (file, _) = lastBackup(context) ?: return 0
        val json = JSONObject(file.readText())
        val files = json.getJSONArray("files")
        val changes = ArrayList<TagChange>()
        for (i in 0 until files.length()) {
            val o = files.getJSONObject(i)
            val before = o.getJSONObject("before")
            val values = HashMap<TagField, String?>()
            before.keys().forEach { k -> runCatching { TagField.valueOf(k) }.getOrNull()?.let { values[it] = before.getString(k) } }
            changes.add(TagChange(File(o.getString("path")), values))
        }
        var restored = 0
        for (c in changes) {
            try {
                val audio = AudioFileIO.read(c.file)
                val tag = audio.tagOrCreateAndSetDefault
                for ((field, value) in c.values) {
                    if (value.isNullOrBlank()) runCatching { tag.deleteField(field.key) } else tag.setField(field.key, value)
                }
                audio.commit()
                restored++
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo restaurar ${c.file.name}", e)
            }
        }
        file.delete()
        CoverGuard.clear()
        reloadLibrary(changes.map { it.file })
        return restored
    }

    private fun backupDir(context: Context) = File(context.filesDir, "tag_backups").apply { mkdirs() }

    /** Pide a la biblioteca que vuelva a leer las carpetas tocadas. */
    private fun reloadLibrary(files: List<File>) {
        val ml = Medialibrary.getInstance()
        val folders = files.mapNotNull { it.parentFile?.absolutePath }.distinct()
        if (folders.size > 20) ml.reload()
        else folders.forEach { ml.reload(Uri.fromFile(File(it)).toString()) }
    }

    /** Título sacado del nombre del fichero: sin extensión ni número de pista. */
    fun titleFromFileName(file: File): String = file.nameWithoutExtension
            .replace(Regex("""^\s*(\d{1,2}[-.]?)?\d{1,3}\s*[-._)]+\s*"""), "")
            .replace('_', ' ')
            .trim()
            .ifEmpty { file.nameWithoutExtension }

    /** Número de pista al principio del nombre del fichero («07 - ...» → 7), o null. */
    fun trackFromFileName(file: File): Int? =
            Regex("""^\s*(?:\d{1,2}[-.])?(\d{1,3})\s*[-._) ]""").find(file.nameWithoutExtension)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..199 }
}
