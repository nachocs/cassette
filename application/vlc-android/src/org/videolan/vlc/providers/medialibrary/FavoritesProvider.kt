/*
 * Cassette: pestaña «Favoritos» de Audio (todas las canciones marcadas con la estrella).
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.providers.medialibrary

import android.content.Context
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.tools.Settings
import org.videolan.vlc.viewmodels.SortableModel

class FavoritesProvider(context: Context, model: SortableModel) : MedialibraryProvider<MediaWrapper>(context, model) {

    override val sortKey = "cassette_favorites"
    override fun canSortByDuration() = true
    override fun canSortByAlbum() = true
    override fun canSortByLastModified() = true
    override fun canSortByReleaseDate() = true
    override fun canSortByInsertionDate() = true
    override fun canSortByName() = true
    override fun canSortByFileNameName() = true
    override val isAudioPermDependant = true

    init {
        sort = Settings.getInstance(context).getInt(sortKey, Medialibrary.SORT_DEFAULT)
        desc = Settings.getInstance(context).getBoolean("${sortKey}_desc", false)
        if (sort == Medialibrary.SORT_DEFAULT) sort = Medialibrary.SORT_ARTIST
        onlyFavorites = true
    }

    override fun getAll(): Array<MediaWrapper> = medialibrary.getAudio(sort, desc, Settings.includeMissing, true)

    override fun getPage(loadSize: Int, startposition: Int): Array<MediaWrapper> {
        val list = if (model.filterQuery == null) medialibrary.getPagedAudio(sort, desc, Settings.includeMissing, true, loadSize, startposition)
        else medialibrary.searchAudio(model.filterQuery, sort, desc, Settings.includeMissing, true, loadSize, startposition)
        model.viewModelScope.launch { completeHeaders(list, startposition) }
        return list
    }

    // La biblioteca no cuenta solo los favoritos: son pocos, se cuentan directamente
    override fun getTotalCount() = if (model.filterQuery == null) getAll().size
    else medialibrary.searchAudio(model.filterQuery, sort, desc, Settings.includeMissing, true, 10_000, 0).size
}
