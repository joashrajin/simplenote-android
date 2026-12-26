package com.automattic.simplenote.utils

import android.app.Application
import android.os.Looper
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UndoBarWaitingTest {
    @Test
    fun anUndoThatWaitsForTheLastOneToGoIsStillShownAfterACollection() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).also {
            it.get().setTheme(com.google.android.material.R.style.Theme_Material3_Light)
        }.setup().get()
        val content = FrameLayout(activity).also(activity::setContentView)
        val shown = { activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text }
        val controller = UndoBarController(null)
        val looper = shadowOf(Looper.getMainLooper())
        controller.showUndoBar(content, "first")
        looper.idle()
        assertEquals("first", shown())

        controller.showUndoBar(content, "second")
        // Messages in the main thread's queue hold it at first, and nothing does while the first one goes.
        while (!looper.isIdle) {
            looper.runOneTask()
            collectGarbage()
        }

        assertEquals("second", shown())
    }

    private fun collectGarbage() {
        val collected = WeakReference(Any())
        while (collected.get() != null) {
            System.gc()
            Thread.sleep(10)
        }
    }
}
