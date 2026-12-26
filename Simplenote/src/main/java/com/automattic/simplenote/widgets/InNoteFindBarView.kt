package com.automattic.simplenote.widgets

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.automattic.simplenote.R

class InNoteFindBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface Listener {
        fun onQueryChanged(query: String)
        fun onPreviousClicked()
        fun onNextClicked()
        fun onCloseClicked()
    }

    val queryInput: EditText
    val matchCountText: TextView
    val previousButton: ImageButton
    val nextButton: ImageButton
    val closeButton: ImageButton

    private var listener: Listener? = null
    private var suppressQueryCallback = false

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusable = true
        elevation = resources.getDimension(R.dimen.elevation_bar)
        LayoutInflater.from(context).inflate(R.layout.view_in_note_find_bar, this, true)

        queryInput = findViewById(R.id.find_query_input)
        matchCountText = findViewById(R.id.find_match_count)
        previousButton = findViewById(R.id.button_previous)
        nextButton = findViewById(R.id.button_next)
        closeButton = findViewById(R.id.button_close_find)

        // The controller restores the query. The view restoring it too would start the search over.
        queryInput.isSaveEnabled = false
        queryInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (!suppressQueryCallback) {
                    listener?.onQueryChanged(s?.toString().orEmpty())
                }
            }
        })

        queryInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                listener?.onNextClicked()
                true
            } else {
                false
            }
        }

        queryInput.setOnKeyListener { _, keyCode, event ->
            when (keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        if (event.isShiftPressed) {
                            listener?.onPreviousClicked()
                        } else {
                            listener?.onNextClicked()
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_ESCAPE -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        listener?.onCloseClicked()
                    }
                    true
                }
                else -> false
            }
        }

        previousButton.setOnClickListener { listener?.onPreviousClicked() }
        previousButton.setOnLongClickListener { view ->
            showButtonTooltip(view, R.string.previous)
        }

        nextButton.setOnClickListener { listener?.onNextClicked() }
        nextButton.setOnLongClickListener { view ->
            showButtonTooltip(view, R.string.next)
        }

        closeButton.setOnClickListener { listener?.onCloseClicked() }
        closeButton.setOnLongClickListener { view ->
            showButtonTooltip(view, R.string.close_find_bar)
        }

        updateMatchStatus(0, 0)
    }

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun setQuerySilently(query: String) {
        if (queryInput.text?.toString() == query) {
            return
        }
        suppressQueryCallback = true
        queryInput.setText(query)
        queryInput.setSelection(query.length)
        suppressQueryCallback = false
    }

    fun getQuery(): String = queryInput.text?.toString().orEmpty()

    fun updateMatchStatus(currentOneBased: Int, total: Int) {
        val displayCurrent = if (total > 0) currentOneBased.coerceIn(1, total) else 0
        matchCountText.text = context.getString(R.string.find_match_count, displayCurrent, total)
        val canNavigate = total > 1
        previousButton.isEnabled = canNavigate
        nextButton.isEnabled = canNavigate
    }

    fun focusQueryInput(showKeyboard: Boolean = true) {
        queryInput.requestFocus()
        queryInput.setSelection(queryInput.text?.length ?: 0)
        if (showKeyboard) {
            queryInput.post {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(queryInput, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun showButtonTooltip(view: View, labelRes: Int): Boolean {
        if (view.isHapticFeedbackEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        Toast.makeText(context, context.getString(labelRes), Toast.LENGTH_SHORT).show()
        return true
    }
}
