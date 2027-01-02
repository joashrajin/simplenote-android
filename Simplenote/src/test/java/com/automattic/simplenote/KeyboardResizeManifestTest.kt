package com.automattic.simplenote

import android.app.Application
import android.content.ComponentName
import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.authentication.SimplenoteSignupActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class KeyboardResizeManifestTest {
    // Before Android 11 a window only hears of the keyboard when it asks to be resized. A Compose screen has no
    // scrolling view for the system to see, so it has to ask in the manifest.
    @Test
    fun composeScreensAskToBeResizedByTheKeyboard() {
        val context = ApplicationProvider.getApplicationContext<Application>()

        val screens = listOf(
            TagsActivity::class.java,
            CollaboratorsActivity::class.java,
            SimplenoteSignupActivity::class.java,
        )
        screens.forEach { screen ->
            val info = context.packageManager.getActivityInfo(ComponentName(context, screen), 0)

            assertEquals(screen.simpleName, SOFT_INPUT_ADJUST_RESIZE, info.softInputMode and SOFT_INPUT_MASK_ADJUST)
        }
    }
}
