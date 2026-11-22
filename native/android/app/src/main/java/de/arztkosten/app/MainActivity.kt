package de.arztkosten.app

import android.app.DatePickerDialog
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

data class Invoice(val id: Long, val title: String, val cents: Int, val percent: Double, val date: String, val photo: String?, val bhReceived: Int, val pkvReceived: Int) {
    val bhClaim get() = (cents * percent / 100.0).roundToInt()
    val pkvClaim get() = cents - bhClaim
    val bhOpen get() = (bhClaim - bhReceived).coerceAtLeast(0)
    val pkvOpen get() = (pkvClaim - pkvReceived).coerceAtLeast(0)
}
class InvoiceDb(context: Context): SQLiteOpenHelper(context, "arztkosten-native.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE invoices(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, cents INTEGER NOT NULL, percent REAL NOT NULL, date TEXT NOT NULL, photo TEXT, bhReceived INTEGER NOT NULL DEFAULT 0, pkvReceived INTEGER NOT NULL DEFAULT 0)") }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    fun all(): List<Invoice> = readableDatabase.rawQuery("SELECT id,title,cents,percent,date,photo,bhReceived,pkvReceived FROM invoices ORDER BY date DESC,id DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(Invoice(c.getLong(0), c.getString(1), c.getInt(2), c.getDouble(3), c.getString(4), c.getString(5), c.getInt(6), c.getInt(7))) }
    }
    fun add(title: String, cents: Int, percent: Double, date: String, photo: String?) { writableDatabase.insertOrThrow("invoices", null, ContentValues().apply { put("title", title); put("cents", cents); put("percent", percent); put("date", date); put("photo", photo) }) }
    fun payment(id: Long, field: String, cents: Int) { require(field == "bhReceived" || field == "pkvReceived"); writableDatabase.update("invoices", ContentValues().apply { put(field, cents) }, "id=?", arrayOf(id.toString())) }
    fun delete(id: Long) { writableDatabase.delete("invoices", "id=?", arrayOf(id.toString())) }
}
fun money(cents: Int): String = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(cents / 100.0)
fun parseCents(value: String): Int? {
    val cleaned = value.replace("€", "").replace(" ", "").replace(".", "").replace(",", ".")
    return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 && it <= 10000000 }?.let { (it * 100).roundToInt() }
}
fun detectAmount(text: String): Int? {
    val lines = text.lines()
    val regex = Regex("\\b(?:\\d{1,3}(?:\\.\\d{3})*|\\d+),\\d{2}\\b")
    return lines.flatMapIndexed { index, line ->
        val context = lines.subList((index-1).coerceAtLeast(0), (index+2).coerceAtMost(lines.size)).joinToString(" ").lowercase()
        regex.findAll(line).mapNotNull { m -> parseCents(m.value)?.let { it to (it.toDouble() + if (listOf("gesamtbetrag", "rechnungsbetrag", "zu zahlen", "zahlbetrag", "endbetrag", "summe", "gesamt").any(context::contains)) 100000000.0 else 0.0) } }.toList()
    }.maxByOrNull { it.second }?.first
}
class MainActivity: ComponentActivity() {
    private lateinit var db: InvoiceDb
    private lateinit var root: LinearLayout
    private var selectedPhoto: String? = null
    private var amountInput: EditText? = null
    private var photoUri: Uri? = null
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) photoUri?.let { scan(it) } }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) {
        try { val file = newPhoto(); contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }; selectedPhoto = file.absolutePath; scan(Uri.fromFile(file)) }
        catch (_: Exception) { toast("Bild konnte nicht geladen werden") }
    } }
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); db = InvoiceDb(this); overview() }
    private fun text(s: String, size: Float = 16f) = TextView(this).apply { text = s; textSize = size; setPadding(0, 8, 0, 8) }
    private fun button(s: String, action: () -> Unit) = Button(this).apply { text = s; setOnClickListener { action() } }
    private fun field(hint: String, value: String = "") = EditText(this).apply { this.hint = hint; setText(value); setSingleLine() }
    private fun screen(title: String) {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 48) }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        root.addView(text(title, 28f))
    }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    private fun newPhoto(): File = File(filesDir, "photos/${UUID.randomUUID()}.jpg").apply { parentFile?.mkdirs() }
    private fun scan(uri: Uri) {
        try {
            val image = InputImage.fromFilePath(this, uri)
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image)
                .addOnSuccessListener { result -> val found = detectAmount(result.text); if (found != null) amountInput?.setText(String.format(Locale.GERMANY, "%.2f", found / 100.0)) else toast("Kein Betrag erkannt – bitte manuell eingeben") }
                .addOnFailureListener { toast("OCR fehlgeschlagen – Betrag manuell eingeben") }
        } catch (_: Exception) { toast("Bild konnte nicht erkannt werden") }
    }
    private fun overview() {
        screen("Arztkosten · PKV & Beihilfe")
        val items = db.all()
        root.addView(text("Rechnungsvolumen: ${money(items.sumOf { it.cents })}", 19f))
        root.addView(text("Bereits erstattet: ${money(items.sumOf { it.bhReceived + it.pkvReceived })}"))
        root.addView(text("Beihilfe offen: ${money(items.sumOf { it.bhOpen })}"))
        root.addView(text("PKV offen: ${money(items.sumOf { it.pkvOpen })}"))
        root.addView(button("+ Rechnung erfassen") { create() })
        items.forEach { inv ->
            root.addView(button("${inv.title} · ${money(inv.cents)}\n${inv.date} · Offen ${money(inv.bhOpen + inv.pkvOpen)}") { detail(inv) })
        }
    }
    private fun create() {
        selectedPhoto = null
        screen("Neue Rechnung")
        root.addView(button("Foto aufnehmen") {
            val file = newPhoto(); selectedPhoto = file.absolutePath
            photoUri = FileProvider.getUriForFile(this, "$packageName.files", file)
            photoUri?.let { camera.launch(it) }
        })
        root.addView(button("Foto auswählen") { gallery.launch("image/*") })
        root.addView(text("Erkannten Rechnungsbetrag bitte prüfen."))
        val title = field("Bezeichnung (optional)"); root.addView(title)
        val amount = field("Rechnungsbetrag (€)"); amountInput = amount; root.addView(amount)
        val percent = field("Beihilfeanteil (%)", "50"); root.addView(percent)
        var date = LocalDate.now()
        lateinit var dateButton: Button
        dateButton = button("Einreichdatum: $date") {
            DatePickerDialog(this, { _, year, month, day -> date = LocalDate.of(year, month + 1, day); dateButton.text = "Einreichdatum: $date" }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        root.addView(dateButton)
        root.addView(button("Rechnung speichern") {
            val cents = parseCents(amount.text.toString())
            val share = percent.text.toString().replace(',', '.').toDoubleOrNull()
            if (cents == null || cents <= 0 || share == null || !share.isFinite() || share !in 0.0..100.0) { toast("Bitte gültigen Betrag und Prozentwert eingeben"); return@button }
            db.add(title.text.toString().ifBlank { "Arztrechnung" }, cents, share, date.toString(), selectedPhoto)
            overview()
        })
        root.addView(button("Abbrechen") { overview() })
    }
    private fun detail(inv: Invoice) {
        screen(inv.title)
        root.addView(text("Rechnung: ${money(inv.cents)} · ${inv.date} · Beihilfe ${inv.percent}%"))
        inv.photo?.let { path ->
            BitmapFactory.decodeFile(path)?.let { bitmap -> root.addView(ImageView(this).apply { setImageBitmap(bitmap); adjustViewBounds = true; maxHeight = 500 }) }
        }
        fun payer(name: String, claim: Int, received: Int, column: String) {
            root.addView(text("$name · Anspruch ${money(claim)} · erhalten ${money(received)} · offen ${money((claim-received).coerceAtLeast(0))}"))
            val amount = field("Neue Zahlung (€)"); root.addView(amount)
            root.addView(button("$name-Zahlung buchen") {
                val cents = parseCents(amount.text.toString())
                if (cents == null || cents <= 0 || cents > claim - received) { toast("Zahlung muss positiv sein und darf offenen Anspruch nicht überschreiten"); return@button }
                db.payment(inv.id, column, received + cents)
                detail(db.all().first { it.id == inv.id })
            })
            if (received > 0) root.addView(button("$name-Zahlungen zurücksetzen") { db.payment(inv.id, column, 0); detail(db.all().first { it.id == inv.id }) })
        }
        payer("Beihilfe", inv.bhClaim, inv.bhReceived, "bhReceived")
        payer("PKV", inv.pkvClaim, inv.pkvReceived, "pkvReceived")
        root.addView(button("Rechnung löschen") {
            android.app.AlertDialog.Builder(this).setTitle("Rechnung löschen?").setNegativeButton("Abbrechen", null).setPositiveButton("Löschen") { _, _ -> db.delete(inv.id); inv.photo?.let { File(it).delete() }; overview() }.show()
        })
        root.addView(button("Zurück") { overview() })
    }
}
