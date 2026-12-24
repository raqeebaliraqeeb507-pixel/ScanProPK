package pk.scanpro

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private var pages by mutableStateOf(listOf<Uri>())
    private var cnic by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var text by mutableStateOf<String?>(null)
    private var files by mutableStateOf(listOf<File>())
    private var pending: ByteArray? = null

    private val scanner = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val uris = GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pages?.map { it.imageUri }.orEmpty()
        if (cnic && uris.size == 1) toast("فرنٹ اور بیک دونوں درکار ہیں / Need front and back")
        else if (uris.isNotEmpty()) pages = uris
    }

    private val saver = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val data = pending
        if (uri != null && data != null) work {
            contentResolver.openOutputStream(uri)!!.use { it.write(data) }
        }
    }

    private fun toast(message: String?) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun work(block: suspend () -> Unit) = lifecycleScope.launch {
        busy = true
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: Exception) {
            toast(e.localizedMessage)
        } catch (e: OutOfMemoryError) {
            toast("میموری کم ہے / Out of memory: use fewer pages")
        } finally {
            busy = false
            refresh()
        }
    }

    private fun refresh() {
        files = File(filesDir, "docs").walk().filter { it.isFile }.sortedByDescending { it.lastModified() }.toList()
    }

    private fun scan(isCnic: Boolean) {
        cnic = isCnic
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(if (isCnic) 2 else 20)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(this)
            .addOnSuccessListener { scanner.launch(IntentSenderRequest.Builder(it).build()) }
            .addOnFailureListener { toast(it.localizedMessage) }
    }

    private fun qr() {
        GmsBarcodeScanning.getClient(this).startScan()
            .addOnSuccessListener { text = it.rawValue ?: "" }
            .addOnFailureListener { toast(it.localizedMessage) }
    }

    private fun ocr() = work {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val result = recognizer.use { r ->
            pages.joinToString("\n\n") {
                Tasks.await(r.process(InputImage.fromBitmap(loadBitmap(this, it), 0))).text
            }
        }
        withContext(Dispatchers.Main) { text = result.ifBlank { "No text found / ٹیکسٹ نہیں ملا" } }
    }

    private fun share(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val intent = Intent(Intent.ACTION_SEND)
            .setType(if (file.extension == "jpg") "image/jpeg" else "application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri("", uri)
        startActivity(Intent.createChooser(intent, "Share / شیئر"))
    }

    private fun export(name: String, data: ByteArray) {
        pending = data
        saver.launch(name)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        PDFBoxResourceLoader.init(applicationContext)
        refresh()
        setContent {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Scaffold(bottomBar = {
                    if (pages.isEmpty()) Button(
                        onClick = { scan(false) }, enabled = !busy,
                        modifier = Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth().height(64.dp)
                    ) { Text("کیمرہ اسکین / Camera Scan") }
                }) { inner ->
                    Column(Modifier.padding(inner).padding(horizontal = 16.dp).fillMaxSize()) {
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (pages.isEmpty()) Library() else Editor()
                    }
                }
                text?.let { TextDialog(it) }
            }
        }
    }

    @Composable
    private fun Chips(options: List<String>, selected: String, onSelect: (String) -> Unit) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { FilterChip(selected = it == selected, onClick = { onSelect(it) }, label = { Text(it) }) }
        }
    }

    @Composable
    private fun Library() {
        var query by remember { mutableStateOf("") }
        var folder by remember { mutableStateOf("All") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scan(true) }) { Text("شناختی کارڈ / CNIC") }
            OutlinedButton(onClick = { qr() }) { Text("QR / بارکوڈ") }
        }
        OutlinedTextField(query, { query = it }, label = { Text("تلاش / Search") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Chips(listOf("All") + FOLDERS, folder) { folder = it }
        val selected = remember { mutableStateListOf<File>() }
        PdfToolbar(selected.filter { it.exists() }, !busy) { job ->
            selected.clear()
            work { job() }
        }
        AllToolsGrid(selected.singleOrNull { it.exists() }, !busy) { job ->
            selected.clear()
            work { job() }
        }
        val shown = files.filter {
            (folder == "All" || it.parentFile?.name == folder) && it.name.contains(query, true)
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.path }) { file ->
                var confirm by remember { mutableStateOf(false) }
                var newName by remember { mutableStateOf<String?>(null) }
                newName?.let { value ->
                    AlertDialog(
                        onDismissRequest = { newName = null },
                        title = { Text("نام بدلیں / Rename") },
                        text = { OutlinedTextField(value, { newName = it }, singleLine = true) },
                        confirmButton = {
                            TextButton(enabled = value.isNotBlank(), onClick = {
                                val base = value.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
                                val target = File(file.parentFile, "$base.${file.extension}")
                                if (target.exists() || !file.renameTo(target)) toast("نام تبدیل نہیں ہوا / Rename failed")
                                newName = null
                                refresh()
                            }) { Text("OK") }
                        },
                        dismissButton = { TextButton(onClick = { newName = null }) { Text("Cancel") } }
                    )
                }
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${file.name}  •  ${file.parentFile?.name}")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            if (file.extension == "pdf") Checkbox(file in selected, { if (it) selected.add(file) else selected.remove(file) })
                            TextButton(onClick = { share(file) }) { Text("Share") }
                            TextButton(onClick = { export(file.name, file.readBytes()) }) { Text("Save") }
                            TextButton(onClick = { newName = file.nameWithoutExtension }) { Text("Rename") }
                            TextButton(onClick = {
                                if (confirm) { file.delete(); refresh() } else confirm = true
                            }) { Text(if (confirm) "Confirm?" else "Delete") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Editor() {
        var name by remember { mutableStateOf("Scan-${System.currentTimeMillis() / 1000}") }
        var folder by remember { mutableStateOf(if (cnic) "CNIC" else "Notes") }
        var filter by remember { mutableStateOf("Original") }
        BackHandler { pages = emptyList() }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("نام / Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Chips(FOLDERS, folder) { folder = it }
            Chips(FILTERS.keys.toList(), filter) { filter = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    val uris = pages
                    work {
                        saveDocument(applicationContext, uris, name, folder, filter, cnic)
                        withContext(Dispatchers.Main) { pages = emptyList() }
                    }
                }) { Text("محفوظ / Save") }
                OutlinedButton(enabled = !busy, onClick = { ocr() }) { Text("OCR") }
                TextButton(onClick = { pages = emptyList() }) { Text("Cancel") }
            }
            pages.forEach { uri ->
                val image = remember(uri) { loadBitmap(this@MainActivity, uri).asImageBitmap() }
                Image(image, null, Modifier.fillMaxWidth(), colorFilter = ColorFilter.colorMatrix(ColorMatrix(FILTERS.getValue(filter))))
            }
        }
    }

    @Composable
    private fun TextDialog(value: String) {
        AlertDialog(
            onDismissRequest = { text = null },
            confirmButton = { TextButton(onClick = { text = null }) { Text("بند / Close") } },
            text = {
                Column {
                    SelectionContainer(Modifier.weight(1f, false).verticalScroll(rememberScrollState())) { Text(value) }
                    Row {
                        TextButton(onClick = {
                            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("text", value))
                        }) { Text("Copy") }
                        TextButton(onClick = {
                            val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value)
                            startActivity(Intent.createChooser(i, "Share"))
                        }) { Text("Share") }
                        TextButton(onClick = { export("text.txt", value.toByteArray()) }) { Text("Save TXT") }
                    }
                }
            }
        )
    }
}
