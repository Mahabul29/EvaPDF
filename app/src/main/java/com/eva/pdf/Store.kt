package com.eva.pdf

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File

/** File system access: scanning, favorites, recent, folders and recycle bin. */
class Store(private val context: Context) {
    private val prefs = context.getSharedPreferences("evapdf", Context.MODE_PRIVATE)
    val root: File = Environment.getExternalStorageDirectory()
    val home: File get() = File(root, "Documents/EvaPdf").apply { mkdirs() }
    private val trash: File get() = File(root, ".EvaPdfTrash").apply { mkdirs() }

    private val documentTypes = setOf("pdf", "docx")

    /** Walks shared storage and also asks MediaStore, which covers SD cards. */
    fun scan(): List<File> {
        val private = setOf(File(root, "Android/data"), File(root, "Android/obb"))
        val walked = root.walkTopDown()
            .onEnter { !it.name.startsWith(".") && it !in private }
            .filter { it.isFile && it.extension.lowercase() in documentTypes }
            .toList()
        return (walked + indexed()).distinctBy { it.absolutePath }
    }

    private fun indexed(): List<File> = runCatching {
        val found = mutableListOf<File>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns.DATA),
            "_data LIKE '%.pdf' OR _data LIKE '%.docx'", null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val file = File(cursor.getString(0) ?: continue)
                if ("/." !in file.path && file.isFile) found.add(file)
            }
        }
        found
    }.getOrDefault(emptyList())

    fun folders(): List<File> = home.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()

    /** A file name in [dir] that does not overwrite anything. */
    fun unique(dir: File, name: String): File {
        dir.mkdirs()
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var file = File(dir, name)
        var i = 1
        while (file.exists()) file = File(dir, "$base ($i).$ext").also { i++ }
        return file
    }

    fun output(name: String) = unique(home, name)

    fun published(file: File) =
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null)

    fun displayName(uri: Uri): String {
        var name: String? = null
        context.contentResolver.query(uri, null, null, null, null)?.use {
            val col = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (col >= 0 && it.moveToFirst()) name = it.getString(col)
        }
        return (name ?: uri.lastPathSegment ?: "file").replace('/', '_')
    }

    fun copy(uri: Uri, dir: File, name: String = displayName(uri)): File {
        val target = unique(dir, name)
        context.contentResolver.openInputStream(uri)!!.use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    fun favorites(): Set<String> = prefs.getStringSet("favorites", emptySet())!!.toSet()

    fun toggleFavorite(file: File) {
        val set = favorites().toMutableSet()
        if (!set.add(file.absolutePath)) set.remove(file.absolutePath)
        prefs.edit().putStringSet("favorites", set).apply()
    }

    fun recent(): List<File> = prefs.getString("recent", "")!!
        .split('\n').filter { it.isNotEmpty() }.map(::File).filter { it.exists() }

    fun addRecent(file: File) {
        val list = listOf(file.absolutePath) + recent().map { it.absolutePath }.filter { it != file.absolutePath }
        prefs.edit().putString("recent", list.take(50).joinToString("\n")).apply()
    }

    fun move(from: File, to: File) {
        if (!from.renameTo(to)) {
            from.copyTo(to)
            check(from.delete()) { "Could not move ${from.name}" }
        }
        published(from)
        published(to)
    }

    private fun trashIndex() = JSONObject(prefs.getString("trash", "{}")!!)

    fun delete(file: File) {
        val target = unique(trash, file.name)
        val original = file.absolutePath
        move(file, target)
        prefs.edit().putString("trash", trashIndex().put(target.name, original).toString()).apply()
    }

    fun trashed(): List<File> = trash.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun restore(file: File) {
        val original = File(trashIndex().optString(file.name, File(home, file.name).absolutePath))
        move(file, unique(original.parentFile ?: home, original.name))
    }

    fun purge(file: File) {
        file.delete()
    }
}
