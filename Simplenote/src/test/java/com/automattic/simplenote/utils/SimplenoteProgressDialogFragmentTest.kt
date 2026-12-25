package com.automattic.simplenote.utils

import android.app.Application
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.automattic.simplenote.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * Magic-link and delete-account flows dismiss this dialog from network callbacks, which can land
 * after the host saved its state (app backgrounded) or was destroyed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SimplenoteProgressDialogFragmentTest {
    @Test
    fun dismissAfterStateSaveRemovesDialogWithoutThrowing() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager
        val dialog = SimplenoteProgressDialogFragment.newInstance("Loading")
        dialog.showNow(fragmentManager, SimplenoteProgressDialogFragment.TAG)

        controller.saveInstanceState(Bundle())

        assertTrue(fragmentManager.isStateSaved)
        dialog.dismiss()
        fragmentManager.executePendingTransactions()
        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun dismissImmediatelyAfterShowRemovesPendingDialog() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager
        val dialog = SimplenoteProgressDialogFragment.newInstance("Loading")
        dialog.show(fragmentManager, SimplenoteProgressDialogFragment.TAG)

        dialog.dismiss()
        fragmentManager.executePendingTransactions()

        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun dismissAfterHostDestroyedDoesNotThrow() {
        val controller = launchHost()
        val dialog = SimplenoteProgressDialogFragment.newInstance("Loading")
        dialog.showNow(controller.get().supportFragmentManager, SimplenoteProgressDialogFragment.TAG)

        controller.pause().stop().destroy()

        dialog.dismiss()
    }

    @Test
    fun restoreAfterDismissWhileStateSavedDoesNotBringDialogBack() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager
        val dialog = SimplenoteProgressDialogFragment.newInstance("Loading")
        dialog.showNow(fragmentManager, SimplenoteProgressDialogFragment.TAG)

        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState)
        dialog.dismiss()
        fragmentManager.executePendingTransactions()
        controller.destroy()

        val restored = launchHost(savedState)
        restored.get().supportFragmentManager.executePendingTransactions()
        assertNull(restored.get().supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun configChangeKeepsDialogVisibleAfterRecreation() {
        val controller = launchHost()
        val dialog = SimplenoteProgressDialogFragment.newInstance("Loading")
        dialog.showNow(controller.get().supportFragmentManager, SimplenoteProgressDialogFragment.TAG)

        controller.recreate()

        val fragmentManager = controller.get().supportFragmentManager
        fragmentManager.executePendingTransactions()
        val recreated = fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG)
            as? SimplenoteProgressDialogFragment
        assertNotNull(recreated)
        assertNotSame(dialog, recreated)
        assertNotNull(recreated!!.dialog)
        assertTrue(recreated.dialog!!.isShowing)
        assertEquals("Loading", recreated.dialog!!.findViewById<TextView>(R.id.message).text.toString())
    }

    @Test
    fun processDeathRestorationDismissesProgressDialog() {
        val controller = launchHost()
        val dialog = SimplenoteProgressDialogFragment.newInstance("Loading")
        dialog.showNow(controller.get().supportFragmentManager, SimplenoteProgressDialogFragment.TAG)

        val savedState = Bundle()
        controller.pause().stop().saveInstanceState(savedState).destroy()

        val restored = launchHost(savedState)
        restored.get().supportFragmentManager.executePendingTransactions()
        assertNull(restored.get().supportFragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun dialogShowsTheMessageAndProgressBar() {
        val controller = launchHost()
        val dialog = SimplenoteProgressDialogFragment.newInstance("Loading")
        dialog.showNow(controller.get().supportFragmentManager, SimplenoteProgressDialogFragment.TAG)

        val dialogView = dialog.dialog!!
        assertNotNull(dialogView.findViewById<View>(R.id.message))
        assertNotNull(dialogView.findViewById<View>(android.R.id.progress))
        assertEquals("Loading", dialogView.findViewById<TextView>(R.id.message).text.toString())
    }

    @Test
    fun companionShowDisplaysUnstyledDialog() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager

        val shown = SimplenoteProgressDialogFragment.show(fragmentManager, "Signing in")
        fragmentManager.executePendingTransactions()

        assertNotNull(shown)
        assertEquals(0, shown!!.theme)
        assertSame(shown, fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
        assertTrue(shown.dialog!!.isShowing)
        assertEquals("Signing in", shown.dialog!!.findViewById<TextView>(R.id.message).text.toString())
    }

    @Test
    fun companionShowAppliesStyleAndThemeWhenProvided() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager

        val shown = SimplenoteProgressDialogFragment.show(
            fragmentManager = fragmentManager,
            message = "Signing up",
            style = DialogFragment.STYLE_NO_TITLE,
            theme = R.style.Simperium,
            skipIfShowing = true
        )
        fragmentManager.executePendingTransactions()

        assertNotNull(shown)
        assertEquals(R.style.Simperium, shown!!.theme)
        assertTrue(shown.dialog!!.isShowing)
        assertEquals("Signing up", shown.dialog!!.findViewById<TextView>(R.id.message).text.toString())
    }

    @Test
    fun companionShowWithSkipIfShowingDoesNotStackDuplicate() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager

        val first = SimplenoteProgressDialogFragment.show(
            fragmentManager = fragmentManager,
            message = "First",
            style = DialogFragment.STYLE_NO_TITLE,
            theme = R.style.Simperium,
            skipIfShowing = true
        )
        fragmentManager.executePendingTransactions()

        val second = SimplenoteProgressDialogFragment.show(
            fragmentManager = fragmentManager,
            message = "Second",
            style = DialogFragment.STYLE_NO_TITLE,
            theme = R.style.Simperium,
            skipIfShowing = true
        )
        fragmentManager.executePendingTransactions()

        assertSame(first, second)
        val dialogs = fragmentManager.fragments.filterIsInstance<SimplenoteProgressDialogFragment>()
        assertEquals(1, dialogs.size)
        assertEquals("First", dialogs.single().dialog!!.findViewById<TextView>(R.id.message).text.toString())
    }

    @Test
    fun companionDismissWhenTagAbsentIsNoOp() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager

        SimplenoteProgressDialogFragment.dismiss(fragmentManager)
        fragmentManager.executePendingTransactions()

        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun companionDismissWhenDifferentFragmentAtTagDoesNotThrowOrRemoveIt() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager
        val otherFragment = Fragment()
        fragmentManager.beginTransaction()
            .add(otherFragment, SimplenoteProgressDialogFragment.TAG)
            .commitNow()

        SimplenoteProgressDialogFragment.dismiss(fragmentManager)
        fragmentManager.executePendingTransactions()

        assertSame(otherFragment, fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun companionDismissImmediatelyAfterShowRemovesPendingDialog() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager

        SimplenoteProgressDialogFragment.show(fragmentManager, "Deleting")
        SimplenoteProgressDialogFragment.dismiss(fragmentManager)
        fragmentManager.executePendingTransactions()

        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun companionDismissAfterConfigChangeRemovesRecreatedDialog() {
        val controller = launchHost()
        SimplenoteProgressDialogFragment.show(controller.get().supportFragmentManager, "Loading")
        controller.get().supportFragmentManager.executePendingTransactions()

        controller.recreate()

        val recreatedManager = controller.get().supportFragmentManager
        recreatedManager.executePendingTransactions()
        assertNotNull(recreatedManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))

        SimplenoteProgressDialogFragment.dismiss(recreatedManager)
        recreatedManager.executePendingTransactions()

        assertNull(recreatedManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    @Test
    fun companionDismissAfterStateSaveRemovesDialogWithoutThrowing() {
        val controller = launchHost()
        val fragmentManager = controller.get().supportFragmentManager
        SimplenoteProgressDialogFragment.show(fragmentManager, "Loading")
        fragmentManager.executePendingTransactions()

        controller.saveInstanceState(Bundle())
        assertTrue(fragmentManager.isStateSaved)

        SimplenoteProgressDialogFragment.dismiss(fragmentManager)
        fragmentManager.executePendingTransactions()

        assertNull(fragmentManager.findFragmentByTag(SimplenoteProgressDialogFragment.TAG))
    }

    private fun launchHost(savedState: Bundle? = null): ActivityController<AppCompatActivity> {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_Simplestyle)
        return if (savedState == null) controller.setup() else controller.setup(savedState)
    }
}
