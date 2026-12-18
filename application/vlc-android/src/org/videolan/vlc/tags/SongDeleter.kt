/*
 * Cassette: borrar del todo la canción, también desde Android Auto.
 *
 * En el coche no hay diálogos, así que el botón pide dos pulsaciones: la primera lo «arma»
 * (cambia el icono y avisa en el subtítulo) y solo la segunda, en unos segundos y con la misma
 * canción sonando, borra. La canción sale de la cola (la reproducción pasa a la siguiente),
 * se borra el fichero y la biblioteca vuelve a leer su carpeta.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.media.MediaUtils
import java.io.File

object SongDeleter {
    private const val TAG = "Cassette/Delete"
    const val CUSTOM_ACTION_DELETE = "cassette.action.DELETE_SONG"
    private const val CONFIRM_MS = 6_000L

    private var armedLocation: String? = null
    private var armedAt = 0L

    /** Solo canciones que son un fichero del móvil. */
    fun canDelete(mw: MediaWrapper?): Boolean {
        if (mw == null || mw.type == MediaWrapper.TYPE_VIDEO || mw.type == MediaWrapper.TYPE_STREAM) return false
        val uri = mw.uri ?: return false
        return uri.scheme == "file" && uri.path?.let { File(it).isFile } == true
    }

    /** ¿Está el botón del coche esperando la segunda pulsación para esta canción? */
    fun isArmed(service: PlaybackService): Boolean {
        val location = armedLocation ?: return false
        return location == service.currentMediaWrapper?.location && System.currentTimeMillis() - armedAt < CONFIRM_MS
    }

    /** Pulsación del botón «Borrar canción» de Android Auto (o de la notificación). */
    fun onCarAction(service: PlaybackService) {
        val mw = service.currentMediaWrapper ?: return
        if (!canDelete(mw)) {
            service.displaySubtitleMessage(service.getString(R.string.cassette_delete_not_possible))
            return
        }
        if (!isArmed(service)) {
            val armedTime = System.currentTimeMillis()
            armedLocation = mw.location
            armedAt = armedTime
            service.displaySubtitleMessage(service.getString(R.string.cassette_delete_confirm_car))
            service.executeUpdate(true)
            service.lifecycleScope.launch {
                delay(CONFIRM_MS + 200)
                if (armedAt == armedTime && armedLocation != null) {
                    armedLocation = null
                    service.executeUpdate(true)
                }
            }
            return
        }
        armedLocation = null
        service.lifecycleScope.launch {
            val ok = delete(service, mw)
            service.displaySubtitleMessage(service.getString(
                    if (ok) R.string.cassette_delete_done else R.string.cassette_delete_failed, mw.title))
        }
    }

    /** Desde el móvil: pregunta y borra. [service] puede ser null si no hay nada sonando. */
    fun confirmAndDelete(activity: FragmentActivity, service: PlaybackService?, mw: MediaWrapper) {
        if (!canDelete(mw)) {
            android.widget.Toast.makeText(activity, R.string.cassette_delete_not_possible, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val path = mw.uri.path ?: return
        AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.cassette_delete_title, mw.title))
                .setMessage(activity.getString(R.string.cassette_delete_message, path))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete) { _, _ ->
                    activity.lifecycleScope.launch {
                        val ok = delete(service, mw)
                        android.widget.Toast.makeText(activity, activity.getString(
                                if (ok) R.string.cassette_delete_done else R.string.cassette_delete_failed, mw.title),
                                android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                .show()
    }

    /** Quita la canción de la cola (pasa a la siguiente si sonaba) y borra el fichero. */
    suspend fun delete(service: PlaybackService?, mw: MediaWrapper): Boolean {
        val location = mw.location
        service?.let { leaveQueue(it, setOf(location)) }
        val ok = try {
            MediaUtils.deleteMedia(mw, null)
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo borrar $location", e)
            false
        }
        Log.i(TAG, "Borrar ${mw.uri?.path}: ${if (ok) "borrada" else "falló"}")
        if (ok) CoverGuard.clear()
        return ok
    }

    /**
     * Saca de la cola las canciones que se van a borrar. Si suena una de ellas, antes pasa a la
     * siguiente que no se borra (VLC, al quitar la canción que suena cuando es la primera, para la
     * reproducción); si no queda ninguna, para. Si estaba en pausa, sigue en pausa.
     */
    suspend fun leaveQueue(service: PlaybackService, locations: Set<String>) = withContext(Dispatchers.Main) {
        if (service.media.none { it.location in locations }) return@withContext
        Log.i(TAG, "Cola: ${service.media.size} canciones, suena ${service.currentMediaWrapper?.title}, hay siguiente: ${service.hasNext()}")
        if (service.currentMediaWrapper?.location in locations) {
            val wasPlaying = service.isPlaying
            if (service.media.all { it.location in locations }) service.stop()
            else {
                var tries = service.media.size
                while (tries-- > 0 && service.currentMediaWrapper?.location in locations && service.hasNext()) {
                    val before = service.currentMediaWrapper?.location
                    service.next()
                    var wait = 40
                    while (wait-- > 0 && service.currentMediaWrapper?.location == before) delay(50)
                }
                Log.i(TAG, "Ahora suena ${service.currentMediaWrapper?.title}")
                when {
                    service.currentMediaWrapper?.location in locations -> service.stop()
                    !wasPlaying -> service.pause()
                }
            }
        }
        locations.forEach { service.removeLocation(it) }
        delay(500)
        Log.i(TAG, "Tras quitarla: ${service.media.size} canciones, suena ${service.currentMediaWrapper?.title}, reproduciendo: ${service.isPlaying}")
    }
}
