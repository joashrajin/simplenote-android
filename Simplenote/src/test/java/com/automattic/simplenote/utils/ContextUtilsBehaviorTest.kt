package com.automattic.simplenote.utils

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.ByteArrayInputStream
import java.io.IOException

class ContextUtilsBehaviorTest {
    @Test
    fun readCssFileReturnsEmptyStringForEmptyAsset() {
        val context = mock(Context::class.java)
        val resources = mock(Resources::class.java)
        val assets = mock(AssetManager::class.java)
        `when`(context.resources).thenReturn(resources)
        `when`(resources.assets).thenReturn(assets)
        `when`(assets.open("empty.css")).thenReturn(ByteArrayInputStream(ByteArray(0)))

        assertEquals("", ContextUtils.readCssFile(context, "empty.css"))
    }

    @Test
    fun readCssFileReturnsNullWhenAssetOpenThrowsIOException() {
        val context = mock(Context::class.java)
        val resources = mock(Resources::class.java)
        val assets = mock(AssetManager::class.java)
        `when`(context.resources).thenReturn(resources)
        `when`(resources.assets).thenReturn(assets)
        `when`(assets.open("missing.css")).thenThrow(IOException("missing"))

        assertNull(ContextUtils.readCssFile(context, "missing.css"))
    }
}
