package com.automattic.simplenote

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import com.automattic.simplenote.databinding.ActivityTagAddBinding
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.ThemeUtils
import com.automattic.simplenote.viewmodels.AddTagViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class AddTagActivity : AppCompatActivity() {
    private val keyboardHandler = Handler(Looper.getMainLooper())
    private val viewModel: AddTagViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeUtils.setTheme(this)
        super.onCreate(savedInstanceState)

        with(ActivityTagAddBinding.inflate(layoutInflater)) {
            setContentView(root)
            setupLayout()
            setupViews()
            setObservers()

            viewModel.start()

            // This faux-dialog window keeps its Theme.Transparent.Dialog bar appearance;
            // only the IME (keyboard) insets need handling for dialog positioning.
            ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
                val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, imeInsets.bottom)
                insets
            }
        }

    }

    override fun onResume() {
        super.onResume()
        DisplayUtils.disableScreenshotsIfLocked(this)
    }

    override fun onPause() {
        keyboardHandler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun ActivityTagAddBinding.setupViews() {
        title.text = getString(R.string.add_tag)
        tagInput.doAfterTextChanged { s -> viewModel.updateUiState(s.toString()) }
        buttonNegative.setOnClickListener { viewModel.close() }
        buttonPositive.setOnClickListener { viewModel.saveTag() }
    }

    private fun ActivityTagAddBinding.setupLayout() {
        val widthScreen = resources.displayMetrics.widthPixels
        val widthMargin =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 56f, resources.displayMetrics).toInt()
        val widthMaximum =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 312f, resources.displayMetrics).toInt()
        layout.layoutParams.width = widthMaximum.coerceAtMost(widthScreen - widthMargin)
        layout.requestLayout()
        (layout.parent as View).setOnClickListener { viewModel.close() }
        layout.setOnClickListener(null)
    }

    private fun ActivityTagAddBinding.setObservers() {
        // Observe changes in the UI state
        viewModel.uiState.observe(this@AddTagActivity, { (_, errorMsg) ->
            // Validate if the current state has an error
            if (errorMsg != null) {
                tagLayout.error = getString(errorMsg)
                buttonPositive.isEnabled = false
            } else {
                // If there is not an error, enable save button
                tagLayout.error = null
                buttonPositive.isEnabled = true
            }
        })

        viewModel.event.observe(this@AddTagActivity, { event: AddTagViewModel.Event? ->
            keyboardHandler.removeCallbacksAndMessages(null)
            when (event) {
                AddTagViewModel.Event.START -> {
                    buttonPositive.isEnabled = false
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        keyboardHandler.postDelayed(
                            {
                                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                    tagInput.requestFocus()
                                    DisplayUtils.showKeyboard(tagInput)
                                }
                            },
                            KEYBOARD_DELAY_MS
                        )
                    }
                }
                AddTagViewModel.Event.CLOSE -> finishAfterTransition()
                AddTagViewModel.Event.FINISH -> {
                    HapticFeedbackUtils.performConfirm(root)
                    DisplayUtils.hideKeyboard(tagInput)
                    setResult(RESULT_OK)
                    finishAfterTransition()
                }
                AddTagViewModel.Event.SHOW_ERROR -> {
                    HapticFeedbackUtils.performReject(root)
                    DisplayUtils.hideKeyboard(tagInput)
                    showDialogError()
                }
                else -> {} // Do nothing
            }
        })
    }

    private fun showDialogError() {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.error)
            .setMessage(
                HtmlCompat.fromHtml(
                    String.format(
                        getString(R.string.dialog_tag_error_message),
                        getString(R.string.dialog_tag_error_message_email),
                        "<span style=\"color:#",
                        Integer.toHexString(
                            ThemeUtils.getColorFromAttribute(
                                this,
                                R.attr.colorAccent
                            ) and 0xffffff
                        ),
                        "\">",
                        "</span>"
                    ),
                    HtmlCompat.FROM_HTML_MODE_LEGACY
                )
            )
            .setPositiveButton(android.R.string.ok, null)
            .create()
            .apply {
                window?.let { DisplayUtils.disableScreenshotsIfLocked(it) }
                show()
            }

        dialog.findViewById<TextView>(android.R.id.message)?.movementMethod = LinkMovementMethod.getInstance()
    }

    companion object {
        internal const val KEYBOARD_DELAY_MS = 300L
    }
}
