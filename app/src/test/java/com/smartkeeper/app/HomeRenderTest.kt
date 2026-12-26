package com.smartkeeper.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeRenderTest {

    @Test
    fun renderOrganizeReview() {
        val rootTree = "content://com.android.externalstorage.documents/tree/primary%3A"
        RuntimeEnvironment.getApplication().getSharedPreferences("sk", Context.MODE_PRIVATE)
            .edit()
            .putString("trees", "[\"$rootTree\"]")
            .putString("tree_labels", "{\"$rootTree\":\"التخزين الداخلى\"}")
            .putInt("excluded_count", 37)
            .commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        @Suppress("UNCHECKED_CAST")
        val files = MainActivity::class.java.getDeclaredField("files").apply { isAccessible = true }
            .get(activity) as MutableList<MainActivity.FileRow>
        fun row(name: String, size: Long, path: String) = MainActivity.FileRow(
            "$rootTree/document/primary%3A$name", name, size, System.currentTimeMillis(),
            "application/octet-stream", "صور", "hash-$name", rootTree, path
        )
        files.add(row("IMG_20261224_191230.jpg", 3_400_000, "DCIM/Camera"))
        files.add(row("VID_20261224_191230.mp4", 18_000_000, "DCIM/Camera"))
        files.add(row("report.pdf", 900_000, "Download"))
        files.add(row("archive.zip", 5_200_000, "Download"))
        files.add(row("voice.m4a", 1_100_000, "Download"))
        files.add(row("setup.apk", 12_000_000, "Download"))
        MainActivity::class.java.getDeclaredMethod("showOrganizeReview").apply { isAccessible = true }.invoke(activity)

        val w = 1080
        val h = 2400
        val root: View = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        FileOutputStream("/tmp/organize-render.png").use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun findScroll(v: View): android.widget.ScrollView? {
        if (v is android.widget.ScrollView) return v
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                findScroll(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @Test
    fun renderRepairScreen() {
        val rootTree = "content://com.android.externalstorage.documents/tree/primary%3A"
        RuntimeEnvironment.getApplication().getSharedPreferences("sk", Context.MODE_PRIVATE)
            .edit().putString("trees", "[\"$rootTree\"]")
            .putString("tree_labels", "{\"$rootTree\":\"التخزين الداخلى\"}").commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val db = MainActivity::class.java.getDeclaredField("db").apply { isAccessible = true }.get(activity) as LocalStore
        val batch = android.content.ContentValues().apply {
            put("created", System.currentTimeMillis()); put("files", 3); put("note", "تنظيم تلقائى")
        }
        val batchId = db.writableDatabase.insert("move_batches", null, batch)
        listOf(
            Triple("IMG_20261224_191230.jpg", "2026-12-24_صورة_191230.jpg", "DCIM/Camera"),
            Triple("VID_20261224_191230.mp4", "2026-12-24_فيديو_191232.mp4", "DCIM/Camera"),
            Triple("report.pdf", "2026-12-24_مستند_191240.pdf", "Download")
        ).forEach { (orig, now, path) ->
            val v = android.content.ContentValues().apply {
                put("original_uri", "$rootTree/document/primary%3A$orig")
                put("current_uri", "$rootTree/document/primary%3Aصور%2F$now")
                put("name", orig); put("hash", "h-$orig"); put("size", 1_000_000); put("mime", "application/octet-stream")
                put("root_uri", rootTree); put("parent_path", path); put("batch_id", batchId)
                put("created", System.currentTimeMillis())
            }
            db.writableDatabase.insert("moves", null, v)
        }
        MainActivity::class.java.getDeclaredMethod("showRenameRepair").apply { isAccessible = true }.invoke(activity)
        val w = 1080
        val h = 2400
        val root: View = activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        FileOutputStream("/tmp/repair-render.png").use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun renderSortScreen() {
        val rootTree = "content://com.android.externalstorage.documents/tree/primary%3A"
        RuntimeEnvironment.getApplication().getSharedPreferences("sk", Context.MODE_PRIVATE)
            .edit().putString("trees", "[\"$rootTree\"]")
            .putString("tree_labels", "{\"$rootTree\":\"التخزين الداخلى\"}").commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        @Suppress("UNCHECKED_CAST")
        val files = MainActivity::class.java.getDeclaredField("files").apply { isAccessible = true }
            .get(activity) as MutableList<MainActivity.FileRow>
        fun row(name: String, size: Long, path: String, cat: String) = MainActivity.FileRow(
            "$rootTree/document/primary%3A$path%2F$name", name, size, System.currentTimeMillis(),
            "application/octet-stream", cat, "hash-$name", rootTree, path
        )
        files.add(row("IMG_001.jpg", 3_400_000, "DCIM/Camera", "صور"))
        files.add(row("IMG_002.jpg", 3_100_000, "DCIM/Camera", "صور"))
        files.add(row("VID_001.mp4", 18_000_000, "DCIM/Camera", "فيديوهات"))
        files.add(row("report.pdf", 900_000, "Download", "مستندات"))
        files.add(row("setup.apk", 12_000_000, "Download", "تطبيقات"))
        files.add(row("voice.m4a", 1_100_000, "Recordings", "صوتيات"))
        files.add(row("notes.txt", 4_000, "Stuff", "مستندات"))
        MainActivity::class.java.getDeclaredMethod("showSortScreen").apply { isAccessible = true }.invoke(activity)
        val w = 1080
        val h = 2400
        val root: View = activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        FileOutputStream("/tmp/sort-render.png").use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        // scrolled to the bottom: destinations summary + the pinned action bar
        findScroll(root)?.fullScroll(View.FOCUS_DOWN)
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        val bottomShot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bottomShot))
        FileOutputStream("/tmp/sort-render-bottom.png").use { bottomShot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun renderHome() {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3ADCIM"
        RuntimeEnvironment.getApplication().getSharedPreferences("sk", Context.MODE_PRIVATE)
            .edit()
            .putString("trees", "[\"$tree\"]")
            .putString("tree_labels", "{\"$tree\":\"صور الكاميرا\"}")
            .commit()

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val w = 1080
        val h = 2400
        val root: View = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        FileOutputStream("/tmp/home-render.png").use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

        // second shot scrolled to the very bottom: proves the last card clears the fixed bottom bar
        val scroll = findScroll(root)
        if (scroll != null) {
            val content = scroll.getChildAt(0)
            scroll.scrollTo(0, content.height)
            root.draw(Canvas(bitmap))
            FileOutputStream("/tmp/home-render-bottom.png").use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        println("RENDER_WROTE /tmp/home-render.png")
    }
}
