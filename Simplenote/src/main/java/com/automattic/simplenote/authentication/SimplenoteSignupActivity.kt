package com.automattic.simplenote.authentication

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.automattic.simplenote.R
import com.automattic.simplenote.ThemedAppCompatActivity
import com.automattic.simplenote.authentication.magiclink.MagicLinkConfirmationFragment
import com.automattic.simplenote.utils.SystemBarUtils
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class SimplenoteSignupActivity : ThemedAppCompatActivity() {
    private lateinit var toolbar: Toolbar

    private val backStackListener = FragmentManager.OnBackStackChangedListener {
        val fragment = supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG)
        when {
            fragment is SignInFragment -> toolbar.setTitle(R.string.login_screen_title)
            fragment is SignupFragment -> toolbar.setTitle(R.string.simperium_button_signup)
            fragment is MagicLinkConfirmationFragment -> toolbar.setTitle(R.string.magic_link_enter_code_title)
        }
    }

    private val returnToAuthOnBack = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            val fragment = supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG)
            if (fragment is MagicLinkConfirmationFragment) {
                // Old logic doesn't expect a backstack of fragments. This is to fit magic links only.
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
                return
            }
            // This is weird. But see SimplenoteCredentialsActivity for why this is necessary.
            startActivity(Intent(this@SimplenoteSignupActivity, SimplenoteAuthenticationActivity::class.java))
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_signup)
        val isSignUp = !intent.getBooleanExtra(KEY_IS_LOGIN, false)
        initContainer(isSignUp)
        initToolbar(isSignUp)

        // Edge-to-edge comes from ThemedAppCompatActivity; wire this screen's insets.
        SystemBarUtils.applyInsets(
            findViewById(R.id.main),
            toolbar,
            findViewById(R.id.fragment_container)
        )

        onBackPressedDispatcher.addCallback(this, returnToAuthOnBack)
    }

    override fun onPause() {
        super.onPause()
        supportFragmentManager.removeOnBackStackChangedListener(backStackListener)
    }

    override fun onResume() {
        super.onResume()
        supportFragmentManager.addOnBackStackChangedListener(backStackListener)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun initContainer(isSignUp: Boolean) {
        if (supportFragmentManager.findFragmentByTag(SIGNUP_FRAGMENT_TAG) == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, createFragment(isSignUp), SIGNUP_FRAGMENT_TAG)
                .commit()
        }
    }

    private fun initToolbar(isSignUp: Boolean) {
        toolbar = findViewById(com.simperium.R.id.toolbar)
        toolbar.setTitle(if (isSignUp) R.string.simperium_button_signup else R.string.login_screen_title)
        setSupportActionBar(toolbar)

        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
        }
    }

    private fun createFragment(isSignUp: Boolean): Fragment =
        if (isSignUp) SignupFragment() else SignInFragment()

    companion object {
        const val SIGNUP_FRAGMENT_TAG = "signup"

        // Used to differentiate between sign in and sign up in the sign in activity
        const val KEY_IS_LOGIN = "KEY_IS_LOGIN"
    }
}
