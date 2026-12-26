package com.smartkeeper.app

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ar-rEG-xxhdpi")
class HomeStateTest {

    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ADCIM"

    private fun seedFolder() {
        RuntimeEnvironment.getApplication().getSharedPreferences("sk", Context.MODE_PRIVATE)
            .edit()
            .putString("trees", "[\"$tree\"]")
            .putString("tree_labels", "{\"$tree\":\"DCIM\"}")
            .commit()
    }

    private fun field(activity: MainActivity, name: String): Any? =
        MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)

    private fun call(activity: MainActivity, name: String) =
        MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)

    private fun texts(root: View, out: MutableList<String> = mutableListOf()): List<String> {
        if (root is TextView) out.add(root.text?.toString() ?: "")
        if (root is ViewGroup) for (i in 0 until root.childCount) texts(root.getChildAt(i), out)
        return out
    }

    @Test
    fun scanCardIsEnabledAndFolderNameShowsWhenAFolderIsSaved() {
        seedFolder()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val card = field(activity, "scanCardView") as View
        assertTrue("scan card must be enabled when a folder is saved", card.isEnabled)
        val all = texts(activity.window.decorView)
        assertTrue("folder name must be shown. Texts=" + all.joinToString(" | "), all.any { it.contains("DCIM") })
    }

    @Test
    fun scanCardIsDisabledAndLabelledWhileScanning() {
        seedFolder()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        MainActivity::class.java.getDeclaredField("busy").apply { isAccessible = true }.setBoolean(activity, true)
        call(activity, "refreshBusyState")

        val card = field(activity, "scanCardView") as View
        val title = field(activity, "scanTitleView") as TextView
        val stop = field(activity, "stopView") as View
        assertFalse("scan card must be disabled while scanning", card.isEnabled)
        assertTrue("title must say the scan is running", title.text.toString().contains("جاري الفحص"))
        assertTrue("a stop control must be visible while scanning", stop.visibility == View.VISIBLE)
    }
}
