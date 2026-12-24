package pk.scanpro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import java.io.File

val FOLDERS = listOf("CNIC", "Bills", "Notes")

private fun gray(c: Float, t: Float) = floatArrayOf(
    .299f * c, .587f * c, .114f * c, 0f, t,
    .299f * c, .587f * c, .114f * c, 0f, t,
    .299f * c, .587f * c, .114f * c, 0f, t,
    0f, 0f, 0f, 1f, 0f
)

val FILTERS = linkedMapOf(
    "Original" to floatArrayOf(1f,0f,0f,0f,0f, 0f,1f,0f,0f,0f, 0f,0f,1f,0f,0f, 0f,0f,0f,1f,0f),
    "Magic Color" to floatArrayOf(1.45f,0f,0f,0f,-25f, 0f,1.45f,0f,0f,-25f, 0f,0f,1.45f,0f,-25f, 0f,0f,0f,1f,0f),
    "B&W Crisp" to gray(2.4f, -160f),
    "Grayscale" to gray(1f, 0f)
)

fun loadBitmap(context: Context, uri: Uri): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2600) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options)!! }
}

private fun paint(filter: String) = Paint(Paint.FILTER_BITMAP_FLAG).apply {
    colorFilter = ColorMatrixColorFilter(FILTERS.getValue(filter))
}

/** A4 = 595 x 842 pt. CNIC = 85.6 x 54 mm in points. */
private fun drawCnic(canvas: Canvas, pages: List<Bitmap>, filter: String) {
    val w = 85.6f * 72 / 25.4f
    val h = 54f * 72 / 25.4f
    val x = (595 - w) / 2
    canvas.drawColor(android.graphics.Color.WHITE)
    pages.take(2).forEachIndexed { i, b ->
        val y = if (i == 0) 150f else 480f
        canvas.drawBitmap(b, null, RectF(x, y, x + w, y + h), paint(filter))
    }
}

private fun drawFit(canvas: Canvas, b: Bitmap, filter: String) {
    canvas.drawColor(android.graphics.Color.WHITE)
    val s = minOf(595f / b.width, 842f / b.height)
    val w = b.width * s
    val h = b.height * s
    val x = (595 - w) / 2
    val y = (842 - h) / 2
    canvas.drawBitmap(b, null, RectF(x, y, x + w, y + h), paint(filter))
}

fun saveDocument(context: Context, uris: List<Uri>, name: String, folder: String, filter: String, cnic: Boolean) {
    val dir = File(context.filesDir, "docs/$folder").apply { mkdirs() }
    val base = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "Scan" }
    var file = File(dir, "$base.pdf")
    var n = 2
    while (file.exists()) file = File(dir, "$base-${n++}.pdf")
    val pdf = PdfDocument()
    try {
        val count = if (cnic) 1 else uris.size
        for (i in 0 until count) {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
            if (cnic) drawCnic(page.canvas, uris.map { loadBitmap(context, it) }, filter)
            else drawFit(page.canvas, loadBitmap(context, uris[i]), filter)
            pdf.finishPage(page)
        }
        file.outputStream().use { pdf.writeTo(it) }
    } finally {
        pdf.close()
    }
    if (cnic) {
        val jpg = Bitmap.createBitmap(2480, 3508, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(jpg).apply { scale(2480f / 595, 3508f / 842) }
        drawCnic(canvas, uris.map { loadBitmap(context, it) }, filter)
        File(dir, file.nameWithoutExtension + ".jpg").outputStream().use {
            jpg.compress(Bitmap.CompressFormat.JPEG, 95, it)
        }
        jpg.recycle()
    }
}
