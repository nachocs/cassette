/*
 * Cassette: revisión de la biblioteca. Recorre las carpetas de música, lee las etiquetas de
 * verdad (no lo que cree la biblioteca de VLC) y propone arreglos.
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.vlc.tags

import android.app.AlertDialog
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.Medialibrary
import java.io.File
import kotlin.coroutines.coroutineContext

class LibraryReviewDialog : CassetteDialog() {

    /** Un problema encontrado y su arreglo (vacío si solo es un aviso). */
    data class Issue(val title: String, val detail: String, val changes: List<TagChange>, val rescan: List<File> = emptyList(), val checked: Boolean = true)

    private lateinit var list: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var fixButton: View
    private lateinit var undoButton: View
    private val boxes = ArrayList<Pair<CheckBox, Issue>>()
    private var scanJob: Job? = null

    override fun buildView(): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bgColor) }
        root.addView(header("Revisar biblioteca"))
        progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        root.addView(progress, matchWrap().apply { setMargins(dp(20), 0, dp(20), 0) })
        status = label("", 13f, dim).apply { setPadding(dp(20), dp(4), dp(20), dp(8)) }
        root.addView(status, matchWrap())
        list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), dp(12)) }
        root.addView(ScrollView(ctx).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(8), dp(12), dp(12)) }
        undoButton = button("Deshacer último cambio") { undo() }
        bar.addView(undoButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(View(ctx), LinearLayout.LayoutParams(dp(8), 1))
        fixButton = button("Arreglar lo marcado", primary = true) { confirmFix() }
        bar.addView(fixButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, matchWrap())
        scan()
        return root
    }

    private fun refreshUndo() {
        val last = TagEngine.lastBackup(requireContext())
        undoButton.isEnabled = last != null
        undoButton.alpha = if (last != null) 1f else 0.4f
    }

    private fun scan() {
        refreshUndo()
        fixButton.isEnabled = false
        list.removeAllViews()
        boxes.clear()
        progress.visibility = View.VISIBLE
        scanJob = lifecycleScope.launch {
            val issues = withContext(Dispatchers.IO) { findIssues { msg -> launch(Dispatchers.Main) { status.text = msg } } }
            progress.visibility = View.GONE
            showIssues(issues)
        }
    }

    private fun showIssues(issues: List<Issue>) {
        val fixable = issues.count { it.changes.isNotEmpty() || it.rescan.isNotEmpty() }
        status.text = if (issues.isEmpty()) "Todo en orden: no he encontrado nada que arreglar. 🎉"
        else "He encontrado ${issues.size} cosas ($fixable con arreglo). Desmarca lo que no quieras tocar."
        if (issues.count { it.changes.isNotEmpty() || it.rescan.isNotEmpty() } > 1) {
            list.addView(button("Desmarcar todo") {}.apply {
                setOnClickListener {
                    val anyChecked = boxes.any { it.first.isChecked }
                    boxes.forEach { it.first.isChecked = !anyChecked }
                    text = if (anyChecked) "Marcar todo" else "Desmarcar todo"
                }
            }, matchWrap())
        }
        for (issue in issues) {
            val card = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(cardColor)
                setPadding(dp(12), dp(8), dp(12), dp(10))
            }
            val canFix = issue.changes.isNotEmpty() || issue.rescan.isNotEmpty()
            val box = checkBox(issue.title, canFix && issue.checked).apply {
                isEnabled = canFix
                textSize = 15f
            }
            card.addView(box)
            card.addView(label(issue.detail, 13f, dim).apply { setPadding(dp(32), 0, 0, 0) })
            list.addView(card, matchWrap().apply { setMargins(0, dp(4), 0, dp(4)) })
            if (canFix) boxes.add(box to issue)
        }
        fixButton.isEnabled = boxes.isNotEmpty()
    }

    private fun confirmFix() {
        val chosen = boxes.filter { it.first.isChecked }.map { it.second }
        val files = chosen.flatMap { it.changes }.map { it.file }.distinct().size
        if (chosen.isEmpty()) return
        AlertDialog.Builder(requireContext())
                .setTitle("¿Arreglar ${chosen.size} cosas?")
                .setMessage(if (files > 0) "Se cambiarán las etiquetas de $files ficheros. Se guarda una copia de las etiquetas antiguas para poder deshacerlo." else "Se volverán a escanear esas carpetas.")
                .setPositiveButton("Arreglar") { _, _ -> fix(chosen) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun fix(chosen: List<Issue>) {
        val appContext = requireContext().applicationContext
        progress.visibility = View.VISIBLE
        fixButton.isEnabled = false
        status.text = "Guardando…"
        lifecycleScope.launch {
            // Varios arreglos pueden tocar el mismo fichero: se juntan en un solo cambio por fichero
            val merged = chosen.flatMap { it.changes }.groupBy { it.file }.map { (f, cs) -> TagChange(f, cs.fold(HashMap<TagField, String?>()) { acc, c -> acc.putAll(c.values); acc }) }
            val (ok, failed) = withContext(Dispatchers.IO) {
                val r = if (merged.isNotEmpty()) TagEngine.write(appContext, merged, "Revisar biblioteca: ${chosen.size} arreglos") else 0 to emptyList()
                chosen.flatMap { it.rescan }.map { it.absolutePath }.distinct().forEach { Medialibrary.getInstance().reload(Uri.fromFile(File(it)).toString()) }
                r
            }
            Toast.makeText(appContext, if (failed.isEmpty()) "Arreglado: $ok ficheros. La biblioteca se está actualizando." else "Arreglados $ok; fallaron ${failed.size}", Toast.LENGTH_LONG).show()
            scan()
        }
    }

    private fun undo() {
        val (_, desc) = TagEngine.lastBackup(requireContext()) ?: return
        AlertDialog.Builder(requireContext())
                .setTitle("¿Deshacer?")
                .setMessage("Se devolverán las etiquetas como estaban antes de: $desc")
                .setPositiveButton("Deshacer") { _, _ ->
                    val appContext = requireContext().applicationContext
                    progress.visibility = View.VISIBLE
                    lifecycleScope.launch {
                        val n = withContext(Dispatchers.IO) { TagEngine.undoLast(appContext) }
                        Toast.makeText(appContext, "Restaurados $n ficheros", Toast.LENGTH_LONG).show()
                        scan()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    // ------------------------------------------------------------------ búsqueda de problemas

    private class Song(val file: File, val tags: Tags, val discFromFolder: Int?)

    /** Carpeta de un disco: la de las canciones, o la de encima si se llama «CD1», «Disc 2»… */
    private val discFolder = Regex("""^(?:cd|disc|disk|disco)\s*[-_.]?\s*(\d{1,2})\b.*""", RegexOption.IGNORE_CASE)

    private suspend fun findIssues(report: (String) -> Unit): List<Issue> {
        report("Buscando canciones en las carpetas de música…")
        val roots = Medialibrary.getInstance().foldersList.orEmpty()
                .mapNotNull { runCatching { Uri.parse(it).path }.getOrNull() }
                .map { File(it) }.filter { it.isDirectory }
                .ifEmpty { listOf(File("/storage/emulated/0/Music")) }
        val audioFiles = ArrayList<File>()
        val ignoredDirs = HashSet<File>()
        for (root in roots) walk(root, audioFiles, ignoredDirs)
        // Lo que la biblioteca de VLC tiene indexado
        val known = Medialibrary.getInstance().getAudio(Medialibrary.SORT_DEFAULT, false, true, false)
                ?.mapNotNull { it.uri?.path }?.toHashSet() ?: hashSetOf()
        val knownDirs = known.mapNotNull { File(it).parent }.toHashSet()
        // Solo carpetas de música: las que la biblioteca ya conoce o las que cuelgan de «Music»
        // (así no salen notas de voz de WhatsApp ni tonos de llamada)
        val files = audioFiles.distinctBy { it.absolutePath }.filter { f ->
            f.parent in knownDirs || f.absolutePath.contains("/Music/", ignoreCase = true)
        }

        val songs = ArrayList<Song>(files.size)
        val unreadable = ArrayList<File>()
        files.forEachIndexed { i, f ->
            if (!coroutineContext.isActive) return emptyList()
            if (i % 25 == 0) report("Leyendo etiquetas: $i de ${files.size}…")
            val tags = TagEngine.read(f)
            if (tags == null) unreadable.add(f)
            else songs.add(Song(f, tags, f.parentFile?.name?.let { discFolder.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }))
        }
        report("Comprobando ${songs.size} canciones…")
        val issues = ArrayList<Issue>()

        // Agrupar por disco: carpeta, o carpeta de encima si son subcarpetas CD1/CD2
        val groups = songs.groupBy { s -> if (s.discFromFolder != null) s.file.parentFile!!.parentFile!! else s.file.parentFile!! }

        // Nombres de disco que usan varias carpetas: ahí VLC mezcla los discos si falta el artista del álbum
        val albumOwners = HashMap<String, MutableMap<File, String>>()
        for ((folder, ss) in groups) {
            for ((albumKey, disc) in albumsIn(ss)) {
                val who = disc.map { it.tags[TagField.ALBUM_ARTIST].orEmpty().ifEmpty { it.tags[TagField.ARTIST].orEmpty() } }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
                albumOwners.getOrPut(albumKey) { HashMap() }[folder] = who
            }
        }

        for ((folder, ss) in groups.toSortedMap(compareBy { it.absolutePath.lowercase() })) {
            val album = ss.mapNotNull { it.tags[TagField.ALBUM]?.takeIf { a -> a.isNotBlank() } }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val artists = ss.map { it.tags[TagField.ARTIST].orEmpty() }.filter { it.isNotBlank() }
            val mainArtist = artists.groupingBy { it }.eachCount().maxByOrNull { it.value }
            val name = "${mainArtist?.key ?: "?"} — ${album ?: folder.name}"

            // 1. «Artista del álbum» que falta o que no es el mismo en todo el disco.
            //    Se mira cada disco por separado (mismo nombre de disco dentro de la carpeta): una carpeta
            //    con canciones sueltas de varios artistas no es un disco y no se le pone un artista común.
            for ((albumKey, disc) in albumsIn(ss)) {
                if (disc.size < 2) continue
                val discAlbum = disc.first().tags[TagField.ALBUM].orEmpty()
                val discArtists = disc.map { it.tags[TagField.ARTIST].orEmpty() }.filter { it.isNotBlank() }
                val discMain = discArtists.groupingBy { it }.eachCount().maxByOrNull { it.value }
                val discName = "${discMain?.key ?: "?"} — $discAlbum"
                val topAA = disc.mapNotNull { it.tags[TagField.ALBUM_ARTIST]?.takeIf { a -> a.isNotBlank() } }
                        .groupingBy { it }.eachCount().maxByOrNull { it.value }
                val proposed = when {
                    // Lo que diga la mayoría del disco
                    topAA != null && topAA.value * 2 > disc.size -> topAA.key
                    discMain != null && discMain.value >= discArtists.size * 0.8 -> discMain.key
                    discArtists.distinct().size > 1 -> "Various Artists"
                    topAA != null -> topAA.key
                    else -> continue
                }
                val targets = disc.filter { it.tags[TagField.ALBUM_ARTIST].orEmpty() != proposed }
                if (targets.isEmpty()) continue
                val missing = targets.count { it.tags[TagField.ALBUM_ARTIST].isNullOrBlank() }
                val odd = targets.mapNotNull { it.tags[TagField.ALBUM_ARTIST]?.takeIf { a -> a.isNotBlank() } }.distinct()
                val what = listOfNotNull(
                        if (missing > 0) "$missing canciones sin «artista del álbum»" else null,
                        if (odd.isNotEmpty()) "${targets.size - missing} con otro distinto (${odd.take(2).joinToString(", ") { "«$it»" }})" else null
                ).joinToString(" y ")
                // Otras carpetas con un disco del mismo nombre y de otro artista
                val others = albumOwners[albumKey].orEmpty().filterKeys { it != folder }.values
                        .filter { it.isNotBlank() && !it.equals(proposed, true) && !it.equals(discMain?.key, true) }.distinct()
                val clash = if (others.isNotEmpty()) "\n⚠ Ahora se mezcla con «$discAlbum» de ${others.take(3).joinToString(", ")}." else ""
                issues.add(Issue(if (missing > 0) "$discName: falta el artista del álbum" else "$discName: artista del álbum distinto",
                        "$what: se pondrá «$proposed» en todas.$clash",
                        targets.map { TagChange(it.file, mapOf(TagField.ALBUM_ARTIST to proposed)) }))
            }

            // 2. Varios nombres de disco en la misma carpeta (sin contar CD1/CD2 distintos)
            val albums = ss.mapNotNull { it.tags[TagField.ALBUM]?.takeIf { a -> a.isNotBlank() } }.distinct()
            if (albums.size > 1 && album != null && ss.none { it.discFromFolder != null }) {
                val wrong = ss.filter { !it.tags[TagField.ALBUM].isNullOrBlank() && it.tags[TagField.ALBUM] != album }
                val sameArtist = wrong.all { it.tags[TagField.ARTIST].orEmpty().equals(mainArtist?.key.orEmpty(), true) }
                if (wrong.size < ss.size / 2 && sameArtist) issues.add(Issue("$name: nombres de disco distintos",
                        "${wrong.size} canciones dicen ser de otro disco (${wrong.mapNotNull { it.tags[TagField.ALBUM] }.distinct().take(2).joinToString(" / ") { "«$it»" }}): se pondrá «$album».",
                        wrong.map { TagChange(it.file, mapOf(TagField.ALBUM to album)) }, checked = false))
            }

            // 3. Subcarpetas CD1/CD2 sin número de disco: las pistas de los dos discos se intercalan
            val discs = ss.mapNotNull { it.discFromFolder }.distinct()
            if (discs.size > 1) {
                val noDisc = ss.filter { s -> s.discFromFolder != null && s.tags[TagField.DISC]?.substringBefore('/')?.toIntOrNull() != s.discFromFolder }
                if (noDisc.isNotEmpty()) issues.add(Issue("$name: falta el número de disco",
                        "${noDisc.size} canciones repartidas en ${discs.size} carpetas de disco no dicen de qué disco son, así que las pistas se intercalan. Se pondrá el número de la carpeta.",
                        noDisc.map { TagChange(it.file, mapOf(TagField.DISC to it.discFromFolder.toString())) }))
            }

            // 4. Sin título
            val noTitle = ss.filter { it.tags[TagField.TITLE].isNullOrBlank() }
            if (noTitle.isNotEmpty()) issues.add(Issue("$name: canciones sin título",
                    "${noTitle.size} canciones sin título salen con el nombre del fichero. Se pondrá, por ejemplo, «${TagEngine.titleFromFileName(noTitle[0].file)}».",
                    noTitle.map { TagChange(it.file, mapOf(TagField.TITLE to TagEngine.titleFromFileName(it.file))) }))

            // 5. Sin número de pista (el disco se ordena mal)
            val noTrack = ss.filter { it.tags[TagField.TRACK].isNullOrBlank() && TagEngine.trackFromFileName(it.file) != null }
            if (noTrack.isNotEmpty() && ss.size > 1) issues.add(Issue("$name: canciones sin número de pista",
                    "${noTrack.size} canciones sin número de pista: el disco no puede salir en su orden. Se pondrá el número del nombre del fichero.",
                    noTrack.map { TagChange(it.file, mapOf(TagField.TRACK to TagEngine.trackFromFileName(it.file).toString())) }))

            // 6. Canciones que la biblioteca no tiene
            val missing = ss.filter { it.file.absolutePath !in known }
            if (missing.isNotEmpty()) issues.add(Issue("$name: ${missing.size} canciones no salen en la biblioteca",
                    "Por ejemplo «${missing[0].file.name}». Se volverá a escanear la carpeta.",
                    emptyList(), missing.mapNotNull { it.file.parentFile }.distinct()))
        }

        val (opus, broken) = unreadable.partition { it.extension.equals("opus", true) }
        if (opus.isNotEmpty()) issues.add(Issue("${opus.size} canciones en formato Opus sin revisar",
                "Cassette todavía no sabe leer ni editar etiquetas de ficheros .opus, así que no las he revisado (se siguen oyendo bien).", emptyList()))
        if (broken.isNotEmpty()) issues.add(Issue("${broken.size} ficheros con etiquetas que no se pueden leer",
                "Puede que estén dañados: ${broken.take(3).joinToString { it.name }}${if (broken.size > 3) "…" else ""}", emptyList()))
        if (ignoredDirs.isNotEmpty()) issues.add(Issue("${ignoredDirs.size} carpetas ocultas a la biblioteca",
                "Tienen un fichero «.nomedia», así que VLC no mira dentro: ${ignoredDirs.take(3).joinToString { it.name }}${if (ignoredDirs.size > 3) "…" else ""}. Si quieres verlas, borra ese fichero con un gestor de archivos.", emptyList()))

        // Lo más grave primero: discos que se mezclan con otros
        return issues.sortedByDescending { it.detail.contains("⚠") }
    }

    /** Discos de una carpeta: canciones con el mismo nombre de disco (sin distinguir mayúsculas). */
    private fun albumsIn(songs: List<Song>): Map<String, List<Song>> = songs
            .filter { !it.tags[TagField.ALBUM].isNullOrBlank() }
            .groupBy { it.tags[TagField.ALBUM]!!.trim().lowercase() }

    private fun walk(dir: File, out: MutableList<File>, ignored: MutableSet<File>) {
        val children = dir.listFiles() ?: return
        if (children.any { it.name == ".nomedia" }) {
            if (children.count { it.isFile && TagEngine.fileOf(Uri.fromFile(it)) != null } >= 3 && dir.absolutePath.contains("/Music", true)) ignored.add(dir)
            return
        }
        for (c in children) {
            if (c.name.startsWith(".")) continue
            if (c.isDirectory) {
                if (c.name == "Android") continue
                walk(c, out, ignored)
            } else if (TagEngine.fileOf(Uri.fromFile(c)) != null) out.add(c)
        }
    }
}
