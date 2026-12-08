package com.automattic.simplenote.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.automattic.simplenote.NotesActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class IntentUtilsTest {
    private val context: Context = mock()
    private val packageManager: PackageManager = mock()

    @Test
    fun missingLauncherFallsBackToNotesActivity() {
        whenever(context.packageName).thenReturn(PACKAGE_NAME)
        whenever(context.packageManager).thenReturn(packageManager)
        whenever(packageManager.getLaunchIntentForPackage(PACKAGE_NAME)).thenReturn(null)

        assertEquals(NotesActivity::class.java.name, IntentUtils.getMainActivityClassName(context))
    }

    @Test
    fun launcherIntentWithoutComponentFallsBackToNotesActivity() {
        val launchIntent: Intent = mock()
        whenever(context.packageName).thenReturn(PACKAGE_NAME)
        whenever(context.packageManager).thenReturn(packageManager)
        whenever(packageManager.getLaunchIntentForPackage(PACKAGE_NAME)).thenReturn(launchIntent)
        whenever(launchIntent.component).thenReturn(null)

        assertEquals(NotesActivity::class.java.name, IntentUtils.getMainActivityClassName(context))
    }

    @Test
    fun availableLauncherClassIsPreserved() {
        val aliasClass = "com.automattic.simplenote.NotesActivitySustainerAlias"
        val launchIntent: Intent = mock()
        val component: ComponentName = mock()
        whenever(context.packageName).thenReturn(PACKAGE_NAME)
        whenever(context.packageManager).thenReturn(packageManager)
        whenever(packageManager.getLaunchIntentForPackage(PACKAGE_NAME)).thenReturn(launchIntent)
        whenever(launchIntent.component).thenReturn(component)
        whenever(component.className).thenReturn(aliasClass)

        assertEquals(aliasClass, IntentUtils.getMainActivityClassName(context))
    }

    companion object {
        private const val PACKAGE_NAME = "com.automattic.simplenote.debug"
    }
}
