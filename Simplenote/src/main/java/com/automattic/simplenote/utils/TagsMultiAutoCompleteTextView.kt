package com.automattic.simplenote.utils

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.widget.AdapterView
import android.widget.LinearLayout.LayoutParams
import androidx.appcompat.widget.AppCompatMultiAutoCompleteTextView
import com.automattic.simplenote.R
import com.automattic.simplenote.models.Tag
import com.simperium.client.Bucket

open class TagsMultiAutoCompleteTextView : AppCompatMultiAutoCompleteTextView, AdapterView.OnItemClickListener {
    private var bucketTag: Bucket<Tag>? = null
    private var tagAddedListener: OnTagAddedListener? = null
    private val textWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            layoutParams = if (s.isNotEmpty()) {
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            } else {
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            }
        }

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
        }

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            if (count >= 1 && s[start] == SearchTokenizer.SPACE) {
                saveTagOrShowError(s.toString())
            }
        }
    }

    interface OnTagAddedListener {
        fun onTagAdded(tag: String?)
    }

    constructor(context: Context) : super(context) {
        init()
    }

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        init()
    }

    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle) {
        init()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                saveTagOrShowError(text.toString())
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // The view is null for a suggestion that is not on screen, which a keyboard can still offer.
    override fun onItemClick(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
        notifyTagsChanged()
    }

    open fun init() {
        setOnItemClickListener(this)
        addTextChangedListener(textWatcher)
    }

    open fun notifyTagsChanged() {
        val lexical = text.toString().trim()
        val bucket = bucketTag
        val canonical = if (bucket != null) TagUtils.getCanonicalFromLexical(bucket, lexical) else lexical
        notifyTagsChanged(canonical)
    }

    open fun notifyTagsChanged(tag: String?) {
        tagAddedListener?.onTagAdded(tag)
    }

    private fun saveTagOrShowError(text: String) {
        if (TagUtils.hashTagValid(text)) {
            notifyTagsChanged()
        } else {
            removeTextChangedListener(textWatcher)
            val trimmedText = text.trim()
            setText(trimmedText)
            setSelection(trimmedText.length)
            addTextChangedListener(textWatcher)
            DialogUtils.showDialogWithEmail(context, context.getString(R.string.rename_tag_message_length))
        }
    }

    fun setBucketTag(bucket: Bucket<Tag>?) {
        bucketTag = bucket
    }

    fun setOnTagAddedListener(listener: OnTagAddedListener?) {
        tagAddedListener = listener
    }
}
