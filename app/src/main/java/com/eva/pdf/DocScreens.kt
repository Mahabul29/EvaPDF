package com.eva.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import android.graphics.Color as AColor

@Composable
private fun TopBar(app: MainActivity, title: String, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton({ app.screen = Screen.Main }) { Icon(Icons.Filled.ArrowBack, "Back") } },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Header)
    )
}

@Composable
private fun rememberPage(file: File, index: Int, width: Int): Bitmap? {
    val bitmap by produceState<Bitmap?>(null, file.path, index, width) {
        value = withContext(Dispatchers.IO) { runCatching { PdfOps.page(file, index, width) }.getOrNull() }
    }
    return bitmap
}

@Composable
private fun PageImage(file: File, index: Int, width: Int, modifier: Modifier) {
    val bitmap = rememberPage(file, index, width)
    if (bitmap == null) Box(modifier.aspectRatio(0.707f).background(Color.White))
    else Image(bitmap.asImageBitmap(), "Page ${index + 1}", modifier, contentScale = ContentScale.FillWidth)
}

@Composable
fun ViewerScreen(app: MainActivity, file: File) {
    val count = remember(file) { runCatching { PdfOps.pageCount(file) }.getOrDefault(0) }
    Column {
        TopBar(app, file.name) {
            IconButton({ app.share(listOf(file)) }) { Icon(Icons.Filled.Share, "Share") }
            IconButton({ app.print(file) }) { Icon(Icons.Filled.Print, "Print") }
            IconButton({
                app.dialog = Dialog.Choose("Edit", Mode.entries.map { mode ->
                    mode.title to { app.screen = Screen.Editor(file, mode) }
                })
            }) { Icon(Icons.Filled.Edit, "Edit") }
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(count) { PageImage(file, it, 1440, Modifier.fillMaxWidth()) }
        }
    }
}

/** Positions and sizes are fractions of the page width/height, so they survive scaling. */
private sealed interface Mark {
    data class Stroke(val points: List<Pair<Float, Float>>, val color: Int, val width: Float) : Mark
    data class Label(val x: Float, val y: Float, val text: String) : Mark
    data class Cover(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String) : Mark
}

private fun draw(canvas: Canvas, w: Float, h: Float, mark: Mark) {
    when (mark) {
        is Mark.Stroke -> {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mark.color
                style = Paint.Style.STROKE
                strokeWidth = mark.width * w
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val path = android.graphics.Path()
            mark.points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * w, y * h) else path.lineTo(x * w, y * h) }
            canvas.drawPath(path, paint)
        }
        is Mark.Label -> drawText(canvas, mark.text, mark.x * w, mark.y * h, w * (1 - mark.x), w * 0.028f)
        is Mark.Cover -> {
            val white = Paint().apply { color = AColor.WHITE }
            canvas.drawRect(mark.left * w, mark.top * h, mark.right * w, mark.bottom * h, white)
            val size = ((mark.bottom - mark.top) * h * 0.72f).coerceAtMost(w * 0.04f)
            drawText(canvas, mark.text, mark.left * w, mark.top * h, w * (1 - mark.left), size)
        }
    }
}

private fun drawText(canvas: Canvas, text: String, x: Float, y: Float, width: Float, size: Float) {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = AColor.BLACK }
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt().coerceAtLeast(1)).build()
    canvas.save()
    canvas.translate(x, y)
    layout.draw(canvas)
    canvas.restore()
}

@Composable
fun EditorScreen(app: MainActivity, screen: Screen.Editor) {
    val file = screen.file
    val mode = screen.mode
    val count = remember(file) { runCatching { PdfOps.pageCount(file) }.getOrDefault(0) }
    if (count == 0) {
        Column {
            TopBar(app, mode.title)
            Text("Cannot open this PDF. If it is locked, unlock it first.", Modifier.padding(24.dp))
        }
        return
    }
    var page by remember(screen) { mutableIntStateOf(screen.page) }
    var marks by remember(screen, page) { mutableStateOf(listOf<Mark>()) }
    var live by remember(screen, page) { mutableStateOf<Mark?>(null) }
    var highlight by remember { mutableStateOf(true) }
    val bitmap = rememberPage(file, page, 1440)

    fun stroke(points: List<Pair<Float, Float>>) = when {
        mode == Mode.Sign -> Mark.Stroke(points, AColor.rgb(10, 30, 120), 0.004f)
        highlight -> Mark.Stroke(points, AColor.argb(100, 255, 230, 0), 0.028f)
        else -> Mark.Stroke(points, AColor.RED, 0.005f)
    }

    fun save() {
        val source = bitmap ?: return
        val overlay = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(overlay)
        marks.forEach { draw(canvas, source.width.toFloat(), source.height.toFloat(), it) }
        app.task("Saved a new copy in Documents/EvaPdf") {
            val out = app.save("${file.nameWithoutExtension}_edited.pdf") { PdfOps.stamp(file, page, overlay, it) }
            withContext(Dispatchers.Main) { app.screen = Screen.Viewer(out) }
        }
    }

    Column {
        TopBar(app, mode.title) {
            IconButton({ marks = marks.dropLast(1) }, enabled = marks.isNotEmpty()) { Icon(Icons.Filled.Undo, "Undo") }
            TextButton(::save, enabled = marks.isNotEmpty()) { Text("Save") }
        }
        Text(
            when (mode) {
                Mode.EditText -> "Drag a box over old text, then type the replacement."
                Mode.AddText -> "Tap where the text should start."
                Mode.Annotate -> "Draw on the page with your finger."
                Mode.Sign -> "Draw your signature where you want it."
            },
            Modifier.padding(12.dp)
        )
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            if (bitmap == null) CircularProgressIndicator()
            else Box(Modifier.aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
                Image(bitmap.asImageBitmap(), "Page", Modifier.fillMaxSize())
                androidx.compose.foundation.Canvas(
                    Modifier.fillMaxSize().pointerInput(screen, page, highlight) {
                        fun at(x: Float, y: Float) = (x / size.width).coerceIn(0f, 1f) to (y / size.height).coerceIn(0f, 1f)
                        if (mode == Mode.AddText) detectTapGestures { offset ->
                            val (x, y) = at(offset.x, offset.y)
                            app.dialog = Dialog.Input("Text", "", multiline = true) { marks = marks + Mark.Label(x.coerceAtMost(0.95f), y, it) }
                        } else {
                            var points = listOf<Pair<Float, Float>>()
                            detectDragGestures(
                                onDragStart = { points = listOf(at(it.x, it.y)) },
                                onDrag = { change, _ ->
                                    points = points + at(change.position.x, change.position.y)
                                    live = if (mode == Mode.EditText) {
                                        val a = points.first()
                                        val b = points.last()
                                        Mark.Cover(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second), "")
                                    } else stroke(points)
                                },
                                onDragEnd = {
                                    val mark = live
                                    live = null
                                    if (mark is Mark.Cover) {
                                        if (mark.right - mark.left > 0.02f && mark.bottom - mark.top > 0.005f) {
                                            app.dialog = Dialog.Input("Replacement text", "") { marks = marks + mark.copy(text = it) }
                                        }
                                    } else if (mark != null) marks = marks + mark
                                },
                                onDragCancel = { live = null }
                            )
                        }
                    }
                ) {
                    drawIntoCanvas { canvas ->
                        (marks + listOfNotNull(live)).forEach { draw(canvas.nativeCanvas, size.width, size.height, it) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.Center, Alignment.CenterVertically) {
            if (mode == Mode.Annotate) FilterChip(highlight, { highlight = !highlight }, { Text(if (highlight) "Highlighter" else "Red pen") })
            Spacer(Modifier.weight(1f))
            // Marks belong to one page, so changing page is blocked until they are saved or undone.
            IconButton({ page-- }, enabled = page > 0 && marks.isEmpty()) { Icon(Icons.Filled.ChevronLeft, "Previous") }
            Text("${page + 1} / $count")
            IconButton({ page++ }, enabled = page < count - 1 && marks.isEmpty()) { Icon(Icons.Filled.ChevronRight, "Next") }
        }
    }
}

@Composable
fun PagesScreen(app: MainActivity, file: File) {
    var pages by remember(file) {
        mutableStateOf(List(runCatching { PdfOps.pageCount(file) }.getOrDefault(0)) { it to 0 })
    }

    fun swap(a: Int, b: Int) {
        pages = pages.toMutableList().also { it[a] = pages[b]; it[b] = pages[a] }
    }

    Column {
        TopBar(app, "Manage pages") {
            TextButton({
                app.task("Saved a new copy") {
                    app.save("${file.nameWithoutExtension}_pages.pdf") { PdfOps.arrange(file, pages, it) }
                    withContext(Dispatchers.Main) { app.screen = Screen.Main }
                }
            }, enabled = pages.isNotEmpty()) { Text("Save") }
        }
        if (pages.isEmpty()) Text("No pages. If the PDF is locked, unlock it first.", Modifier.padding(24.dp))
        LazyColumn {
            itemsIndexed(pages, key = { _, p -> p.first }) { i, (index, turn) ->
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(100.dp), Alignment.Center) {
                        PageImage(file, index, 240, Modifier.width(70.dp).rotate(turn.toFloat()))
                    }
                    Text("${i + 1}", Modifier.weight(1f).padding(start = 8.dp))
                    IconButton({ swap(i, i - 1) }, enabled = i > 0) { Icon(Icons.Filled.ArrowUpward, "Up") }
                    IconButton({ swap(i, i + 1) }, enabled = i < pages.lastIndex) { Icon(Icons.Filled.ArrowDownward, "Down") }
                    IconButton({ pages = pages.toMutableList().also { it[i] = index to (turn + 90) % 360 } }) {
                        Icon(Icons.Filled.RotateRight, "Rotate")
                    }
                    IconButton({ pages = pages - (index to turn) }, enabled = pages.size > 1) { Icon(Icons.Filled.Delete, "Delete") }
                }
            }
        }
    }
}

@Composable
fun TrashScreen(app: MainActivity) {
    val trashed = remember(app.version) { app.store.trashed() }
    Column {
        TopBar(app, "Recycle bin")
        if (trashed.isEmpty()) Text("Recycle bin is empty", Modifier.padding(24.dp))
        LazyColumn {
            items(trashed, key = { it.path }) { file ->
                ListItem(
                    headlineContent = { Text(file.name) },
                    trailingContent = {
                        Row {
                            IconButton({ app.task("Restored") { app.store.restore(file) } }) { Icon(Icons.Filled.Restore, "Restore") }
                            IconButton({
                                app.dialog = Dialog.Choose("Delete ${file.name} forever?", listOf("Delete forever" to {
                                    app.task("Deleted") { app.store.purge(file) }
                                }))
                            }) { Icon(Icons.Filled.DeleteForever, "Delete forever") }
                        }
                    }
                )
            }
        }
    }
}
