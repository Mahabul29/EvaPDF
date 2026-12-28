package com.eva.pdf

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    lateinit var store: Store
    var screen by mutableStateOf<Screen>(Screen.Main)
    var tab by mutableIntStateOf(0)
    var files by mutableStateOf(listOf<File>())
    var version by mutableIntStateOf(0)
    var granted by mutableStateOf(false)
    var scanning by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var dialog by mutableStateOf<Dialog?>(null)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private val importer = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) task("Imported") { uris.forEach { store.published(store.copy(it, store.home)) } }
    }

    private val images = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) task("PDF saved in Documents/EvaPdf") {
            val temp = uris.mapIndexed { i, uri -> store.copy(uri, cacheDir, "image$i.jpg") }
            try {
                save("images.pdf") { PdfOps.imagesToPdf(temp, it) }
            } finally {
                temp.forEach { it.delete() }
            }
        }
    }

    private val scanner = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val uri = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf?.uri
        if (uri != null) task("Scan saved") { store.published(store.copy(uri, store.home, "scan.pdf")) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        store = Store(this)
        setContent { App(this) }
        openFrom(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun openFrom(intent: Intent?) {
        val uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        task(null) {
            val file = store.copy(uri, File(cacheDir, "opened"))
            withContext(Dispatchers.Main) { open(file) }
        }
    }

    private fun hasAccess() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun askAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else {
            permissions.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    fun refresh() {
        granted = hasAccess()
        if (!granted) return
        if (scanning) return
        scanning = true
        lifecycleScope.launch {
            try {
                files = withContext(Dispatchers.IO) { store.scan() }
                version++
            } catch (e: Exception) {
                toast("File search failed: ${e.message}")
            } finally {
                scanning = false
            }
        }
    }

    fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    /** Runs [work] off the main thread with a progress spinner. */
    fun task(done: String?, work: suspend () -> Unit) {
        lifecycleScope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { work() }
                done?.let(::toast)
            } catch (e: Throwable) {
                toast("Failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy = false
                refresh()
            }
        }
    }

    /** Builds [name] in the output folder; a partial file is removed if [write] fails. */
    fun save(name: String, write: (File) -> Unit): File {
        val out = store.output(name)
        try {
            write(out)
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
        store.published(out)
        return out
    }

    fun open(file: File) {
        if (file.extension.equals("docx", true)) {
            external(file)
            return
        }
        store.addRecent(file)
        version++
        try {
            PdfOps.pageCount(file)
            screen = Screen.Viewer(file)
        } catch (e: SecurityException) {
            dialog = Dialog.Input("Password", "", secret = true) { password ->
                task(null) {
                    val temp = File(cacheDir, "unlocked.pdf")
                    PdfOps.unlock(file, password, temp)
                    withContext(Dispatchers.Main) { screen = Screen.Viewer(temp) }
                }
            }
        } catch (e: Exception) {
            toast("Cannot open this PDF")
        }
    }

    private fun uri(file: File) = FileProvider.getUriForFile(this, "$packageName.files", file)

    private fun mime(file: File) = when (file.extension.lowercase()) {
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        else -> "*/*"
    }

    private fun external(file: File) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri(file), mime(file))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (e: Exception) {
            toast("No app can open Word files")
        }
    }

    fun share(list: List<File>) {
        if (list.isEmpty()) return
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(list.map(::uri)))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Share"))
    }

    fun print(file: File) {
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                old: PrintAttributes?, new: PrintAttributes?, signal: CancellationSignal?,
                callback: LayoutResultCallback, extras: Bundle?
            ) {
                val info = PrintDocumentInfo.Builder(file.name)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?, destination: ParcelFileDescriptor,
                signal: CancellationSignal?, callback: WriteResultCallback
            ) {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(destination).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
        (getSystemService(PRINT_SERVICE) as PrintManager).print(file.name, adapter, null)
    }

    fun importFiles() = importer.launch(arrayOf("application/pdf", mime(File("a.docx"))))

    fun pickImages() = images.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    fun scan() {
        val options = GmsDocumentScannerOptions.Builder()
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setGalleryImportAllowed(true)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { scanner.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { toast("Scanner unavailable: ${it.message}") }
    }
}
