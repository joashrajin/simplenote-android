package com.automattic.simplenote.utils

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class IntentUtilsAliasedIntentTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun aliasedIntentTargetsTheMainActivityOfThisPackage() {
        val intent = IntentUtils.maybeAliasedIntent(context)

        val component = requireNotNull(intent.component)
        assertEquals(context.packageName, component.packageName)
        assertEquals(IntentUtils.getMainActivityClassName(context), component.className)
    }
}
