package com.eva.pdf

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val tabs = listOf(
    "Home" to Icons.Filled.Description, "Recent" to Icons.Filled.Schedule,
    "Favorite" to Icons.Filled.Star, "Tools" to Icons.Filled.GridView
)

@Composable
fun MainScreen(app: MainActivity) {
    var query by remember { mutableStateOf<String?>(null) }
    Scaffold(
        containerColor = Background,
        bottomBar = {
            NavigationBar(containerColor = Background) {
                tabs.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(
                        selected = app.tab == i,
                        onClick = { app.tab = i; query = null },
                        icon = { Icon(icon, label) },
                        label = { Text(label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Accent, selectedTextColor = Accent, indicatorColor = Color.Transparent
                        )
                    )
                }
            }
        },
        floatingActionButton = {
            if (app.tab != 3 && app.granted) FloatingActionButton(
                onClick = {
                    app.dialog = Dialog.Choose("Add", listOf(
                        "Scan to PDF" to { app.scan() },
                        "Image to PDF" to { app.pickImages() },
                        "Import files" to { app.importFiles() }
                    ))
                },
                containerColor = Accent, contentColor = Color.White, shape = CircleShape
            ) { Icon(Icons.Filled.Add, "Add") }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Column(Modifier.fillMaxWidth().background(Header).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({
                        app.dialog = Dialog.Choose("EvaPdf", listOf(
                            "Refresh files" to { app.refresh() },
                            "Storage permission" to { app.askAccess() },
                            "Recycle bin" to { app.screen = Screen.Trash }
                        ))
                    }) { Icon(Icons.Filled.Menu, "Menu") }
                    Spacer(Modifier.weight(1f))
                    if (app.tab != 3) IconButton({ query = if (query == null) "" else null }) {
                        Icon(if (query == null) Icons.Filled.Search else Icons.Filled.Close, "Search")
                    }
                }
                val q = query
                if (q != null) OutlinedTextField(
                    q, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search files") }
                ) else Text(
                    if (app.tab == 0) "EvaPdf" else tabs[app.tab].first,
                    Modifier.padding(start = 12.dp, bottom = 12.dp), fontSize = 34.sp, fontWeight = FontWeight.Bold
                )
            }
            if (!app.granted) {
                Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                    Text("Allow file access so EvaPdf can show and save your documents.", textAlign = TextAlign.Center)
                    Spacer(Modifier.height(16.dp))
                    Button(app::askAccess) { Text("Allow access") }
                }
            } else if (app.tab == 3) ToolsScreen(app)
            else key(app.tab) { FileList(app, query.orEmpty()) }
        }
    }
}

@Composable
private fun FileList(app: MainActivity, query: String) {
    var type by remember { mutableStateOf("All") }
    var sort by remember { mutableStateOf("Newest") }
    var grid by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<File>()) }
    var folder by remember { mutableStateOf<File?>(null) }

    val version = app.version
    val favorites = remember(version) { app.store.favorites() }
    val folders = remember(version) { app.store.folders() }
    val source = remember(version, app.tab, app.files, folder) {
        when (app.tab) {
            1 -> app.store.recent()
            2 -> app.files.filter { it.absolutePath in favorites }
            else -> app.files.filter { folder == null || it.parentFile == folder }
        }
    }
    val shown = source
        .filter { type == "All" || it.extension.equals(if (type == "PDF") "pdf" else "docx", true) }
        .filter { it.name.contains(query, true) }
        .let { list ->
            when {
                app.tab == 1 -> list
                sort == "Name" -> list.sortedBy { it.name.lowercase() }
                sort == "Size" -> list.sortedByDescending { it.length() }
                else -> list.sortedByDescending { it.lastModified() }
            }
        }

    fun stopSelecting() { selecting = false; selected = emptySet() }

    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton({
            app.dialog = Dialog.Choose("File type", listOf("All", "PDF", "Word").map { it to { type = it } })
        }) { Text("$type ▾", color = Color.White, fontSize = 18.sp) }
        Spacer(Modifier.weight(1f))
        if (selecting) {
            Text("${selected.size}")
            IconButton({ app.share(selected.toList()) }) { Icon(Icons.Filled.Share, "Share") }
            IconButton({
                val targets = selected.toList()
                if (targets.isNotEmpty()) app.dialog = Dialog.Choose("Move ${targets.size} file(s) to Recycle bin?", listOf("Move to Recycle bin" to {
                    app.task("Moved to Recycle bin") { targets.forEach(app.store::delete) }
                    stopSelecting()
                }))
            }) { Icon(Icons.Filled.Delete, "Delete") }
            IconButton(::stopSelecting) { Icon(Icons.Filled.Close, "Cancel") }
        } else {
            if (app.tab == 0) IconButton({ createFolder(app) }) { Icon(Icons.Filled.CreateNewFolder, "New folder") }
            if (app.tab == 1) IconButton({ grid = !grid }) {
                Icon(if (grid) Icons.Filled.ViewList else Icons.Filled.GridView, "View")
            } else IconButton({
                app.dialog = Dialog.Choose("Sort by", listOf("Newest", "Name", "Size").map { it to { sort = it } })
            }) { Icon(Icons.Filled.Sort, "Sort") }
            IconButton({ selecting = true }) { Icon(Icons.Filled.Checklist, "Select") }
        }
    }

    if (app.tab == 0 && folder != null) {
        Row(Modifier.fillMaxWidth().clickable { folder = null }.padding(horizontal = 24.dp, vertical = 12.dp)) {
            Icon(Icons.Filled.ArrowBack, "Back")
            Spacer(Modifier.width(12.dp))
            Text(folder!!.name)
        }
    }

    fun tap(file: File) {
        if (selecting) selected = if (file in selected) selected - file else selected + file
        else app.open(file)
    }

    fun hold(file: File) { selecting = true; selected = selected + file }

    val showFolders = app.tab == 0 && folder == null && query.isEmpty() && folders.isNotEmpty()
    if (shown.isEmpty() && !showFolders && app.scanning) {
        Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text("Searching for files…")
        }
    } else if (shown.isEmpty() && !showFolders) {
        Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(Icons.Filled.Folder, null, Modifier.size(96.dp), tint = Color(0xFFFFC107))
            Text("No files yet", fontSize = 20.sp)
            if (app.tab == 0) TextButton(app::refresh) { Text("Search again") }
        }
    } else if (grid && app.tab == 1) {
        LazyVerticalGrid(GridCells.Fixed(3), contentPadding = PaddingValues(12.dp)) {
            items(shown, key = { it.path }) { file ->
                Column(
                    Modifier.combinedClickable(onClick = { tap(file) }, onLongClick = { hold(file) })
                        .background(if (file in selected) Accent.copy(alpha = 0.3f) else Color.Transparent)
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Thumbnail(file, Modifier.fillMaxWidth().aspectRatio(0.75f))
                    Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                }
            }
        }
    } else {
        LazyColumn(contentPadding = PaddingValues(bottom = 90.dp)) {
            if (showFolders) items(folders, key = { "dir:" + it.path }) { dir ->
                Row(Modifier.fillMaxWidth().clickable { folder = dir }.padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Folder, null, Modifier.size(40.dp), tint = Color(0xFFFFC107))
                    Spacer(Modifier.width(20.dp))
                    Text(dir.name, fontSize = 17.sp)
                }
            }
            items(shown, key = { it.path }) { file ->
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (file in selected) Accent.copy(alpha = 0.3f) else Color.Transparent)
                        .combinedClickable(onClick = { tap(file) }, onLongClick = { hold(file) })
                        .padding(start = 16.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Thumbnail(file, Modifier.size(56.dp, 66.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(file.name, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val date = SimpleDateFormat("MM/dd/yyyy", Locale.US).format(Date(file.lastModified()))
                        val size = Formatter.formatShortFileSize(LocalContext.current, file.length())
                        Text("$date · $size", color = Muted, fontSize = 13.sp)
                    }
                    IconButton({ fileMenu(app, file, file.absolutePath in favorites) }) {
                        Icon(Icons.Filled.MoreVert, "More", tint = Muted)
                    }
                }
            }
        }
    }
}

fun createFolder(app: MainActivity) {
    app.dialog = Dialog.Input("Folder name", "") { name ->
        app.task("Folder created") {
            check(File(app.store.home, name.replace('/', '_').trim()).mkdirs()) { "Folder could not be created" }
        }
    }
}

private fun fileMenu(app: MainActivity, file: File, favorite: Boolean) {
    app.dialog = Dialog.Choose(file.name, listOf(
        (if (favorite) "Remove from favorite" else "Add to favorite") to { app.store.toggleFavorite(file); app.version++ },
        "Share" to { app.share(listOf(file)) },
        "Rename" to {
            app.dialog = Dialog.Input("Rename", file.nameWithoutExtension) { name ->
                app.task("Renamed") {
                    val target = File(file.parentFile, "${name.replace('/', '_')}.${file.extension}")
                    check(!target.exists()) { "A file with that name already exists" }
                    app.store.move(file, target)
                }
            }
        },
        "Move to folder" to {
            val dirs = listOf(app.store.home) + app.store.folders()
            app.dialog = Dialog.Choose("Move to", dirs.map { dir ->
                dir.name to { app.task("Moved") { app.store.move(file, app.store.unique(dir, file.name)) } }
            })
        },
        "Delete" to { app.task("Moved to Recycle bin") { app.store.delete(file) } }
    ))
}

@Composable
private fun Thumbnail(file: File, modifier: Modifier) {
    val bitmap by produceState<Bitmap?>(null, file.path, file.lastModified()) {
        value = withContext(Dispatchers.IO) {
            if (file.extension.equals("pdf", true)) runCatching { PdfOps.page(file, 0, 160) }.getOrNull() else null
        }
    }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(Color.White), Alignment.Center) {
        val b = bitmap
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Filled.Description, null, tint = Accent)
    }
}

private class Tool(val label: String, val icon: ImageVector, val color: Color, val action: () -> Unit)

private val Blue = Color(0xFF1E7BFF)
private val Green = Color(0xFF00C176)
private val Cyan = Color(0xFF2BB0FF)
private val Red = Color(0xFFF43F54)
private val Yellow = Color(0xFFFFB20F)
private val Orange = Color(0xFFFF6A2B)
private val Purple = Color(0xFF6249FF)

@Composable
private fun ToolsScreen(app: MainActivity) {
    fun pick(done: (File) -> Unit) { app.dialog = Dialog.PickPdf(false) { done(it.first()) } }
    fun edit(mode: Mode) = pick { app.screen = Screen.Editor(it, mode) }

    val sections = listOf(
        "Convert" to listOf(
            Tool("Image to PDF", Icons.Filled.Image, Blue) { app.pickImages() },
            Tool("Scan to PDF", Icons.Filled.DocumentScanner, Green) { app.scan() },
            Tool("Word to PDF", Icons.Filled.PictureAsPdf, Cyan) {
                val docs = app.files.filter { it.extension.equals("docx", true) }
                if (docs.isEmpty()) app.toast("No .docx files found")
                else app.dialog = Dialog.Choose("Select a Word file", docs.map { file ->
                    file.name to {
                        app.task("PDF saved (text only)") {
                            app.save("${file.nameWithoutExtension}.pdf") { PdfOps.textToPdf(PdfOps.docxText(file), it) }
                        }
                    }
                })
            },
            Tool("PDF to Word", Icons.Filled.Article, Red) {
                pick { file ->
                    app.task("Word file saved (text only)") {
                        app.save("${file.nameWithoutExtension}.docx") { PdfOps.pdfToDocx(file, it) }
                    }
                }
            },
            Tool("Text to PDF", Icons.Filled.TextFields, Yellow) {
                app.dialog = Dialog.Input("Type or paste text", "", multiline = true) { text ->
                    app.task("PDF saved") { app.save("text.pdf") { PdfOps.textToPdf(text, it) } }
                }
            },
            Tool("PDF to image", Icons.Filled.Photo, Orange) {
                pick { file ->
                    app.task("Images saved in Pictures/EvaPdf") {
                        val dir = File(app.store.root, "Pictures/EvaPdf")
                        PdfOps.toImages(file) { app.store.unique(dir, "${file.nameWithoutExtension}_$it.jpg") }
                            .forEach(app.store::published)
                    }
                }
            },
            Tool("PDF to long image", Icons.Filled.Panorama, Purple) {
                pick { file ->
                    app.task("Image saved in Pictures/EvaPdf") {
                        val out = app.store.unique(File(app.store.root, "Pictures/EvaPdf"), "${file.nameWithoutExtension}_long.jpg")
                        PdfOps.toLongImage(file, out)
                        app.store.published(out)
                    }
                }
            }
        ),
        "Edit" to listOf(
            Tool("Edit text", Icons.Filled.EditNote, Cyan) { edit(Mode.EditText) },
            Tool("Add text", Icons.Filled.Title, Blue) { edit(Mode.AddText) },
            Tool("Annotate", Icons.Filled.BorderColor, Orange) { edit(Mode.Annotate) },
            Tool("Sign", Icons.Filled.Draw, Purple) { edit(Mode.Sign) }
        ),
        "Manage" to listOf(
            Tool("Import files", Icons.Filled.UploadFile, Blue) { app.importFiles() },
            Tool("Create folder", Icons.Filled.CreateNewFolder, Purple) { createFolder(app) },
            Tool("Recycle bin", Icons.Filled.Delete, Green) { app.screen = Screen.Trash },
            Tool("Print", Icons.Filled.Print, Orange) { pick(app::print) }
        ),
        "Other" to listOf(
            Tool("Merge PDF", Icons.Filled.CallMerge, Yellow) {
                app.dialog = Dialog.PickPdf(true) { list ->
                    app.task("Merged PDF saved") { app.save("merged.pdf") { PdfOps.merge(list, it) } }
                }
            },
            Tool("Split PDF", Icons.Filled.CallSplit, Green) { pick { split(app, it) } },
            Tool("Manage pages", Icons.Filled.AutoStories, Purple) { pick { app.screen = Screen.Pages(it) } },
            Tool("Compress", Icons.Filled.Compress, Yellow) {
                pick { file ->
                    app.task(null) {
                        var smaller = false
                        val out = app.store.output("${file.nameWithoutExtension}_compressed.pdf")
                        try {
                            smaller = PdfOps.compress(file, out)
                        } catch (e: Throwable) {
                            out.delete()
                            throw e
                        }
                        if (smaller) app.store.published(out)
                        withContext(Dispatchers.Main) {
                            app.toast(if (smaller) "Compressed PDF saved" else "This PDF is already as small as this tool can make it")
                        }
                    }
                }
            },
            Tool("Lock PDF", Icons.Filled.Lock, Red) {
                pick { file ->
                    app.dialog = Dialog.Input("New password", "", secret = true) { password ->
                        app.task("Locked copy saved") {
                            app.save("${file.nameWithoutExtension}_locked.pdf") { PdfOps.lock(file, password, it) }
                        }
                    }
                }
            },
            Tool("Unlock PDF", Icons.Filled.LockOpen, Purple) {
                pick { file ->
                    app.dialog = Dialog.Input("Current password", "", secret = true) { password ->
                        app.task("Unlocked copy saved") {
                            app.save("${file.nameWithoutExtension}_unlocked.pdf") { PdfOps.unlock(file, password, it) }
                        }
                    }
                }
            }
        )
    )

    LazyColumn(contentPadding = PaddingValues(16.dp)) {
        items(sections) { (title, tools) ->
            Text(title, Modifier.padding(top = 12.dp, bottom = 16.dp), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            tools.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                    row.forEach { tool ->
                        Column(Modifier.weight(1f).clickable(onClick = tool.action), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(56.dp).background(tool.color.copy(alpha = 0.13f), CircleShape), Alignment.Center) {
                                Icon(tool.icon, null, Modifier.size(28.dp), tint = tool.color)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(tool.label, fontSize = 13.sp, textAlign = TextAlign.Center)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private fun split(app: MainActivity, file: File) {
    val count = runCatching { PdfOps.pageCount(file) }.getOrNull()
    if (count == null) {
        app.toast("Cannot open this PDF. If it is locked, unlock it first.")
        return
    }
    app.dialog = Dialog.Choose("Split ($count pages)", listOf(
        "Extract a page range" to {
            app.dialog = Dialog.Input("Pages, e.g. 1-3, 5", "1") { text ->
                app.task("New PDF saved") {
                    val pages = PdfOps.parseRange(text, count).map { it to 0 }
                    app.save("${file.nameWithoutExtension}_part.pdf") { PdfOps.arrange(file, pages, it) }
                }
            }
        },
        "Every page as its own PDF" to {
            app.task("Saved $count PDFs") {
                for (i in 0 until count) {
                    app.save("${file.nameWithoutExtension}_${i + 1}.pdf") { PdfOps.arrange(file, listOf(i to 0), it) }
                }
            }
        }
    ))
}
