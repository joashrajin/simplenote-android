package com.automattic.simplenote

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentFactory
import com.automattic.simplenote.utils.ThemeUtils
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShortcutDialogFragmentTest {
    private val controllers = mutableListOf<ActivityController<AppCompatActivity>>()

    @After
    fun tearDown() {
        controllers.forEach { it.close() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun buildActivity(): ActivityController<AppCompatActivity> =
        Robolectric.buildActivity(AppCompatActivity::class.java).also { controllers.add(it) }

    @Test
    fun defaultFactoryCanInstantiateFragment() {
        val fragment = instantiate()

        assertTrue(fragment is ShortcutDialogFragment)
    }

    @Test
    fun previewArgumentSurvivesSavedArgumentTransfer() {
        val original = ShortcutDialogFragment.newInstance(true)
        val restored = instantiate()

        restored.arguments = Bundle(original.requireArguments())

        assertTrue(restored.requireArguments().getBoolean("ARG_IS_PREVIEW"))
    }

    @Test
    fun showShortcutsSkipsWhenActivityIsFinishing() {
        val controller = buildActivity()
        controller.get().setTheme(ThemeUtils.getStyle(controller.get()))
        val activity = controller.setup().get()
        activity.finish()

        ShortcutDialogFragment.showShortcuts(activity, false)

        assertNull(activity.supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG))
    }

    @Test
    fun showShortcutsSkipsWhenFragmentManagerStateIsSaved() {
        val controller = buildActivity()
        controller.get().setTheme(ThemeUtils.getStyle(controller.get()))
        val activity = controller.setup().get()
        controller.pause().stop().saveInstanceState(Bundle())

        ShortcutDialogFragment.showShortcuts(activity, true)

        assertNull(activity.supportFragmentManager.findFragmentByTag(ShortcutDialogFragment.DIALOG_TAG))
    }

    @Test
    fun onCreateDialogHandlesMissingArgumentsWithoutCrashing() {
        val controller = buildActivity()
        controller.get().setTheme(ThemeUtils.getStyle(controller.get()))
        val activity = controller.setup().get()
        val fragment = ShortcutDialogFragment()

        fragment.showNow(activity.supportFragmentManager, ShortcutDialogFragment.DIALOG_TAG)

        assertNotNull(fragment.dialog)
    }

    private fun instantiate() = FragmentFactory().instantiate(
        ShortcutDialogFragment::class.java.classLoader!!,
        ShortcutDialogFragment::class.java.name,
    )
}
