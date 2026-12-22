package de.arztkosten.app

import android.app.DatePickerDialog
import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.biometric.BiometricPrompt
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.fragment.app.FragmentActivity
import androidx.core.content.ContextCompat
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.Gravity
import android.os.Build
import android.text.InputType
import android.net.Uri
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

data class Invoice(val id: Long, val title: String, val cents: Int, val percent: Double, val date: String, val photo: String?, val bhReceived: Int, val pkvReceived: Int) {
    val bhClaim get() = (cents * percent / 100.0).roundToInt()
    val pkvClaim get() = cents - bhClaim
    val bhOpen get() = (bhClaim - bhReceived).coerceAtLeast(0)
    val pkvOpen get() = (pkvClaim - pkvReceived).coerceAtLeast(0)
}
class InvoiceDb(context: Context): SQLiteOpenHelper(context, "arztkosten-native.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE invoices(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, cents INTEGER NOT NULL, percent REAL NOT NULL, date TEXT NOT NULL, photo TEXT, bhReceived INTEGER NOT NULL DEFAULT 0, pkvReceived INTEGER NOT NULL DEFAULT 0, bhReminderSent INTEGER NOT NULL DEFAULT 0, pkvReminderSent INTEGER NOT NULL DEFAULT 0)") }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE invoices ADD COLUMN bhReminderSent INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE invoices ADD COLUMN pkvReminderSent INTEGER NOT NULL DEFAULT 0")
        }
    }
    fun reminderSent(id: Long, payer: String): Boolean {
        val column = if (payer == "beihilfe") "bhReminderSent" else "pkvReminderSent"
        readableDatabase.rawQuery("SELECT $column FROM invoices WHERE id=?", arrayOf(id.toString())).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) != 0 else true
        }
    }
    fun markReminderSent(id: Long, payer: String) {
        val column = if (payer == "beihilfe") "bhReminderSent" else "pkvReminderSent"
        writableDatabase.update("invoices", ContentValues().apply { put(column, 1) }, "id=?", arrayOf(id.toString()))
    }
    fun all(): List<Invoice> = readableDatabase.rawQuery("SELECT id,title,cents,percent,date,photo,bhReceived,pkvReceived FROM invoices ORDER BY date DESC,id DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(Invoice(c.getLong(0), c.getString(1), c.getInt(2), c.getDouble(3), c.getString(4), c.getString(5), c.getInt(6), c.getInt(7))) }
    }
    fun add(title: String, cents: Int, percent: Double, date: String, photo: String?) { writableDatabase.insertOrThrow("invoices", null, ContentValues().apply { put("title", title); put("cents", cents); put("percent", percent); put("date", date); put("photo", photo) }) }
    fun payment(id: Long, field: String, cents: Int, claim: Int) {
        require(field == "bhReceived" || field == "pkvReceived")
        require(cents in 0..claim)
        writableDatabase.update("invoices", ContentValues().apply {
            put(field, cents)
            if (cents == claim) put(if (field == "bhReceived") "bhReminderSent" else "pkvReminderSent", 0)
        }, "id=?", arrayOf(id.toString()))
    }
    fun delete(id: Long) { writableDatabase.delete("invoices", "id=?", arrayOf(id.toString())) }
}
private val germanDateFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.GERMANY)
fun germanDate(date: LocalDate): String = date.format(germanDateFormatter)
fun germanDate(isoDate: String): String = runCatching {
    germanDate(LocalDate.parse(isoDate))
}.getOrDefault(isoDate)
fun money(cents: Number): String = NumberFormat.getCurrencyInstance(Locale.GERMANY).format(cents.toDouble() / 100.0)
private val amountPattern = Regex("""^(?:[0-9]+|[0-9]*[,.][0-9]{1,2}|[0-9]{1,3}(?:\.[0-9]{3})+(?:,[0-9]{1,2})?|[0-9]{1,3}(?:,[0-9]{3})+\.[0-9]{1,2})$""")
private val fractionPattern = Regex("""[,.]([0-9]{1,2})$""")
fun parseCents(value: String): Int? {
    val clean = value.trim().removeSuffix("€").removeSuffix("EUR").trimEnd()
        .replace(Regex("""[ \u00a0\u202f](?=\d{3}(?:[ ,.\u00a0\u202f]|$))"""), ".")
    if (!amountPattern.matches(clean)) return null
    val fraction = fractionPattern.find(clean)
    val whole = clean.take(fraction?.range?.first ?: clean.length).filter { it.isDigit() }
    val euros = whole.ifEmpty { "0" }.toIntOrNull() ?: return null
    val minor = fraction?.groupValues?.get(1)?.padEnd(2, '0')?.toInt() ?: 0
    return (euros * 100L + minor).takeIf { it <= 1_000_000_000L }?.toInt()
}
fun detectAmount(text: String): Int? {
    val lines = text.lines()
    val regex = Regex("\\b(?:\\d{1,3}(?:\\.\\d{3})*|\\d+),\\d{2}\\b")
    return lines.flatMapIndexed { index, line ->
        val direct = listOf("gesamtbetrag", "rechnungsbetrag", "zu zahlen", "zahlbetrag", "endbetrag").any(line.lowercase()::contains)
        val context = lines.subList((index-1).coerceAtLeast(0), (index+2).coerceAtMost(lines.size)).joinToString(" ").lowercase()
        regex.findAll(line).mapNotNull { m -> parseCents(m.value)?.let { it to (it.toDouble() + if (direct) 3e9 else if (listOf("gesamtbetrag", "rechnungsbetrag", "zu zahlen", "zahlbetrag", "endbetrag", "summe", "gesamt").any(context::contains)) 1.1e9 else 0.0) } }.toList()
    }.maxByOrNull { it.second }?.first
}
class MainActivity: FragmentActivity() {
    private lateinit var db: InvoiceDb
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) ReminderScheduler.sync(this)
    }
    private lateinit var root: LinearLayout
    private var lockOverlay: View? = null
    private var locked = true
    private var authenticating = false
    private var foreground = false
    private var currentScreen: () -> Unit = { overview() }
    private var selectedPhoto: String? = null
    private var pendingPhoto: String? = null
    private var amountInput: EditText? = null
    private var scanLabel: TextView? = null
    private var photoPreview: ImageView? = null

    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val path = pendingPhoto
        pendingPhoto = null
        if (taken && path != null && File(path).length() > 0) {
            selectedPhoto?.let { File(it).delete() }
            selectedPhoto = path
            presentPhoto(path)
            scan(Uri.fromFile(File(path)))
        } else {
            path?.let { File(it).delete() }
            scanLabel?.text = "Aufnahme abgebrochen. Du kannst es erneut versuchen."
        }
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            var target: File? = null
            try {
                target = newPhoto()
                val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("Kein Bildzugriff")
                input.use { stream -> target.outputStream().use { output -> stream.copyTo(output) } }
                if (target.length() == 0L) throw IllegalStateException("Bild ist leer")
                selectedPhoto?.let { File(it).delete() }
                selectedPhoto = target.absolutePath
                presentPhoto(target.absolutePath)
                scan(Uri.fromFile(target))
            } catch (_: Exception) {
                target?.delete()
                scanLabel?.text = "Bild konnte nicht geöffnet werden. Bitte erneut versuchen."
                toast("Das ausgewählte Bild konnte nicht geladen werden.")
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = InvoiceDb(this)
        Brand.darkMode = getSharedPreferences("wa_ci_ui", MODE_PRIVATE).getBoolean("darkMode", false)
        applySystemBars()
        // Block screenshots and sensitive previews in recent-apps.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val requestedId = intent.getLongExtra("invoiceId", -1L)
        intent.removeExtra("invoiceId")
        val requested = if (requestedId > 0) db.all().firstOrNull { it.id == requestedId } else null
        if (requested == null) overview() else detail(requested)
        showLock()
        ReminderScheduler.createChannel(this)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ReminderScheduler.sync(this)
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        if (locked && !authenticating) {
            window.decorView.post { if (locked && foreground && !authenticating) authenticate() }
        }
    }

    override fun onStop() {
        foreground = false
        if (!authenticating) {
            locked = true
            showLock()
        }
        super.onStop()
    }

    private fun showLock() {
        val content = findViewById<FrameLayout>(android.R.id.content) ?: return
        lockOverlay?.let {
            if (it.parent === content) return
            (it.parent as? android.view.ViewGroup)?.removeView(it)
        }
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Brand.background)
            isClickable = true
            isFocusable = true
            elevation = px(20).toFloat()
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(px(26), px(24), px(26), px(24))
        }
        val icon = txt("🔒", 46f)
        icon.gravity = Gravity.CENTER
        body.addView(icon)
        body.addView(gap(20))
        val heading = txt("Arztkosten geschützt", 25f, Brand.navy, true)
        heading.gravity = Gravity.CENTER
        body.addView(heading)
        body.addView(gap(12))
        val description = txt("Bitte mit Fingerabdruck, Gesichtserkennung oder Geräte-PIN entsperren.", 15f, Brand.muted)
        description.gravity = Gravity.CENTER
        body.addView(description)
        body.addView(gap(24))
        body.addView(btn("App entsperren") { authenticate() })
        body.addView(gap(10))
        body.addView(btn("Gerätesperre einrichten", false) {
            startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        })
        overlay.addView(body, FrameLayout.LayoutParams(-1, -1))
        content.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        lockOverlay = overlay
    }

    private fun authenticate() {
        if (!locked || authenticating || !foreground) return
        val authenticators = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            toast("Bitte richte Biometrie oder eine Geräte-PIN in den Einstellungen ein.")
            showLock()
            return
        }
        authenticating = true
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authenticating = false
                    if (!foreground) return
                    locked = false
                    val content = findViewById<FrameLayout>(android.R.id.content)
                    lockOverlay?.let { content?.removeView(it) }
                    lockOverlay = null
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    authenticating = false
                    locked = true
                    showLock()
                }
                override fun onAuthenticationFailed() {
                    // The platform prompt remains open; don't expose invoices.
                }
            })
        try {
            prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
                .setTitle("WA-CI Arztkosten")
                .setSubtitle("Rechnungen sicher öffnen")
                .setAllowedAuthenticators(authenticators)
                .build())
        } catch (_: Exception) {
            authenticating = false
            locked = true
            showLock()
            toast("Geräte-Authentifizierung konnte nicht gestartet werden.")
        }
    }
    private fun applySystemBars() {
        window.statusBarColor = Brand.background
        window.navigationBarColor = Brand.background
        window.decorView.systemUiVisibility =
            if (Brand.darkMode) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }
    private fun toggleAppearance() {
        Brand.darkMode = !Brand.darkMode
        getSharedPreferences("wa_ci_ui", MODE_PRIVATE).edit().putBoolean("darkMode", Brand.darkMode).apply()
        applySystemBars()
        currentScreen()
    }
    private fun px(value: Int) = Brand.dp(this, value)
    private fun gap(value: Int) = Brand.gap(this, value)
    private fun txt(s: String, size: Float = 15f, color: Int = Brand.ink, bold: Boolean = false) = Brand.text(this, s, size, color, bold)
    private fun btn(s: String, primary: Boolean = true, action: () -> Unit) = Brand.button(this, s, primary, action)
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    private fun newPhoto(): File = File(filesDir, "photos/${UUID.randomUUID()}.jpg").apply { parentFile?.mkdirs() }

    private fun screen(title: String, subline: String, showTheme: Boolean = true) {
        // Window insets apply to a non-scrolling parent, so content cannot
        // slide underneath the status bar while the user edits a bill.
        val shell = FrameLayout(this).apply { setBackgroundColor(Brand.background) }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(Brand.background)
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(12), px(20), px(48))
        }
        scroll.addView(root)
        shell.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(shell) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        setContentView(shell)
        ViewCompat.requestApplyInsets(shell)
        val topline = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topline.addView(txt("WA—CI   /   ARZTKOSTEN", 11f, Brand.teal, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (showTheme) topline.addView(btn(if (Brand.darkMode) "☀  LIGHT" else "☾  DARK", false) { toggleAppearance() },
            LinearLayout.LayoutParams(px(110), px(44)))
        root.addView(topline)
        root.addView(gap(12))
        root.addView(txt(title, 30f, Brand.navy, true))
        root.addView(gap(4))
        root.addView(txt(subline, 14f, Brand.muted))
        root.addView(gap(22))
    }
    private fun addCard(card: LinearLayout, space: Int = 14) {
        root.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(space) })
    }
    private fun cardTitle(s: String, c: LinearLayout) {
        c.addView(txt(s, 18f, Brand.navy, true))
        c.addView(gap(10))
    }
    private fun infoRow(card: LinearLayout, label: String, value: String, accent: Int = Brand.ink) {
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val name = txt(label, 14f, Brand.muted)
        line.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(txt(value, 15f, accent, true))
        card.addView(line)
        card.addView(gap(12))
    }
    private fun input(hint: String, value: String = "", numeric: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            setSingleLine(true)
            textSize = 16f
            setTextColor(Brand.inputText)
            setHintTextColor(Brand.inputHint)
            if (numeric) {
                keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789,.")
                setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                if (Build.VERSION.SDK_INT >= 24) imeHintLocales = android.os.LocaleList.forLanguageTags("de-DE")
            } else inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(px(16), px(12), px(16), px(12))
            background = Brand.shape(Brand.inputBackground, px(13).toFloat(), Brand.inputBorder)
            minHeight = px(52)
        }
    private fun field(container: LinearLayout, label: String, hint: String, value: String = "", numeric: Boolean = false): EditText {
        container.addView(txt(label, 13f, Brand.navy, true))
        container.addView(gap(7))
        val view = input(hint, value, numeric)
        container.addView(view, LinearLayout.LayoutParams(-1, -2))
        container.addView(gap(14))
        return view
    }
    private fun thumbnail(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) })
    }
    private fun presentPhoto(path: String) {
        try {
            photoPreview?.apply {
                setImageBitmap(thumbnail(path))
                visibility = View.VISIBLE
            }
            scanLabel?.text = "Foto gespeichert · Betrag wird offline erkannt …"
        } catch (_: Exception) {
            scanLabel?.text = "Vorschau nicht verfügbar. Betrag kann manuell eingegeben werden."
        }
    }
    private fun scan(uri: Uri) {
        val field = amountInput ?: return
        val path = selectedPhoto
        try {
            val image = InputImage.fromFilePath(this, uri)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (path != selectedPhoto || field !== amountInput) return@addOnSuccessListener
                    if (field.text.isNotBlank()) {
                        scanLabel?.text = "Vorhandenen Betrag bitte mit dem Foto abgleichen."
                        return@addOnSuccessListener
                    }
                    val found = detectAmount(result.text)
                    if (found != null) {
                        field.setText(String.format(Locale.GERMANY, "%.2f", found / 100.0))
                        scanLabel?.text = "✓ Betrag lokal erkannt. Bitte vor dem Speichern prüfen."
                    } else {
                        scanLabel?.text = "Kein Betrag erkannt. Bitte manuell eingeben."
                    }
                }
                .addOnFailureListener {
                    if (path != selectedPhoto || field !== amountInput) return@addOnFailureListener
                    scanLabel?.text = "Erkennung fehlgeschlagen. Bitte Betrag manuell eingeben."
                }
                .addOnCompleteListener { recognizer.close() }
        } catch (_: Exception) {
            scanLabel?.text = "Foto konnte nicht gelesen werden. Bitte Betrag manuell eingeben."
        }
    }
    private fun startCamera() {
        try {
            val file = newPhoto()
            pendingPhoto = file.absolutePath
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            camera.launch(uri)
        } catch (_: Exception) {
            pendingPhoto?.let { File(it).delete() }
            pendingPhoto = null
            scanLabel?.text = "Kamera nicht verfügbar. Bitte Bild aus Galerie wählen."
            toast("Die Systemkamera konnte nicht geöffnet werden.")
        }
    }
    private fun startGallery() {
        try { gallery.launch("image/*") }
        catch (_: Exception) { scanLabel?.text = "Galerie nicht verfügbar"; toast("Die Bilderauswahl konnte nicht geöffnet werden.") }
    }
    private fun overview() {
        selectedPhoto?.let { File(it).delete() }
        selectedPhoto = null
        amountInput = null
        ReminderScheduler.sync(this)
        currentScreen = { overview() }
        screen("Deine Erstattungen", "Alle Rechnungen. Ein klarer Überblick.")
        val items = db.all()
        val paid = items.sumOf { it.bhReceived.toLong() + it.pkvReceived }
        val openBh = items.sumOf { it.bhOpen.toLong() }
        val openPkv = items.sumOf { it.pkvOpen.toLong() }
        val hero = Brand.card(this, Brand.hero)
        hero.addView(txt("NOCH OFFEN", 12f, 0xFF9FB4CC.toInt(), true))
        hero.addView(gap(8))
        hero.addView(txt(money(openBh + openPkv), 36f, Brand.white, true))
        hero.addView(gap(12))
        hero.addView(txt("Aus ${items.size} erfassten Rechnungen", 13f, 0xFFBED2E2.toInt()))
        hero.addView(gap(14))
        val line = View(this).apply { setBackgroundColor(0xFF364D65.toInt()) }
        hero.addView(line, LinearLayout.LayoutParams(-1, px(1)))
        hero.addView(gap(13))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(txt("✓ Erstattet", 13f, 0xFFB5EEE6.toInt(), true), LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(txt(money(paid), 17f, Brand.white, true))
        hero.addView(row)
        addCard(hero)
        val split = Brand.card(this)
        cardTitle("Erstattungen nach Träger", split)
        infoRow(split, "Beihilfe · noch offen", money(openBh), Brand.orange)
        infoRow(split, "PKV · noch offen", money(openPkv), Brand.orange)
        infoRow(split, "Rechnungsvolumen", money(items.sumOf { it.cents.toLong() }))
        addCard(split)
        root.addView(btn("＋  Neue Rechnung erfassen") { create() })
        root.addView(gap(24))
        root.addView(txt("DEINE RECHNUNGEN", 12f, Brand.muted, true))
        root.addView(gap(12))
        if (items.isEmpty()) {
            val empty = Brand.card(this)
            empty.addView(txt("Noch keine Rechnungen vorhanden", 17f, Brand.navy, true))
            empty.addView(gap(8))
            empty.addView(txt("Fotografiere deine erste Rechnung oder wähle ein Bild aus der Galerie.", 14f, Brand.muted))
            addCard(empty)
        }
        items.forEach { inv ->
            val card = Brand.card(this)
            val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            heading.addView(txt(inv.title, 16f, Brand.navy, true), LinearLayout.LayoutParams(0, -2, 1f))
            heading.addView(txt(money(inv.cents), 17f, Brand.navy, true))
            card.addView(heading)
            card.addView(gap(8))
            card.addView(txt("Eingereicht ${germanDate(inv.date)}   ·   Beihilfe ${inv.percent.toInt()} %", 12f, Brand.muted))
            card.addView(gap(12))
            val remaining = inv.bhOpen + inv.pkvOpen
            val statusColor = if (remaining == 0) Brand.teal else Brand.orange
            card.addView(txt(if (remaining == 0) "✓ Vollständig erstattet" else "Noch offen: ${money(remaining)}", 13f, statusColor, true))
            card.addView(gap(12))
            card.addView(btn("Rechnung öffnen", false) { detail(inv) })
            card.addView(gap(8))
            card.addView(btn("✕  Rechnung löschen", false) { confirmDelete(inv) })
            addCard(card)
        }
        root.addView(gap(14))
        root.addView(txt("Privat & lokal: Keine Cloud-Übertragung von Rechnungsbildern.", 12f, Brand.muted))
    }
    private fun create() {
        currentScreen = { create() }
        selectedPhoto = null
        pendingPhoto = null
        screen("Neue Rechnung", "Foto erfassen und Beträge aufteilen.", showTheme = false)
        val photoCard = Brand.card(this)
        cardTitle("01   Rechnungsfoto", photoCard)
        photoCard.addView(txt("Die Texterkennung läuft auf deinem Gerät – ohne Cloud-KI.", 13f, Brand.muted))
        photoCard.addView(gap(14))
        photoCard.addView(btn("◉  Foto aufnehmen") { startCamera() })
        photoCard.addView(gap(8))
        photoCard.addView(btn("▧  Bild aus Galerie wählen", false) { startGallery() })
        photoCard.addView(gap(12))
        val preview = ImageView(this).apply {
            adjustViewBounds = true
            maxHeight = px(210)
            visibility = View.GONE
        }
        photoPreview = preview
        photoCard.addView(preview, LinearLayout.LayoutParams(-1, -2))
        val scanStatus = txt("Du kannst den Betrag auch ohne Foto eintragen.", 12f, Brand.muted)
        scanLabel = scanStatus
        photoCard.addView(gap(12))
        photoCard.addView(scanStatus)
        addCard(photoCard)
        val details = Brand.card(this)
        cardTitle("02   Rechnungsdaten", details)
        val title = field(details, "Bezeichnung", "z. B. Zahnarztpraxis")
        val amount = field(details, "Rechnungsbetrag (€)", "z. B. 125,80", numeric = true)
        amountInput = amount
        val percent = field(details, "Beihilfeanteil (%)", "50", "50", numeric = true)
        val splitText = txt("Beihilfe 0,00 €   ·   PKV 0,00 €", 14f, Brand.teal, true)
        val previewSplit = {
            val cents = parseCents(amount.text.toString())
            val share = percent.text.toString().replace(',', '.').toDoubleOrNull()
            splitText.text = if (cents != null && share != null && share.isFinite() && share in 0.0..100.0) {
                val bh = (cents * share / 100.0).roundToInt()
                "Beihilfe ${money(bh)}   ·   PKV ${money(cents - bh)}"
            } else "Bitte Betrag und Anteil prüfen"
        }
        val watcher = object: TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { previewSplit() }
            override fun afterTextChanged(s: Editable?) {}
        }
        amount.addTextChangedListener(watcher)
        percent.addTextChangedListener(watcher)
        details.addView(splitText)
        details.addView(gap(16))
        var date = LocalDate.now()
        details.addView(txt("Einreichdatum", 13f, Brand.navy, true))
        details.addView(gap(8))
        lateinit var dateButton: TextView
        dateButton = btn("◷  ${germanDate(date)}", false) {
            DatePickerDialog(this, { _, year, month, day ->
                date = LocalDate.of(year, month + 1, day)
                dateButton.text = "◷  ${germanDate(date)}"
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        details.addView(dateButton)
        addCard(details)
        root.addView(btn("Rechnung speichern") {
            val cents = parseCents(amount.text.toString())
            val share = percent.text.toString().replace(',', '.').toDoubleOrNull()
            if (cents == null || cents <= 0 || share == null || !share.isFinite() || share !in 0.0..100.0) {
                toast("Bitte gültigen Betrag und Beihilfeanteil eingeben.")
                return@btn
            }
            try {
                db.add(title.text.toString().trim().ifEmpty { "Arztrechnung" }, cents, share, date.toString(), selectedPhoto)
                selectedPhoto = null
                overview()
            } catch (_: Exception) { toast("Rechnung konnte nicht gespeichert werden.") }
        })
        root.addView(gap(8))
        root.addView(btn("Abbrechen", false) { overview() })
    }
    private fun confirmDelete(inv: Invoice) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Rechnung löschen?")
            .setMessage("„${inv.title}“ und das zugehörige Foto werden unwiderruflich gelöscht.")
            .setNegativeButton("Abbrechen", null)
            .setPositiveButton("Löschen") { _, _ ->
                try {
                    db.delete(inv.id)
                    ReminderScheduler.cancel(this, inv.id)
                    inv.photo?.let { File(it).delete() }
                    overview()
                } catch (_: Exception) { toast("Rechnung konnte nicht gelöscht werden.") }
            }.show()
    }
    private fun detail(inv: Invoice) {
        currentScreen = { detail(db.all().firstOrNull { it.id == inv.id } ?: inv) }
        screen(inv.title, "Eingereicht am ${germanDate(inv.date)}")
        val summary = Brand.card(this, Brand.hero)
        summary.addView(txt("RECHNUNGSBETRAG", 12f, 0xFFBED2E2.toInt(), true))
        summary.addView(gap(8))
        summary.addView(txt(money(inv.cents), 32f, Brand.white, true))
        summary.addView(gap(6))
        summary.addView(txt("Beihilfeanteil: ${inv.percent} %", 13f, 0xFFBED2E2.toInt()))
        addCard(summary)
        inv.photo?.let { path ->
            try {
                thumbnail(path)?.let { bitmap ->
                    val imageCard = Brand.card(this)
                    imageCard.addView(txt("Rechnungsfoto", 15f, Brand.navy, true))
                    imageCard.addView(gap(10))
                    imageCard.addView(ImageView(this).apply {
                        setImageBitmap(bitmap)
                        adjustViewBounds = true
                        maxHeight = px(350)
                    })
                    addCard(imageCard)
                }
            } catch (_: Exception) {}
        }
        fun paymentCard(name: String, claim: Int, received: Int, column: String) {
            val card = Brand.card(this)
            cardTitle(name, card)
            infoRow(card, "Berechneter Anspruch", money(claim))
            infoRow(card, "Bereits erhalten", money(received), Brand.teal)
            infoRow(card, "Noch offen", money((claim-received).coerceAtLeast(0)), Brand.orange)
            if (received < claim) {
                card.addView(btn("✓  Gesamten Betrag von $name erhalten") {
                    try {
                        db.payment(inv.id, column, claim, claim)
                        ReminderScheduler.sync(this)
                        detail(db.all().first { it.id == inv.id })
                    } catch (_: Exception) { toast("Erstattung konnte nicht gespeichert werden.") }
                })
                card.addView(gap(8))
                val payment = field(card, "Erhaltene Teilzahlung (€)", "z. B. 50,00", numeric = true)
                card.addView(btn("Zahlung hinzufügen") {
                    val cents = parseCents(payment.text.toString())
                    if (cents == null || cents <= 0 || cents > claim - received) {
                        toast("Der Betrag muss positiv sein und darf den offenen Anspruch nicht überschreiten.")
                        return@btn
                    }
                    try {
                        db.payment(inv.id, column, received + cents, claim)
                        ReminderScheduler.sync(this)
                        detail(db.all().first { it.id == inv.id })
                    } catch (_: Exception) { toast("Zahlung konnte nicht gespeichert werden.") }
                })
            } else {
                card.addView(txt(if (claim == 0) "Kein Anspruch" else "✓ Vollständig erhalten", 14f, Brand.teal, true))
            }
            if (received > 0) {
                card.addView(gap(10))
                card.addView(btn("Erstattungsbetrag korrigieren", false) {
                    val edit = input("Bereits erhalten (€)", String.format(Locale.GERMANY, "%.2f", received / 100.0), numeric = true)
                    android.app.AlertDialog.Builder(this)
                        .setTitle("Erstattung $name korrigieren")
                        .setView(edit)
                        .setNegativeButton("Abbrechen", null)
                        .setPositiveButton("Speichern") { _, _ ->
                            val value = parseCents(edit.text.toString())
                            if (value == null || value > claim) toast("Ungültiger Betrag")
                            else try { db.payment(inv.id, column, value, claim); ReminderScheduler.sync(this); detail(db.all().first { it.id == inv.id }) }
                            catch (_: Exception) { toast("Korrektur fehlgeschlagen") }
                        }.show()
                })
            }
            addCard(card)
        }
        paymentCard("Beihilfe", inv.bhClaim, inv.bhReceived, "bhReceived")
        paymentCard("Private Krankenversicherung", inv.pkvClaim, inv.pkvReceived, "pkvReceived")
        root.addView(btn("← Zur Übersicht", false) { overview() })
        root.addView(gap(10))
        root.addView(btn("Rechnung löschen", false) { confirmDelete(inv) })
    }
}
