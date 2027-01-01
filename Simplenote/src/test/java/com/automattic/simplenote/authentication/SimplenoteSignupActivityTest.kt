package com.automattic.simplenote.authentication

import android.content.Intent
import android.view.MenuItem
import androidx.appcompat.app.ActionBar
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.R
import com.automattic.simplenote.authentication.magiclink.MagicLinkConfirmationFragment
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Pins what SimplenoteSignupActivity sets up in onCreate and how it handles back: the fragment it
 * adds under SIGNUP_FRAGMENT_TAG depending on KEY_IS_LOGIN, the toolbar title and up affordance it
 * derives from that, the backstack listener that retitles the toolbar while resumed, and the two
 * back paths (return to the authentication activity, versus falling through on the magic link
 * confirmation screen).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [35])
class SimplenoteSignupActivityTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Test
    fun defaultLaunchAddsTheSignupFragmentAndTitlesTheToolbarForSignup() {
        val activity = create()
        activity.supportFragmentManager.executePendingTransactions()

        val fragment = activity.supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG)
        assertTrue(fragment is SignupFragment)
        assertEquals(SIGNUP_FRAGMENT_TAG, fragment?.tag)
        assertEquals(R.id.fragment_container, fragment?.id)
        assertEquals(activity.getString(R.string.simperium_button_signup), toolbar(activity).title)
        assertTrue(activity.supportActionBar!!.displayOptions and ActionBar.DISPLAY_HOME_AS_UP != 0)
    }

    @Test
    fun loginExtraAddsTheSignInFragmentAndTitlesTheToolbarForLogin() {
        val activity = create(isLogin = true)
        activity.supportFragmentManager.executePendingTransactions()

        val fragment = activity.supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG)
        assertTrue(fragment is SignInFragment)
        assertEquals(SIGNUP_FRAGMENT_TAG, fragment?.tag)
        assertEquals(activity.getString(R.string.login_screen_title), toolbar(activity).title)
    }

    @Test
    fun homeMenuItemTriggersBackToTheAuthenticationActivityAndFinishes() {
        val activity = resumedActivity()
        val item = mock<MenuItem> { on { itemId } doReturn android.R.id.home }

        assertTrue(activity.onOptionsItemSelected(item))

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(SimplenoteAuthenticationActivity::class.java.name, started?.component?.className)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun backOnTheMagicLinkConfirmationSkipsTheAuthenticationNavigationAndRearmsTheCallback() {
        val activity = resumedActivity()
        activity.supportFragmentManager.executePendingTransactions()
        activity.supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, MagicLinkConfirmationFragment.newInstance(USERNAME), SIGNUP_FRAGMENT_TAG)
            .commitNow()

        activity.onBackPressedDispatcher.onBackPressed()

        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)

        val confirmation = requireNotNull(activity.supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG))
        assertTrue(confirmation is MagicLinkConfirmationFragment)
        activity.supportFragmentManager.beginTransaction().remove(confirmation).commitNow()

        activity.onBackPressedDispatcher.onBackPressed()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(SimplenoteAuthenticationActivity::class.java.name, started?.component?.className)
    }

    @Test
    fun backstackChangeRetitlesTheToolbarForTheMagicLinkConfirmation() {
        val activity = resumedActivity()
        activity.supportFragmentManager.executePendingTransactions()

        activity.supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, MagicLinkConfirmationFragment.newInstance(USERNAME), SIGNUP_FRAGMENT_TAG)
            .addToBackStack(null)
            .commit()
        activity.supportFragmentManager.executePendingTransactions()

        assertEquals(activity.getString(R.string.magic_link_enter_code_title), toolbar(activity).title)
    }

    @Test
    fun theCodeScreenKeepsItsTitleThroughRecreation() {
        val intent = Intent(ApplicationProvider.getApplicationContext(), SimplenoteSignupActivity::class.java)
            .putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, true)
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java, intent).setup()
        controller.get().supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, MagicLinkConfirmationFragment.newInstance(USERNAME), SIGNUP_FRAGMENT_TAG)
            .addToBackStack(null)
            .commit()
        controller.get().supportFragmentManager.executePendingTransactions()

        controller.recreate()
        val recreated = controller.get()

        assertEquals(recreated.getString(R.string.magic_link_enter_code_title), toolbar(recreated).title)
        recreated.onBackPressedDispatcher.onBackPressed()
        recreated.supportFragmentManager.executePendingTransactions()
        assertEquals(recreated.getString(R.string.login_screen_title), toolbar(recreated).title)
    }

    @Test
    fun backOnConfirmationFragmentPopsBackToSignupAndKeepsToolbarSynced() {
        val activity = resumedActivity()
        activity.supportFragmentManager.executePendingTransactions()

        activity.supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, ConfirmationFragment.newInstance(USERNAME, true), SIGNUP_FRAGMENT_TAG)
            .addToBackStack(null)
            .commit()
        activity.supportFragmentManager.executePendingTransactions()

        assertTrue(activity.supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) is ConfirmationFragment)
        assertEquals(activity.getString(R.string.simperium_button_signup), toolbar(activity).title)

        activity.onBackPressedDispatcher.onBackPressed()
        activity.supportFragmentManager.executePendingTransactions()

        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)
        assertTrue(activity.supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) is SignupFragment)
        assertEquals(activity.getString(R.string.simperium_button_signup), toolbar(activity).title)
    }

    @Test
    fun homeMenuItemOnConfirmationFragmentReturnsToSignupFragment() {
        val activity = resumedActivity()
        activity.supportFragmentManager.executePendingTransactions()

        activity.supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, ConfirmationFragment.newInstance(USERNAME, true), SIGNUP_FRAGMENT_TAG)
            .addToBackStack(null)
            .commit()
        activity.supportFragmentManager.executePendingTransactions()

        val item = mock<MenuItem> { on { itemId } doReturn android.R.id.home }
        assertTrue(activity.onOptionsItemSelected(item))
        activity.supportFragmentManager.executePendingTransactions()

        assertNull(shadowOf(activity).nextStartedActivity)
        assertFalse(activity.isFinishing)
        assertTrue(activity.supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) is SignupFragment)
    }

    @Test
    fun pauseRemovesTheBackStackChangedListener() {
        val controller = Robolectric.buildActivity(SimplenoteSignupActivity::class.java)
        val activity = controller.setup().get()
        activity.supportFragmentManager.executePendingTransactions()
        controller.pause()

        activity.supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, MagicLinkConfirmationFragment.newInstance(USERNAME), SIGNUP_FRAGMENT_TAG)
            .addToBackStack(null)
            .commit()
        activity.supportFragmentManager.executePendingTransactions()

        assertEquals(activity.getString(R.string.simperium_button_signup), toolbar(activity).title)
    }

    private fun create(isLogin: Boolean = false): SimplenoteSignupActivity {
        val intent = Intent(ApplicationProvider.getApplicationContext(), SimplenoteSignupActivity::class.java)
        intent.putExtra(SimplenoteSignupActivity.KEY_IS_LOGIN, isLogin)
        return Robolectric.buildActivity(SimplenoteSignupActivity::class.java, intent).create().get()
    }

    private fun resumedActivity(): SimplenoteSignupActivity =
        Robolectric.buildActivity(SimplenoteSignupActivity::class.java).setup().get()

    private fun toolbar(activity: SimplenoteSignupActivity): Toolbar = activity.findViewById(R.id.toolbar)

    private companion object {
        const val SIGNUP_FRAGMENT_TAG = SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG
        const val USERNAME = "user@example.com"
    }
}
