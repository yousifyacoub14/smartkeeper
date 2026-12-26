package com.smartkeeper.app

import android.app.AlertDialog
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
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
    private val treeLabels = mutableMapOf<String, String>()
    private var homeGeneration = 0
    private var currentScreen = "home"
    private var scanCardView: LinearLayout? = null
    private var organizeCardView: LinearLayout? = null
    private var bottomBar: LinearLayout? = null
    private var sortBar: LinearLayout? = null
    private var scanTitleView: TextView? = null
    private var scanSubView: TextView? = null
    private var stopView: TextView? = null
    private var bottomScan: TextView? = null
    private var bottomOrganize: TextView? = null
    @Volatile private var scanCancelled = false
    @Volatile private var scanCount = 0
    private var files = mutableListOf<FileRow>()
    private var duplicateGroups: List<List<FileRow>> = emptyList()
    private var excludedFiles = 0
    private var copyFallbacks = 0
    private var similarCancelled = false
    private val sortUnchecked = mutableSetOf<String>()
    private val excludedDirs = mutableListOf<String>()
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
        val savedLabels = prefs.getString("tree_labels", null)
        if (savedLabels != null) {
            try {
                val o = JSONObject(savedLabels)
                o.keys().forEach { key -> treeLabels[key] = o.optString(key) }
            } catch (_: Exception) { }
        }
        treeUris.forEach { uri -> if (treeLabels[uri.toString()] == null) treeLabels[uri.toString()] = labelFromUri(uri) }
        renderHome()
    }

    private fun renderHome() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(14), dp(12), dp(14), dp(8))
            setBackgroundColor(0xFFF1F6F3.toInt())
        }
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(dp(15), dp(13), dp(15), dp(13))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF1F8A70.toInt(), 0xFF2BB08F.toInt(), 0xFF47C4A6.toInt())).apply {
                cornerRadius = dp(22).toFloat()
            }
            elevation = dp(3).toFloat()
        }
        val heroTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }
        heroTop.addView(icon(R.drawable.ic_shield, 0xFFFFFFFF.toInt(), 26).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
            background = rounded(0x33FFFFFF, 13)
            val pad = dp(9)
            setPadding(pad, pad, pad, pad)
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
        }
        titles.addView(TextView(this).apply {
            text = "SmartKeeper"
            maxLines = 1
            gravity = Gravity.RIGHT
            textSize = 23f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        titles.addView(TextView(this).apply {
            text = "حافظ ملفاتك… منظّم وآمن"
            maxLines = 1
            gravity = Gravity.RIGHT
            textSize = 12.5f
            setTextColor(0xEEFFFFFF.toInt())
            setPadding(0, dp(3), 0, 0)
        })
        heroTop.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        hero.addView(heroTop, LinearLayout.LayoutParams(-1, -2))
        val tagline = TextView(this).apply {
            text = "يفهم قبل ما يتصرف • يحافظ قبل ما يحذف"
            gravity = Gravity.CENTER
            textSize = 11.5f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(0x2BFFFFFF)
                cornerRadius = dp(11).toFloat()
            }
        }
        hero.addView(tagline, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(11) })
        rootLayout.addView(hero, LinearLayout.LayoutParams(-1, -2))

        status = TextView(this).apply {
            textSize = 12.5f
            setTextColor(0xFF24574B.toInt())
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(0xFFE5F3ED.toInt(), 14, 0xFFCFE7DE.toInt())
        }
        rootLayout.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(9) })

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, 0, 0, dp(74))
        }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body)
        rootLayout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(4) })

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(2))
        }
        val bScan = TextView(this).apply {
            text = "فحص"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFF8A4B22.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = ripple(0xFFFFF6EC.toInt(), 14, 0xFFF6E3CB.toInt(), 0x22000000)
            setOnClickListener { guarded("فحص") { scan() } }
        }
        val bOrganize = TextView(this).apply {
            text = "صنّف"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFF17604F.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = ripple(0xFFEAF6F1.toInt(), 14, 0xFFC9E6DA.toInt(), 0x22000000)
            setOnClickListener { guarded("صنّف") { showSortScreen() } }
        }
        bottomScan = bScan
        bottomOrganize = bOrganize
        bottom.addView(bScan, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        bottom.addView(bOrganize, LinearLayout.LayoutParams(0, dp(48), 1f))
        bottomBar = bottom
        rootLayout.addView(bottom, LinearLayout.LayoutParams(-1, -2))

        val sortActionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(2))
            visibility = View.GONE
        }
        sortBar = sortActionBar
        rootLayout.addView(sortActionBar, LinearLayout.LayoutParams(-1, -2))

        setContentView(rootLayout)
        refreshHome()
    }

    // --- small view helpers for the card layout ---
    private fun ripple(fill: Int, radiusDp: Int, stroke: Int? = null, rippleColor: Int = 0x33FFFFFF): android.graphics.drawable.Drawable {
        val base = rounded(fill, radiusDp, stroke)
        val mask = GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = dp(radiusDp).toFloat() }
        return android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(rippleColor), base, mask)
    }

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun icon(res: Int, tint: Int, sizeDp: Int = 20): ImageView = ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** Back arrow + screen title. Every sub-screen starts with this. */
    private fun screenHeader(title: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(6))
        }
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(0xFFE7F5EF.toInt(), 12)
            addView(icon(R.drawable.ic_arrow_right, 0xFF1F8A70.toInt(), 14))
            addView(TextView(this@MainActivity).apply {
                text = "رجوع"
                textSize = 13f
                setTextColor(0xFF1F8A70.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(6), 0, 0, 0)
            })
            setOnClickListener { guarded("رجوع للرئيسية") { refreshHome() } }
        })
        row.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(0xFF21443B.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    /** The main bar is hidden while a screen owns its own action bar. */
    private fun showMainBar() {
        sortBar?.visibility = View.GONE
        bottomBar?.visibility = View.VISIBLE
    }

    private fun renderSortBar(total: Int, onGo: () -> Unit) {
        val bar = sortBar ?: return
        bar.removeAllViews()
        bar.visibility = View.VISIBLE
        bottomBar?.visibility = View.GONE
        val cancel = TextView(this).apply {
            text = "إلغاء"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFF8A4B22.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = ripple(0xFFFFF6EC.toInt(), 14, 0xFFF6E3CB.toInt(), 0x22000000)
            setOnClickListener { refreshHome() }
        }
        val go = TextView(this).apply {
            text = "صنّف الآن ($total ملف)"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = ripple(0xFF1F8A70.toInt(), 14, 0xFF1F8A70.toInt(), 0x33FFFFFF)
            setOnClickListener { onGo() }
        }
        bar.addView(cancel, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        bar.addView(go, LinearLayout.LayoutParams(0, dp(48), 2f))
    }

    private fun sectionTitle(text: String, trailing: String? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(11), dp(4), dp(7))
        }
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 14.5f
            setTextColor(0xFF24574B.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) {
            row.addView(TextView(this).apply {
                this.text = trailing
                textSize = 11.5f
                setTextColor(0xFF6B8C81.toInt())
                setPadding(dp(9), dp(3), dp(9), dp(3))
                background = rounded(0xFFE4EFEA.toInt(), 8)
            })
        }
        body.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(0xFFFFFFFF.toInt(), 18, 0xFFE6EFEA.toInt())
        setPadding(dp(6), dp(4), dp(6), dp(6))
        elevation = dp(1).toFloat()
    }

    private fun folderRow(parent: LinearLayout, label: String, index: Int, uri: Uri, labelView: TextView) {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        line.addView(icon(R.drawable.ic_folder, 0xFF1F8A70.toInt(), 20).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(9) }
        })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labelView.text = label
        labelView.textSize = 14f
        labelView.setTextColor(0xFF21443B.toInt())
        labelView.setTypeface(labelView.typeface, android.graphics.Typeface.BOLD)
        texts.addView(labelView)
        texts.addView(TextView(this).apply {
            text = "جاهز للفحص • صلاحية محفوظة"
            textSize = 11f
            setTextColor(0xFF7C968E.toInt())
            setPadding(0, dp(2), 0, 0)
        })
        line.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(TextView(this).apply {
            text = "إزالة"
            textSize = 12f
            setTextColor(0xFFC2683F.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = ripple(0xFFFBEFE7.toInt(), 9, null, 0x33000000)
            setOnClickListener { guarded("إزالة مجلد ${index + 1}") { removeFolder(uri) } }
        })
        parent.addView(line, marginParams())
    }

    private fun toolTile(parent: LinearLayout, iconRes: Int, label: String, tint: Int, tintBg: Int, action: () -> Unit) {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(10), dp(6), dp(10))
            background = ripple(0xFFFFFFFF.toInt(), 16, 0xFFE6EFEA.toInt(), 0x22000000)
            setOnClickListener { guarded("فتح: $label") { action() } }
        }
        tile.addView(icon(iconRes, tint, 20).apply {
            background = rounded(tintBg, 13)
            val pad = dp(9)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        })
        tile.addView(TextView(this).apply {
            this.text = label
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTextColor(0xFF21443B.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(7), 0, 0)
        })
        parent.addView(tile, LinearLayout.LayoutParams(0, dp(88), 1f).apply { marginEnd = dp(8) })
    }

    /** Big primary action card: used for both «فحص» and «تنظيم», with equal weight. */
    private fun primaryCard(iconRes: Int, title: String, subtitle: String,
                            fill: Int, stroke: Int, titleColor: Int, subColor: Int,
                            out: (TextView, TextView) -> Unit = { _, _ -> },
                            action: () -> Unit): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = ripple(fill, 18, stroke)
            setOnClickListener { guarded(title) { action() } }
        }
        card.addView(icon(iconRes, titleColor, 22).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(11) }
        })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleView = TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(titleColor)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val subView = TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setTextColor(subColor)
            setPadding(0, dp(3), 0, 0)
        }
        texts.addView(titleView)
        texts.addView(subView)
        card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        out(titleView, subView)
        return card
    }

    /** A real switch: 44x24 rounded track with a white thumb that slides between the two ends. */
    private fun buildSwitch(checked: Boolean, onToggle: (Boolean) -> Unit): LinearLayout {
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (checked) Gravity.RIGHT or Gravity.CENTER_VERTICAL else Gravity.LEFT or Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(2))
            background = rounded(if (checked) 0xFF2BB08F.toInt() else 0xFFD3DCD8.toInt(), 12)
        }
        val thumb = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        }
        track.addView(thumb, LinearLayout.LayoutParams(dp(20), dp(20)))
        var isOn = checked
        track.setOnClickListener {
            guarded("الوضع التلقائى") {
                isOn = !isOn
                track.gravity = if (isOn) Gravity.RIGHT or Gravity.CENTER_VERTICAL else Gravity.LEFT or Gravity.CENTER_VERTICAL
                track.background = rounded(if (isOn) 0xFF2BB08F.toInt() else 0xFFD3DCD8.toInt(), 12)
                onToggle(isOn)
            }
        }
        return track
    }

    private fun guarded(where: String, block: () -> Unit) {
        setStatus("▶ $where")
        try { block() } catch (t: Throwable) { reportError(where, t) }
    }

    private fun reportError(where: String, t: Throwable) {
        val head = "${t.javaClass.name}: ${t.message ?: "(بدون رسالة)"}"
        val detail = "$head\n" + t.stackTrace.take(6).joinToString("\n") { "  at $it" }
        try { if (::status.isInitialized) status.text = "خطأ فى $where: $head" } catch (_: Throwable) {}
        try {
            File(filesDir, "smartkeeper-errors.txt").appendText("\n[${Date()}] $where\n$detail\n")
        } catch (_: Throwable) {}
        try {
            AlertDialog.Builder(this).setTitle("خطأ فى $where").setMessage(detail)
                .setPositiveButton("حسناً", null).show()
        } catch (_: Throwable) {}
    }

    private fun refreshHome() {
        showMainBar()
        val gen = ++homeGeneration
        currentScreen = "home"
        body.removeAllViews()
        try {
            val automatic = getSharedPreferences("sk", MODE_PRIVATE).getBoolean("auto_mode", true)
            setStatus(if (treeUris.isEmpty())
                "أضف مجلداً أو أكثر ليكونوا نطاق عمل SmartKeeper."
            else "المجلدات المحددة: ${treeUris.size}. الفحص محلي ولا يرسل بيانات.")

            sectionTitle("مجلدات العمل", if (treeUris.isEmpty()) null else "${treeUris.size} مجلد")
            val folderCard = card()
            body.addView(folderCard, marginParams())
            val labelViews = mutableListOf<Pair<Uri, TextView>>()
            treeUris.forEachIndexed { index, uri ->
                val holder = TextView(this)
                labelViews.add(uri to holder)
                val label = treeLabels[uri.toString()] ?: labelFromUri(uri).also { treeLabels[uri.toString()] = it }
                folderRow(folderCard, label, index, uri, holder)
            }
            folderCard.addView(TextView(this).apply {
                text = "+  إضافة مجلد"
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(0xFF1F8A70.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(11), dp(10), dp(11), dp(10))
                background = rounded(0xFFF7FCFA.toInt(), 13, 0xFF9CCDBB.toInt())
                setOnClickListener { guarded("إضافة مجلد") { chooseFolder() } }
            }, marginParams())

            // two primary actions with equal weight: scan and organize
            val scanCard = primaryCard(R.drawable.ic_scan, "فحص جميع المجلدات",
                "قراءة فقط • يكتشف المتطابق ببصمة SHA-256",
                0xFFFFF6EC.toInt(), 0xFFF6E3CB.toInt(), 0xFF8A4B22.toInt(), 0xFFA9784F.toInt(),
                out = { t, sub -> scanTitleView = t; scanSubView = sub }) { scan() }
            scanCardView = scanCard
            body.addView(scanCard, marginParams())

            val stop = TextView(this).apply {
                text = "إيقاف"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(0xFF8A4B22.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = rounded(0xFFFFFFFF.toInt(), 11, 0xFFF6E3CB.toInt())
                visibility = View.GONE
                setOnClickListener { guarded("إيقاف الفحص") { scanCancelled = true } }
            }
            stopView = stop
            body.addView(stop, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })

            body.addView(primaryCard(R.drawable.ic_organize, "صنّف",
                "اختار المجلدات وصنّفها بضغطة — نقل حقيقى بيحافظ على تاريخ الملف",
                0xFFEDF3FB.toInt(), 0xFFCFE0F2.toInt(), 0xFF2F5A7E.toInt(), 0xFF6E8FA8.toInt()) { showSortScreen() },
                marginParams())
            val anyMoves = try { db.moveBatches(1).isNotEmpty() } catch (_: Throwable) { false }
            if (anyMoves) {
                body.addView(primaryCard(R.drawable.ic_restore, "رجّع الأسماء والمسارات الأصلية",
                    "يرجّع كل ملف لاسمه ومساره الأصلى من سجل النقل",
                    0xFFFDF0E8.toInt(), 0xFFF6D9C4.toInt(), 0xFF8A4B22.toInt(), 0xFFA9765A.toInt()) { showRenameRepair() },
                    marginParams())
            }
            refreshBusyState()

            // tools
            sectionTitle("الأدوات")
            val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            body.addView(row1, marginParams())
            val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            body.addView(row2, marginParams())
            toolTile(row1, R.drawable.ic_files, "الملفات المصنفة", 0xFF3B6E9C.toInt(), 0xFFE7F0F8.toInt()) { showFiles() }
            toolTile(row1, R.drawable.ic_duplicates, "الملفات المتطابقة", 0xFF6B5B9C.toInt(), 0xFFEFEBF8.toInt()) { showDuplicates() }
            toolTile(row1, R.drawable.ic_vault, "الخزينة", 0xFF1F8A70.toInt(), 0xFFE7F5EF.toInt()) { showVault() }
            toolTile(row2, R.drawable.ic_similar, "ملفات متشابه", 0xFF7A5E9C.toInt(), 0xFFF0EAF8.toInt()) { showSimilar() }
            toolTile(row2, R.drawable.ic_logs, "سجل العمليات", 0xFF9A8226.toInt(), 0xFFF8F3DE.toInt()) { showLogs() }
            toolTile(row2, R.drawable.ic_prefs, "التفضيلات", 0xFFC2683F.toInt(), 0xFFFDEDE3.toInt()) { showPreferences() }

            // auto mode
            val toggleCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = rounded(0xFFFFFFFF.toInt(), 18, 0xFFE6EFEA.toInt())
            }
            val toggleTexts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            toggleTexts.addView(TextView(this).apply {
                text = "الوضع التلقائي"
                textSize = 13.5f
                setTextColor(0xFF21443B.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            toggleTexts.addView(TextView(this).apply {
                text = "بعد كل فحص: ينظّم الملفات فى مجلدات تلقائياً، وبيفتح مراجعة المكرر لتأكيد الحذف — ويفضل نسخة واحدة دايماً"
                textSize = 11f
                setTextColor(0xFF7C968E.toInt())
                setPadding(0, dp(3), 0, 0)
            })
            toggleCard.addView(toggleTexts, LinearLayout.LayoutParams(0, -2, 1f))
            toggleCard.addView(buildSwitch(automatic) { value ->
                getSharedPreferences("sk", MODE_PRIVATE).edit().putBoolean("auto_mode", value).apply()
            }, LinearLayout.LayoutParams(dp(44), dp(24)))
            body.addView(toggleCard, marginParams())

            val batches = try { db.moveBatches(1) } catch (_: Throwable) { emptyList() }
            if (batches.isNotEmpty()) {
                val batch = batches.first()
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(batch.second))
                body.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    background = rounded(0xFFEAF6F1.toInt(), 16, 0xFFC9E6DA.toInt())
                    addView(icon(R.drawable.ic_restore, 0xFF17604F.toInt(), 20).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) }
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = "رجّع الملفات مكانها (${batch.third} ملف • $stamp)"
                        textSize = 13f
                        setTextColor(0xFF17604F.toInt())
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    setOnClickListener {
                        guarded("إرجاع آخر عملية تنظيم") {
                            confirm("هيتم إرجاع ${batch.third} ملف من آخر عملية تنظيم لمساراتها الأصلية، " +
                                    "مع التحقق من الحجم والبصمة، ومن غير استبدال أى ملف موجود. تابع؟") {
                                restoreBatch(batch.first)
                            }
                        }
                    }
                }, marginParams())
            }

            addText("الفحص لا يشمل مجلدات التطبيقات أو كل الجهاز — أنت تحدد النطاق.")

            resolveRoots(gen, scanCard, labelViews)
        } catch (t: Throwable) {
            reportError("refreshHome", t)
            try {
                body.removeAllViews()
                addButton("إضافة مجلد") { chooseFolder() }
                addButton("إعادة المحاولة") { refreshHome() }
            } catch (_: Throwable) {}
        }
    }

    /**
     * SAF queries must never run on the UI thread.
     *
     * Deliberately does NOT use DocumentFile.canRead(): on many devices it returns false for a
     * tree URI that was persisted with takePersistableUriPermission, which used to leave the scan
     * button permanently disabled. Whether a folder is really readable is decided by trying to
     * list it during the scan itself, where a failure can be reported with its reason.
     */
    private fun resolveRoots(gen: Int, scanCard: View, labelViews: List<Pair<Uri, TextView>>) {
        val snapshot = treeUris.toList()
        if (snapshot.isEmpty()) return
        executor.execute {
            val better = mutableMapOf<String, String>()
            snapshot.forEach { uri ->
                val key = uri.toString()
                val known = treeLabels[key]
                val name = try { DocumentFile.fromTreeUri(this, uri)?.name } catch (_: Throwable) { null }
                val usable = name?.trim()?.takeIf { it.isNotEmpty() && it != "مجلد محدد" }
                // the provider name only replaces a label we do not really have
                if (usable != null && (known == null || known == "مجلد محدد" || known == "التخزين الداخلى")) {
                    better[key] = usable
                }
            }
            if (better.isEmpty()) return@execute
            runOnUiThread {
                better.forEach { (key, value) -> treeLabels[key] = value }
                labelViews.forEach { (uri, view) -> treeLabels[uri.toString()]?.let { view.text = it } }
                if (gen == homeGeneration) persistFolders()
            }
        }
    }

    /**
     * Folder name straight from the tree URI: no provider query, so the row can never sit on "…"
     * waiting for a slow provider.
     */
    private fun labelFromUri(uri: Uri): String {
        val docId = try { android.provider.DocumentsContract.getTreeDocumentId(uri) } catch (_: Throwable) { null }
        var raw = docId?.substringAfterLast(':') ?: ""
        if (raw.isBlank()) raw = uri.lastPathSegment?.substringAfterLast('/') ?: ""
        if (raw.isBlank() || raw == "primary" || raw.endsWith(":")) return "التخزين الداخلى"
        return try { java.net.URLDecoder.decode(raw, "UTF-8") } catch (_: Throwable) { raw }
    }

    private fun persistFolders() {
        val array = JSONArray()
        treeUris.forEach { array.put(it.toString()) }
        val labels = JSONObject()
        treeUris.forEach { uri -> labels.put(uri.toString(), treeLabels[uri.toString()] ?: labelFromUri(uri)) }
        getSharedPreferences("sk", MODE_PRIVATE).edit()
            .putString("trees", array.toString())
            .putString("tree_labels", labels.toString())
            .remove("tree").apply()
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
        guarded("فتح منتقي المجلدات") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }
            startActivityForResult(i, pickerCode)
        }
    }

    @Deprecated("Compatibility with Android SAF result flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickerCode) return
        try {
            if (resultCode != RESULT_OK) { refreshHome(); return }
            val uri = data?.data
            if (uri == null) {
                showMessage("لم يرجع منتقي المجلدات أى مجلد.")
                refreshHome()
                return
            }
            val readFlag = Intent.FLAG_GRANT_READ_URI_PERMISSION
            val writeFlag = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val granted = data.flags and (readFlag or writeFlag)
            if ((granted and readFlag) == 0) {
                showMessage("لم يمنح مزود الملفات صلاحية قراءة المجلد.")
                refreshHome()
                return
            }
            // Some providers grant read only. Asking for write anyway throws and used to drop the folder.
            var persisted = false
            var lastError: Exception? = null
            for (candidate in listOf(granted, readFlag)) {
                try {
                    contentResolver.takePersistableUriPermission(uri, candidate)
                    persisted = true
                    break
                } catch (e: Exception) { lastError = e }
            }
            if (!persisted) {
                showMessage("تعذر حفظ صلاحية الوصول للمجلد: ${lastError?.message ?: "رفض مزود الملفات"}")
                refreshHome()
                return
            }
            if (treeUris.none { it == uri }) {
                treeUris.add(uri)
                treeLabels[uri.toString()] = labelFromUri(uri)
            }
            persistFolders()
        } catch (t: Throwable) {
            reportError("onActivityResult", t)
        } finally {
            // The screen must always be rebuilt after the picker returns.
            try { refreshHome() } catch (t: Throwable) { reportError("refreshHome", t) }
        }
    }

    private fun scan(auto: Boolean = true, review: Boolean = false) {
        val roots = treeUris.distinct()
        if (roots.isEmpty()) { showMessage("أضف مجلداً واحداً على الأقل."); return }
        if (busy) return
        scanCancelled = false
        scanCount = 0
        excludedFiles = 0
        excludedDirs.clear()
        setBusy(true, "جاري فحص جميع المجلدات… لا يتم تعديل الملفات.")
        executor.execute {
            try {
                val scanned = mutableListOf<FileRow>()
                val seenUris = mutableSetOf<String>()
                var readableRoots = 0
                val failures = mutableListOf<String>()
                roots.forEach { uri ->
                    val label = treeLabels[uri.toString()] ?: uri.lastPathSegment ?: "مجلد"
                    try {
                        val root = DocumentFile.fromTreeUri(this, uri) ?: error("تعذر الوصول إلى URI المجلد")
                        val before = scanned.size
                        walk(root, scanned, uri.toString(), "", seenUris)
                        readableRoots++
                        if (scanned.size == before) failures.add("$label: المجلد فاضي أو الصلاحية انتهت")
                    } catch (t: Throwable) {
                        failures.add("$label: ${t.javaClass.simpleName}: ${t.message ?: "خطأ غير معروف"}")
                    }
                }
                if (scanCancelled) {
                    files = scanned
                    getSharedPreferences("sk", MODE_PRIVATE).edit()
                        .putInt("excluded_count", excludedFiles)
                        .putString("excluded_dirs", excludedDirs.take(6).joinToString("، "))
                        .apply()
                    db.replaceScan(scanned)
                    runOnUiThread {
                        setBusy(false, "اتوقف الفحص. ${scanned.size} ملف اتقرا.")
                        showFiles()
                    }
                    return@execute
                }
                if (readableRoots == 0) error(
                    "تعذرت قراءة أى مجلد محدد.\n" + failures.joinToString("\n") +
                    "\n\nجرّب: اضغط «إزالة» على المجلد وأضفه تانى، وتأكد إن صلاحية التخزين لسه ممنوحة."
                )
                val dupes = scanned.filter { it.size >= 0 && !it.hash.startsWith("UNREADABLE-") }.groupBy { it.size }
                    .filterValues { it.size > 1 }.values.flatMap { sameSize ->
                        sameSize.groupBy { it.hash }.values.filter { it.size > 1 }
                    }
                files = scanned
                duplicateGroups = dupes
                getSharedPreferences("sk", MODE_PRIVATE).edit()
                    .putInt("excluded_count", excludedFiles)
                    .putString("excluded_dirs", excludedDirs.take(6).joinToString("، "))
                    .apply()
                db.replaceScan(scanned)
                db.log("SCAN", "اكتمل فحص ${scanned.size} ملفاً؛ مجموعات تكرار ${dupes.size}")
                runOnUiThread {
                    setBusy(false, "اكتمل الفحص: ${scanned.size} ملفاً، ${dupes.size} مجموعة تكرار، ${excludedFiles} ملف مستثنى.")
                    showFiles()
                    val autoEnabled = getSharedPreferences("sk", MODE_PRIVATE).getBoolean("auto_mode", true)
                    if (auto && autoEnabled && scanned.isNotEmpty()) {
                        val pending = files.filterNot { alreadyInBucket(it) }
                        val prefs = getSharedPreferences("sk", MODE_PRIVATE)
                        if (pending.isNotEmpty() && !prefs.getBoolean("organize_confirmed", false)) {
                            val total = pending.sumOf { it.size }
                            confirm("هينقل ${pending.size} ملف (${formatSize(total)}) لمجلدات التصنيف تلقائياً من غير مراجعة كل مرة. موافق؟") {
                                prefs.edit().putBoolean("organize_confirmed", true).apply()
                                runAutoPipeline()
                            }
                        } else {
                            runAutoPipeline()
                        }
                    }
                    else if (review && duplicateGroups.isNotEmpty()) showDuplicates()
                }
            } catch (e: Exception) {
                runOnUiThread { setBusy(false, "تعذر الفحص: ${e.message ?: "خطأ غير معروف"}") }
            }
        }
    }

    private fun walk(dir: DocumentFile, out: MutableList<FileRow>, rootUri: String, parentPath: String, seenUris: MutableSet<String>) {
        val children = try { dir.listFiles() } catch (t: Throwable) {
            reportError("قراءة مجلد ${parentPath.ifEmpty { "الجذر" }}", t)
            return
        }
        for (f in children) {
            if (scanCancelled) return
            if (f.isDirectory) {
                val childName = f.name ?: continue
                val childPath = if (parentPath.isEmpty()) childName else "$parentPath/$childName"
                if (isExcludedDir(childPath)) {
                    if (excludedDirs.size < 40) excludedDirs.add(childPath)
                    excludedFiles += countFilesIn(f, intArrayOf(20000))
                    continue
                }
                walk(f, out, rootUri, childPath, seenUris)
            } else if (f.isFile && (f.name ?: "").startsWith(".")) {
                excludedFiles++
            } else if (f.isFile && f.canRead() && seenUris.add(f.uri.toString())) {
                val size = f.length()
                val hash = try { sha256(f.uri) } catch (_: Exception) { "UNREADABLE-${UUID.randomUUID()}" }
                var modified = f.lastModified()
                if (modified <= 0) modified = lastModifiedOf(f.uri)
                out.add(FileRow(f.uri.toString(), f.name ?: "بدون_اسم", size, modified,
                    f.type ?: "application/octet-stream", categoryFor(f.name ?: ""), hash, rootUri, parentPath))
                // progress on the UI thread roughly every 20 files
                if (out.size % 20 == 0) {
                    val soFar = out.size
                    runOnUiThread {
                        scanCount = soFar
                        scanTitleView?.text = "جاري الفحص… $soFar ملف"
                    }
                }
            }
        }
    }

    /** App folders and hidden folders are never scanned or moved. */
    private fun isExcludedDir(path: String): Boolean {
        val segs = path.split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return false
        val lower = segs.map { it.lowercase() }
        if (lower.any { it.startsWith(".") }) return true
        if (lower.any { it == "whatsapp" || it == "telegram" }) return true
        for (i in 0 until lower.size - 1) {
            if (lower[i] == "android" && (lower[i + 1] == "data" || lower[i + 1] == "obb" || lower[i + 1] == "media")) return true
        }
        return false
    }

    /** Count files inside an excluded folder without hashing or indexing them. */
    private fun countFilesIn(dir: DocumentFile, budget: IntArray): Int {
        if (budget[0] <= 0) return 0
        val kids = try { dir.listFiles() } catch (_: Throwable) { return 0 }
        var n = 0
        for (k in kids) {
            if (budget[0] <= 0) break
            if (k.isDirectory) n += countFilesIn(k, budget)
            else if (k.isFile) { n++; budget[0]-- }
        }
        return n
    }

    /** Real display name straight from the provider; null when the document is gone. */
    private fun displayNameOf(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Throwable) { null }

    /** File date straight from the provider (DocumentFile often reports 0). */
    private fun lastModifiedOf(uri: Uri): Long = try {
        contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L } ?: 0L
    } catch (_: Throwable) { 0L }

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
        currentScreen = "files"
        screenHeader("الملفات المكتشفة")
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

    /**
     * Duplicate review. Exact duplicates (same size + same SHA-256) are deleted for real by
     * default, but only after this review and an explicit confirmation, and at least one copy of
     * every group always stays. Vaulting is still offered as an alternative.
     */
    private fun showDuplicates() {
        body.removeAllViews()
        currentScreen = "duplicates"
        screenHeader("الملفات المتطابقة")

        val plan = duplicateDeletePlan()
        val freed = plan.sumOf { it.size }
        addText("التطابق هنا = نفس الحجم ونفس بصمة SHA-256. مفيش مطابقة بالاسم أو الشكل.")

        if (duplicateGroups.isEmpty()) {
            addText("لا توجد نتائج. نفّذ الفحص أولاً.")
            addButton("رجوع للرئيسية") { refreshHome() }
            return
        }

        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(0xFFFFF6EC.toInt(), 18, 0xFFF6E3CB.toInt())
        }
        summary.addView(TextView(this).apply {
            text = "هيتم حذف ${plan.size} ملف مكرر"
            textSize = 15f
            setTextColor(0xFF8A4B22.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        summary.addView(TextView(this).apply {
            text = "المساحة اللى هتتحرر: ${formatSize(freed)} • ${duplicateGroups.size} مجموعة"
            textSize = 12f
            setTextColor(0xFFA9784F.toInt())
            setPadding(0, dp(4), 0, 0)
        })
        summary.addView(TextView(this).apply {
            text = "كل مجموعة هتفضل فيها نسخة واحدة على الأقل. الحذف نهائى ومش بيرجع."
            textSize = 11f
            setTextColor(0xFFA9784F.toInt())
            setPadding(0, dp(6), 0, 0)
        })
        body.addView(summary, marginParams())

        if (plan.isEmpty()) {
            addText("مفيش نسخ زائدة قابلة للحذف — كل النسخ المطابقة معلّمة كملفات مهمة.")
        }

        duplicateGroups.forEachIndexed { idx, group ->
            val keep = keepSetFor(group)
            val removable = group.filterNot { row -> keep.any { it.uri == row.uri } }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(13), dp(10), dp(13), dp(10))
                background = rounded(0xFFFFFFFF.toInt(), 16, 0xFFE6EFEA.toInt())
            }
            card.addView(TextView(this).apply {
                text = "مجموعة ${idx + 1} • ${formatSize(group.first().size)} • ${group.size} نسخ"
                textSize = 13f
                setTextColor(0xFF21443B.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            group.forEach { row ->
                val isKept = keep.any { it.uri == row.uri }
                val line = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(7), 0, 0) }
                line.addView(TextView(this).apply {
                    text = if (isKept) "✔ تفضل: ${row.name}" else "✕ هيتحذف: ${row.name}"
                    textSize = 12f
                    setTextColor(if (isKept) 0xFF1F8A70.toInt() else 0xFFB5544F.toInt())
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                line.addView(TextView(this).apply {
                    text = if (row.parentPath.isBlank()) "جذر المجلد" else row.parentPath
                    textSize = 10.5f
                    setTextColor(0xFF7C968E.toInt())
                })
                card.addView(line)
            }
            if (removable.isEmpty()) card.addView(TextView(this).apply {
                text = "كل نسخ المجموعة مهمة — مفيش حذف هنا."
                textSize = 11f
                setTextColor(0xFF7C968E.toInt())
                setPadding(0, dp(6), 0, 0)
            })
            body.addView(card, marginParams())
        }

        if (plan.isNotEmpty()) {
            val delete = TextView(this).apply {
                text = "احذف نهائى (${plan.size} ملف • ${formatSize(freed)})"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(0xFFB5544F.toInt(), 14)
                setOnClickListener {
                    guarded("حذف المكرر") {
                        confirm("هيتم حذف ${plan.size} ملف نهائياً وتحرير ${formatSize(freed)}. " +
                                "كل مجموعة هيفضل فيها نسخة واحدة على الأقل. الحذف مش بيرجع — تابع؟") {
                            deleteDuplicates(plan)
                        }
                    }
                }
            }
            body.addView(delete, marginParams())
            addButton("سيبها فى الخزينة بدل الحذف") {
                confirm("هيتم نقل ${plan.size} ملف مكرر إلى خزينة التطبيق بدل حذفها. تابع؟") {
                    quarantine(plan)
                }
            }
        }
        addButton("رجوع للرئيسية") { refreshHome() }
    }

    /** One keeper per group: everything marked important, otherwise the first copy. */
    private fun keepSetFor(group: List<FileRow>): List<FileRow> {
        val important = group.filter { db.isImportant(it) }
        return if (important.isNotEmpty()) important else listOf(group.first())
    }

    /** Duplicates that may be deleted: never every copy of a group. */
    private fun duplicateDeletePlan(): List<FileRow> {
        val out = mutableListOf<FileRow>()
        duplicateGroups.forEach { group ->
            if (group.size < 2) return@forEach
            val keep = keepSetFor(group)
            if (keep.size >= group.size) return@forEach
            out.addAll(group.filterNot { row -> keep.any { it.uri == row.uri } })
        }
        return out
    }

    /** Deletes one verified duplicate. Returns null on success, or what went wrong for the user. */
    private fun deleteOne(row: FileRow): String? {
        return try {
            val doc = DocumentFile.fromSingleUri(this, Uri.parse(row.uri)) ?: return "الملف غير متاح — لسه موجود"
            if (doc.delete()) {
                db.log("DELETE", "حذف مكرر: ${row.name} — ${row.uri}")
                null
            } else {
                db.log("DELETE-FAIL", "${row.name} — المزود رفض الحذف")
                "مزود الملفات رفض الحذف — الملف لسه موجود"
            }
        } catch (t: Throwable) {
            db.log("DELETE-FAIL", "${row.name} — ${t.message ?: t.javaClass.simpleName}")
            "${t.message ?: t.javaClass.simpleName} — الملف لسه موجود"
        }
    }

    /** Never overwrite: append a number until the name is free in the destination folder. */
    private fun uniqueNameIn(existing: List<String>, wanted: String): String {
        if (existing.none { it == wanted }) return wanted
        val ext = wanted.substringAfterLast('.', "")
        val stem = wanted.substringBeforeLast('.', wanted)
        for (i in 2..50) {
            val candidate = if (ext.isEmpty()) "${stem}_$i" else "${stem}_$i.$ext"
            if (existing.none { it == candidate }) return candidate
        }
        return wanted
    }

    /** Never overwrite: append a number until the name is free in the destination folder. */
    private fun uniqueName(dest: DocumentFile, wanted: String): String {
        if (dest.findFile(wanted) == null) return wanted
        val ext = wanted.substringAfterLast('.', "")
        val stem = wanted.substringBeforeLast('.', wanted)
        for (i in 2..50) {
            val candidate = if (ext.isEmpty()) "${stem}_$i" else "${stem}_$i.$ext"
            if (dest.findFile(candidate) == null) return candidate
        }
        return wanted
    }

    /** Organise bucket, decided by the file extension only — never by its name. */
    private fun organizeBucket(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "jpg","jpeg","png","webp","gif","bmp","heic","heif","tif","tiff","svg" -> "صور"
            "mp4","mkv","mov","avi","3gp","webm","m4v","flv","wmv" -> "فيديوهات"
            "mp3","wav","m4a","aac","ogg","flac","opus","amr","wma" -> "صوتيات"
            "pdf","doc","docx","txt","rtf","odt","xls","xlsx","csv","ppt","pptx" -> "مستندات"
            "zip","rar","7z","tar","gz","bz2","xz","iso" -> "أرشيف"
            "apk","xapk","apks" -> "تطبيقات"
            else -> "أخرى"
        }
    }

    /** True when the file already sits in a folder that this bucket would resolve to. */
    private fun alreadyInBucket(row: FileRow): Boolean {
        val parent = row.parentPath.substringAfterLast('/')
        if (parent.isBlank()) return false
        return categoryAliases(organizeBucket(row.name)).any { it.equals(parent, ignoreCase = true) }
    }

    /** The device's own folders for a bucket — these are what the user wants when he picks the root. */
    private fun systemFolders(bucket: String): List<String> = when (bucket) {
        "صور" -> listOf("Pictures")
        "فيديوهات" -> listOf("Movies", "Videos")
        "صوتيات" -> listOf("Music", "Audio")
        "مستندات" -> listOf("Documents", "Docs")
        "أرشيف" -> listOf("Archives", "Archive")
        "تطبيقات" -> listOf("Apps")
        else -> listOf("Others", "Other")
    }

    /** Arabic names used when the selected folder has no standard folder of its own. */
    private fun arabicFolders(bucket: String): List<String> = when (bucket) {
        "صور" -> listOf("صور")
        "فيديوهات" -> listOf("فيديو")
        "صوتيات" -> listOf("صوت")
        "مستندات" -> listOf("مستندات")
        "أرشيف" -> listOf("أرشيف")
        "تطبيقات" -> listOf("تطبيقات")
        else -> listOf("أخرى")
    }

    /** All names that count as this bucket's folder, whatever the language. */
    private fun categoryAliases(bucket: String): List<String> =
        (systemFolders(bucket) + arabicFolders(bucket)).distinct()

    /** True when the selected tree is the storage root, where the device folders live. */
    private fun isStorageRoot(treeUri: Uri): Boolean {
        val id = try { DocumentsContract.getTreeDocumentId(treeUri) } catch (_: Throwable) { return false }
        return id.substringAfter(':', "").isBlank()
    }

    /** Folder name the review screen should show for a bucket. */
    private fun destinationLabel(treeUri: Uri, bucket: String): String =
        if (isStorageRoot(treeUri)) systemFolders(bucket).first() else arabicFolders(bucket).first()

    /**
     * Returns the folder for a bucket inside the selected tree: an existing folder with any of the
     * aliases is reused, otherwise one is created. Never leaves the tree, never creates a duplicate.
     */
    private fun resolveCategoryFolder(treeUri: Uri, bucket: String, preferEnglish: Boolean = false): Pair<Uri, String> {
        val atRoot = isStorageRoot(treeUri) || preferEnglish
        // at the storage root the device folders win; inside a sub-folder the Arabic name comes first
        val preferred = if (atRoot) systemFolders(bucket) + arabicFolders(bucket) else arabicFolders(bucket) + systemFolders(bucket)
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val children = listChildren(treeUri, rootId)
        for (alias in preferred) {
            val hit = children.firstOrNull { it.third && it.second.equals(alias, ignoreCase = true) }
            if (hit != null) return DocumentsContract.buildDocumentUriUsingTree(treeUri, hit.first) to hit.second
        }
        val createName = if (atRoot) systemFolders(bucket).first() else arabicFolders(bucket).first()
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
        val created = DocumentsContract.createDocument(
            contentResolver, rootUri, DocumentsContract.Document.MIME_TYPE_DIR, createName
        ) ?: throw IllegalStateException("تعذر إنشاء مجلد «$createName»")
        return created to createName
    }

    /** Copies one file into its category folder, verifies size + SHA-256, then removes the original. */
    private fun moveOne(row: FileRow, category: String, batchId: Long, preferEnglish: Boolean = false): String? {
        return try {
            val treeUri = Uri.parse(row.rootUri)
            val (destUri, folderName) = resolveCategoryFolder(treeUri, category, preferEnglish)
            val destId = DocumentsContract.getDocumentId(destUri)
            val existingNames = listChildren(treeUri, destId).map { it.second }
            val target = row.name
            if (existingNames.any { it == target }) return "يوجد ملف بنفس الاسم في $folderName — لم يُستبدل"
            val mime = row.mime.ifBlank { "application/octet-stream" }

            // Preferred path: a real move inside the same provider keeps the file's own date,
            // copies nothing and needs no extra space. Only if the provider refuses do we copy.
            val srcUri = Uri.parse(row.uri)
            val srcDocId = try { DocumentsContract.getDocumentId(srcUri) } catch (_: Throwable) { "" }
            val srcParentId = srcDocId.substringBeforeLast('/', "")
            if (srcParentId.isNotEmpty()) {
                val moved = try {
                    DocumentsContract.moveDocument(
                        contentResolver, srcUri,
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, srcParentId), destUri
                    )
                } catch (_: Throwable) { null }
                if (moved != null) {
                    var finalName = displayNameOf(moved) ?: row.name
                    if (finalName != target) {
                        val taken = listChildren(treeUri, destId).map { it.second }.filter { it != finalName }
                        val wantedName = uniqueNameIn(taken, target)
                        val renamed = try { DocumentsContract.renameDocument(contentResolver, moved, wantedName) } catch (_: Throwable) { null }
                        if (renamed != null) finalName = wantedName
                        else db.log("RENAME-FAIL", "$finalName → $wantedName — المزود رفض الاسم الجديد")
                    }
                    val movedSize = try {
                        contentResolver.query(moved, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
                            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
                    } catch (_: Throwable) { -1L }
                    db.moveAdd(row, moved.toString(), batchId)
                    db.log("MOVE", "نقل مباشر ${row.name}: ${row.parentPath.ifBlank { "الجذر" }} → $folderName (التاريخ محفوظ)")
                    return if (movedSize >= 0 && movedSize != row.size)
                        "اتنقل في $folderName لكن الحجم مش مطابق ($movedSize بدل ${row.size})" else null
                }
            }
            copyFallbacks++

            // The provider may refuse a new name: fall back to the old one and log the failure.
            var finalName = target
            var created = createDocumentIn(destUri, mime, target)
            if (created == null && target != row.name) {
                db.log("RENAME-FAIL", "${row.name} → $target — المزود رفض الاسم الجديد، الاسم القديم اتساب")
                finalName = row.name
                created = createDocumentIn(destUri, mime, row.name)
            }
            if (created == null) return "تعذر إنشاء الملف في $folderName"
            var copied = false
            contentResolver.openInputStream(Uri.parse(row.uri))?.use { input ->
                contentResolver.openOutputStream(created)?.use { output ->
                    input.copyTo(output)
                    copied = true
                }
            }
            if (!copied) {
                try { DocumentsContract.deleteDocument(contentResolver, created) } catch (_: Throwable) { }
                return "تعذر قراءة الملف الأصلي أو الكتابة في الوجهة"
            }
            if (sha256(created) != row.hash) {
                try { DocumentsContract.deleteDocument(contentResolver, created) } catch (_: Throwable) { }
                return "فشل التحقق من النسخة (الحجم أو البصمة) — لم يُحذف الأصل"
            }
            val removed = try {
                DocumentsContract.deleteDocument(contentResolver, Uri.parse(row.uri))
            } catch (_: Throwable) {
                try { DocumentFile.fromSingleUri(this, Uri.parse(row.uri))?.delete() == true } catch (_: Throwable) { false }
            }
            db.moveAdd(row, created.toString(), batchId)
            db.log("MOVE", "تنظيم ${row.name}: ${row.parentPath.ifBlank { "الجذر" }} → $folderName")
            if (finalName != row.name) db.log("RENAME", "${row.name} → $finalName")
            if (!removed) "اتنقل واتحقق في $folderName، لكن المزود رفض حذف الأصل — الاتنين موجودين" else null
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        }
    }

    /** Real deletion of verified duplicates, one by one, with every outcome logged. */
    private fun deleteDuplicates(rows: List<FileRow>) {
        if (rows.isEmpty()) return
        setBusy(true, "جاري حذف ${rows.size} ملفاً مكرراً…")
        executor.execute {
            var deleted = 0
            var freed = 0L
            val errors = mutableListOf<String>()
            rows.forEach { row ->
                val problem = deleteOne(row)
                if (problem == null) { deleted++; freed += row.size } else errors.add("${row.name}: $problem")
            }
            runOnUiThread {
                setBusy(false, "اتحذف $deleted ملف مكرر، اتحرر ${formatSize(freed)}. ${errors.size} ملف لسه موجود.")
                if (errors.isNotEmpty()) showMessage(errors.take(8).joinToString("\n"))
                scan(false)
            }
        }
    }

    /**
     * Auto mode organises on its own: every file goes to its category folder, verified by size and
     * SHA-256, nothing overwritten, everything logged so it can be undone. Duplicate deletion is
     * NOT automatic: after the organise pass the scan is repeated and the duplicate review screen
     * opens so the user confirms the deletion himself.
     */
    private fun runAutoPipeline() {
        val items = files.filterNot { alreadyInBucket(it) }.map { OrganizeItem(it, organizeBucket(it.name)) }
        if (items.isEmpty()) {
            scan(false, review = true)
            return
        }
        setBusy(true, "الوضع التلقائي: تنظيم ${items.size} ملف…")
        executor.execute {
            val batchId = db.newBatch(items.size, "تنظيم تلقائى")
            copyFallbacks = 0
            var moved = 0
            val errors = mutableListOf<String>()
            items.forEach { item ->
                val problem = moveOne(item.row, item.targetCategory, batchId)
                if (problem == null) moved++ else errors.add("${item.row.name}: $problem")
            }
            runOnUiThread {
                val dateNote = if (copyFallbacks > 0) " ${copyFallbacks} ملف التاريخ بتاعه اتغير (المزود مش بيدعم النقل المباشر)." else ""
                setBusy(false, "الوضع التلقائي: اتنظم $moved ملف. ${errors.size} مشكلة.$dateNote")
                if (copyFallbacks > 0) db.log("MOVE", "نسخ بدل نقل مباشر لـ$copyFallbacks ملف — التاريخ اتغير")
                db.log("AUTO", "تنظيم تلقائى $moved ملف")
                if (errors.isNotEmpty()) showMessage(errors.take(8).joinToString("\n"))
                scan(false, review = true)
            }
        }
    }

    // ---- SAF document helpers: talk to the provider directly, not through DocumentFile ----

    private fun listChildren(treeUri: Uri, parentDocId: String): List<Triple<String, String, Boolean>> {
        val out = mutableListOf<Triple<String, String, Boolean>>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                out.add(Triple(
                    c.getString(0) ?: "",
                    c.getString(1) ?: "",
                    c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                ))
            }
        }
        return out
    }

    private fun resolveOrCreateFolder(treeUri: Uri, segments: List<String>): Uri {
        var docId = DocumentsContract.getTreeDocumentId(treeUri)
        for (segment in segments) {
            if (segment.isBlank()) continue
            val existing = listChildren(treeUri, docId).firstOrNull { it.second == segment && it.third }
            docId = if (existing != null) {
                existing.first
            } else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                val created = DocumentsContract.createDocument(
                    contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, segment
                ) ?: throw IllegalStateException("تعذر إنشاء المجلد «$segment»")
                DocumentsContract.getDocumentId(created)
            }
        }
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
    }

    private fun createDocumentIn(parentUri: Uri, mime: String, name: String): Uri? {
        for (m in listOf(mime.ifBlank { "application/octet-stream" }, "application/octet-stream").distinct()) {
            try {
                DocumentsContract.createDocument(contentResolver, parentUri, m, name)?.let { return it }
            } catch (_: Throwable) { }
        }
        return null
    }

    /** Puts a whole organise batch back where it came from: real move first, copy only if refused. */
    private fun restoreBatch(batchId: Long) {
        setBusy(true, "جاري إرجاع الملفات لمساراتها الأصلية…")
        executor.execute {
            var ok = 0
            var direct = 0
            var copied = 0
            val problems = mutableListOf<String>()
            val rows = db.movesForBatch(batchId)
            rows.forEach { m ->
                try {
                    if (m.rootUri.isBlank()) throw IllegalStateException("مسار الجذر الأصلى غير معروف")
                    val treeUri = Uri.parse(m.rootUri)
                    val segments = if (m.parentPath.isBlank()) emptyList() else m.parentPath.split("/").filter { it.isNotBlank() }
                    val parentUri = resolveOrCreateFolder(treeUri, segments)
                    val parentId = DocumentsContract.getDocumentId(parentUri)
                    var uri = Uri.parse(m.currentUri)
                    val curName = displayNameOf(uri) ?: throw IllegalStateException("الملف مش موجود فى مكانه الحالى")
                    val curDocId = DocumentsContract.getDocumentId(uri)
                    val curParentId = curDocId.substringBeforeLast('/', "")
                    var movedDirectly = false
                    if (curParentId != parentId) {
                        val moved = try {
                            DocumentsContract.moveDocument(
                                contentResolver, uri,
                                DocumentsContract.buildDocumentUriUsingTree(treeUri, curParentId), parentUri
                            )
                        } catch (_: Throwable) { null }
                        if (moved != null) { uri = moved; movedDirectly = true }
                    }
                    if (movedDirectly || curParentId == parentId) {
                        val finalName = displayNameOf(uri) ?: m.name
                        if (finalName != m.name) {
                            val taken = listChildren(treeUri, parentId).map { it.second }.filter { it != finalName }
                            val wanted = uniqueNameIn(taken, m.name)
                            val renamed = try { DocumentsContract.renameDocument(contentResolver, uri, wanted) } catch (_: Throwable) { null }
                                ?: throw IllegalStateException("رجع لمكانه لكن المزود رفض إعادة الاسم الأصلى")
                            uri = renamed
                        }
                        direct++
                        ok++
                        db.log("RESTORE", "إرجاع مباشر ${m.name} إلى ${m.parentPath.ifBlank { "الجذر" }} (التاريخ محفوظ)")
                        return@forEach
                    }
                    // Provider refused the real move: copy, verify, then delete the old copy.
                    if (listChildren(treeUri, parentId).any { it.second == m.name }) {
                        problems.add("${m.name}: فيه ملف بنفس الاسم فى المكان الأصلى — لم يُستبدل")
                        db.log("RESTORE-FAIL", "${m.name} — الاسم موجود فى المكان الأصلى")
                        return@forEach
                    }
                    val created = createDocumentIn(parentUri, m.mime, m.name)
                        ?: throw IllegalStateException("المزود رفض إنشاء الملف فى «${m.parentPath.ifBlank { "الجذر" }}»")
                    var written = false
                    contentResolver.openInputStream(Uri.parse(m.currentUri))?.use { input ->
                        contentResolver.openOutputStream(created)?.use { out ->
                            input.copyTo(out)
                            written = true
                        }
                    }
                    if (!written) {
                        try { DocumentsContract.deleteDocument(contentResolver, created) } catch (_: Throwable) { }
                        throw IllegalStateException("تعذر قراءة النسخة الحالية")
                    }
                    val hash = try { sha256(created) } catch (_: Throwable) { "" }
                    if (hash != m.hash) {
                        try { DocumentsContract.deleteDocument(contentResolver, created) } catch (_: Throwable) { }
                        throw IllegalStateException("فشل التحقق من البصمة — لم يتغير شىء")
                    }
                    val removed = try {
                        DocumentsContract.deleteDocument(contentResolver, Uri.parse(m.currentUri))
                    } catch (_: Throwable) {
                        try { DocumentFile.fromSingleUri(this, Uri.parse(m.currentUri))?.delete() == true } catch (_: Throwable) { false }
                    }
                    if (!removed) problems.add("${m.name}: رجع واتحقق، لكن المزود رفض حذف النسخة فى مجلد التصنيف")
                    copied++
                    ok++
                    db.log("RESTORE", "إرجاع بالنسخ ${m.name} إلى ${m.parentPath.ifBlank { "الجذر" }} — التاريخ اتغير")
                } catch (t: Throwable) {
                    val reason = t.message ?: t.javaClass.simpleName
                    problems.add("${m.name}: $reason")
                    db.log("RESTORE-FAIL", "${m.name} — $reason")
                }
            }
            runOnUiThread {
                val note = if (copied > 0) " $copied ملف اترجع بالنسخ فالتاريخ بتاعه اتغير." else ""
                setBusy(false, "اترجّع $ok من ${rows.size} ملف (نقل مباشر $direct). ${problems.size} مشكلة.$note")
                if (problems.isNotEmpty()) {
                    showMessage("رجّع $ok من ${rows.size} ملف.\n\nأول المشاكل:\n" + problems.take(10).joinToString("\n"))
                }
                scan(false)
            }
        }
    }

    private fun addFileCard(row: FileRow) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(9), dp(11), dp(9))
            background = rounded(0xFFFFFFFF.toInt(), 14, 0xFFE6EFEA.toInt())
            setOnClickListener { guarded("تفاصيل ${row.name}") { showFileDetails(row) } }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = row.name
            textSize = 13.5f
            setTextColor(0xFF21443B.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        texts.addView(TextView(this).apply {
            text = "${row.category} • ${formatSize(row.size)}"
            textSize = 11f
            setTextColor(0xFF7C968E.toInt())
            setPadding(0, dp(2), 0, 0)
        })
        card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(TextView(this).apply {
            text = "تفاصيل \u203A"
            textSize = 11.5f
            setTextColor(0xFF1F8A70.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        body.addView(card, marginParams())
    }

    /** Full detail card for one file: metadata, SHA-256, thumbnail preview and an open action. */
    private fun showFileDetails(row: FileRow) {
        currentScreen = "file"
        body.removeAllViews()
        screenHeader("تفاصيل الملف")

        val preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(0xFFE7F5EF.toInt(), 16)
            visibility = View.GONE
        }
        body.addView(preview, LinearLayout.LayoutParams(-1, dp(170)).apply { bottomMargin = dp(8) })

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(11), dp(13), dp(11))
            background = rounded(0xFFFFFFFF.toInt(), 16, 0xFFE6EFEA.toInt())
        }
        head.addView(TextView(this).apply {
            text = row.name
            textSize = 15f
            setTextColor(0xFF21443B.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        head.addView(TextView(this).apply {
            text = row.category
            textSize = 11.5f
            setTextColor(0xFF1F8A70.toInt())
            setPadding(dp(9), dp(3), dp(9), dp(3))
            background = rounded(0xFFE7F5EF.toInt(), 8)
        })
        body.addView(head, marginParams())

        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = rounded(0xFFFFFFFF.toInt(), 16, 0xFFE6EFEA.toInt())
        }
        detailRow(details, "النوع", if (row.mime.isBlank()) "غير معروف" else row.mime)
        detailRow(details, "الحجم", formatSize(row.size))
        detailRow(details, "تاريخ التعديل",
            if (row.modified > 0) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(row.modified)) else "غير متاح")
        detailRow(details, "المسار", if (row.parentPath.isBlank()) "جذر المجلد" else row.parentPath)
        detailRow(details, "البصمة SHA-256", row.hash, selectable = true)
        body.addView(details, marginParams())

        val open = TextView(this).apply {
            text = "افتح الملف"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(0xFF1F8A70.toInt(), 14)
            setOnClickListener { guarded("افتح الملف") { openFile(row) } }
        }
        body.addView(open, marginParams())

        addButton("تنظيم") { organizeFile(row) }
        addText("الفتح بيتم بتطبيق تانى على الجهاز، وبصلاحية قراءة مؤقتة للملف ده بس.")

        loadThumbnail(row, preview)
    }

    private fun detailRow(parent: LinearLayout, label: String, value: String, selectable: Boolean = false) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 11.5f
            setTextColor(0xFF7C968E.toInt())
        }, LinearLayout.LayoutParams(dp(96), -2))
        row.addView(TextView(this).apply {
            text = value
            textSize = 12.5f
            setTextColor(0xFF21443B.toInt())
            if (selectable) {
                setTextIsSelectable(true)
                textSize = 11f
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(row)
    }

    private fun loadThumbnail(row: FileRow, target: ImageView) {
        val isImage = row.mime.startsWith("image/")
        val isVideo = row.mime.startsWith("video/")
        if (!isImage && !isVideo) return
        executor.execute {
            var bmp: android.graphics.Bitmap? = null
            try {
                val uri = Uri.parse(row.uri)
                if (isImage) {
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                    bmp = contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, opts)
                    }
                } else {
                    val mmr = android.media.MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(this, uri)
                        bmp = mmr.getFrameAtTime(1_000_000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally {
                        try { mmr.release() } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) { bmp = null }
            val image = bmp
            runOnUiThread {
                if (image != null) {
                    target.setImageBitmap(image)
                    target.visibility = View.VISIBLE
                } else {
                    target.visibility = View.GONE
                }
            }
        }
    }

    private fun openFile(row: FileRow) {
        val uri = Uri.parse(row.uri)
        val providerMime = try { contentResolver.getType(uri) } catch (_: Throwable) { null }
        val mime = providerMime
            ?: row.mime.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(row.name.substringAfterLast('.', "").lowercase(Locale.ROOT))
            ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            val chooser = Intent.createChooser(intent, "افتح الملف بـ")
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(chooser)
        } catch (t: Throwable) {
            try {
                startActivity(intent)
            } catch (t2: Throwable) {
                showMessage("مفيش تطبيق على الجهاز يقدر يفتح النوع ده ($mime).\n${t2.message ?: ""}")
            }
        }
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
        currentScreen = "vault"
        screenHeader("الخزينة")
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

    /** Review screen: every file with its current path and proposed destination folder. */
    private fun showOrganizeReview() {
        currentScreen = "organize"
        body.removeAllViews()
        screenHeader("مراجعة التنظيم")
        if (files.isEmpty()) {
            addText("مفيش ملفات مفحوصة. اعمل «فحص جميع المجلدات» الأول.")
            addButton("رجوع للرئيسية") { refreshHome() }
            return
        }
        addText("مجلدات التطبيقات (واتساب، تيليجرام، Android) مستثناة ومش هتتنقل.")
        val excludedNow = getSharedPreferences("sk", MODE_PRIVATE).getInt("excluded_count", excludedFiles)
        addText("$excludedNow ملف مستثنى فى مجلدات تطبيقات.")
        val items = files.filterNot { alreadyInBucket(it) }.map { OrganizeItem(it, organizeBucket(it.name)) }
        val counts = items.groupingBy { it.targetCategory }.eachCount().toList().sortedByDescending { it.second }
        addText("هيتم نقل الملفات إلى مجلدات أخرى. مفيش حذف ومفيش استبدال.")
        val sampleTree = treeUris.firstOrNull()
        if (sampleTree != null) {
            if (isStorageRoot(sampleTree)) {
                addText("الوجهة: مجلدات الجهاز الموجودة: Pictures للصور، Movies للفيديو، Music للصوت، Documents للمستندات، Archives للمضغوط، Apps للتطبيقات. لو مفيش مجلد مناسب هيتعمل.")
            } else {
                addText("الوجهة: مجلدات تصنيف جوه المجلد المختار. لو عايز الملفات تتوزع على مجلدات الجهاز نفسها، اختار جذر التخزين بدل المجلد الفرعى.")
            }
        }
        addText("${items.size} ملف هيتوزع على ${counts.size} مجلد تصنيف.")
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = rounded(0xFFFFFFFF.toInt(), 16, 0xFFE6EFEA.toInt())
        }
        counts.forEach { (category, count) ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, dp(7)) }
            val target = treeUris.firstOrNull()?.let { destinationLabel(it, category) } ?: category
            row.addView(TextView(this).apply {
                text = "$category ← $target"
                textSize = 12.5f
                setTextColor(0xFF21443B.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = "$count ملف"
                textSize = 11.5f
                setTextColor(0xFF1F8A70.toInt())
                setPadding(dp(9), dp(2), dp(9), dp(2))
                background = rounded(0xFFE7F5EF.toInt(), 8)
            })
            summary.addView(row)
        }
        body.addView(summary, marginParams())

        items.take(200).forEachIndexed { index, item ->
            val row = item.row
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(11), dp(9), dp(11), dp(9))
                background = rounded(0xFFFFFFFF.toInt(), 14, 0xFFE6EFEA.toInt())
                setOnClickListener { guarded("تعديل وجهة ${row.name}") { editDestination(items, index) } }
            }
            card.addView(TextView(this).apply {
                text = row.name
                textSize = 13f
                setTextColor(0xFF21443B.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = "من: ${if (row.parentPath.isBlank()) "جذر المجلد" else row.parentPath}"
                textSize = 11f
                setTextColor(0xFF7C968E.toInt())
                setPadding(0, dp(3), 0, 0)
            })
            card.addView(TextView(this).apply {
                text = "إلى: " + (treeUris.firstOrNull()?.let { destinationLabel(it, item.targetCategory) } ?: item.targetCategory) + "/  •  " + formatSize(row.size)
                textSize = 11.5f
                setTextColor(0xFF1F8A70.toInt())
                setPadding(0, dp(2), 0, 0)
            })
            body.addView(card, marginParams())
        }
        if (items.size > 200) addText("بيتم عرض أول 200 ملف؛ الباقى هيتنظم بنفس القواعد.")

        val run = TextView(this).apply {
            text = "تنفيذ التنظيم (${items.size} ملف)"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(0xFF1F8A70.toInt(), 14)
            setOnClickListener {
                guarded("تنفيذ التنظيم") {
                    confirm("هيتم نسخ كل ملف والتحقق من الحجم والبصمة، وبعدها إزالة الأصل. مفيش استبدال لأى ملف موجود. تابع؟") {
                        runOrganize(items)
                    }
                }
            }
        }
        body.addView(run, marginParams())
        addButton("إلغاء والرجوع") { refreshHome() }
    }

    private data class OrganizeItem(val row: FileRow, var targetCategory: String)

    private fun editDestination(items: List<OrganizeItem>, index: Int) {
        val item = items[index]
        val input = EditText(this).apply { setText(item.targetCategory) }
        AlertDialog.Builder(this)
            .setTitle("مجلد التصنيف لـ ${item.row.name}")
            .setView(input)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ -> guarded("حفظ وجهة") {
                val value = input.text.toString().trim().replace("/", "").replace("\\", "")
                if (value.isNotBlank()) { item.targetCategory = value; showOrganizeReview() }
            } }
            .show()
    }

    private fun runOrganize(items: List<OrganizeItem>) {
        if (items.isEmpty()) return
        setBusy(true, "جاري تنظيم ${items.size} ملفاً… نسخ وتحقق قبل أى حذف.")
        executor.execute {
            val batchId = db.newBatch(items.size, "تنظيم يدوى")
            var done = 0
            val errors = mutableListOf<String>()
            items.forEach { item ->
                val problem = moveOne(item.row, item.targetCategory, batchId)
                if (problem == null) done++ else errors.add("${item.row.name}: $problem")
            }
            runOnUiThread {
                setBusy(false, "اتنظم $done ملف. ${errors.size} مشكلة.")
                if (errors.isNotEmpty()) showMessage(errors.take(8).joinToString("\n"))
                scan(false)
            }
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
                    db.moveAdd(row, created.uri.toString(), db.newBatch(1, "تنظيم ملف واحد"))
                    db.log("MOVE", "تنظيم ${row.name} داخل $folderName")
                    msg = "تم التنظيم والتحقق من الملف."
                } catch (e: Exception) { msg = e.message ?: msg }
                runOnUiThread { showMessage(msg); scan(false) }
            }
        }
    }

    private data class RepairItem(val id: Long, val currentUri: String, val originalName: String,
                                  val rootUri: String, val parentPath: String)

    /** Original name/path for every moved file, following the chain of moves back to the first one. */
    private fun repairPlan(): List<RepairItem> {
        val rows = try { db.allMoves() } catch (_: Throwable) { return emptyList() }
        if (rows.isEmpty()) return emptyList()
        val byCurrent = rows.groupBy { it.currentUri }
        val out = LinkedHashMap<String, RepairItem>()
        rows.forEach { r ->
            var root = r
            val seen = mutableSetOf(r.id)
            while (true) {
                val prev = byCurrent[root.originalUri]?.firstOrNull { it.id !in seen } ?: break
                seen.add(prev.id); root = prev
            }
            if (root.name.isBlank()) return@forEach
            out.putIfAbsent(r.currentUri, RepairItem(r.id, r.currentUri, root.name, root.rootUri, root.parentPath))
        }
        return out.values.toList()
    }

    private fun showRenameRepair() {
        body.removeAllViews()
        currentScreen = "repair"
        screenHeader("رجّع الأسماء والمسارات الأصلية")
        val plan = repairPlan()
        if (plan.isEmpty()) {
            addText("مفيش سجل نقل محفوظ، فمفيش أسماء أصلية أرجعها. الأسماء الحالية اتسابت زى ما هى.")
            addButton("رجوع للرئيسية") { refreshHome() }
            return
        }
        addText("هيرجع ${plan.size} ملف لاسمه الأصلى ومكانه الأصلى. مفيش كتابة فوق أى ملف موجود: لو الاسم الأصلى محجوز بيتزود لاحقة.")
        val preview = plan.take(10)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = rounded(0xFFFFFFFF.toInt(), 16, 0xFFE6EFEA.toInt())
        }
        preview.forEach { item ->
            val current = displayNameOf(Uri.parse(item.currentUri))
            box.addView(TextView(this).apply {
                text = if (current != null) "$current ← ${item.originalName}" else "الأصلى: ${item.originalName}"
                textSize = 11.5f
                setTextColor(0xFF21443B.toInt())
                gravity = Gravity.START
                setPadding(0, dp(5), 0, dp(5))
            })
        }
        body.addView(box, marginParams())
        if (plan.size > preview.size) addText("وأول ${preview.size} أسماء من ${plan.size} معروضة فوق.")
        val covered = plan.map { it.currentUri }.toSet()
        val untouched = files.count { it.uri !in covered }
        if (untouched > 0) addText("$untouched ملف مفحوص مالوش سجل إعادة تسمية — مش هيتلمس.")
        addButton("نفّذ الإصلاح (${plan.size} ملف)") {
            confirm("إرجاع ${plan.size} ملف لاسمه ومساره الأصلى؟") { runRenameRepair(plan) }
        }
        addButton("رجوع للرئيسية") { refreshHome() }
    }

    private fun runRenameRepair(plan: List<RepairItem>) {
        setBusy(true, "جاري إرجاع ${plan.size} اسم…")
        executor.execute {
            var ok = 0
            var failed = 0
            var missing = 0
            var suffixed = 0
            val problems = mutableListOf<String>()
            plan.forEach { item ->
                try {
                    val treeUri = Uri.parse(item.rootUri)
                    var uri = Uri.parse(item.currentUri)
                    val docId = DocumentsContract.getDocumentId(uri)
                    val currentParentId = docId.substringBeforeLast('/', "")
                    val currentName = displayNameOf(uri)
                    if (currentName == null) {
                        missing++
                        problems.add("${item.originalName}: الملف مش موجود فى مكانه")
                        return@forEach
                    }
                    val segments = if (item.parentPath.isBlank()) emptyList() else item.parentPath.split("/").filter { it.isNotBlank() }
                    val targetUri = resolveOrCreateFolder(treeUri, segments)
                    val targetId = DocumentsContract.getDocumentId(targetUri)
                    if (currentParentId != targetId) {
                        val sourceParentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentParentId)
                        val moved = DocumentsContract.moveDocument(contentResolver, uri, sourceParentUri, targetUri)
                        if (moved == null) {
                            failed++
                            problems.add("$currentName: المزود رفض إرجاع الملف لمكانه الأصلى")
                            return@forEach
                        }
                        uri = moved
                    }
                    if (currentName != item.originalName) {
                        val taken = listChildren(treeUri, targetId).map { it.second }.filter { it != currentName }
                        val wanted = uniqueNameIn(taken, item.originalName)
                        if (wanted != item.originalName) suffixed++
                        val renamed = try { DocumentsContract.renameDocument(contentResolver, uri, wanted) } catch (_: Throwable) { null }
                        if (renamed == null) {
                            val df = DocumentFile.fromSingleUri(this, uri)
                            if (df?.renameTo(wanted) != true) {
                                failed++
                                problems.add("$currentName: المزود رفض إعادة التسمية")
                                return@forEach
                            }
                        }
                    }
                    ok++
                } catch (t: Throwable) {
                    failed++
                    problems.add("${item.originalName}: ${t.javaClass.simpleName} ${t.message ?: ""}".trim())
                }
            }
            db.log("REPAIR", "إرجاع الأسماء: نجح $ok، فشل $failed، مش موجود $missing، لاحقة $suffixed")
            runOnUiThread {
                setBusy(false, "الإصلاح: نجح $ok، فشل $failed، مش موجود $missing.")
                val report = buildString {
                    append("تم إرجاع $ok ملف لاسمه ومساره الأصلى.")
                    if (suffixed > 0) append("\n$suffixed ملف الاسم الأصلى كان محجوز فاتزود لاحقة.")
                    if (missing > 0) append("\n$missing ملف مش موجود فى مكانه.")
                    if (failed > 0) append("\nفشل $failed ملف.")
                    if (problems.isNotEmpty()) append("\n\nأول الأسباب:\n" + problems.take(8).joinToString("\n"))
                }
                showMessage(report)
                scan(false)
            }
        }
    }

    // ---------------- «صنّف»: folders the user marks, one category each ----------------

    private val sortCategories = listOf("صور", "فيديوهات", "صوتيات", "مستندات", "أرشيف", "تطبيقات", "أخرى")

    private data class SortRow(val path: String, val name: String, val count: Int,
                               var category: String?, var checked: Boolean) {
        val counts: MutableMap<String, Int> = LinkedHashMap()
        var pending: Int = count
    }

    /** Folder name → category, Arabic or English. Null when the name means nothing to us. */
    private fun categoryForFolderName(name: String): String? =
        sortCategories.firstOrNull { cat -> categoryAliases(cat).any { it.equals(name, ignoreCase = true) } }

    private fun showSortScreen() {
        body.removeAllViews()
        currentScreen = "sort"
        screenHeader("صنّف")
        if (files.isEmpty()) {
            addText("مفيش ملفات مفحوصة. اعمل «فحص جميع المجلدات» الأول.")
            addButton("رجوع للرئيسية") { refreshHome() }
            return
        }
        addText("علّم على المجلدات اللى عايز تدخل فى التصنيف. كل ملف بيروح لصنفه حسب امتداده هو، والاسم الأصلى بيتحفظ. لو الصنف ملوش مجلد موجود بيتعمل بالإنجليزى (Pictures, Movies, Music, Documents, Archives, Apps). مفيش إعادة تسمية لأى مجلد.")
        val rows = files.groupBy { it.parentPath }.filterKeys { it.isNotBlank() }
            .map { (path, list) ->
                val toMove = list.filter { !alreadyInBucket(it) }
                val buckets = toMove.groupingBy { organizeBucket(it.name) }.eachCount()
                SortRow(path, path, list.size, null, toMove.isNotEmpty() && path !in sortUnchecked)
                    .also { it.counts.putAll(buckets); it.pending = toMove.size }
            }
            .sortedBy { it.path }
        if (rows.isEmpty()) {
            addText("كل الملفات فى جذر المجلد المختار، مفيش مجلدات فرعية.")
            addButton("رجوع للرئيسية") { refreshHome() }
            return
        }
        rows.forEach { row ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = rounded(0xFFFFFFFF.toInt(), 15, 0xFFE6EFEA.toInt())
            }
            val top = LinearLayout(this).apply {
                orientation = Gravity.CENTER_VERTICAL.let { LinearLayout.HORIZONTAL }
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(CheckBox(this).apply {
                isChecked = row.checked
                buttonTintList = ColorStateList.valueOf(0xFF1F8A70.toInt())
                setOnCheckedChangeListener { _, v ->
                    row.checked = v
                    if (v) sortUnchecked.remove(row.path) else sortUnchecked.add(row.path)
                    showSortScreen()
                }
            }, LinearLayout.LayoutParams(-2, -2))
            top.addView(TextView(this).apply {
                text = "${row.name}  •  ${row.count} ملف"
                textSize = 13f
                setTextColor(0xFF21443B.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.START
            }, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(top)
            card.addView(TextView(this).apply {
                text = row.counts.entries.sortedByDescending { it.value }
                    .joinToString("، ") { "${it.key} ${it.value}" }
                textSize = 11.5f
                setTextColor(0xFF5C8B7C.toInt())
                gravity = Gravity.START
                setPadding(0, dp(3), 0, 0)
            })
            if (row.pending < row.count) {
                card.addView(TextView(this).apply {
                    text = "${row.count - row.pending} ملف مصنّف خلاص — هيتساب"
                    textSize = 11f
                    setTextColor(0xFF9AAFA8.toInt())
                    gravity = Gravity.START
                    setPadding(0, dp(2), 0, 0)
                })
            }
            body.addView(card, marginParams())
        }
        val chosen = rows.filter { it.checked }
        val perCategory = LinkedHashMap<String, Int>()
        chosen.forEach { row -> row.counts.forEach { (cat, n) -> perCategory[cat] = (perCategory[cat] ?: 0) + n } }
        val total = chosen.sumOf { it.pending }
        addText("الوجهات:")
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(8), dp(13), dp(8))
            background = rounded(0xFFFFFFFF.toInt(), 15, 0xFFE6EFEA.toInt())
        }
        val rootUri = treeUris.firstOrNull()
        if (perCategory.isEmpty()) {
            summary.addView(TextView(this).apply {
                text = "علّم على مجلد واحد على الأقل."
                textSize = 12f
                setTextColor(0xFF5C8B7C.toInt())
            })
        }
        perCategory.entries.sortedByDescending { it.value }.forEach { (cat, n) ->
            val target = if (rootUri != null) destinationLabel(rootUri, cat) else systemFolders(cat).first()
            summary.addView(TextView(this).apply {
                text = "$cat ← $target ($n)"
                textSize = 12.5f
                setTextColor(0xFF21443B.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.START
                setPadding(0, dp(4), 0, dp(4))
            })
        }
        body.addView(summary, marginParams())
        renderSortBar(total) {
            val picked = rows.filter { it.checked && it.pending > 0 }
            if (picked.isEmpty()) {
                showMessage("علّم على مجلد واحد على الأقل فيه ملفات محتاجة تصنيف.")
                return@renderSortBar
            }
            val lines = perCategory.entries.sortedByDescending { it.value }
                .joinToString("\n") { "${it.key} ← ${if (rootUri != null) destinationLabel(rootUri, it.key) else systemFolders(it.key).first()} (${it.value})" }
            confirm("هيتنقل ${picked.sumOf { it.pending }} ملف من ${picked.size} مجلد:\n$lines\n\nمفيش حذف ومفيش استبدال. نكمل؟") {
                runSort(picked)
            }
        }
    }

    private fun runSort(selected: List<SortRow>) {
        if (busy) return
        setBusy(true, "جاري التصنيف… لا يتم حذف أى ملف.")
        executor.execute {
            val batchId = db.newBatch(selected.sumOf { it.pending }, "تصنيف")
            copyFallbacks = 0
            var moved = 0
            val errors = mutableListOf<String>()
            selected.forEach { sr ->
                val inFolder = files.filter { it.parentPath == sr.path }
                for (row in inFolder) {
                    if (scanCancelled) break
                    val cat = organizeBucket(row.name)
                    if (alreadyInBucket(row)) continue
                    val problem = moveOne(row, cat, batchId, preferEnglish = true)
                    if (problem == null) moved++ else errors.add("${row.name}: $problem")
                }
            }
            db.log("SORT", "تصنيف: اتنقل $moved ملف من ${selected.size} مجلد")
            runOnUiThread {
                val note = if (copyFallbacks > 0) " $copyFallbacks ملف اتنقل بالنسخ فالتاريخ بتاعه اتغير." else ""
                setBusy(false, "التصنيف: اتنقل $moved ملف. ${errors.size} مشكلة.$note")
                if (errors.isNotEmpty()) showMessage(errors.take(8).joinToString("\n"))
                scan(false)
            }
        }
    }

    // ---------------- «ملفات متشابه»: perceptual review, no bulk delete ----------------

    private fun isImageName(name: String): Boolean =
        organizeBucket(name) == "صور" && name.substringAfterLast('.', "").lowercase(Locale.ROOT) != "svg"

    private fun isVideoName(name: String): Boolean = organizeBucket(name) == "فيديوهات"

    private fun grayOf(color: Int): Int =
        (((color shr 16) and 0xFF) * 299 + ((color shr 8) and 0xFF) * 587 + (color and 0xFF) * 114) / 1000

    /** 64-bit difference hash: 9x8 grey, one bit per horizontal neighbour comparison. */
    private fun dHash(uri: Uri): Triple<String, Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } } catch (_: Throwable) { return null }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 9 && bounds.outHeight / (sample * 2) >= 8) sample *= 2
        val bmp = try {
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        } catch (_: Throwable) { null } ?: return null
        return try {
            val small = Bitmap.createScaledBitmap(bmp, 9, 8, true)
            val px = IntArray(72)
            small.getPixels(px, 0, 9, 0, 0, 9, 8)
            val bits = StringBuilder(64)
            for (y in 0 until 8) for (x in 0 until 8) {
                bits.append(if (grayOf(px[y * 9 + x]) > grayOf(px[y * 9 + x + 1])) '1' else '0')
            }
            val hex = (0 until 16).joinToString("") { i -> Integer.toHexString(bits.substring(i * 4, i * 4 + 4).toInt(2)) }
            if (small !== bmp) small.recycle()
            Triple(hex, bounds.outWidth, bounds.outHeight)
        } catch (_: Throwable) { null } finally { bmp.recycle() }
    }

    private fun hamming(a: String, b: String): Int {
        if (a.length != b.length || a.isEmpty()) return 64
        var d = 0
        for (i in a.indices) {
            val x = Character.digit(a[i], 16) xor Character.digit(b[i], 16)
            d += Integer.bitCount(x)
        }
        return d
    }

    private fun videoDurationMs(uri: Uri): Long? {
        val mmr = MediaMetadataRetriever()
        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd -> mmr.setDataSource(pfd.fileDescriptor) }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (_: Throwable) { null } finally { try { mmr.release() } catch (_: Throwable) { } }
    }

    private fun showSimilar() {
        body.removeAllViews()
        currentScreen = "similar"
        screenHeader("ملفات متشابه")
        val images = files.filter { isImageName(it.name) }
        val videos = files.filter { isVideoName(it.name) }
        if (images.isEmpty() && videos.isEmpty()) {
            addText("مفيش صور أو فيديوهات مفحوصة. اعمل فحص الأول.")
            addButton("رجوع للرئيسية") { refreshHome() }
            return
        }
        addText("الصور: بصمة بصرية dHash 64-bit — نفس المجموعة لو الاختلاف ≤ 8 بت ونسبة الأبعاد قريبة. الفيديو: المدة ±٢ ثانية والحجم ±١٠٪.")
        addText("الشاشة للمراجعة بس. مفيش حذف جماعى: كل ملف بيتحذف لوحده وبعد تأكيد.")
        val progress = TextView(this).apply {
            text = "جاهز للحساب: ${images.size} صورة، ${videos.size} فيديو"
            textSize = 12f
            setTextColor(0xFF5C8B7C.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(6))
        }
        body.addView(progress, marginParams())
        val stop = TextView(this).apply {
            text = "إيقاف الحساب"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(0xFF8A4B22.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(0xFFFFFFFF.toInt(), 11, 0xFFF6E3CB.toInt())
            visibility = View.GONE
            setOnClickListener { guarded("إيقاف الحساب") { similarCancelled = true } }
        }
        body.addView(stop, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(results)
        addButton("احسب البصمات وقارن") { startSimilarScan(images, videos, progress, stop, results) }
        addButton("رجوع للرئيسية") { refreshHome() }
    }

    private fun startSimilarScan(images: List<FileRow>, videos: List<FileRow>,
                                 progress: TextView, stop: TextView, results: LinearLayout) {
        if (busy) return
        similarCancelled = false
        setBusy(true, "جاري حساب البصمات…")
        stop.visibility = View.VISIBLE
        progress.visibility = View.VISIBLE
        executor.execute {
            val all = images + videos
            var done = 0
            val fps = HashMap<String, LocalStore.Fingerprint>()
            for (row in all) {
                if (similarCancelled) break
                val cached = try { db.fpGet(row.uri) } catch (_: Throwable) { null }
                val fp = if (cached != null && cached.size == row.size && cached.modified == row.modified) cached else {
                    if (isImageName(row.name)) {
                        dHash(Uri.parse(row.uri))?.let { (hex, w, h) ->
                            LocalStore.Fingerprint(row.size, row.modified, "image", hex, w, h).also {
                                try { db.fpPut(row.uri, it) } catch (_: Throwable) { }
                            }
                        }
                    } else {
                        videoDurationMs(Uri.parse(row.uri))?.let {
                            LocalStore.Fingerprint(row.size, row.modified, "video", it.toString(), 0, 0).also { f ->
                                try { db.fpPut(row.uri, f) } catch (_: Throwable) { }
                            }
                        }
                    }
                }
                if (fp != null) fps[row.uri] = fp
                done++
                if (done % 5 == 0 || done == all.size) {
                    val shown = done
                    runOnUiThread { progress.text = "حساب البصمات: $shown من ${all.size}" }
                }
            }
            val groups = buildSimilarGroups(images, videos, fps)
            runOnUiThread {
                stop.visibility = View.GONE
                setBusy(false, if (similarCancelled) "اتوقف الحساب عند $done من ${all.size}." else "خلص الحساب: ${groups.size} مجموعة متشابهة.")
                progress.text = if (similarCancelled) "اتوقف الحساب — النتيجة جزئية." else "خلص: ${groups.size} مجموعة من ${all.size} ملف."
                renderSimilarGroups(groups, results)
            }
        }
    }

    private data class SimilarGroup(val kind: String, val rows: List<FileRow>, val note: String)

    private fun buildSimilarGroups(images: List<FileRow>, videos: List<FileRow>,
                                   fps: Map<String, LocalStore.Fingerprint>): List<SimilarGroup> {
        val out = mutableListOf<SimilarGroup>()
        val imgRows = images.filter { fps[it.uri]?.kind == "image" }
        val parent = IntArray(imgRows.size) { it }
        fun find(x: Int): Int { var i = x; while (parent[i] != i) i = parent[i]; return i }
        fun union(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) parent[rb] = ra }
        for (i in imgRows.indices) {
            val fa = fps[imgRows[i].uri]!!
            for (j in i + 1 until imgRows.size) {
                val fb = fps[imgRows[j].uri]!!
                if (hamming(fa.value, fb.value) > 8) continue
                if (fa.w <= 0 || fa.h <= 0 || fb.w <= 0 || fb.h <= 0) continue
                val ra = fa.w.toDouble() / fa.h
                val rb = fb.w.toDouble() / fb.h
                if (Math.abs(ra - rb) / Math.max(ra, rb) <= 0.15) union(i, j)
            }
        }
        imgRows.indices.groupBy { find(it) }.values.filter { it.size > 1 }.forEach { idx ->
            out.add(SimilarGroup("image", idx.map { imgRows[it] }, "بصمة بصرية متقاربة"))
        }
        val vidRows = videos.filter { fps[it.uri]?.kind == "video" }.sortedBy { fps[it.uri]!!.value.toLongOrNull() ?: 0L }
        var i = 0
        while (i < vidRows.size) {
            var j = i + 1
            val base = fps[vidRows[i].uri]!!.value.toLongOrNull() ?: 0L
            while (j < vidRows.size) {
                val d = fps[vidRows[j].uri]!!.value.toLongOrNull() ?: 0L
                val sizeRatio = Math.abs(vidRows[j].size - vidRows[i].size).toDouble() / Math.max(1L, vidRows[i].size)
                if (Math.abs(d - base) <= 2000 && sizeRatio <= 0.10) j++ else break
            }
            if (j - i > 1) out.add(SimilarGroup("video", vidRows.subList(i, j), "نفس المدة تقريباً ونفس الحجم تقريباً"))
            i = j
        }
        return out.sortedByDescending { it.rows.size }
    }

    private fun renderSimilarGroups(groups: List<SimilarGroup>, results: LinearLayout) {
        results.removeAllViews()
        if (groups.isEmpty()) {
            addTextViewTo(results, "مفيش مجموعات متشابهة. لو الصور مش متشابهة فعلاً ده طبيعى.")
            return
        }
        groups.forEachIndexed { idx, g ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(13), dp(10), dp(13), dp(10))
                background = rounded(0xFFFFFFFF.toInt(), 16, 0xFFE6EFEA.toInt())
            }
            addTextViewTo(card, "مجموعة ${idx + 1} • ${g.rows.size} ملف • ${g.note}", bold = true)
            g.rows.forEach { row ->
                val line = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                addTextViewTo(line, "${row.name}\n${row.parentPath.ifBlank { "الجذر" }} • ${formatSize(row.size)}")
                val del = TextView(this).apply {
                    text = "احذف"
                    textSize = 11.5f
                    setTextColor(0xFF8A4B22.toInt())
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    background = rounded(0xFFFDF0E8.toInt(), 10, 0xFFF6D9C4.toInt())
                    setOnClickListener {
                        confirm("تحذف «${row.name}» نهائى؟ مفيش رجوع بعد الحذف.") {
                            val problem = deleteOne(row)
                            if (problem == null) {
                                showMessage("اتحذف ${row.name}.")
                                scan(false)
                            } else showMessage(problem)
                        }
                    }
                }
                line.addView(del, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                card.addView(line)
            }
            results.addView(card, marginParams())
        }
    }

    private fun addTextViewTo(parent: LinearLayout, value: String, bold: Boolean = false) {
        parent.addView(TextView(this).apply {
            text = value
            textSize = if (bold) 13f else 11.5f
            setTextColor(if (bold) 0xFF21443B.toInt() else 0xFF4A6B62.toInt())
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.START
            setPadding(0, dp(3), 0, dp(3))
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun showLogs() {
        body.removeAllViews()
        currentScreen = "logs"
        screenHeader("سجل العمليات")
        addButton("رجّع الأسماء والمسارات الأصلية") { showRenameRepair() }
        val batches = try { db.moveBatches(10) } catch (_: Throwable) { emptyList() }
        if (batches.isNotEmpty()) {
            sectionTitle("عمليات تنظيم قابلة للإرجاع")
            batches.forEach { batch ->
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(batch.second))
                addButton("رجّع عملية $stamp (${batch.third} ملف)") {
                    confirm("إرجاع ${batch.third} ملف من العملية دى لمساراتها الأصلية؟") { restoreBatch(batch.first) }
                }
            }
            sectionTitle("السجل")
        }
        db.logs().forEach { addText("${it.first} • ${it.second}") }
    }

    private fun showPreferences() {
        body.removeAllViews()
        currentScreen = "prefs"
        screenHeader("التفضيلات")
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
            .setPositiveButton("متابعة") { _, _ -> guarded("تأكيد", yes) }.show()
    }

    private fun addButton(label: String, action: () -> Unit): Button {
        val b = Button(this).apply { text = label; setOnClickListener { guarded(label, action) } }
        body.addView(b, marginParams())
        return b
    }

    private fun addText(value: String) {
        val t = TextView(this).apply {
            text = value; textSize = 11f; setTextColor(0xFF7C968E.toInt())
            setPadding(dp(8), dp(9), dp(8), dp(9))
        }
        body.addView(t, marginParams())
    }

    private fun marginParams() = LinearLayout.LayoutParams(-1, -2).apply {
        bottomMargin = dp(6)
    }

    private fun setBusy(value: Boolean, message: String) {
        busy = value
        if (value) scanCount = 0
        runOnUiThread {
            refreshBusyState()
            status.text = message
        }
    }

    /** The scan card is disabled only while a scan is actually running. */
    private fun refreshBusyState() {
        val card = scanCardView ?: return
        val hasFolder = treeUris.isNotEmpty()
        card.isEnabled = hasFolder && !busy
        card.alpha = if (!hasFolder) 0.45f else 1f
        scanTitleView?.text = if (busy) "جاري الفحص… $scanCount ملف" else "فحص جميع المجلدات"
        scanSubView?.text = if (busy) "بيقرا الملفات ومش بيعدّل حاجة • اضغط «إيقاف» لو عايز" else "قراءة فقط • يكتشف المتطابق ببصمة SHA-256"
        stopView?.visibility = if (busy) View.VISIBLE else View.GONE
        bottomScan?.let { it.isEnabled = hasFolder && !busy; it.alpha = if (it.isEnabled) 1f else 0.45f }
        bottomOrganize?.let { it.isEnabled = files.isNotEmpty() && !busy; it.alpha = if (it.isEnabled) 1f else 0.45f }
    }

    /** A running job owns the status line; nothing else may paint over it. */
    private fun setStatus(text: String) {
        if (busy) return
        status.text = text
    }

    private fun showMessage(message: String) {
        try {
            AlertDialog.Builder(this).setMessage(message).setPositiveButton("حسناً", null).show()
        } catch (t: Throwable) { reportError("showMessage", t) }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_073_741_824 -> "%.2f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576 -> "%.2f MB".format(bytes / 1_048_576.0)
        bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun sanitize(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(100)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @Deprecated("Back navigation: sub-screens return home, home asks before closing")
    override fun onBackPressed() {
        if (currentScreen != "home") { guarded("رجوع للرئيسية") { refreshHome() }; return }
        guarded("تأكيد الخروج") {
            AlertDialog.Builder(this)
                .setTitle("قفل SmartKeeper")
                .setMessage("متأكد إنك عايز تقفل التطبيق؟")
                .setNegativeButton("لا، كمّل", null)
                .setPositiveButton("أيوه، اقفل") { _, _ -> finish() }
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning from the folder picker must never leave a screen without listeners.
        if (::body.isInitialized && ::rootLayout.isInitialized && body.childCount == 0) refreshHome()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
    }
}

/** Lightweight persistent local store using SQLite; no third-party cloud/database. */
class LocalStore(activity: Activity) : android.database.sqlite.SQLiteOpenHelper(activity, "smartkeeper.db", null, 5) {
    private val appContext: android.content.Context = activity.applicationContext
    override fun onCreate(db: android.database.sqlite.SQLiteDatabase) {
        db.execSQL("""CREATE TABLE vault (
            id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, size INTEGER, mime TEXT,
            hash TEXT, original_uri TEXT, parent_uri TEXT, root_uri TEXT, parent_path TEXT, vault_path TEXT, created INTEGER)""")
        db.execSQL("CREATE TABLE logs (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, detail TEXT, created INTEGER)")
        db.execSQL("CREATE TABLE scan (uri TEXT PRIMARY KEY, name TEXT, size INTEGER, category TEXT, hash TEXT, modified INTEGER)")
        db.execSQL("""CREATE TABLE moves (id INTEGER PRIMARY KEY AUTOINCREMENT, original_uri TEXT, current_uri TEXT,
            name TEXT, hash TEXT, size INTEGER, mime TEXT, root_uri TEXT, parent_path TEXT, batch_id INTEGER, created INTEGER)""")
        db.execSQL("CREATE TABLE move_batches (id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER, files INTEGER, note TEXT)")
        db.execSQL("CREATE TABLE important_files (root_uri TEXT, parent_path TEXT, name TEXT, hash TEXT, PRIMARY KEY(root_uri,parent_path,name,hash))")
        db.execSQL("""CREATE TABLE fingerprints (uri TEXT PRIMARY KEY, size INTEGER, modified INTEGER,
            kind TEXT, value TEXT, w INTEGER, h INTEGER)""")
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
        if (oldVersion < 5) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS fingerprints (uri TEXT PRIMARY KEY, size INTEGER,
                modified INTEGER, kind TEXT, value TEXT, w INTEGER, h INTEGER)""")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE moves ADD COLUMN size INTEGER")
            db.execSQL("ALTER TABLE moves ADD COLUMN mime TEXT")
            db.execSQL("ALTER TABLE moves ADD COLUMN root_uri TEXT")
            db.execSQL("ALTER TABLE moves ADD COLUMN parent_path TEXT")
            db.execSQL("ALTER TABLE moves ADD COLUMN batch_id INTEGER")
            db.execSQL("ALTER TABLE moves ADD COLUMN created INTEGER")
            db.execSQL("CREATE TABLE IF NOT EXISTS move_batches (id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER, files INTEGER, note TEXT)")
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
    fun newBatch(files: Int, note: String): Long {
        val v = android.content.ContentValues().apply {
            put("created", System.currentTimeMillis()); put("files", files); put("note", note)
        }
        return writableDatabase.insertOrThrow("move_batches", null, v)
    }

    /** One row per moved file, keeping everything needed to put it back where it was. */
    fun moveAdd(r: MainActivity.FileRow, current: String, batchId: Long) {
        val v = android.content.ContentValues().apply {
            put("original_uri", r.uri); put("current_uri", current); put("name", r.name)
            put("hash", r.hash); put("size", r.size); put("mime", r.mime)
            put("root_uri", r.rootUri); put("parent_path", r.parentPath)
            put("batch_id", batchId); put("created", System.currentTimeMillis())
        }
        writableDatabase.insert("moves", null, v)
    }

    data class MoveItem(val name: String, val mime: String, val size: Long, val hash: String,
                        val currentUri: String, val rootUri: String, val parentPath: String)

    data class Fingerprint(val size: Long, val modified: Long, val kind: String, val value: String, val w: Int, val h: Int)

    fun fpGet(uri: String): Fingerprint? {
        readableDatabase.rawQuery(
            "SELECT size, modified, kind, value, w, h FROM fingerprints WHERE uri=?", arrayOf(uri)
        ).use { c ->
            if (c.moveToNext()) return Fingerprint(c.getLong(0), c.getLong(1), c.getString(2) ?: "", c.getString(3) ?: "", c.getInt(4), c.getInt(5))
        }
        return null
    }

    fun fpPut(uri: String, fp: Fingerprint) {
        val v = android.content.ContentValues().apply {
            put("uri", uri); put("size", fp.size); put("modified", fp.modified)
            put("kind", fp.kind); put("value", fp.value); put("w", fp.w); put("h", fp.h)
        }
        writableDatabase.insertWithOnConflict("fingerprints", null, v, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    data class MoveRow(val id: Long, val originalUri: String, val currentUri: String, val name: String,
                       val rootUri: String, val parentPath: String)

    /** Every move ever recorded, newest first, for the name/path repair. */
    fun allMoves(): List<MoveRow> {
        val out = mutableListOf<MoveRow>()
        readableDatabase.rawQuery(
            "SELECT id, original_uri, current_uri, name, root_uri, parent_path FROM moves ORDER BY id DESC", null
        ).use { c ->
            while (c.moveToNext()) out.add(MoveRow(
                c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "",
                c.getString(4) ?: "", c.getString(5) ?: ""
            ))
        }
        return out
    }

    fun moveBatches(limit: Int = 10): List<Triple<Long, Long, Int>> {
        val out = mutableListOf<Triple<Long, Long, Int>>()
        readableDatabase.rawQuery(
            "SELECT id, created, files FROM move_batches ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(Triple(c.getLong(0), c.getLong(1), c.getInt(2)))
        }
        return out
    }

    fun movesForBatch(batchId: Long): List<MoveItem> {
        val out = mutableListOf<MoveItem>()
        readableDatabase.rawQuery(
            "SELECT name, mime, size, hash, current_uri, root_uri, parent_path FROM moves WHERE batch_id=? ORDER BY id DESC",
            arrayOf(batchId.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(MoveItem(
                c.getString(0) ?: "", c.getString(1) ?: "", c.getLong(2), c.getString(3) ?: "",
                c.getString(4) ?: "", c.getString(5) ?: "", c.getString(6) ?: ""
            ))
        }
        return out
    }
}
