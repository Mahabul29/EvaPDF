package com.eva.pdf

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.File

val Background = Color(0xFF1D1D22)
val Header = Color(0xFF15162A)
val Accent = Color(0xFF1565FF)
val Muted = Color(0xFF6F7C99)

enum class Mode(val title: String) { EditText("Edit text"), AddText("Add text"), Annotate("Annotate"), Sign("Sign") }

sealed interface Screen {
    data object Main : Screen
    data class Viewer(val file: File) : Screen
    data class Editor(val file: File, val mode: Mode, val page: Int = 0) : Screen
    data class Pages(val file: File) : Screen
    data object Trash : Screen
}

sealed interface Dialog {
    class Input(val title: String, val initial: String, val secret: Boolean = false, val multiline: Boolean = false, val done: (String) -> Unit) : Dialog
    class Choose(val title: String, val options: List<Pair<String, () -> Unit>>) : Dialog
    class PickPdf(val multiple: Boolean, val done: (List<File>) -> Unit) : Dialog
}

@Composable
fun App(app: MainActivity) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Background, surface = Background, onPrimary = Color.White)) {
        Surface(Modifier.fillMaxSize(), color = Background) {
            BackHandler(app.screen != Screen.Main) { app.screen = Screen.Main }
            BackHandler(app.screen == Screen.Main && app.tab != 0) { app.tab = 0 }
            when (val s = app.screen) {
                Screen.Main -> MainScreen(app)
                is Screen.Viewer -> ViewerScreen(app, s.file)
                is Screen.Editor -> EditorScreen(app, s)
                is Screen.Pages -> PagesScreen(app, s.file)
                Screen.Trash -> TrashScreen(app)
            }
            app.dialog?.let { Dialogs(app, it) }
            if (app.busy) AlertDialog(
                onDismissRequest = {},
                confirmButton = {},
                text = { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(); Spacer(Modifier.width(20.dp)); Text("Please wait…") } }
            )
        }
    }
}

@Composable
private fun Dialogs(app: MainActivity, dialog: Dialog) {
    fun close() { app.dialog = null }
    key(dialog) {
        when (dialog) {
            is Dialog.Input -> {
                var text by remember { mutableStateOf(dialog.initial) }
                AlertDialog(
                    onDismissRequest = ::close,
                    title = { Text(dialog.title) },
                    text = {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            singleLine = !dialog.multiline,
                            minLines = if (dialog.multiline) 5 else 1,
                            maxLines = if (dialog.multiline) 10 else 1,
                            visualTransformation = if (dialog.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                            keyboardOptions = if (dialog.secret) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default
                        )
                    },
                    confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { close(); dialog.done(text) }) { Text("OK") } },
                    dismissButton = { TextButton(::close) { Text("Cancel") } }
                )
            }
            is Dialog.Choose -> AlertDialog(
                onDismissRequest = ::close,
                title = { Text(dialog.title, maxLines = 2) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        dialog.options.forEach { (label, action) ->
                            Text(label, Modifier.fillMaxWidth().clickable { close(); action() }.padding(vertical = 14.dp))
                        }
                    }
                },
                confirmButton = { TextButton(::close) { Text("Close") } }
            )
            is Dialog.PickPdf -> {
                var picked by remember { mutableStateOf(listOf<File>()) }
                val pdfs = app.files.filter { it.extension.equals("pdf", true) }.sortedByDescending { it.lastModified() }
                AlertDialog(
                    onDismissRequest = ::close,
                    title = { Text(if (dialog.multiple) "Select PDFs in order" else "Select a PDF") },
                    text = {
                        if (pdfs.isEmpty()) Text("No PDF files found. Use Import files first.")
                        LazyColumn(Modifier.heightIn(max = 420.dp)) {
                            items(pdfs, key = { it.path }) { file ->
                                val number = picked.indexOf(file) + 1
                                Text(
                                    if (number > 0) "$number.  ${file.name}" else file.name,
                                    Modifier.fillMaxWidth()
                                        .background(if (number > 0) Accent.copy(alpha = 0.3f) else Color.Transparent)
                                        .clickable {
                                            if (!dialog.multiple) { close(); dialog.done(listOf(file)) }
                                            else picked = if (file in picked) picked - file else picked + file
                                        }
                                        .padding(12.dp)
                                )
                            }
                        }
                    },
                    confirmButton = {
                        if (dialog.multiple) TextButton(enabled = picked.size > 1, onClick = { close(); dialog.done(picked) }) { Text("Merge") }
                    },
                    dismissButton = { TextButton(::close) { Text("Cancel") } }
                )
            }
        }
    }
}
