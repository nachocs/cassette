/*
 * Cassette: solo se enseña una carátula si la canción o el disco tienen una propia.
 *
 * La biblioteca de VLC a veces deja a un disco la carátula de otro (por ejemplo, si estuvieron
 * mezclados por compartir nombre y luego se separaron). Aquí se comprueba si la canción lleva
 * una imagen dentro del fichero o si hay una imagen en su carpeta; si no, no se enseña ninguna.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import android.net.Uri
import android.util.Log
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.Album
import org.videolan.medialibrary.interfaces.media.Artist
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

object CoverGuard {
    private const val TAG = "Cassette/Cover"
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
    private val DISC_FOLDER = Regex("""^(?:cd|disc|disk|disco)\s*[-_.]?\s*\d{1,2}\b.*""", RegexOption.IGNORE_CASE)

    /** fichero (ruta|tamaño|fecha) → tiene carátula propia */
    private val fileCache = ConcurrentHashMap<String, Boolean>()
    /** carpeta → tiene alguna imagen */
    private val folderCache = ConcurrentHashMap<String, Boolean>()
    /** disco o artista (tipo:id:pistas) → se puede enseñar su carátula */
    private val itemCache = ConcurrentHashMap<String, Boolean>()

    /** Olvida lo calculado (tras editar etiquetas o volver a escanear). */
    fun clear() {
        fileCache.clear(); folderCache.clear(); itemCache.clear()
    }

    /**
     * La carátula que se puede enseñar para [item], o null. Para discos y artistas consulta la
     * biblioteca: llamar fuera del hilo principal.
     */
    fun artworkFor(item: MediaLibraryItem?): String? {
        val art = item?.artworkMrl
        if (art.isNullOrEmpty() || art.startsWith("http")) return art
        return try {
            if (allowed(item)) art else null
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo comprobar la carátula de ${item.title}", e)
            art
        }
    }

    private fun allowed(item: MediaLibraryItem): Boolean = when (item) {
        is MediaWrapper -> mediaAllowed(item)
        is Album -> itemCache.getOrPut("album:${item.id}:${item.tracksCount}") {
            val tracks = item.tracks.orEmpty()
            val ok = tracks.firstOrNull { mediaAllowed(it) }
            Log.i(TAG, "Disco «${item.title}» de ${item.albumArtist}: ${tracks.size} pistas, " +
                    (ok?.let { "carátula propia en ${it.uri}" } ?: "sin carátula propia") + " (biblioteca: ${item.artworkMrl})")
            ok != null
        }
        is Artist -> itemCache.getOrPut("artist:${item.id}:${item.tracksCount}") {
            // Un artista enseña la carátula de uno de sus discos: tiene que ser un disco con carátula propia
            item.getAlbums(Medialibrary.SORT_RELEASEDATE, false, true, false).orEmpty()
                    .any { it.artworkMrl == item.artworkMrl && allowed(it) }
        }
        else -> true
    }

    private fun mediaAllowed(media: MediaWrapper): Boolean {
        if (media.type == MediaWrapper.TYPE_VIDEO) return true
        val uri = media.uri ?: return true
        if (uri.scheme != "file") return true
        val file = File(uri.path ?: return true)
        if (!file.isFile) return true
        return hasOwnArt(file)
    }

    /** ¿Lleva la canción una imagen dentro o hay una imagen en su carpeta? */
    fun hasOwnArt(file: File): Boolean = fileCache.getOrPut("${file.absolutePath}|${file.length()}|${file.lastModified()}") {
        // Formato desconocido (wav, ape, wma…): no se puede saber, así que se deja la de la biblioteca
        val inside = embedded(file) ?: return@getOrPut true
        inside || folderHasImage(file.parentFile) ||
                (file.parentFile?.name?.let { DISC_FOLDER.matches(it) } == true && folderHasImage(file.parentFile?.parentFile))
    }

    private fun folderHasImage(dir: File?): Boolean {
        dir ?: return false
        return folderCache.getOrPut(dir.absolutePath) {
            dir.listFiles()?.any { it.isFile && it.extension.lowercase() in IMAGE_EXT && it.length() > 1024 } == true
        }
    }

    /**
     * ¿Hay una imagen dentro del fichero? Lee solo las cabeceras. null si el formato no se
     * conoce.
     */
    private fun embedded(file: File): Boolean? = try {
        RandomAccessFile(file, "r").use { f ->
            val head = ByteArray(minOf(f.length(), 10L).toInt())
            f.readFully(head)
            val ext = file.extension.lowercase()
            when {
                head.startsWith("ID3") -> id3HasPicture(f, head)
                head.startsWith("fLaC") -> flacHasPicture(f)
                head.startsWith("OggS") -> search(f, 0, 512 * 1024, "METADATA_BLOCK_PICTURE", ignoreCase = true)
                ext == "m4a" || ext == "mp4" || ext == "aac" || ext == "alac" ->
                    search(f, 0, 512 * 1024, "covr") || search(f, maxOf(0, f.length() - 512 * 1024), 512 * 1024, "covr")
                ext == "mp3" -> false // MP3 sin cabecera ID3: no hay imagen
                else -> null
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun ByteArray.startsWith(s: String) = size >= s.length && s.indices.all { this[it] == s[it].code.toByte() }

    private fun id3HasPicture(f: RandomAccessFile, head: ByteArray): Boolean {
        if (head.size < 10) return false
        val major = head[3].toInt()
        val size = ((head[6].toInt() and 0x7f) shl 21) or ((head[7].toInt() and 0x7f) shl 14) or
                ((head[8].toInt() and 0x7f) shl 7) or (head[9].toInt() and 0x7f)
        // ID3v2.2 usa «PIC»; 2.3 y 2.4 usan «APIC»
        return search(f, 10, minOf(size.toLong(), 8L * 1024 * 1024).toInt(), if (major == 2) "PIC" else "APIC")
    }

    private fun flacHasPicture(f: RandomAccessFile): Boolean {
        var pos = 4L
        while (pos + 4 <= f.length()) {
            f.seek(pos)
            val h = f.readUnsignedByte()
            val len = (f.readUnsignedByte() shl 16) or (f.readUnsignedByte() shl 8) or f.readUnsignedByte()
            if (h and 0x7f == 6) return true
            if (h and 0x80 != 0) return false // último bloque de metadatos
            pos += 4 + len
        }
        return false
    }

    /** Busca un texto ASCII en [length] bytes a partir de [from]. */
    private fun search(f: RandomAccessFile, from: Long, length: Int, needle: String, ignoreCase: Boolean = false): Boolean {
        if (length <= 0) return false
        val n = needle.toByteArray(Charsets.US_ASCII)
        val buf = ByteArray(64 * 1024)
        var pos = from
        val end = minOf(f.length(), from + length)
        var carry = ByteArray(0)
        while (pos < end) {
            f.seek(pos)
            val read = f.read(buf, 0, minOf(buf.size.toLong(), end - pos).toInt())
            if (read <= 0) break
            val chunk = carry + buf.copyOf(read)
            if (indexOf(chunk, n, ignoreCase) >= 0) return true
            carry = chunk.copyOfRange(maxOf(0, chunk.size - n.size + 1), chunk.size)
            pos += read
        }
        return false
    }

    private fun indexOf(hay: ByteArray, n: ByteArray, ignoreCase: Boolean): Int {
        outer@ for (i in 0..hay.size - n.size) {
            for (j in n.indices) {
                val a = hay[i + j]; val b = n[j]
                if (a != b && !(ignoreCase && a.toInt().toChar().lowercaseChar() == b.toInt().toChar().lowercaseChar())) continue@outer
            }
            return i
        }
        return -1
    }
}
