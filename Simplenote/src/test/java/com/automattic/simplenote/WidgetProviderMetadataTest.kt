package com.automattic.simplenote

import android.app.Application
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.res.TypedArray
import android.util.AttributeSet
import android.util.TypedValue
import android.util.Xml
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.annotation.XmlRes
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WidgetProviderMetadataTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun noteWidgetLightMetadata() {
        assertProviderMetadata(
            xmlRes = R.xml.note_widget_info_light,
            expectedDescription = R.string.note_widget_description,
            expectedInitialLayout = R.layout.note_widget_light,
            expectedPreviewImage = R.drawable.note_widget_preview_light,
            expectedPreviewLayout = R.layout.note_widget_preview_light,
            expectedMinWidthRes = R.dimen.cell_widget,
            expectedMinHeightRes = R.dimen.cell_widget,
            expectedTargetCellWidth = 2,
            expectedTargetCellHeight = 2,
            expectedMaxResizeWidthDp = 530f,
            expectedMaxResizeHeightDp = 530f,
            expectedConfigure = NoteWidgetLightConfigureActivity::class.java.name,
            expectedWidgetFeatures = AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE
        )
    }

    @Test
    fun noteWidgetDarkMetadata() {
        assertProviderMetadata(
            xmlRes = R.xml.note_widget_info_dark,
            expectedDescription = R.string.note_widget_description,
            expectedInitialLayout = R.layout.note_widget_dark,
            expectedPreviewImage = R.drawable.note_widget_preview_dark,
            expectedPreviewLayout = R.layout.note_widget_preview_dark,
            expectedMinWidthRes = R.dimen.cell_widget,
            expectedMinHeightRes = R.dimen.cell_widget,
            expectedTargetCellWidth = 2,
            expectedTargetCellHeight = 2,
            expectedMaxResizeWidthDp = 530f,
            expectedMaxResizeHeightDp = 530f,
            expectedConfigure = NoteWidgetDarkConfigureActivity::class.java.name,
            expectedWidgetFeatures = AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE
        )
    }

    @Test
    fun noteListWidgetLightMetadata() {
        assertProviderMetadata(
            xmlRes = R.xml.note_list_widget_info_light,
            expectedDescription = R.string.note_list_widget_description,
            expectedInitialLayout = R.layout.note_list_widget_light_default,
            expectedPreviewImage = R.drawable.note_list_widget_preview_light,
            expectedPreviewLayout = R.layout.note_list_widget_preview_light,
            expectedMinWidthRes = R.dimen.cell_widget_double,
            expectedMinHeightRes = R.dimen.cell_widget,
            expectedTargetCellWidth = 4,
            expectedTargetCellHeight = 3,
            expectedMaxResizeWidthDp = 530f,
            expectedMaxResizeHeightDp = 530f,
            expectedConfigure = null,
            expectedWidgetFeatures = 0
        )
    }

    @Test
    fun noteListWidgetDarkMetadata() {
        assertProviderMetadata(
            xmlRes = R.xml.note_list_widget_info_dark,
            expectedDescription = R.string.note_list_widget_description,
            expectedInitialLayout = R.layout.note_list_widget_dark_default,
            expectedPreviewImage = R.drawable.note_list_widget_preview_dark,
            expectedPreviewLayout = R.layout.note_list_widget_preview_dark,
            expectedMinWidthRes = R.dimen.cell_widget_double,
            expectedMinHeightRes = R.dimen.cell_widget,
            expectedTargetCellWidth = 4,
            expectedTargetCellHeight = 3,
            expectedMaxResizeWidthDp = 530f,
            expectedMaxResizeHeightDp = 530f,
            expectedConfigure = null,
            expectedWidgetFeatures = 0
        )
    }

    @Test
    fun previewLayoutsInflateAsRemoteViewsAndAvoidAppNamespace() {
        val layouts = listOf(
            R.layout.note_widget_preview_light,
            R.layout.note_widget_preview_dark,
            R.layout.note_list_widget_preview_light,
            R.layout.note_list_widget_preview_dark
        )

        for (layoutRes in layouts) {
            val inflated = RemoteViews(context.packageName, layoutRes).apply(context, FrameLayout(context))
            assertNotNull(inflated)
            val textViews = collectTextViews(inflated)
            assertTrue("expected non-empty preview text views", textViews.isNotEmpty())
            assertTrue("preview TextViews must render non-blank text", textViews.all { it.text.isNotBlank() })
            assertPreviewXmlUsesFrameworkAttributes(layoutRes)
        }
    }

    private fun assertProviderMetadata(
        @XmlRes xmlRes: Int,
        @StringRes expectedDescription: Int,
        @LayoutRes expectedInitialLayout: Int,
        @DrawableRes expectedPreviewImage: Int,
        @LayoutRes expectedPreviewLayout: Int,
        expectedMinWidthRes: Int,
        expectedMinHeightRes: Int,
        expectedTargetCellWidth: Int,
        expectedTargetCellHeight: Int,
        expectedMaxResizeWidthDp: Float,
        expectedMaxResizeHeightDp: Float,
        expectedConfigure: String?,
        expectedWidgetFeatures: Int
    ) {
        val parser = context.resources.getXml(xmlRes)
        try {
            var eventType = parser.eventType
            while (eventType != XmlPullParser.START_TAG && eventType != XmlPullParser.END_DOCUMENT) {
                eventType = parser.next()
            }
            assertEquals("appwidget-provider", parser.name)
            val attrs = Xml.asAttributeSet(parser)

            val descriptionRes = readResourceId(attrs, android.R.attr.description)
            assertEquals(expectedDescription, descriptionRes)
            assertTrue(context.getString(descriptionRes).isNotBlank())

            assertEquals(expectedInitialLayout, readResourceId(attrs, android.R.attr.initialLayout))
            assertEquals(expectedPreviewImage, readResourceId(attrs, android.R.attr.previewImage))
            assertEquals(expectedPreviewLayout, readResourceId(attrs, android.R.attr.previewLayout))
            assertEquals(expectedMinWidthRes, readResourceId(attrs, android.R.attr.minWidth))
            assertEquals(expectedMinHeightRes, readResourceId(attrs, android.R.attr.minHeight))
            assertEquals(expectedTargetCellWidth, readInt(attrs, android.R.attr.targetCellWidth))
            assertEquals(expectedTargetCellHeight, readInt(attrs, android.R.attr.targetCellHeight))
            assertDimensionDp(expectedMaxResizeWidthDp, attrs, android.R.attr.maxResizeWidth)
            assertDimensionDp(expectedMaxResizeHeightDp, attrs, android.R.attr.maxResizeHeight)
            assertEquals(expectedWidgetFeatures, readInt(attrs, android.R.attr.widgetFeatures))

            val configure = readAttr(attrs, android.R.attr.configure) { it.getString(0) }
            if (expectedConfigure == null) {
                assertNull(configure)
            } else {
                assertEquals(expectedConfigure, configure)
            }
        } finally {
            parser.close()
        }
    }

    private fun readResourceId(attrs: AttributeSet, @AttrRes attr: Int): Int =
        readAttr(attrs, attr) { it.getResourceId(0, 0) }

    private fun readInt(attrs: AttributeSet, @AttrRes attr: Int): Int =
        readAttr(attrs, attr) { it.getInt(0, 0) }

    private fun assertDimensionDp(expectedDp: Float, attrs: AttributeSet, @AttrRes attr: Int) {
        val value = TypedValue()
        val hasValue = readAttr(attrs, attr) { it.getValue(0, value) }
        assertTrue("missing dimension attribute", hasValue)
        assertEquals(TypedValue.TYPE_DIMENSION, value.type)
        assertEquals(TypedValue.COMPLEX_UNIT_DIP, value.complexUnit)
        assertEquals(expectedDp, TypedValue.complexToFloat(value.data), 0.01f)
    }

    private fun <T> readAttr(attrs: AttributeSet, @AttrRes attr: Int, block: (TypedArray) -> T): T {
        val array = context.obtainStyledAttributes(attrs, intArrayOf(attr))
        return try {
            block(array)
        } finally {
            array.recycle()
        }
    }

    private fun assertPreviewXmlUsesFrameworkAttributes(@LayoutRes layoutRes: Int) {
        val parser = context.resources.getLayout(layoutRes)
        try {
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    var hasAndroidTint = false
                    for (i in 0 until parser.attributeCount) {
                        val namespace = parser.getAttributeNamespace(i)
                        val name = parser.getAttributeName(i)
                        assertTrue(
                            "Preview layout must not use app: attributes ($name)",
                            namespace != APP_NAMESPACE
                        )
                        if (namespace == ANDROID_NAMESPACE && name == "tint") {
                            hasAndroidTint = true
                        }
                    }
                    if (parser.name == "ImageView") {
                        assertTrue("Preview ImageView must use android:tint", hasAndroidTint)
                    }
                }
                eventType = parser.next()
            }
        } finally {
            parser.close()
        }
    }

    private fun collectTextViews(view: View): List<TextView> = buildList {
        if (view is TextView) {
            add(view)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                addAll(collectTextViews(view.getChildAt(i)))
            }
        }
    }

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
        const val APP_NAMESPACE = "http://schemas.android.com/apk/res-auto"
    }
}
