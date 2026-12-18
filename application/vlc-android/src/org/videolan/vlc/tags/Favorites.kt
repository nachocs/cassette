/*
 * Cassette: favoritos a mano (estrella en el coche y en las listas, y su propia lista).
 * Usa la marca de favorito de la biblioteca de VLC, así que vale lo que ya estuviera marcado.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.media.MediaSessionBrowser
import androidx.lifecycle.lifecycleScope

object Favorites {
    const val CUSTOM_ACTION_FAVORITE = "cassette.action.FAVORITE"

    /** Solo canciones de la biblioteca (las que tienen id) pueden ser favoritas. */
    fun canBeFavorite(mw: MediaWrapper?) = mw != null && mw.id > 0L && mw.type != MediaWrapper.TYPE_VIDEO

    /** Cambia la marca. Devuelve el estado nuevo, o null si la biblioteca no la ha guardado. */
    suspend fun toggle(item: MediaLibraryItem): Boolean? = withContext(Dispatchers.IO) {
        val target = !item.isFavorite
        if (item.setFavorite(target)) target else null
    }

    /** Todas las canciones favoritas, por artista. */
    fun list(): Array<MediaWrapper> = Medialibrary.getInstance()
            .getAudio(Medialibrary.SORT_ARTIST, false, false, true) ?: emptyArray()

    /** Botón estrella del reproductor de Android Auto. */
    fun onCarAction(service: PlaybackService) {
        val mw = service.currentMediaWrapper ?: return
        if (!canBeFavorite(mw)) return
        service.lifecycleScope.launch {
            val now = toggle(mw) ?: return@launch
            service.displaySubtitleMessage(service.getString(
                    if (now) R.string.cassette_favorite_added else R.string.cassette_favorite_removed))
            service.executeUpdate(true) // vuelve a publicar los botones: la estrella cambia
            changed(service)
        }
    }

    /** La pantalla inicial y la lista de favoritos de Android Auto se tienen que volver a pedir. */
    fun changed(service: PlaybackService? = PlaybackService.instance) {
        service ?: return
        service.notifyChildrenChanged(MediaSessionBrowser.ID_HOME)
        service.notifyChildrenChanged(MediaSessionBrowser.ID_FAVORITES)
    }
}
