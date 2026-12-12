package com.automattic.simplenote.upgrade

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.NoteEditorFragment
import com.automattic.simplenote.NoteListWidgetDark
import com.automattic.simplenote.NoteListWidgetFactory
import com.automattic.simplenote.NoteListWidgetLight
import com.automattic.simplenote.NoteWidgetDark
import com.automattic.simplenote.NoteWidgetLight
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.utils.PrefUtils
import com.automattic.simplenote.utils.WidgetUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectStreamClass
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Widgets placed by upstream 2.40 keep their configuration and their already-built PendingIntents
 * across the upgrade, until the launcher next asks the fork to redraw them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UpstreamWidgetUpgradeTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        Upstream240.defaultPrefs(application).edit().clear().commit()
    }

    @After
    fun tearDown() {
        Upstream240.defaultPrefs(application).edit().clear().commit()
    }

    @Test
    fun noteWidgetStillFindsItsConfiguredNote() {
        Upstream240.defaultPrefs(application).edit()
            .putString(Upstream240.NOTE_WIDGET_PREFIX + WIDGET_ID, NOTE_KEY)
            .commit()

        assertEquals(NOTE_KEY, PrefUtils.getStringPref(application, PrefUtils.PREF_NOTE_WIDGET_NOTE + WIDGET_ID))
    }

    @Test
    fun widgetTapStatsSerializedByUpstreamDeserializeToTheForksConstants() {
        for (name in Upstream240.WIDGET_STATS) {
            val stat = readSerialized(Upstream240.serializedStat(name))
            assertSame(name, AnalyticsTracker.Stat.valueOf(name), stat)
        }
    }

    @Test
    @Config(sdk = [23, 35])
    @Suppress("DEPRECATION")
    fun widgetClickWhoseStatClassThisBuildLacksReadsAsNoExtra() {
        for ((key, stat) in WIDGET_TAPS) {
            val unguarded = delivered(widgetTap(key, stat), loaderWithoutStat)
            assertThrows(key, RuntimeException::class.java) { unguarded.getSerializableExtra(key) }

            val intent = delivered(widgetTap(key, stat), loaderWithoutStat)
            val lostExtras = WidgetUtils.dropUnreadableWidgetClicks(intent)

            assertFalse(key, intent.hasExtra(Upstream240.KEY_WIDGET_CLICK))
            assertFalse(key, intent.hasExtra(Upstream240.KEY_LIST_WIDGET_CLICK))
            val noteKey = intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // API 33+ reads each Serializable lazily, so the rest of the widget's extras survive.
                assertFalse(key, lostExtras)
                assertEquals(key, NOTE_KEY, noteKey)
                assertTrue(key, intent.getBooleanExtra(NoteEditorFragment.ARG_IS_FROM_WIDGET, false))
            } else {
                assertTrue(key, lostExtras)
            }
        }
    }

    @Test
    @Config(sdk = [23, 35])
    @Suppress("DEPRECATION")
    fun readableWidgetClickSurvivesTheGuard() {
        for ((key, stat) in WIDGET_TAPS) {
            val intent = delivered(widgetTap(key, stat), javaClass.classLoader)
            assertFalse(key, WidgetUtils.dropUnreadableWidgetClicks(intent))

            assertSame(key, AnalyticsTracker.Stat.valueOf(stat), intent.getSerializableExtra(key))
            assertEquals(key, NOTE_KEY, intent.getStringExtra(NoteEditorFragment.ARG_ITEM_ID))
        }
    }

    @Test
    fun widgetExtraKeysAreUnchanged() {
        assertEquals(Upstream240.KEY_WIDGET_CLICK, WidgetUtils.KEY_WIDGET_CLICK)
        assertEquals(Upstream240.KEY_LIST_WIDGET_CLICK, WidgetUtils.KEY_LIST_WIDGET_CLICK)
        assertEquals("is_from_widget", NoteEditorFragment.ARG_IS_FROM_WIDGET)
        assertEquals("item_id", NoteEditorFragment.ARG_ITEM_ID)
        assertEquals("new_note", NoteEditorFragment.ARG_NEW_NOTE)
        assertEquals("markdown_enabled", NoteEditorFragment.ARG_MARKDOWN_ENABLED)
        assertEquals("preview_enabled", NoteEditorFragment.ARG_PREVIEW_ENABLED)
        assertEquals("is_light", NoteListWidgetFactory.EXTRA_IS_LIGHT)
        assertEquals("key_widget_ids_dark", NoteWidgetDark.KEY_WIDGET_IDS_DARK)
        assertEquals("key_widget_ids_light", NoteWidgetLight.KEY_WIDGET_IDS_LIGHT)
        assertEquals("key_list_widget_ids_dark", NoteListWidgetDark.KEY_LIST_WIDGET_IDS_DARK)
        assertEquals("key_list_widget_ids_light", NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT)
    }

    @Test
    fun componentsThatLaunchersAndWidgetsPointAtStillExist() {
        val components = manifestComponents()

        for (name in UPSTREAM_ACTIVITIES + UPSTREAM_RECEIVERS + UPSTREAM_SERVICES) {
            assertTrue("$name missing from the manifest", components.containsKey(name))
            Class.forName(name, false, javaClass.classLoader)
        }
        for (name in UPSTREAM_RECEIVERS) {
            assertTrue(name, hasAction(components.getValue(name), "android.appwidget.action.APPWIDGET_UPDATE"))
            assertEquals(name, "true", components.getValue(name).getAttribute("android:exported"))
        }
        for (name in UPSTREAM_CONFIGURE_ACTIVITIES) {
            assertTrue(name, hasAction(components.getValue(name), "android.appwidget.action.APPWIDGET_CONFIGURE"))
            assertEquals(name, "true", components.getValue(name).getAttribute("android:exported"))
        }

        // Pinned launcher icons can point at the sustainer alias, which upstream also declared.
        val alias = components.getValue(SUSTAINER_ALIAS)
        assertEquals("activity-alias", alias.tagName)
        assertEquals(PACKAGE + ".NotesActivity", resolve(alias.getAttribute("android:targetActivity")))
        assertTrue(hasAction(alias, "android.intent.action.MAIN"))
        assertTrue(hasCategory(alias, "android.intent.category.LAUNCHER"))
        assertTrue(hasCategory(components.getValue(PACKAGE + ".NotesActivity"), "android.intent.category.LAUNCHER"))
    }

    /** Upstream's widget PendingIntent for a tap, built with upstream's literal keys. */
    private fun widgetTap(key: String, stat: String): Intent =
        Intent().setClassName(PACKAGE, "$PACKAGE.NoteEditorActivity")
            .putExtra("item_id", NOTE_KEY)
            .putExtra("is_from_widget", true)
            .putExtra(key, AnalyticsTracker.Stat.valueOf(stat))

    /** The intent as the system hands it to the activity: parcelled, read with [loader]. */
    private fun delivered(intent: Intent, loader: ClassLoader?): Intent {
        val parcel = Parcel.obtain()
        try {
            intent.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return Intent.CREATOR.createFromParcel(parcel).apply { setExtrasClassLoader(loader) }
        } finally {
            parcel.recycle()
        }
    }

    /** Stands in for a build that renamed or removed upstream's Stat enum. */
    private val loaderWithoutStat = object : ClassLoader(UpstreamWidgetUpgradeTest::class.java.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == Upstream240.STAT_CLASS_NAME) {
                throw ClassNotFoundException(name)
            }
            return super.loadClass(name, resolve)
        }
    }

    private fun readSerialized(bytes: ByteArray): Any {
        val loader = javaClass.classLoader
        val input = object : ObjectInputStream(ByteArrayInputStream(bytes)) {
            override fun resolveClass(desc: ObjectStreamClass): Class<*> =
                Class.forName(desc.name, false, loader)
        }
        return input.use { it.readObject() }
    }

    private fun manifestComponents(): Map<String, Element> {
        var file = File("src/main/AndroidManifest.xml")
        if (!file.exists()) {
            file = File("Simplenote", "src/main/AndroidManifest.xml")
        }
        assertTrue("missing manifest", file.exists())
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val components = mutableMapOf<String, Element>()
        for (tag in listOf("activity", "activity-alias", "receiver", "service")) {
            val nodes = document.getElementsByTagName(tag)
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as Element
                components[resolve(element.getAttribute("android:name"))] = element
            }
        }
        return components
    }

    private fun resolve(name: String): String = if (name.startsWith(".")) PACKAGE + name else name

    private fun hasAction(component: Element, action: String): Boolean = hasChild(component, "action", action)

    private fun hasCategory(component: Element, category: String): Boolean = hasChild(component, "category", category)

    private fun hasChild(component: Element, tag: String, name: String): Boolean {
        val nodes = component.getElementsByTagName(tag)
        return (0 until nodes.length).any { (nodes.item(it) as Element).getAttribute("android:name") == name }
    }

    private companion object {
        const val WIDGET_ID = 42
        const val NOTE_KEY = "f8a1c2d3e4b5"
        const val PACKAGE = "com.automattic.simplenote"
        const val SUSTAINER_ALIAS = "$PACKAGE.NotesActivitySustainerAlias"
        val WIDGET_TAPS = listOf(
            Upstream240.KEY_WIDGET_CLICK to "NOTE_WIDGET_NOTE_TAPPED",
            Upstream240.KEY_LIST_WIDGET_CLICK to "NOTE_LIST_WIDGET_NOTE_TAPPED",
        )
        val UPSTREAM_CONFIGURE_ACTIVITIES = listOf(
            "$PACKAGE.NoteWidgetDarkConfigureActivity",
            "$PACKAGE.NoteWidgetLightConfigureActivity",
        )
        val UPSTREAM_ACTIVITIES = listOf(
            "$PACKAGE.NotesActivity",
            "$PACKAGE.NoteEditorActivity",
            "$PACKAGE.DeepLinkActivity",
        ) + UPSTREAM_CONFIGURE_ACTIVITIES
        val UPSTREAM_RECEIVERS = listOf(
            "$PACKAGE.NoteListWidgetDark",
            "$PACKAGE.NoteListWidgetLight",
            "$PACKAGE.NoteWidgetDark",
            "$PACKAGE.NoteWidgetLight",
        )
        val UPSTREAM_SERVICES = listOf(
            "$PACKAGE.NoteListWidgetDarkService",
            "$PACKAGE.NoteListWidgetLightService",
        )
    }
}
