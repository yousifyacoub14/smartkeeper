package com.smartkeeper.app

import android.app.AlertDialog
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * SmartKeeper 0.2.0 — local-first file organizer prototype.
 *
 * Scope:
 * - User-selected SAF folder only; no broad filesystem access.
 * - Read-only scan, SHA-256 exact duplicate detection, extension-based categories.
 * - Review before any move/rename.
 * - Vault operation: copy to app-private internal storage, verify size+SHA-256,
 *   then ask SAF provider to delete original. If deletion fails, keep both and
 *   report the result. Original path/URI metadata is retained for restore.
 * - Organization and rename are explicit user actions.
 * - No internet permission, no cloud processing.
 *
 * Important limitation:
 * Android's SAF providers differ. Some providers refuse delete/rename/create,
 * some expose virtual or cloud-backed files, and app-private vault is removed
 * if the app is uninstalled or its data is cleared. Do not treat this as a
 * production-grade backup. User must export/backup vault before uninstalling.
 */
class MainActivity : Activity() {
    private val pickerCode = 4001
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var body: LinearLayout
    private lateinit var rootLayout: LinearLayout
    private lateinit var db: LocalStore
    private var treeUris = mutableListOf<Uri>()
    private var files = mutableListOf<FileRow>()
    private var duplicateGroups: List<List<FileRow>> = emptyList()
    private var busy = false

    data class FileRow(
        val uri: String, val name: String, val size: Long, val modified: Long,
        val mime: String, val category: String, val hash: String,
        val rootUri: String, val parentPath: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = LocalStore(this)
        val prefs = getSharedPreferences("sk", MODE_PRIVATE)
        val savedTrees = prefs.getString("trees", null)
        treeUris = if (savedTrees != null) {
            try { val a = JSONArray(savedTrees); MutableList(a.length()) { Uri.parse(a.getString(it)) } }
            catch (_: Exception) { mutableListOf() }
        } else {
            prefs.getString("tree", null)?.let { mutableListOf(Uri.parse(it)) } ?: mutableListOf()
        }
        renderHome()
    }

    private fun renderHome() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(12))
            setBackgroundColor(0xFFF7F8FA.toInt())
        }
        val heading = TextView(this).apply {
            text = "SmartKeeper"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(0xFF19324D.toInt())
        }
        val tagline = TextView(this).apply {
            text = "يفهم قبل ما يتصرف • يحافظ قبل ما يحذف"
            textSize = 14f; gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(14))
        }
        status = TextView(this).apply {
            textSize = 13f; setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xFFE8EEF5.toInt())
        }
        rootLayout.addView(heading)
        rootLayout.addView(tagline)
        rootLayout.addView(status)
        val scroll = ScrollView(this)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body)
        rootLayout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(rootLayout)
        refreshHome()
    }

    private fun refreshHome() {
        body.removeAllViews()
        val validRoots = treeUris.mapNotNull { uri -> DocumentFile.fromTreeUri(this, uri)?.takeIf { it.canRead() } }
        status.text = if (validRoots.isNotEmpty()) "المجلدات المحددة: ${validRoots.size}. الفحص محلي ولا يرسل بيانات." else "أضف مجلداً أو أكثر ليكونوا نطاق عمل SmartKeeper."
        addButton("إضافة مجلد") { chooseFolder() }
        val automatic = getSharedPreferences("sk", MODE_PRIVATE).getBoolean("auto_mode", true)
        addButton(if (automatic) "الوضع التلقائي: مفعّل" else "الوضع التلقائي: متوقف") {
            getSharedPreferences("sk", MODE_PRIVATE).edit().putBoolean("auto_mode", !automatic).apply()
            refreshHome()
        }
        treeUris.forEachIndexed { index, uri ->
            val label = DocumentFile.fromTreeUri(this, uri)?.name ?: "مجلد غير متاح"
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            line.addView(TextView(this).apply { text = "${index + 1}. $label"; textSize = 13f }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(Button(this).apply {
                text = "إزالة"
                setOnClickListener { removeFolder(uri) }
            })
            body.addView(line, marginParams())
        }
        addButton("فحص جميع المجلدات") { scan() }.isEnabled = validRoots.isNotEmpty() && !busy
        addButton("عرض الملفات المصنفة") { showFiles() }
        addButton("مجموعات الملفات المتطابقة") { showDuplicates() }
        addButton("خزينة SmartKeeper") { showVault() }
        addButton("سجل العمليات") { showLogs() }
        addButton("التفضيلات والتعلم المحلي") { showPreferences() }
        addText("الوضع التلقائي ينقل النسخ المتطابقة تماماً إلى الخزينة فقط، ولا يحذفها نهائياً. التشابه في الاسم أو الصورة لا يكفي لاتخاذ قرار.")
        addText("الفحص لا يشمل مجلدات التطبيقات الخاصة أو كل الجهاز؛ أندرويد يحدد نطاق الوصول من خلال المجلد الذي تختاره.")
    }

    private fun persistFolders() {
        val array = JSONArray()
        treeUris.forEach { array.put(it.toString()) }
        getSharedPreferences("sk", MODE_PRIVATE).edit().putString("trees", array.toString()).remove("tree").apply()
    }

    private fun removeFolder(uri: Uri) {
        treeUris.removeAll { it == uri }
        if (!db.hasVaultForRoot(uri.toString())) {
            try { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
        }
        persistFolders()
        refreshHome()
    }

    private fun chooseFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(i, pickerCode)
    }

    @Deprecated("Compatibility with Android SAF result flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == pickerCode && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val flags = (data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            if ((flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) {
                showMessage("لم يمنح مزود الملفات صلاحية قراءة المجلد.")
                return
            }
            try { contentResolver.takePersistableUriPermission(uri, flags) }
            catch (e: Exception) {
                showMessage("تعذر حفظ صلاحية الوصول للمجلد: ${e.message ?: "رفض مزود الملفات"}")
                return
            }
            if (treeUris.none { it == uri }) treeUris.add(uri)
            persistFolders()
            refreshHome()
        }
    }

    private fun scan() {
        val roots = treeUris.distinct()
        if (roots.isEmpty()) { showMessage("أضف مجلداً واحداً على الأقل."); return }
        if (busy) return
        setBusy(true, "جاري فحص جميع المجلدات… لا يتم تعديل الملفات.")
        executor.execute {
            try {
                val scanned = mutableListOf<FileRow>()
                val seenUris = mutableSetOf<String>()
                var readableRoots = 0
                roots.forEach { uri ->
                    val root = DocumentFile.fromTreeUri(this, uri) ?: return@forEach
                    if (root.canRead()) {
                        readableRoots++
                        walk(root, scanned, uri.toString(), "", seenUris)
                    }
                }
                if (readableRoots == 0) error("لا يوجد مجلد محدد يمكن قراءته")
                val dupes = scanned.filter { it.size >= 0 && !it.hash.startsWith("UNREADABLE-") }.groupBy { it.size }
                    .filterValues { it.size > 1 }.values.flatMap { sameSize ->
                        sameSize.groupBy { it.hash }.values.filter { it.size > 1 }
                    }
                val autoRedundant = dupes.flatMap { group ->
                    val importantRows = group.filter { db.isImportant(it) }
                    val keptUris = (if (importantRows.isNotEmpty()) importantRows else listOf(group.first()))
                        .map { it.uri }.toSet()
                    group.filterNot { it.uri in keptUris }
                }
                files = scanned
                duplicateGroups = dupes
                db.replaceScan(scanned)
                db.log("SCAN", "اكتمل فحص ${scanned.size} ملفاً؛ مجموعات تكرار ${dupes.size}")
                runOnUiThread {
                    setBusy(false, "اكتمل الفحص: ${scanned.size} ملفاً، ${dupes.size} مجموعة تكرار.")
                    showFiles()
                    val autoEnabled = getSharedPreferences("sk", MODE_PRIVATE).getBoolean("auto_mode", true)
                    if (autoEnabled && dupes.isNotEmpty()) {
                        status.text = "الوضع التلقائي: نقل ${autoRedundant.size} نسخة مطابقة إلى الخزينة؛ النسخة الأصلية لا تُحذف نهائياً."
                        quarantine(autoRedundant)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { setBusy(false, "تعذر الفحص: ${e.message ?: "خطأ غير معروف"}") }
            }
        }
    }

    private fun walk(dir: DocumentFile, out: MutableList<FileRow>, rootUri: String, parentPath: String, seenUris: MutableSet<String>) {
        for (f in dir.listFiles()) {
            if (f.isDirectory) {
                val childName = f.name ?: continue
                val childPath = if (parentPath.isEmpty()) childName else "$parentPath/$childName"
                walk(f, out, rootUri, childPath, seenUris)
            } else if (f.isFile && f.canRead() && seenUris.add(f.uri.toString())) {
                val size = f.length()
                val hash = try { sha256(f.uri) } catch (_: Exception) { "UNREADABLE-${UUID.randomUUID()}" }
                out.add(FileRow(f.uri.toString(), f.name ?: "بدون_اسم", size, f.lastModified(),
                    f.type ?: "application/octet-stream", categoryFor(f.name ?: ""), hash, rootUri, parentPath))
            }
        }
    }

    private fun sha256(uri: Uri): String {
        val md = MessageDigest.getInstance("SHA-256")
        contentResolver.openInputStream(uri)?.use { input ->
            val b = ByteArray(64 * 1024)
            while (true) { val n = input.read(b); if (n < 0) break; if (n > 0) md.update(b, 0, n) }
        } ?: error("تعذر قراءة الملف")
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun categoryFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "jpg","jpeg","png","webp","gif","bmp","heic","heif" -> "صور"
            "mp4","mkv","mov","avi","3gp","webm" -> "فيديوهات"
            "mp3","wav","m4a","aac","ogg","flac","opus" -> "صوتيات"
            "pdf","doc","docx","txt","rtf","odt" -> "مستندات"
            "xls","xlsx","csv" -> "جداول"
            "ppt","pptx" -> "عروض"
            "zip","rar","7z","tar","gz" -> "ملفات مضغوطة"
            "apk","xapk","apks" -> "تطبيقات تثبيت"
            "dwg","dxf","step","stp","stl","obj" -> "ملفات هندسية"
            else -> "أخرى"
        }
    }

    private fun showFiles() {
        body.removeAllViews()
        addButton("رجوع للرئيسية") { refreshHome() }
        addText("الملفات المكتشفة: ${files.size}")
        val grouped = files.groupBy { it.category }.toSortedMap()
        for ((category, rows) in grouped) {
            addText("$category — ${rows.size} ملف")
            rows.take(150).forEach { row ->
                addFileCard(row)
            }
            if (rows.size > 150) addText("تم إظهار أول 150 ملفاً في هذه الفئة.")
        }
    }

    private fun showDuplicates() {
        body.removeAllViews()
        addButton("رجوع للرئيسية") { refreshHome() }
        addText("التطابق هنا يعني تطابق بصمة SHA-256 وحجم الملف، وليس مجرد تشابه الاسم أو الصورة.")
        if (duplicateGroups.isEmpty()) addText("لا توجد نتائج. نفّذ الفحص أولاً.")
        duplicateGroups.forEachIndexed { idx, group ->
            addText("مجموعة ${idx + 1} — ${formatSize(group.first().size)} — ${group.size} نسخ")
            val importantRows = group.filter { db.isImportant(it) }
            val keptUris = (if (importantRows.isNotEmpty()) importantRows else listOf(group.first()))
                .map { it.uri }.toSet()
            group.forEach { row ->
                addText("${if (row.uri in keptUris) "نسخة محفوظة" else "نسخة مطابقة زائدة"}: ${row.name}")
                addText("الموقع: ${row.uri}")
            }
            addButton("استبعاد النسخ الزائدة إلى الخزينة") {
                confirm("سيتم الاحتفاظ بكل نسخة علّمتها كمهمة، أو بنسخة واحدة عند عدم وجود تفضيل. تابع؟") {
                    quarantine(group.filterNot { it.uri in keptUris })
                }
            }
        }
    }

    private fun addFileCard(row: FileRow) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        card.addView(TextView(this).apply {
            text = "${row.name}\n${row.category} • ${formatSize(row.size)}"
            textSize = 14f
        })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val rename = Button(this).apply { text = "إعادة تسمية"; setOnClickListener { renameFile(row) } }
        val organize = Button(this).apply { text = "تنظيم"; setOnClickListener { organizeFile(row) } }
        actions.addView(rename, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(organize, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(actions)
        body.addView(card, marginParams())
    }

    private fun quarantine(rows: List<FileRow>) {
        if (rows.isEmpty()) return
        setBusy(true, "جاري نقل الملفات للخزينة والتحقق من النسخ…")
        executor.execute {
            var success = 0
            val errors = mutableListOf<String>()
            for (row in rows) {
                try {
                    val source = DocumentFile.fromSingleUri(this, Uri.parse(row.uri)) ?: error("مصدر غير متاح")
                    val vaultDir = File(filesDir, "vault").apply { mkdirs() }
                    val safeName = "${UUID.randomUUID()}_${sanitize(row.name)}"
                    val target = File(vaultDir, safeName)
                    contentResolver.openInputStream(Uri.parse(row.uri))?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("تعذرت قراءة المصدر")
                    val copiedHash = sha256File(target)
                    if (target.length() != row.size || copiedHash != row.hash) {
                        target.delete(); error("فشل التحقق من النسخة")
                    }
                    // Register the verified vault copy before touching the original.
                    // If the provider refuses deletion, roll back the record and copied file.
                    val vaultId = try { db.vaultAdd(row, target.absolutePath) }
                    catch (e: Exception) { target.delete(); throw e }
                    if (!source.delete()) {
                        db.vaultDelete(vaultId)
                        target.delete()
                        error("مزود الملفات رفض إزالة الأصل؛ ظل الملف الأصلي في مكانه.")
                    }
                    db.log("VAULT", "تم استبعاد ${row.name} إلى الخزينة")
                    success++
                } catch (e: Exception) { errors.add("${row.name}: ${e.message}") }
            }
            runOnUiThread {
                setBusy(false, "تم نقل $success ملفاً إلى الخزينة. ${errors.size} تعذر نقلها.")
                if (errors.isNotEmpty()) showMessage(errors.take(8).joinToString("\n"))
                scan()
            }
        }
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val b = ByteArray(64 * 1024)
            while (true) { val n = input.read(b); if (n < 0) break; if (n > 0) md.update(b, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun showVault() {
        body.removeAllViews()
        addButton("رجوع للرئيسية") { refreshHome() }
        val entries = db.vaultAll()
        addText("الخزينة: ${entries.size} ملف. لا توجد مدة انتهاء تلقائية.")
        if (entries.isEmpty()) addText("الخزينة فارغة.")
        entries.forEach { item ->
            addText("${item.name}\n${formatSize(item.size)} • سبب الإيداع: نسخة مطابقة ببصمة SHA-256\nالمسار الأصلي: ${item.originalUri}")
            addButton("استرجاع إلى المكان الأصلي") { restore(item.id) }
            addButton("اعتبار الملف مهماً واسترجاعه") { restore(item.id, markImportant = true) }
            addButton("حذف نهائي بموافقتك") {
                confirm("هذا حذف نهائي لا يمكن التراجع عنه. هل تؤكد حذف ${item.name}؟") {
                    val f = File(item.vaultPath)
                    if (f.delete()) { db.vaultDelete(item.id); releaseIfUnused(item.rootUri); db.log("PURGE", "حذف المستخدم نهائياً ${item.name}"); showVault() }
                    else showMessage("تعذر حذف الملف من الخزينة.")
                }
            }
        }
    }

    private fun releaseIfUnused(rootUri: String) {
        if (treeUris.none { it.toString() == rootUri } && !db.hasVaultForRoot(rootUri)) {
            try { contentResolver.releasePersistableUriPermission(Uri.parse(rootUri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
        }
    }

    private fun restore(id: Long, markImportant: Boolean = false) {
        val item = db.vaultGet(id) ?: return
        executor.execute {
            var message = "تعذر الاسترجاع."
            try {
                // SAF URI may no longer resolve after source deletion; recover to selected folder.
                val rootUri = Uri.parse(item.rootUri)
                var parent = DocumentFile.fromTreeUri(this, rootUri) ?: error("المجلد الأصلي غير متاح.")
                if (item.parentPath.isNotBlank()) {
                    item.parentPath.split("/").forEach { segment ->
                        parent = parent.findFile(segment) ?: error("المجلد الأصلي لم يعد موجوداً: $segment")
                    }
                }
                if (!parent.canWrite()) error("المجلد الأصلي لا يسمح بالكتابة.")
                if (parent.findFile(item.name) != null) error("يوجد ملف بنفس الاسم في المكان الأصلي؛ لم يتم استبداله.")
                val created = parent.createFile(item.mime, item.name) ?: error("تعذر إنشاء الملف المسترجع.")
                contentResolver.openOutputStream(created.uri)?.use { out ->
                    File(item.vaultPath).inputStream().use { it.copyTo(out) }
                } ?: error("تعذر الكتابة إلى الملف.")
                if (created.length() != item.size || sha256(created.uri) != item.hash) {
                    created.delete(); error("فشل التحقق من الملف المسترجع.")
                }
                if (markImportant) db.markImportant(item)
                File(item.vaultPath).delete()
                db.vaultDelete(id)
                releaseIfUnused(item.rootUri)
                db.log("RESTORE", "استرجاع ${item.name}")
                message = "تم استرجاع الملف والتحقق منه."
            } catch (e: Exception) { message = e.message ?: message }
            runOnUiThread { showMessage(message); showVault() }
        }
    }

    private fun organizeFile(row: FileRow) {
        val root = DocumentFile.fromTreeUri(this, Uri.parse(row.rootUri)) ?: return
        val folderName = row.category
        confirm("نقل ${row.name} إلى مجلد $folderName داخل المجلد المختار؟") {
            val dest = root.findFile(folderName) ?: root.createDirectory(folderName)
            if (dest == null || !dest.canWrite()) { showMessage("تعذر إنشاء مجلد التصنيف."); return@confirm }
            val src = DocumentFile.fromSingleUri(this, Uri.parse(row.uri))
            if (dest.findFile(row.name) != null) { showMessage("يوجد ملف بنفس الاسم في مجلد التصنيف؛ لم يتم الاستبدال."); return@confirm }
            executor.execute {
                var msg = "تعذر التنظيم."
                try {
                    val created = dest.createFile(row.mime, row.name) ?: error("تعذر إنشاء الملف")
                    contentResolver.openInputStream(Uri.parse(row.uri))!!.use { input ->
                        contentResolver.openOutputStream(created.uri)!!.use { output -> input.copyTo(output) }
                    }
                    if (created.length() != row.size || sha256(created.uri) != row.hash) {
                        created.delete(); error("فشل التحقق من النسخة")
                    }
                    if (src?.delete() != true) { created.delete(); error("تعذر إزالة الملف من مكانه الأصلي؛ لم يتم النقل") }
                    db.moveAdd(row, created.uri.toString(), root.uri.toString())
                    db.log("MOVE", "تنظيم ${row.name} داخل $folderName")
                    msg = "تم التنظيم والتحقق من الملف."
                } catch (e: Exception) { msg = e.message ?: msg }
                runOnUiThread { showMessage(msg); scan() }
            }
        }
    }

    private fun renameFile(row: FileRow) {
        val input = EditText(this).apply { setText(row.name) }
        AlertDialog.Builder(this).setTitle("اسم الملف الجديد").setView(input)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isBlank() || newName.contains("/") || newName.contains("\\")) {
                    showMessage("اسم غير صالح."); return@setPositiveButton
                }
                val file = DocumentFile.fromSingleUri(this, Uri.parse(row.uri))
                if (file?.renameTo(newName) == true) {
                    db.log("RENAME", "${row.name} ← $newName")
                    scan()
                } else showMessage("مزود الملفات لم يسمح بإعادة التسمية.")
            }.show()
    }

    private fun showLogs() {
        body.removeAllViews()
        addButton("رجوع للرئيسية") { refreshHome() }
        db.logs().forEach { addText("${it.first} • ${it.second}") }
    }

    private fun showPreferences() {
        body.removeAllViews()
        addButton("رجوع للرئيسية") { refreshHome() }
        addText("التعلم المحلي: تصحيحاتك تُحفظ على الجهاز ولا تُرسل لأي خادم.")
        val prefs = getSharedPreferences("learning", MODE_PRIVATE)
        val keep = EditText(this).apply { hint = "امتداد أو نوع تفضّل الاحتفاظ به دائماً (مثال: pdf)" }
        body.addView(keep, marginParams())
        addButton("حفظ تفضيل الاحتفاظ") {
            val v = keep.text.toString().trim().lowercase(Locale.ROOT).removePrefix(".")
            if (v.isNotBlank()) {
                prefs.edit().putBoolean("keep_$v", true).apply()
                db.log("PREFERENCE", "تفضيل الاحتفاظ بالامتداد $v")
                showMessage("تم حفظ التفضيل محلياً.")
            }
        }
        addText("التفضيلات الحالية:")
        prefs.all.filter { it.key.startsWith("keep_") && it.value == true }.forEach {
            addText("الاحتفاظ دائماً بملفات: ${it.key.removePrefix("keep_")}")
        }
    }

    private fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("متابعة") { _, _ -> yes() }.show()
    }

    private fun addButton(label: String, action: () -> Unit): Button {
        val b = Button(this).apply { text = label; setOnClickListener { action() } }
        body.addView(b, marginParams())
        return b
    }

    private fun addText(value: String) {
        val t = TextView(this).apply {
            text = value; textSize = 14f; setTextColor(0xFF243447.toInt())
            setPadding(dp(8), dp(9), dp(8), dp(9))
        }
        body.addView(t, marginParams())
    }

    private fun marginParams() = LinearLayout.LayoutParams(-1, -2).apply {
        bottomMargin = dp(6)
    }

    private fun setBusy(value: Boolean, message: String) {
        busy = value
        runOnUiThread { status.text = message }
    }

    private fun showMessage(message: String) {
        AlertDialog.Builder(this).setMessage(message).setPositiveButton("حسناً", null).show()
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_073_741_824 -> "%.2f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576 -> "%.2f MB".format(bytes / 1_048_576.0)
        bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun sanitize(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(100)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}

/** Lightweight persistent local store using SQLite; no third-party cloud/database. */
class LocalStore(activity: Activity) : android.database.sqlite.SQLiteOpenHelper(activity, "smartkeeper.db", null, 3) {
    private val appContext: android.content.Context = activity.applicationContext
    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
        db.execSQL("""CREATE TABLE vault (
            id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, size INTEGER, mime TEXT,
            hash TEXT, original_uri TEXT, parent_uri TEXT, root_uri TEXT, parent_path TEXT, vault_path TEXT, created INTEGER)""")
        db.execSQL("CREATE TABLE logs (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, detail TEXT, created INTEGER)")
        db.execSQL("CREATE TABLE scan (uri TEXT PRIMARY KEY, name TEXT, size INTEGER, category TEXT, hash TEXT, modified INTEGER)")
        db.execSQL("CREATE TABLE moves (id INTEGER PRIMARY KEY AUTOINCREMENT, original_uri TEXT, current_uri TEXT, name TEXT, hash TEXT)")
        db.execSQL("CREATE TABLE important_files (root_uri TEXT, parent_path TEXT, name TEXT, hash TEXT, PRIMARY KEY(root_uri,parent_path,name,hash))")
    }
    override fun onUpgrade(db: android.database.sqlite.SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE vault ADD COLUMN root_uri TEXT")
            db.execSQL("ALTER TABLE vault ADD COLUMN parent_path TEXT")
            val legacy = appContext.getSharedPreferences("sk", android.content.Context.MODE_PRIVATE).getString("tree", null)
            if (legacy != null) {
                val values = android.content.ContentValues().apply { put("root_uri", legacy); put("parent_path", "") }
                db.update("vault", values, "root_uri IS NULL", null)
            }
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE TABLE IF NOT EXISTS important_files (root_uri TEXT, parent_path TEXT, name TEXT, hash TEXT, PRIMARY KEY(root_uri,parent_path,name,hash))")
        }
    }
    fun replaceScan(rows: List<MainActivity.FileRow>) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("scan", null, null)
            rows.forEach { r ->
                val v = android.content.ContentValues().apply {
                    put("uri", r.uri); put("name", r.name); put("size", r.size)
                    put("category", r.category); put("hash", r.hash); put("modified", r.modified)
                }
                writableDatabase.insertWithOnConflict("scan", null, v, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
            }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
    }
    fun log(kind: String, detail: String) {
        val v = android.content.ContentValues().apply {
            put("kind", kind); put("detail", detail); put("created", System.currentTimeMillis())
        }
        writableDatabase.insert("logs", null, v)
    }
    fun logs(): List<Pair<String,String>> {
        val out = mutableListOf<Pair<String,String>>()
        readableDatabase.rawQuery("SELECT kind, detail, created FROM logs ORDER BY id DESC LIMIT 300", null).use { c ->
            while (c.moveToNext()) {
                val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(c.getLong(2)))
                out.add("$date • ${c.getString(0)}" to c.getString(1))
            }
        }
        return out
    }
    data class VaultItem(val id:Long,val name:String,val size:Long,val mime:String,val hash:String,val originalUri:String,val rootUri:String,val parentPath:String,val vaultPath:String)
    fun vaultAdd(r: MainActivity.FileRow, path:String): Long {
        // SAF parent derivation is provider-specific. Store the selected tree as a safe restore destination.
        val v = android.content.ContentValues().apply {
            put("name", r.name); put("size", r.size); put("mime", r.mime); put("hash", r.hash)
            put("original_uri", r.uri); put("root_uri", r.rootUri); put("parent_path", r.parentPath)
            put("vault_path", path); put("created", System.currentTimeMillis())
        }
        val id = writableDatabase.insertOrThrow("vault", null, v)
        return id
    }
    fun vaultAll(): List<VaultItem> {
        val out = mutableListOf<VaultItem>()
        readableDatabase.rawQuery("SELECT id,name,size,mime,hash,original_uri,root_uri,parent_path,vault_path FROM vault ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) out.add(VaultItem(c.getLong(0),c.getString(1),c.getLong(2),c.getString(3),c.getString(4),c.getString(5),c.getString(6) ?: "",c.getString(7) ?: "",c.getString(8)))
        }
        return out
    }
    fun vaultGet(id:Long): VaultItem? = vaultAll().firstOrNull { it.id == id }
    fun vaultDelete(id:Long) { writableDatabase.delete("vault", "id=?", arrayOf(id.toString())) }
    fun hasVaultForRoot(rootUri: String): Boolean {
        readableDatabase.rawQuery("SELECT 1 FROM vault WHERE root_uri=? LIMIT 1", arrayOf(rootUri)).use { return it.moveToFirst() }
    }
    fun markImportant(item: VaultItem) {
        val values = android.content.ContentValues().apply {
            put("root_uri", item.rootUri); put("parent_path", item.parentPath)
            put("name", item.name); put("hash", item.hash)
        }
        writableDatabase.insertWithOnConflict("important_files", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
        log("KEEP", "تم اعتبار ${item.name} ملفاً مهماً؛ سيُفضّل الاحتفاظ به في الفحوص القادمة.")
    }
    fun isImportant(row: MainActivity.FileRow): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM important_files WHERE root_uri=? AND parent_path=? AND name=? AND hash=? LIMIT 1",
            arrayOf(row.rootUri, row.parentPath, row.name, row.hash)
        ).use { return it.moveToFirst() }
    }
    fun moveAdd(r: MainActivity.FileRow, current:String, parent:String) {
        val v = android.content.ContentValues().apply { put("original_uri",r.uri);put("current_uri",current);put("name",r.name);put("hash",r.hash) }
        writableDatabase.insert("moves",null,v)
    }
}
