/*
 * Cassette: editor de etiquetas de una canción o de un disco entero.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import java.io.File

class TagEditorDialog : CassetteDialog() {

    companion object {
        private const val ARG_PATHS = "paths"
        private const val ARG_TITLE = "title"

        /** Abre el editor para una canción, un disco, un artista… (lo que tenga pistas). */
        fun open(activity: FragmentActivity, item: MediaLibraryItem) {
            activity.lifecycleScope.launch {
                val files = withContext(Dispatchers.IO) {
                    val tracks = if (item is MediaWrapper) listOf(item) else item.tracks?.toList().orEmpty()
                    tracks.mapNotNull { TagEngine.fileOf(it.uri) }.distinct()
                }
                if (files.isEmpty()) {
                    Toast.makeText(activity, "Solo se pueden editar canciones guardadas en el móvil", Toast.LENGTH_LONG).show()
                    return@launch
                }
                TagEditorDialog().apply {
                    arguments = bundleOf(ARG_PATHS to ArrayList(files.map { it.absolutePath }), ARG_TITLE to item.title)
                }.show(activity.supportFragmentManager, "cassette_tags")
            }
        }
    }

    private lateinit var files: List<File>
    private var original: Map<File, Tags> = emptyMap()
    private val single get() = files.size == 1
    private val inputs = LinkedHashMap<TagField, EditText>()
    private lateinit var form: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private var titleFromName: CheckBox? = null
    private var trackFromName: CheckBox? = null
    /** Pistas emparejadas con un disco de MusicBrainz (solo al editar varios ficheros). */
    private var mbMatches: Map<File, MbTrack> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        files = requireArguments().getStringArrayList(ARG_PATHS).orEmpty().map { File(it) }
    }

    override fun buildView(): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bgColor) }
        root.addView(header(if (files.size == 1) "Editar etiquetas" else "Editar etiquetas (${files.size} canciones)"))
        progress = ProgressBar(ctx).apply { isIndeterminate = true }
        status = label("", 13f, dim).apply { setPadding(dp(20), 0, dp(20), dp(8)) }
        root.addView(progress, matchWrap())
        root.addView(status, matchWrap())
        form = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), dp(20)) }
        root.addView(ScrollView(ctx).apply { addView(form) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(8), dp(12), dp(12)) }
        bar.addView(button("Buscar en MusicBrainz") { searchMusicBrainz() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(View(ctx), LinearLayout.LayoutParams(dp(8), 1))
        bar.addView(button("Guardar", primary = true) { save() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, matchWrap())
        load()
        return root
    }

    private fun load() {
        lifecycleScope.launch {
            status.text = "Leyendo etiquetas…"
            val tags = withContext(Dispatchers.IO) { files.associateWith { TagEngine.read(it) } }
            progress.visibility = View.GONE
            val unreadable = tags.filterValues { it == null }.keys
            original = tags.filterValues { it != null }.mapValues { it.value!! }
            files = files.filter { it in original }
            if (files.isEmpty()) {
                status.text = "No se pueden leer las etiquetas de estos ficheros (formato no admitido)."
                return@launch
            }
            val readOnly = files.filterNot { TagEngine.canEdit(it) }
            status.text = buildString {
                if (single) append(files[0].absolutePath)
                else append("Los campos con varios valores distintos salen vacíos: si los dejas así, no se tocan.")
                if (unreadable.isNotEmpty()) append("\n${unreadable.size} ficheros no se pueden leer y no se tocarán.")
                if (readOnly.isNotEmpty()) append("\n⚠ ${readOnly.size} ficheros no se pueden escribir.")
            }
            buildForm()
        }
    }

    private fun buildForm() {
        form.removeAllViews()
        inputs.clear()
        val fields = if (single) TagField.values().toList()
        else listOf(TagField.ALBUM_ARTIST, TagField.ALBUM, TagField.ARTIST, TagField.YEAR, TagField.GENRE, TagField.DISC)
        for (field in fields) {
            val values = original.values.map { it[field].orEmpty() }.distinct()
            form.addView(label(fieldName(field), 12f, accent).apply { setPadding(0, dp(12), 0, 0) })
            val edit = EditText(requireContext()).apply {
                setText(if (values.size == 1) values[0] else "")
                hint = if (values.size > 1) "varios: ${values.take(3).joinToString(" / ")}${if (values.size > 3) "…" else ""}" else ""
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#66FFFFFF"))
                isSingleLine = true
                if (field == TagField.YEAR || field == TagField.DISC || field == TagField.TRACK) inputType = InputType.TYPE_CLASS_TEXT
            }
            inputs[field] = edit
            form.addView(edit, matchWrap())
        }
        if (!single) {
            form.addView(label("", 6f))
            val noTitle = original.count { it.value[TagField.TITLE].isNullOrBlank() }
            titleFromName = checkBox("Poner el título sacado del nombre del fichero a las $noTitle canciones sin título", noTitle > 0)
                    .also { if (noTitle > 0) form.addView(it) }
            val noTrack = original.count { it.value[TagField.TRACK].isNullOrBlank() && TagEngine.trackFromFileName(it.key) != null }
            trackFromName = checkBox("Poner el número de pista sacado del nombre del fichero a las $noTrack canciones sin número", noTrack > 0)
                    .also { if (noTrack > 0) form.addView(it) }
            form.addView(label("Canciones", 12f, accent).apply { setPadding(0, dp(16), 0, dp(4)) })
            refreshTrackList()
        }
    }

    private var trackList: LinearLayout? = null

    private fun refreshTrackList() {
        val list = trackList ?: LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }.also { trackList = it; form.addView(it) }
        list.removeAllViews()
        for (f in files.sortedWith(compareBy({ discOf(it) }, { trackOf(it) }, { it.name }))) {
            val t = original[f] ?: continue
            val mb = mbMatches[f]
            val now = "${t[TagField.TRACK].orEmpty().ifEmpty { "–" }}. ${t[TagField.TITLE].orEmpty().ifEmpty { f.name }}"
            val line = if (mb != null) "$now\n   → ${if (mb.disc > 1) "${mb.disc}-" else ""}${mb.position}. ${mb.title}" else now
            list.addView(label(line, 13f, if (mb != null || mbMatches.isEmpty()) Color.WHITE else dim).apply { setPadding(0, dp(3), 0, dp(3)) })
        }
    }

    private fun discOf(f: File) = original[f]?.get(TagField.DISC)?.substringBefore('/')?.toIntOrNull() ?: 1
    private fun trackOf(f: File) = original[f]?.get(TagField.TRACK)?.substringBefore('/')?.toIntOrNull() ?: TagEngine.trackFromFileName(f) ?: 999

    private fun fieldName(f: TagField) = when (f) {
        TagField.TITLE -> "Título"
        TagField.ARTIST -> "Artista"
        TagField.ALBUM_ARTIST -> "Artista del álbum (agrupa el disco)"
        TagField.ALBUM -> "Álbum"
        TagField.TRACK -> "Pista"
        TagField.DISC -> "Disco"
        TagField.YEAR -> "Año"
        TagField.GENRE -> "Género"
    }

    private fun text(f: TagField) = inputs[f]?.text?.toString()?.trim().orEmpty()

    private fun searchMusicBrainz() {
        val ctx = requireContext()
        lifecycleScope.launch {
            status.text = "Buscando en MusicBrainz…"
            progress.visibility = View.VISIBLE
            val found = try {
                withContext(Dispatchers.IO) {
                    if (single) MusicBrainz.searchRecording(text(TagField.TITLE).ifEmpty { TagEngine.titleFromFileName(files[0]) }, text(TagField.ARTIST))
                    else MusicBrainz.searchRelease(text(TagField.ALBUM), text(TagField.ALBUM_ARTIST).ifEmpty { text(TagField.ARTIST) })
                }
            } catch (e: Exception) {
                status.text = "No se pudo conectar con MusicBrainz (${e.message})"
                progress.visibility = View.GONE
                return@launch
            }
            progress.visibility = View.GONE
            // Primero los discos con el mismo nombre que el álbum que ya tiene la canción
            val currentAlbum = MusicBrainz.normalize(text(TagField.ALBUM))
            val results = if (currentAlbum.isEmpty()) found else found.sortedByDescending { MusicBrainz.normalize(it.title) == currentAlbum }
            if (results.isEmpty()) {
                status.text = "MusicBrainz no ha encontrado nada. Prueba a corregir el título o el artista y busca otra vez."
                return@launch
            }
            status.text = "Elige el disco correcto:"
            AlertDialog.Builder(ctx)
                    .setTitle("MusicBrainz")
                    .setItems(results.map { it.label() }.toTypedArray()) { _, which -> applyRelease(results[which]) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
        }
    }

    private fun applyRelease(r: MbRelease) {
        inputs[TagField.ALBUM]?.setText(r.title)
        inputs[TagField.ALBUM_ARTIST]?.setText(r.artist)
        if (r.year.isNotEmpty()) inputs[TagField.YEAR]?.setText(r.year)
        if (single) {
            if (r.recordingTitle.isNotEmpty()) inputs[TagField.TITLE]?.setText(r.recordingTitle)
            if (r.recordingArtist.isNotEmpty()) inputs[TagField.ARTIST]?.setText(r.recordingArtist)
            if (r.track > 0) inputs[TagField.TRACK]?.setText(r.track.toString())
            inputs[TagField.DISC]?.setText(if (r.disc > 1) r.disc.toString() else "")
            status.text = "Datos puestos desde MusicBrainz. Revísalos y pulsa Guardar."
            return
        }
        lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            status.text = "Descargando la lista de pistas…"
            val detail = try { withContext(Dispatchers.IO) { MusicBrainz.release(r.id) } } catch (e: Exception) { null }
            progress.visibility = View.GONE
            if (detail == null) { status.text = "No se pudo descargar la lista de pistas."; return@launch }
            mbMatches = matchTracks(detail.tracks)
            val discs = detail.tracks.map { it.disc }.distinct().size
            if (discs <= 1) inputs[TagField.DISC]?.setText("")
            status.text = "Emparejadas ${mbMatches.size} de ${files.size} canciones con el disco (${detail.tracks.size} pistas). " +
                    "Al guardar se pondrán título, número de pista y disco de cada una."
            refreshTrackList()
        }
    }

    /** Empareja cada fichero con una pista del disco: primero por título, después por posición. */
    private fun matchTracks(tracks: List<MbTrack>): Map<File, MbTrack> {
        val result = HashMap<File, MbTrack>()
        val free = tracks.toMutableList()
        fun title(f: File) = MusicBrainz.normalize(original[f]?.get(TagField.TITLE).orEmpty().ifEmpty { TagEngine.titleFromFileName(f) })
        for (f in files) {
            val t = title(f)
            if (t.isEmpty()) continue
            val hit = free.firstOrNull { MusicBrainz.normalize(it.title) == t }
                    ?: free.firstOrNull { val n = MusicBrainz.normalize(it.title); n.length > 3 && (n.contains(t) || t.contains(n)) }
            if (hit != null) { result[f] = hit; free.remove(hit) }
        }
        // Lo que queda, por número de pista y disco
        val discCount = tracks.map { it.disc }.distinct().size
        for (f in files) {
            if (f in result) continue
            val disc = if (discCount > 1) discOf(f) else 1
            val hit = free.firstOrNull { it.disc == disc && it.position == trackOf(f) } ?: continue
            result[f] = hit
            free.remove(hit)
        }
        return result
    }

    private fun save() {
        val changes = ArrayList<TagChange>()
        for (f in files) {
            val old = original[f] ?: continue
            val values = HashMap<TagField, String?>()
            for ((field, edit) in inputs) {
                val v = edit.text.toString().trim()
                // Con varios ficheros, un campo vacío significa «no tocar»
                if (!single && v.isEmpty()) continue
                if (v != old[field].orEmpty()) values[field] = v.ifEmpty { null }
            }
            if (!single) {
                if (titleFromName?.isChecked == true && old[TagField.TITLE].isNullOrBlank()) values[TagField.TITLE] = TagEngine.titleFromFileName(f)
                if (trackFromName?.isChecked == true && old[TagField.TRACK].isNullOrBlank()) TagEngine.trackFromFileName(f)?.let { values[TagField.TRACK] = it.toString() }
                mbMatches[f]?.let { mb ->
                    if (mb.title != old[TagField.TITLE]) values[TagField.TITLE] = mb.title
                    if (mb.position.toString() != old[TagField.TRACK]?.substringBefore('/')) values[TagField.TRACK] = mb.position.toString()
                    val discs = mbMatches.values.map { it.disc }.distinct().size
                    if (discs > 1 && mb.disc.toString() != old[TagField.DISC]?.substringBefore('/')) values[TagField.DISC] = mb.disc.toString()
                }
            }
            if (values.isNotEmpty()) changes.add(TagChange(f, values))
        }
        if (changes.isEmpty()) {
            Toast.makeText(requireContext(), "No has cambiado nada", Toast.LENGTH_SHORT).show()
            return
        }
        val desc = if (single) "Etiquetas de «${files[0].nameWithoutExtension}»" else "Etiquetas de ${changes.size} canciones (${text(TagField.ALBUM).ifEmpty { requireArguments().getString(ARG_TITLE).orEmpty() }})"
        val appContext = requireContext().applicationContext
        progress.visibility = View.VISIBLE
        status.text = "Guardando ${changes.size} ficheros…"
        lifecycleScope.launch {
            val (ok, failed) = withContext(Dispatchers.IO) { TagEngine.write(appContext, changes, desc) }
            val msg = if (failed.isEmpty()) "Guardado: $ok ${if (ok == 1) "canción" else "canciones"}. La biblioteca se actualizará en unos segundos."
            else "Guardadas $ok; fallaron ${failed.size}: ${failed.take(3).joinToString()}"
            Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
            if (failed.isEmpty()) dismissAllowingStateLoss() else { progress.visibility = View.GONE; status.text = msg }
        }
    }
}
