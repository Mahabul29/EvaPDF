package com.eva.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Xml
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix

object PdfOps {
    private fun <T> renderer(file: File, block: (PdfRenderer) -> T): T =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use(block)
        }

    fun pageCount(file: File): Int = renderer(file) { it.pageCount }

    private fun render(r: PdfRenderer, index: Int, width: Int): Bitmap = r.openPage(index).use { page ->
        val height = (width.toLong() * page.height / page.width).toInt().coerceAtLeast(1)
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.WHITE)
            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }

    // PdfRenderer is not thread safe, so renders are serialized.
    @Synchronized
    fun page(file: File, index: Int, width: Int): Bitmap = renderer(file) { render(it, index, width) }

    fun merge(files: List<File>, out: File) {
        PDFMergerUtility().apply {
            files.forEach { addSource(it) }
            destinationFileName = out.absolutePath
            mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
        }
    }

    /** Writes [pages] (zero based index to extra rotation) of [file] into [out], in that order. */
    fun arrange(file: File, pages: List<Pair<Int, Int>>, out: File) {
        PDDocument.load(file).use { source ->
            PDDocument().use { target ->
                pages.forEach { (index, turn) ->
                    val old = source.getPage(index)
                    val new = target.importPage(old)
                    new.mediaBox = old.mediaBox
                    new.cropBox = old.cropBox
                    new.resources = old.resources
                    new.rotation = (old.rotation + turn) % 360
                }
                target.save(out)
            }
        }
    }

    /** "1-3, 5" -> [0, 1, 2, 4] */
    fun parseRange(text: String, count: Int): List<Int> = text.split(',').flatMap { part ->
        val ends = part.split('-').map { it.trim().toInt() }
        require(ends.size <= 2 && ends.all { it in 1..count } && ends.first() <= ends.last()) {
            "Pages must be between 1 and $count"
        }
        (ends.first()..ends.last()).map { it - 1 }
    }

    fun lock(file: File, password: String, out: File) {
        PDDocument.load(file).use { doc ->
            val policy = StandardProtectionPolicy(password, password, AccessPermission())
            policy.encryptionKeyLength = 128
            doc.protect(policy)
            doc.save(out)
        }
    }

    fun unlock(file: File, password: String, out: File) {
        PDDocument.load(file, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.save(out)
        }
    }

    /** Re-renders every page as JPEG. Returns false if that would not make the file smaller. */
    fun compress(file: File, out: File): Boolean {
        renderer(file) { r ->
            PDDocument().use { doc ->
                for (i in 0 until r.pageCount) {
                    val (w, h) = r.openPage(i).use { it.width to it.height }
                    val bitmap = render(r, i, (w * 1.5f).toInt())
                    val page = PDPage(PDRectangle(w.toFloat(), h.toFloat()))
                    doc.addPage(page)
                    val image = JPEGFactory.createFromImage(doc, bitmap, 0.6f)
                    PDPageContentStream(doc, page).use { it.drawImage(image, 0f, 0f, w.toFloat(), h.toFloat()) }
                    bitmap.recycle()
                }
                doc.save(out)
            }
        }
        val smaller = out.length() < file.length()
        if (!smaller) out.delete()
        return smaller
    }

    /** Stamps a transparent [overlay], covering the whole visible page, onto page [index]. */
    fun stamp(file: File, index: Int, overlay: Bitmap, out: File) {
        PDDocument.load(file).use { doc ->
            val page = doc.getPage(index)
            val box = page.cropBox
            val x = box.lowerLeftX
            val y = box.lowerLeftY
            val w = box.width
            val h = box.height
            val matrix = when ((page.rotation + 360) % 360) {
                90 -> PdfMatrix(0f, h, -w, 0f, x + w, y)
                180 -> PdfMatrix(-w, 0f, 0f, -h, x + w, y + h)
                270 -> PdfMatrix(0f, -h, w, 0f, x, y + h)
                else -> PdfMatrix(w, 0f, 0f, h, x, y)
            }
            val image = LosslessFactory.createFromImage(doc, overlay)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use {
                it.saveGraphicsState()
                it.transform(matrix)
                it.drawImage(image, 0f, 0f, 1f, 1f)
                it.restoreGraphicsState()
            }
            doc.save(out)
        }
    }

    fun imagesToPdf(images: List<File>, out: File) {
        val pdf = PdfDocument()
        try {
            images.forEachIndexed { i, file ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
                var bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: error("Cannot read ${file.name}")
                val turn = when (android.media.ExifInterface(file.path).getAttributeInt("Orientation", 1)) {
                    3 -> 180f
                    6 -> 90f
                    8 -> 270f
                    else -> 0f
                }
                if (turn != 0f) {
                    bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(turn) }, true)
                }
                val height = (595f * bitmap.height / bitmap.width).toInt()
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, height, i + 1).create())
                val matrix = Matrix().apply { setScale(595f / bitmap.width, height.toFloat() / bitmap.height) }
                page.canvas.drawBitmap(bitmap, matrix, null)
                pdf.finishPage(page)
                bitmap.recycle()
            }
            out.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }

    /** A4 pages of wrapped text. Android text layout handles Hindi, Assamese and other scripts. */
    fun textToPdf(text: String, out: File) {
        val paint = TextPaint().apply { textSize = 12f; color = Color.BLACK; isAntiAlias = true }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, 515).build()
        val pdf = PdfDocument()
        try {
            var line = 0
            var number = 1
            do {
                val top = layout.getLineTop(line)
                var end = line
                while (end < layout.lineCount && layout.getLineBottom(end) - top <= 762) end++
                if (end == line) end++
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, number++).create())
                val canvas: Canvas = page.canvas
                canvas.translate(40f, 40f)
                canvas.clipRect(0, 0, 515, layout.getLineBottom(end - 1) - top)
                canvas.translate(0f, -top.toFloat())
                layout.draw(canvas)
                pdf.finishPage(page)
                line = end
            } while (line < layout.lineCount)
            out.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }

    fun docxText(file: File): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry("word/document.xml") ?: error("Not a .docx file")
        zip.getInputStream(entry).use { input ->
            val parser = Xml.newPullParser().apply { setInput(input, "UTF-8") }
            val out = StringBuilder()
            var inText = false
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "w:t" -> inText = true
                        "w:tab" -> out.append('\t')
                        "w:br" -> out.append('\n')
                    }
                    XmlPullParser.TEXT -> if (inText) out.append(parser.text)
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "w:t" -> inText = false
                        "w:p" -> out.append('\n')
                    }
                }
            }
            out.toString()
        }
    }

    fun pdfToDocx(file: File, out: File) {
        val text = PDDocument.load(file).use { PDFTextStripper().getText(it) }
        require(text.isNotBlank()) { "No selectable text found (scanned PDF)" }
        val body = text.lines().joinToString("") { line ->
            val safe = line.filter { it == '\t' || it >= ' ' }
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            "<w:p><w:r><w:t xml:space=\"preserve\">$safe</w:t></w:r></w:p>"
        }
        val head = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
        val parts = mapOf(
            "[Content_Types].xml" to "$head<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>",
            "_rels/.rels" to "$head<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
            "word/document.xml" to "$head<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body</w:body></w:document>"
        )
        ZipOutputStream(out.outputStream()).use { zip ->
            parts.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }

    private fun jpeg(bitmap: Bitmap, out: File) {
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    fun toImages(file: File, target: (Int) -> File): List<File> = renderer(file) { r ->
        (0 until r.pageCount).map { i ->
            val bitmap = render(r, i, 1440)
            target(i + 1).also { jpeg(bitmap, it); bitmap.recycle() }
        }
    }

    fun toLongImage(file: File, out: File) = renderer(file) { r ->
        val ratios = (0 until r.pageCount).map { i -> r.openPage(i).use { it.height.toFloat() / it.width } }
        // Keep the whole image small enough to fit in memory.
        val width = minOf(1080f, 16000f / ratios.sum()).toInt()
        require(width >= 300) { "Too many pages for one image. Split the PDF first." }
        val long = Bitmap.createBitmap(width, ratios.sumOf { (it * width).toInt() }, Bitmap.Config.RGB_565)
        val canvas = Canvas(long)
        var y = 0f
        for (i in ratios.indices) {
            val bitmap = render(r, i, width)
            canvas.drawBitmap(bitmap, 0f, y, null)
            y += bitmap.height
            bitmap.recycle()
        }
        jpeg(long, out)
        long.recycle()
    }
}
