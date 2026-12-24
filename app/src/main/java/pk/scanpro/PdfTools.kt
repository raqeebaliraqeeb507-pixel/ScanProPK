package pk.scanpro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.io.ByteArrayOutputStream
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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
import java.io.File

private fun newFile(source: File, tag: String): File {
    var n = 1
    var out: File
    do { out = File(source.parentFile, "${source.nameWithoutExtension}-$tag${n++}.pdf") } while (out.exists())
    return out
}

private fun merge(files: List<File>) {
    PDFMergerUtility().apply {
        files.forEach { addSource(it) }
        destinationFileName = newFile(files.first(), "merged").path
        mergeDocuments(MemoryUsageSetting.setupMainMemoryOnly())
    }
}

private fun split(file: File) {
    PDDocument.load(file).use { source ->
        require(source.numberOfPages > 1) { "صرف ایک صفحہ ہے / Only one page" }
        for (i in 0 until source.numberOfPages) {
            PDDocument().use {
                it.importPage(source.getPage(i))
                it.save(newFile(file, "p${i + 1}-"))
            }
        }
    }
}

private fun compress(file: File, dpi: Int, quality: Float, out: File = newFile(file, "small")) {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { renderer ->
            PDDocument().use { doc ->
                for (i in 0 until renderer.pageCount) {
                    renderer.openPage(i).use { source ->
                        val w = source.width.toFloat()
                        val h = source.height.toFloat()
                        val bitmap = Bitmap.createBitmap(source.width * dpi / 72, source.height * dpi / 72, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val page = PDPage(PDRectangle(w, h))
                        doc.addPage(page)
                        val image = JPEGFactory.createFromImage(doc, bitmap, quality)
                        PDPageContentStream(doc, page).use { it.drawImage(image, 0f, 0f, w, h) }
                        bitmap.recycle()
                    }
                }
                doc.save(out)
            }
        }
    }
    if (out.length() >= file.length()) {
        out.delete()
        error("فائل مزید چھوٹی نہیں ہوئی / Could not make it smaller")
    }
}

private fun lock(file: File, password: String) {
    PDDocument.load(file).use { doc ->
        val policy = StandardProtectionPolicy(password, password, AccessPermission())
        policy.encryptionKeyLength = 256
        doc.protect(policy)
        doc.save(newFile(file, "locked"))
    }
}

/** Stamps the signature at the bottom right of the last page. */
private fun sign(file: File, signature: Bitmap) {
    PDDocument.load(file).use { doc ->
        val page = doc.getPage(doc.numberOfPages - 1)
        val image = LosslessFactory.createFromImage(doc, signature)
        val s = minOf(160f / signature.width, 80f / signature.height)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use {
            it.drawImage(image, page.cropBox.upperRightX - signature.width * s - 30, page.cropBox.lowerLeftY + 30,
                signature.width * s, signature.height * s)
        }
        doc.save(newFile(file, "signed"))
    }
}

@Composable
fun PdfToolbar(selected: List<File>, enabled: Boolean, run: (() -> Unit) -> Unit) {
    var signing by remember { mutableStateOf<File?>(null) }
    var locking by remember { mutableStateOf<File?>(null) }

    @Composable
    fun Tool(label: String, action: () -> Unit) =
        TextButton(onClick = action, enabled = enabled) { Text(label) }

    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (selected.size > 1) Tool("Merge (${selected.size})") { run { merge(selected) } }
        selected.singleOrNull()?.let { file ->
            Tool("Split") { run { split(file) } }
            Tool("Compress Low") { run { compress(file, 150, .8f) } }
            Tool("Med") { run { compress(file, 110, .65f) } }
            Tool("High") { run { compress(file, 80, .5f) } }
            Tool("دستخط / Sign") { signing = file }
            Tool("لاک / Lock") { locking = file }
        }
    }
    signing?.let { file ->
        SignatureDialog({ signing = null }) { bitmap -> signing = null; run { sign(file, bitmap) } }
    }
    locking?.let { file ->
        var password by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { locking = null },
            title = { Text("پاس ورڈ / Password") },
            text = { OutlinedTextField(password, { password = it }, singleLine = true, visualTransformation = PasswordVisualTransformation()) },
            confirmButton = {
                TextButton(enabled = password.length >= 4, onClick = { locking = null; run { lock(file, password) } }) { Text("Lock") }
            }
        )
    }
}

@Composable
private fun SignatureDialog(onDismiss: () -> Unit, onDone: (Bitmap) -> Unit) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("دستخط / Signature") },
        text = {
            Canvas(Modifier.fillMaxWidth().height(180.dp).background(Color.White)
                .onSizeChanged { size = it }
                .pointerInput(Unit) {
                    detectDragGestures(onDragStart = { strokes.add(listOf(it)) }) { change, _ ->
                        change.consume()
                        strokes[strokes.lastIndex] = strokes.last() + change.position
                    }
                }) {
                strokes.forEach { s -> s.zipWithNext { a, b -> drawLine(Color.Black, a, b, 6f) } }
            }
        },
        confirmButton = {
            TextButton(enabled = strokes.isNotEmpty(), onClick = {
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 6f; strokeCap = Paint.Cap.ROUND }
                strokes.forEach { s -> s.zipWithNext { a, b -> canvas.drawLine(a.x, a.y, b.x, b.y, paint) } }
                onDone(bitmap)
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = { strokes.clear() }) { Text("Clear") } }
    )
}

private fun unique(dir: File, base: String, ext: String): File {
    var n = 1
    var f: File
    do { f = File(dir, "$base-${n++}.$ext") } while (f.exists())
    return f
}

private fun outDir(c: Context) = File(c.filesDir, "docs/Notes").apply { mkdirs() }

private fun oriented(c: Context, uri: Uri): Bitmap {
    val b = loadBitmap(c, uri)
    val degrees = c.contentResolver.openInputStream(uri)!!.use {
        when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
            3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f
        }
    }
    return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(degrees) }, true)
}

private fun imagesToPdf(c: Context, uris: List<Uri>, cnic: Boolean) {
    val temp = uris.map { uri ->
        File.createTempFile("img", ".jpg", c.cacheDir).also { f ->
            f.outputStream().use { oriented(c, uri).compress(Bitmap.CompressFormat.JPEG, 95, it) }
        }
    }
    try {
        saveDocument(c, temp.map { Uri.fromFile(it) }, if (cnic) "CNIC" else "Images",
            if (cnic) "CNIC" else "Notes", "Original", cnic)
    } finally {
        temp.forEach { it.delete() }
    }
}

private fun passport(c: Context, uri: Uri, copies: Int, background: Int) {
    val source = oriented(c, uri)
    val segmenter = Segmentation.getClient(
        SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build())
    val mask = try { Tasks.await(segmenter.process(InputImage.fromBitmap(source, 0))) } finally { segmenter.close() }
    val pixels = IntArray(source.width * source.height)
    source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
    val confidence = mask.buffer.apply { rewind() }.asFloatBuffer()
    for (i in pixels.indices) {
        val p = confidence.get()
        fun mix(shift: Int) = (((pixels[i] shr shift and 255) * p + (background shr shift and 255) * (1 - p)).toInt()) shl shift
        pixels[i] = (255 shl 24) or mix(16) or mix(8) or mix(0)
    }
    val photo = Bitmap.createBitmap(pixels, source.width, source.height, Bitmap.Config.ARGB_8888)
    val w = minOf(photo.width, photo.height * 35 / 45)
    val h = w * 45 / 35
    val crop = Bitmap.createBitmap(photo, (photo.width - w) / 2, (photo.height - h) / 4, w, h)
    val sheet = Bitmap.createBitmap(2480, 3508, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(sheet)
    canvas.drawColor(android.graphics.Color.WHITE)
    val border = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = android.graphics.Color.GRAY }
    val pw = 35f * 300 / 25.4f
    val ph = 45f * 300 / 25.4f
    for (i in 0 until copies) {
        val x = (2480 - 4 * pw - 150) / 2 + i % 4 * (pw + 50)
        val y = 150 + i / 4 * (ph + 50)
        val rect = RectF(x, y, x + pw, y + ph)
        canvas.drawBitmap(crop, null, rect, Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.drawRect(rect, border)
    }
    val jpg = unique(outDir(c), "Passport", "jpg")
    jpg.outputStream().use { sheet.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    val pdf = PdfDocument()
    val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
    page.canvas.drawBitmap(sheet, null, RectF(0f, 0f, 595f, 842f), null)
    pdf.finishPage(page)
    File(jpg.parentFile, jpg.nameWithoutExtension + ".pdf").outputStream().use { pdf.writeTo(it) }
    pdf.close()
}

private fun exactPdf(c: Context, file: File, kb: Int) {
    val out = unique(outDir(c), "${file.nameWithoutExtension}-${kb}KB", "pdf")
    if (file.length() <= kb * 1024) { file.copyTo(out); return }
    for ((dpi, q) in listOf(150 to .8f, 120 to .65f, 100 to .5f, 80 to .4f, 60 to .3f, 45 to .2f)) {
        runCatching { compress(file, dpi, q, out) }
        if (out.exists() && out.length() <= kb * 1024) return
        out.delete()
    }
    error("${kb}KB ممکن نہیں / Cannot reach ${kb}KB")
}

private fun exactKb(c: Context, uri: Uri, kb: Int) {
    if (c.contentResolver.getType(uri) == "application/pdf") {
        val temp = File(c.cacheDir, "Document.pdf")
        c.contentResolver.openInputStream(uri)!!.use { input -> temp.outputStream().use { input.copyTo(it) } }
        try { exactPdf(c, temp, kb) } finally { temp.delete() }
        return
    }
    var bitmap = oriented(c, uri)
    while (bitmap.width >= 100 && bitmap.height >= 100) {
        for (quality in 90 downTo 40 step 10) {
            val bytes = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes)
            if (bytes.size() <= kb * 1024) {
                unique(outDir(c), "Image-${kb}KB", "jpg").writeBytes(bytes.toByteArray())
                return
            }
        }
        bitmap = Bitmap.createScaledBitmap(bitmap, bitmap.width * 4 / 5, bitmap.height * 4 / 5, true)
    }
    error("${kb}KB ممکن نہیں / Cannot reach ${kb}KB")
}

private fun toImages(file: File) {
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { renderer ->
            for (i in 0 until renderer.pageCount) renderer.openPage(i).use { page ->
                val b = Bitmap.createBitmap(page.width * 200 / 72, page.height * 200 / 72, Bitmap.Config.ARGB_8888)
                b.eraseColor(android.graphics.Color.WHITE)
                page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                unique(file.parentFile!!, "${file.nameWithoutExtension}-page${i + 1}", "jpg")
                    .outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                b.recycle()
            }
        }
    }
}

private fun editPage(file: File, number: Int, delete: Boolean) {
    PDDocument.load(file).use { doc ->
        require(number in 1..doc.numberOfPages) { "غلط صفحہ نمبر / Invalid page" }
        if (delete) {
            require(doc.numberOfPages > 1) { "آخری صفحہ نہیں ہٹ سکتا / Cannot delete only page" }
            doc.removePage(number - 1)
        } else doc.getPage(number - 1).let { it.rotation = (it.rotation + 90) % 360 }
        doc.save(newFile(file, "edited"))
    }
}

/** Blank text adds "1 / N"; otherwise the text becomes a watermark. Drawn by Android, so Urdu works. */
private fun stampText(file: File, text: String) {
    PDDocument.load(file).use { doc ->
        doc.pages.forEachIndexed { i, page ->
            val label = text.ifBlank { "${i + 1} / ${doc.numberOfPages}" }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 64f
                color = if (text.isBlank()) android.graphics.Color.BLACK else 0x60808080
            }
            val bitmap = Bitmap.createBitmap(paint.measureText(label).toInt() + 20, 96, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(bitmap).drawText(label, 10f, 70f, paint)
            val box = page.cropBox
            val ratio = bitmap.width / 96f
            val h = if (text.isBlank()) 16f else minOf(90f, box.width * .8f / ratio)
            val y = if (text.isBlank()) box.lowerLeftY + 12 else box.lowerLeftY + (box.height - h) / 2
            val image = LosslessFactory.createFromImage(doc, bitmap)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use {
                it.drawImage(image, box.lowerLeftX + (box.width - h * ratio) / 2, y, h * ratio, h)
            }
        }
        doc.save(newFile(file, "stamped"))
    }
}

private fun unlock(file: File, password: String) {
    PDDocument.load(file, password).use {
        it.isAllSecurityToBeRemoved = true
        it.save(newFile(file, "unlocked"))
    }
}

@Composable
fun AllToolsGrid(selected: File?, enabled: Boolean, run: (() -> Unit) -> Unit) {
    val c = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var copies by remember { mutableStateOf(8) }
    var color by remember { mutableStateOf(-1) }
    var kb by remember { mutableStateOf(100) }
    var front by remember { mutableStateOf<Uri?>(null) }

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) run { passport(c, uri, copies, color) }
    }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) run { imagesToPdf(c, uris, false) }
    }
    val any = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run { exactKb(c, uri, kb) }
    }
    val card = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val first = front
        if (uri == null) front = null
        else if (first == null) { front = uri; dialog = "back" }
        else { front = null; run { imagesToPdf(c, listOf(first, uri), true) } }
    }
    fun show(name: String) { input = ""; dialog = name }
    fun onPdf(action: (File) -> Unit) {
        if (selected?.extension == "pdf") action(selected)
        else android.widget.Toast.makeText(c, "پہلے ایک PDF پر ٹِک لگائیں / Tick one PDF", android.widget.Toast.LENGTH_SHORT).show()
    }

    TextButton(onClick = { open = !open }) { Text("تمام ٹولز / All Tools") }
    if (open) listOf<Pair<String, () -> Unit>>(
        "Passport Photo" to { show("passport") },
        "CNIC A4" to { front = null; card.launch("image/*") },
        "Exact KB" to { show("kb") },
        "Images → PDF" to { images.launch("image/*") },
        "PDF → Images" to { onPdf { f -> run { toImages(f) } } },
        "Rotate / Delete" to { onPdf { show("page") } },
        "Numbers / Mark" to { onPdf { show("stamp") } },
        "Unlock PDF" to { onPdf { show("unlock") } }
    ).chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { (label, action) ->
                OutlinedButton(onClick = action, enabled = enabled, modifier = Modifier.weight(1f)) { Text(label) }
            }
        }
    }

    if (dialog.isEmpty()) return
    @Composable
    fun Option(label: String, action: () -> Unit) = TextButton(onClick = { dialog = ""; action() }) { Text(label) }
    AlertDialog(
        onDismissRequest = { dialog = ""; front = null },
        text = {
            Column {
                when (dialog) {
                    "passport" -> for (n in listOf(8, 12)) {
                        Option("$n — سفید / White") { copies = n; color = -1; photo.launch("image/*") }
                        Option("$n — ہلکا نیلا / Light blue") { copies = n; color = 0xFFADD8E6.toInt(); photo.launch("image/*") }
                    }
                    "kb" -> for (size in listOf(50, 100, 200, 500)) Option("$size KB") {
                        kb = size; any.launch(arrayOf("image/*", "application/pdf"))
                    }
                    "back" -> Option("اب بیک چنیں / Pick back side") { card.launch("image/*") }
                    else -> OutlinedTextField(input, { input = it }, singleLine = true, label = {
                        Text(when (dialog) { "page" -> "Page number"; "stamp" -> "Watermark (empty = 1 / N)"; else -> "Password" })
                    }, visualTransformation = if (dialog == "unlock") PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
                }
            }
        },
        confirmButton = {
            val value = input
            when (dialog) {
                "page" -> Row {
                    Option("Rotate 90°") { onPdf { f -> run { editPage(f, value.toIntOrNull() ?: 0, false) } } }
                    Option("Delete") { onPdf { f -> run { editPage(f, value.toIntOrNull() ?: 0, true) } } }
                }
                "stamp" -> Option("OK") { onPdf { f -> run { stampText(f, value) } } }
                "unlock" -> Option("Unlock") { onPdf { f -> run { unlock(f, value) } } }
            }
        }
    )
}
