package com.automattic.simplenote.authentication

import android.app.Application
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import com.automattic.simplenote.R
import com.automattic.simplenote.authentication.magiclink.MagicLinkConfirmationFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MagicLinkableFragmentTest {
    @Test
    fun loginConfirmationReplacesTheSignInViewAndKeepsBackNavigation() {
        val fragmentManager = mock<FragmentManager>()
        val transaction = mock<FragmentTransaction>()
        whenever(fragmentManager.beginTransaction()).thenReturn(transaction)
        whenever(transaction.add(any<Int>(), any<Fragment>(), any<String>())).thenReturn(transaction)
        whenever(transaction.replace(any<Int>(), any<Fragment>(), any<String>())).thenReturn(transaction)
        whenever(transaction.addToBackStack(null)).thenReturn(transaction)
        whenever(transaction.commit()).thenReturn(1)
        val fragment = spy(TestMagicLinkableFragment())
        doReturn(fragmentManager).whenever(fragment).parentFragmentManager

        fragment.showLoginConfirmation("user@example.com")

        val confirmation = argumentCaptor<Fragment>()
        verify(transaction).replace(
            eq(R.id.fragment_container),
            confirmation.capture(),
            eq(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG),
        )
        assertTrue(confirmation.firstValue is MagicLinkConfirmationFragment)
        assertEquals(
            "user@example.com",
            confirmation.firstValue.requireArguments().getString(MagicLinkConfirmationFragment.PARAM_USERNAME),
        )
        verify(transaction, never()).add(any<Int>(), any<Fragment>(), any<String>())
        verify(transaction).addToBackStack(null)
        verify(transaction).commit()
    }

    @Test
    fun signUpConfirmationReplacesTheSignUpViewAndKeepsBackNavigation() {
        val fragmentManager = mock<FragmentManager>()
        val transaction = mock<FragmentTransaction>()
        whenever(fragmentManager.beginTransaction()).thenReturn(transaction)
        whenever(transaction.add(any<Int>(), any<Fragment>(), any<String>())).thenReturn(transaction)
        whenever(transaction.replace(any<Int>(), any<Fragment>(), any<String>())).thenReturn(transaction)
        whenever(transaction.addToBackStack(anyOrNull())).thenReturn(transaction)
        whenever(transaction.commit()).thenReturn(1)
        val fragment = spy(TestMagicLinkableFragment())
        doReturn(fragmentManager).whenever(fragment).parentFragmentManager

        fragment.showSignUpConfirmation("user@example.com")

        val confirmation = argumentCaptor<Fragment>()
        verify(transaction).replace(
            eq(R.id.fragment_container),
            confirmation.capture(),
            eq(SimplenoteSignupActivity.SIGNUP_FRAGMENT_TAG),
        )
        assertTrue(confirmation.firstValue is ConfirmationFragment)
        assertEquals(
            "user@example.com",
            confirmation.firstValue.requireArguments().getString("CONFIRMATION_EMAIL_KEY"),
        )
        assertTrue(confirmation.firstValue.requireArguments().getBoolean("IS_SIGNUP_KEY"))
        verify(transaction, never()).add(any<Int>(), any<Fragment>(), any<String>())
        verify(transaction).addToBackStack(null)
        verify(transaction).commit()
    }

    private class TestMagicLinkableFragment : MagicLinkableFragment() {
        fun showLoginConfirmation(email: String) = showConfirmationScreen(email, false)

        fun showSignUpConfirmation(email: String) = showConfirmationScreen(email, true)
    }
}
