package com.automattic.simplenote.widgets

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.DynamicLayout
import android.text.Editable
import android.text.InputFilter
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ImageSpan
import android.util.AttributeSet
import android.view.ActionMode
import android.view.DragEvent
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewParent
import android.view.ViewTreeObserver
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.AdapterView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.AppCompatMultiAutoCompleteTextView
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.automattic.simplenote.R
import com.automattic.simplenote.analytics.AnalyticsTracker
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AppLog
import com.automattic.simplenote.utils.ChecklistUtils
import com.automattic.simplenote.utils.DisplayUtils
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.HapticFeedbackUtils
import com.automattic.simplenote.utils.LinkTokenizer
import com.automattic.simplenote.utils.LongLines
import com.automattic.simplenote.utils.SimplenoteLinkify
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_ID
import com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX
import com.automattic.simplenote.utils.ThemeUtils
import com.simperium.client.Bucket
import java.util.Locale
import java.util.regex.Pattern

open class SimplenoteEditText : AppCompatMultiAutoCompleteTextView, AdapterView.OnItemClickListener {
    companion object {
        private val INTERNOTE_LINK_PATTERN_EDIT: Pattern =
            Pattern.compile("([^]]*)(]\\(" + SIMPLENOTE_LINK_PREFIX + SIMPLENOTE_LINK_ID + "\\))")
        private val INTERNOTE_LINK_PATTERN_FULL: Pattern =
            Pattern.compile("(?s)(.)*(\\[)" + INTERNOTE_LINK_PATTERN_EDIT)
        private const val CHECKBOX_LENGTH = 2 // one ClickableSpan character + one space character
        private const val MAX_SAFE_LINE_WINDOW = 2048
        internal const val MAX_INTERNOTE_LINK_TOKEN_LENGTH = Note.MAX_TITLE_LINE_CHARS
        private val CHECKLIST_PREFIX_PATTERN: Pattern = Pattern.compile("^\\s*-[ \\t]+$")
        private const val CHECKLIST_ICON_HOLD_MILLIS = 1000L
        private const val CHECKLIST_ICON_BULK_CHANGE = 64

        /**
         * After an insertion, SpannableStringBuilder does not sort its spans again until a span is added or removed.
         * Until then, the replace() calls that convert checklists can miss the TextWatcher of the DynamicLayout, which
         * then keeps line offsets beyond the end of the text and crashes the next draw (#1914). Adding and removing a
         * span sorts the spans again. A span at the end of the text is added at the end of the span array, so only the
         * spans that are out of order move.
         */
        @JvmStatic
        private fun sortSpans(editable: Editable) {
            val marker = Any()
            editable.setSpan(marker, editable.length, editable.length, Spanned.SPAN_POINT_POINT)
            editable.removeSpan(marker)
        }
    }

    private var mTokenizer: LinkTokenizer? = null
    private var mSkipNextItemClick = false
    private var mChecklistAccessibilityHelper: ChecklistAccessibilityHelper? = null

    // Null while the TextView constructor sets the initial text and before Kotlin initializes this property.
    private val mChecklistUndoKeeper: ChecklistUndoKeeper? = ChecklistUndoKeeper()
    private var mSelectionMenu: ActionMode? = null
    private var mIsUndoingOrRedoing = false
    private var mIsSettingText = false
    private var mTextToHold: String? = null

    /**
     * The text of a note that is too long to lay out, see [LongLines]. The editor holds it here and shows none of it,
     * so that whatever reads the editor, a save above all, gets exactly what was put in.
     */
    var heldText: String? = null
        private set

    // Nullable because TextView's constructor calls onSelectionChanged before this field is assigned.
    private val listeners: MutableList<OnSelectionChangedListener?>?
    private var mOnCheckboxToggledListener: OnCheckboxToggledListener? = null
    private var mOnChecklistErrorListener: OnChecklistErrorListener? = null
    private var mHasReportedChecklistException = false
    private var mIsConvertingChecklists = false
    private var mHasReportedLayoutOutOfSync = false
    private var mFollowingCursor = false
    private var mKeepScrollPosition = false
    private var mCursorScrollOwed = false
    private var mFollowCursorAtIconUpdate = false
    private var mChecklistIconWindow: ChecklistIconWindow? = null
    private var mChecklistViewTreeObserver: ViewTreeObserver? = null
    private var mChecklistIconWindowUpdateQueued = false
    private val mChecklistIconWindowHandler = Handler(Looper.getMainLooper())
    private var mChecklistIconWindowUpdate: Runnable? = null
    private val mChecklistScrollListener =
        ViewTreeObserver.OnScrollChangedListener { scheduleChecklistIconWindowUpdate() }
    private val mChecklistViewportListener =
        View.OnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (bottom - top != oldBottom - oldTop || right - left != oldRight - oldLeft) {
                // A keyboard opening over a cursor that was in view has to bring it back. The editor is not measured
                // again for that, so the update below does it.
                if (isCursorInView(view as NestedScrollView, oldBottom - oldTop)) {
                    mFollowCursorAtIconUpdate = true
                    mKeepScrollPosition = false
                }
                scheduleChecklistIconWindowUpdate()
            }
        }
    // A scroll view keeps a touch to itself while it is scrolling, and takes the ones beside the editor, so the editor
    // hears of neither. Either way the user has taken over from a scroll to the cursor.
    private val mChecklistViewportTouchListener = View.OnTouchListener { _, _ ->
        stopFollowingCursor()
        false
    }
    private val mChecklistViewportWheelListener = View.OnGenericMotionListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            stopFollowingCursor()
        }
        false
    }
    private var mChecklistViewport: View? = null
    private var mChecklistIconPinnedLimit = -1
    private var mChecklistIconWindowPendingLayout = false
    // Checklists converted under a layout and left without an icon, until the next update has seen them.
    private var mChecklistIconsLeftOut = 0
    private val mReleaseChecklistIconHold = Runnable {
        mChecklistIconPinnedLimit = -1
        scheduleChecklistIconWindowUpdate()
    }

    // The system's copy closes the selection menu, which is only ever handed to this callback.
    init {
        customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                mSelectionMenu = mode
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false

            override fun onDestroyActionMode(mode: ActionMode) {
                mSelectionMenu = null
            }
        }
    }

    override fun enoughToFilter(): Boolean {
        val text: Editable? = text
        if (text == null || text.length == 0) {
            return false
        }

        val end = selectionEnd
        if (end < 0 || end > text.length) {
            return false
        }

        val tokenizer = mTokenizer ?: return false

        val nextNewline = TextUtils.indexOf(text, '\n', end)
        val maxLineEnd = if (nextNewline >= 0) nextNewline else text.length
        val windowEnd = Math.min(maxLineEnd, end + MAX_SAFE_LINE_WINDOW)
        val substringCursor = text.subSequence(end, windowEnd)
        val matcherEdit = INTERNOTE_LINK_PATTERN_EDIT.matcher(substringCursor)

        // When an internote link title is being edited, don't show an autocomplete popup.
        if (matcherEdit.lookingAt()) {
            val substringEdit = substringCursor.subSequence(0, matcherEdit.end())
            val matcherFull = INTERNOTE_LINK_PATTERN_FULL.matcher(substringEdit)

            if (!matcherFull.lookingAt()) {
                return false
            }
        }

        val start = tokenizer.findTokenStart(text, end)
        val tokenLength = end - start
        if (!isValidLinkTokenSpan(text, start, end) ||
            tokenLength < 1 ||
            tokenLength > MAX_INTERNOTE_LINK_TOKEN_LENGTH
        ) {
            return false
        }

        if (isChecklistPattern(text, start, end)) {
            return false
        }

        return true
    }

    override fun replaceText(text: CharSequence?) {
        val editable = getText()
        val tokenizer = mTokenizer
        val end = selectionEnd
        if (editable == null || tokenizer == null || end <= 0 || end > editable.length) {
            mSkipNextItemClick = true
            return
        }

        val start = tokenizer.findTokenStart(editable, end)
        if (!isValidLinkTokenSpan(editable, start, end)) {
            mSkipNextItemClick = true
            return
        }

        mSkipNextItemClick = false
        super.replaceText(text)
    }

    private fun isValidLinkTokenSpan(text: CharSequence, start: Int, end: Int): Boolean {
        if (start <= 0 || start > end || end > text.length || text[start - 1] != '[') {
            return false
        }
        var backslashes = 0
        var escapeIndex = start - 2
        while (escapeIndex >= 0 && text[escapeIndex] == '\\') {
            backslashes++
            escapeIndex--
        }
        if (backslashes % 2 == 1) {
            return false
        }
        for (i in start until end) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r' || ch == ']') {
                return false
            }
        }
        return true
    }

    private fun isChecklistPattern(text: CharSequence, tokenStart: Int, tokenEnd: Int): Boolean {
        val token = text.subSequence(tokenStart, tokenEnd)
        val isChecklistToken = token.isBlank() ||
            (token.length == 1 && (token[0] == 'x' || token[0] == 'X'))
        if (!isChecklistToken) {
            return false
        }

        val bracketIndex = tokenStart - 1
        var lineStart = bracketIndex
        while (lineStart > 0 && text[lineStart - 1] != '\n' && text[lineStart - 1] != '\r') {
            lineStart--
        }
        val prefix = text.subSequence(lineStart, bracketIndex)
        return CHECKLIST_PREFIX_PATTERN.matcher(prefix).matches()
    }

    fun interface OnCheckboxToggledListener {
        fun onCheckboxToggled()
    }

    fun interface OnChecklistErrorListener {
        fun onChecklistError(error: Throwable)
    }

    fun interface OnUndoRedoStateChangedListener {
        fun onUndoRedoStateChanged(canUndo: Boolean, canRedo: Boolean)
    }

    constructor(context: Context) : super(context) {
        listeners = ArrayList()
        setLinkTokenizer()
    }

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        listeners = ArrayList()
        setLinkTokenizer()
    }

    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle) {
        listeners = ArrayList()
        setLinkTokenizer()
    }

    open fun addOnSelectionChangedListener(o: OnSelectionChangedListener?) {
        listeners!!.add(o)
    }

    private fun setLinkTokenizer() {
        setEmojiCompatEnabled(false)
        val tokenizer = LinkTokenizer()
        mTokenizer = tokenizer
        setOnItemClickListener(this)
        setTokenizer(tokenizer)
        setThreshold(1)
        val helper = ChecklistAccessibilityHelper(this)
        mChecklistAccessibilityHelper = helper
        ViewCompat.setAccessibilityDelegate(this, helper)
        attachChecklistUndoKeeper()
    }

    // Every setText brings a new text, which the keeper has to be set on again.
    private fun attachChecklistUndoKeeper() {
        val editable: Editable? = text
        val keeper = mChecklistUndoKeeper
        if (keeper != null && editable != null) {
            keeper.attachTo(editable)
        }
    }

    override fun beginBatchEdit() {
        super.beginBatchEdit()
        mChecklistUndoKeeper?.beginBatchEdit()
    }

    override fun endBatchEdit() {
        super.endBatchEdit()
        mChecklistUndoKeeper?.endBatchEdit()
    }

    // TextView freezes its last undo edit after an autocorrection and around the edits of a drop.
    override fun onCommitCorrection(info: CorrectionInfo?) {
        super.onCommitCorrection(info)
        mChecklistUndoKeeper?.commitCorrection()
    }

    override fun onDragEvent(event: DragEvent): Boolean {
        val keeper = mChecklistUndoKeeper
        if (event.action != DragEvent.ACTION_DROP || keeper == null) {
            return super.onDragEvent(event)
        }
        keeper.beginDrop()
        try {
            return super.onDragEvent(event)
        } finally {
            keeper.endDrop()
        }
    }

    /**
     * Copies or cuts a selection with checkboxes in it as markdown. A box is a no-break space with a span that the
     * clipboard does not keep, so the system's copy would leave blank gaps, here and in other apps. Returns false for a
     * selection without a box, which is left to the system.
     */
    private fun copyOrCutChecklists(isCut: Boolean): Boolean {
        val editable = text ?: return false
        val start = if (isFocused) maxOf(0, minOf(selectionStart, selectionEnd)) else 0
        val end = if (isFocused) maxOf(0, selectionStart, selectionEnd) else editable.length
        if (start >= end || editable.getSpans(start, end, CheckableSpan::class.java).isEmpty()) {
            return false
        }

        val markdown = serializeChecklists(
            ChecklistUtils.CHECKED_MARKDOWN,
            ChecklistUtils.UNCHECKED_MARKDOWN,
            start,
            end,
        )
        try {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, markdown))
        } catch (e: RuntimeException) {
            // Too much for the clipboard, so nothing is cut. The system's copy is left to say that it failed, and where
            // it would crash instead, that is caught too.
            runCatching { super.onTextContextMenuItem(android.R.id.copy) }
            return true
        }
        if (isCut) {
            editable.delete(start, end)
        } else {
            mSelectionMenu?.finish()
        }
        return true
    }

    // Copy, cut, undo and redo come through here from the selection menu and from the keyboard.
    override fun onTextContextMenuItem(id: Int): Boolean {
        if ((id == android.R.id.copy || id == android.R.id.cut) && copyOrCutChecklists(id == android.R.id.cut)) {
            return true
        }
        val keeper = mChecklistUndoKeeper
        if ((id != android.R.id.undo && id != android.R.id.redo) || text == null || keeper == null) {
            return super.onTextContextMenuItem(id)
        }

        keeper.beforeUndoOrRedo()
        mIsUndoingOrRedoing = true
        try {
            return super.onTextContextMenuItem(id)
        } finally {
            mIsUndoingOrRedoing = false
            val undone: Editable? = text
            if (undone != null && keeper.afterUndoOrRedo(id == android.R.id.redo, undone) > 0) {
                mChecklistAccessibilityHelper?.invalidateRoot()
            }
            // Boxes an undo or redo brings into view need their icons, whether or not it restored any spans. Until
            // they have them the note is shorter, and they can push the cursor out of view as they arrive.
            mFollowCursorAtIconUpdate = true
            mKeepScrollPosition = false
            scheduleChecklistIconWindowUpdate()
        }
    }

    /**
     * True while an undo or redo changes the text. The undo history does not record what text watchers change then,
     * so a watcher that changes the text at that point leaves the history out of step with it.
     */
    val isUndoingOrRedoing: Boolean
        get() = mIsUndoingOrRedoing

    open val canUndo: Boolean
        get() = mChecklistUndoKeeper?.canUndo == true

    open val canRedo: Boolean
        get() = mChecklistUndoKeeper?.canRedo == true

    open fun setOnUndoRedoStateChangedListener(listener: OnUndoRedoStateChangedListener?) {
        mChecklistUndoKeeper?.setOnUndoRedoStateChangedListener(
            listener?.let {
                ChecklistUndoKeeper.OnUndoRedoStateChangedListener { canUndo, canRedo ->
                    it.onUndoRedoStateChanged(canUndo, canRedo)
                }
            }
        )
    }

    /**
     * Converts the checklists of a note just put in the editor. TextView forgets its undo history when its text is
     * set, so the conversion is kept out of it too: undone, the watcher would convert the checklist again without
     * the history knowing, and a redo would then change the wrong characters.
     */
    fun processChecklistsOutsideUndoHistory() {
        processChecklistsOutsideUndoHistory(0, text?.length ?: 0)
    }

    private fun processChecklistsOutsideUndoHistory(start: Int, count: Int) {
        val editable: Editable = text ?: return

        val filters = editable.filters
        editable.filters = arrayOf<InputFilter>()
        mChecklistUndoKeeper?.setRecording(false)
        try {
            convertChecklists(start, count)
        } finally {
            mChecklistUndoKeeper?.setRecording(true)
            editable.filters = filters
        }
    }

    private fun shouldOverridePredictiveTextBehavior(): Boolean {
        val currentKeyboard: String? = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD
        )

        return "samsung" == Build.MANUFACTURER.lowercase(Locale.US) && Build.VERSION.SDK_INT >= 33 &&
            (currentKeyboard != null && currentKeyboard.startsWith("com.samsung.android.honeyboard"))
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val baseInputConnection = super.onCreateInputConnection(outAttrs)

        if (shouldOverridePredictiveTextBehavior()) {
            AppLog.add(AppLog.Type.EDITOR, "Samsung keyboard detected, overriding predictive text behavior")
            return SamsungInputConnection(this, baseInputConnection!!)
        }

        return baseInputConnection
    }

    override fun onItemClick(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
        if (mSkipNextItemClick) {
            mSkipNextItemClick = false
            return
        }
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.INTERNOTE_LINK_CREATED,
            AnalyticsTracker.CATEGORY_LINK,
            "internote_link_created"
        )
        @Suppress("UNCHECKED_CAST")
        val cursor = parent!!.adapter.getItem(position) as Bucket.ObjectCursor<Note>?
        val key = cursor!!.getString(cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)).replace("note", "")
        val text = SimplenoteLinkify.getNoteLink(key)
        val start = Math.max(selectionStart, 0)
        val end = Math.max(selectionEnd, 0)
        editableText.replace(Math.min(start, end), Math.max(start, end), text, 0, text.length)
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        mKeepScrollPosition = false
        mCursorScrollOwed = true
        if (listeners != null) {
            for (l in listeners) {
                l!!.onSelectionChanged(selStart, selEnd)
            }
        }
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            clearFocus()
        }

        return super.onKeyPreIme(keyCode, event)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        if (focused) {
            isCursorVisible = true
        }

        // Not forwarded to the checklist helper: it would give the first checkbox keyboard focus, yet key events
        // belong to the text cursor. TalkBack reaches the checkboxes through the node provider instead.
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
    }

    /**
     * TextView forgets its undo history when its text is set. Checklists converted by a text watcher while it is set
     * are kept out of the history too, or an undo would take the boxes back to markdown.
     */
    override fun setText(text: CharSequence?, type: TextView.BufferType?) {
        // Another text altogether, so a scroll to the old one's cursor is over.
        mFollowingCursor = false
        mChecklistIconsLeftOut = 0
        // Before the watchers hear of the new text, so that none of them reads the old held one or none.
        // TextView also sets its own text again for some of its settings, and what is held goes with that text.
        if (text !== editableText) {
            heldText = mTextToHold
            mTextToHold = null
        }
        mIsSettingText = true
        try {
            super.setText(text, type)
        } finally {
            mIsSettingText = false
        }
        val keeper = mChecklistUndoKeeper
        if (keeper != null) {
            keeper.reset()
            attachChecklistUndoKeeper()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            stopFollowingCursor()
        }
        // The layout can be discarded, as fixLineSpacing() does, with a tap already waiting to be handled: without one
        // TextView neither moves the cursor nor opens the keyboard. Reading this padding builds it now.
        if (layout == null && isLaidOut) {
            getExtendedPaddingTop()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        // A wheel over the text: the inner scroll view takes it after this, so the outer one's listener never sees it.
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) {
            stopFollowingCursor()
        }
        return super.dispatchGenericMotionEvent(event)
    }

    /** The user has the scroll now. A scroll to the cursor under way is off, its next aim too if a layout waits. */
    private fun stopFollowingCursor() {
        mKeepScrollPosition = mKeepScrollPosition or (mFollowingCursor && isLayoutRequested)
        mFollowingCursor = false
    }

    /** TextView scrolls to its cursor through here, also after a new layout that left the cursor where it was. */
    override fun bringPointIntoView(offset: Int): Boolean {
        if (mKeepScrollPosition) {
            return false
        }
        val scrolled = super.bringPointIntoView(offset)
        mFollowingCursor = mFollowingCursor or scrolled
        return scrolled
    }

    override fun onDraw(canvas: Canvas) {
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.O || Build.VERSION.SDK_INT == Build.VERSION_CODES.O_MR1) {
            dropBlocksThatAreGone()
        }
        super.onDraw(canvas)
    }

    /**
     * Android 8 keeps a list of the text blocks to draw every time, and renumbers it wrongly when blocks are removed.
     * A number left there for a block that is gone makes drawing throw. Only those are taken out.
     */
    private fun dropBlocksThatAreGone() {
        val dynamicLayout = layout as? DynamicLayout ?: return
        try {
            val count = DynamicLayout::class.java.getMethod("getNumberOfBlocks").invoke(dynamicLayout) as Int
            val listed = DynamicLayout::class.java.getMethod("getBlocksAlwaysNeedToBeRedrawn").invoke(dynamicLayout)
            (listed as? MutableCollection<*>)?.removeAll { it !is Int || it !in 0 until count }
        } catch (_: ReflectiveOperationException) {
            // Without these methods there is nothing to mend.
        }
    }

    override fun onPreDraw(): Boolean {
        val draw = super.onPreDraw()
        mKeepScrollPosition = false
        mCursorScrollOwed = false
        return draw
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        val helper = mChecklistAccessibilityHelper
        if (helper != null && helper.dispatchHoverEvent(event)) {
            return true
        }
        return super.dispatchHoverEvent(event)
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        mChecklistIconPinnedLimit = -1
        mKeepScrollPosition = false
        mChecklistAccessibilityHelper?.invalidateRoot()
    }

    override fun setTextSize(unit: Int, size: Float) {
        super.setTextSize(unit, size)
        scheduleChecklistIconWindowUpdate()
    }

    @SuppressLint("ClickableViewAccessibility") // The viewport's touches are only watched, never taken.
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val observer = viewTreeObserver
        mChecklistViewTreeObserver = observer
        observer.addOnScrollChangedListener(mChecklistScrollListener)
        // A taller viewport exposes checklists without any scroll event: rotation, the keyboard going away.
        mChecklistViewport = findChecklistScrollView()
        val viewport = mChecklistViewport
        if (viewport != null) {
            viewport.addOnLayoutChangeListener(mChecklistViewportListener)
            viewport.setOnTouchListener(mChecklistViewportTouchListener)
            viewport.setOnGenericMotionListener(mChecklistViewportWheelListener)
        }
        scheduleChecklistIconWindowUpdate()
    }

    override fun onDetachedFromWindow() {
        cancelChecklistIconWindowUpdate()
        mChecklistIconWindowHandler.removeCallbacks(mReleaseChecklistIconHold)
        val observer = mChecklistViewTreeObserver
        if (observer != null) {
            observer.removeOnScrollChangedListener(mChecklistScrollListener)
            mChecklistViewTreeObserver = null
        }
        val viewport = mChecklistViewport
        if (viewport != null) {
            viewport.removeOnLayoutChangeListener(mChecklistViewportListener)
            viewport.setOnTouchListener(null)
            viewport.setOnGenericMotionListener(null)
            mChecklistViewport = null
        }
        mFollowingCursor = false
        mKeepScrollPosition = false
        mCursorScrollOwed = false
        mFollowCursorAtIconUpdate = false
        mChecklistIconWindowPendingLayout = false
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (mChecklistIconWindowPendingLayout && layout != null) {
            mChecklistIconWindowPendingLayout = false
            val scrollView = findChecklistScrollView()
            if (
                scrollView != null &&
                (mCursorScrollOwed || mFollowingCursor || isCursorInView(scrollView, scrollView.height))
            ) {
                mFollowCursorAtIconUpdate = true
                mKeepScrollPosition = false
            }
            scheduleChecklistIconWindowUpdate()
        }
    }

    // Updates the ImageSpan drawable to the new checked state
    open fun toggleCheckbox(checkableSpan: CheckableSpan?) {
        val editable = text

        val checkboxStart = editable.getSpanStart(checkableSpan)
        val checkboxEnd = editable.getSpanEnd(checkableSpan)
        if (checkboxStart < 0) {
            // The checklist was removed while the tap was being handled, so there is no state left to report.
            return
        }

        isCursorVisible = false
        HapticFeedbackUtils.performClockTick(this)

        mChecklistAccessibilityHelper?.invalidateVirtualView(checkboxStart)

        val selectionStart = selectionStart
        val selectionEnd = selectionEnd

        val imageSpans = editable.getSpans(checkboxStart, checkboxEnd, ImageSpan::class.java)
        // A checklist outside the icon window has no ImageSpan yet, but its state still changed.
        val newImageSpan = if (imageSpans.size > 0) {
            CenteredImageSpan(context, checkboxIconDrawable(checkableSpan!!.isChecked))
        } else {
            null
        }
        Handler(Looper.getMainLooper()).post {
            // The text can have become shorter than the checkbox's place since the tap.
            if (newImageSpan != null && checkboxEnd <= editable.length) {
                // ImageSpans are static, so we need to remove the old one and replace :|
                editable.setSpan(newImageSpan, checkboxStart, checkboxEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                editable.removeSpan(imageSpans[0])
                fixLineSpacing()
            }

            // Restore the selection
            if (selectionStart >= 0 &&
                selectionStart <= editable.length &&
                selectionEnd <= editable.length && hasFocus()
            ) {
                setSelection(selectionStart, selectionEnd)
                isCursorVisible = true
            }

            mOnCheckboxToggledListener?.onCheckboxToggled()
            scheduleChecklistIconWindowUpdate()
        }
    }

    private fun checkboxIconDrawable(checked: Boolean): Drawable {
        val context = context
        @DrawableRes val resDrawable = if (checked) {
            R.drawable.ic_checkbox_editor_checked_24dp
        } else {
            R.drawable.ic_checkbox_editor_unchecked_24dp
        }
        val iconDrawable = DrawableUtils.tintDrawableWithAttribute(
            context,
            resDrawable,
            if (checked) R.attr.colorAccent else R.attr.colorOnSurfaceVariant
        )
        val iconSize = DisplayUtils.getChecklistIconSize(context, false)
        iconDrawable!!.setBounds(0, 0, iconSize, iconSize)
        return iconDrawable
    }

    private fun findStartOfLineOfSelection(): Int {
        val position = selectionStart
        // getSelectionStart may return -1 if there is no selection nor cursor
        if (position == -1) {
            return 0
        }
        val editable = text
        for (i in position - 1 downTo 0) {
            if (editable[i] == '\n') {
                return i + 1
            }
        }
        return 0
    }

    private fun findEndOfLineOfSelection(): Int {
        // getSelectionEnd may return -1 if there is no selection nor cursor
        // and as the minimum position is 0, use the max value between 0 and getSelectionEnd()
        val position = Math.max(0, selectionEnd)
        val editable = text
        var i = position
        while (i < editable.length) {
            if (editable[i] == '\n') {
                // We return the max here, because when the cursor is at an empty line,
                // i-1 would point to the start of line
                return Math.max(i - 1, position)
            }
            i++
        }
        return editable.length
    }

    // trim() is not equivalent: Java's String.trim() strips every character up to ' ' and nothing else.
    @SuppressLint("TrimLambda")
    open fun insertChecklist() {
        val start = findStartOfLineOfSelection()
        val end = findEndOfLineOfSelection()

        val workingString = SpannableStringBuilder(text.subSequence(start, end))
        val editable = text
        if (editable.length < start || editable.length < end) {
            return
        }

        val previousSelection = selectionStart
        val checkableSpans = workingString.getSpans(0, workingString.length, CheckableSpan::class.java)
        if (checkableSpans.size > 0) {
            // Remove any CheckableSpans found, the last one first so the offsets of the others stay where they were.
            // The markdown needs no space after a checkbox, so the next character goes only if it is a space or tab.
            var removedBeforeSelection = 0
            for (span in checkableSpans.sortedByDescending { workingString.getSpanStart(it) }) {
                val spanStart = workingString.getSpanStart(span)
                val spanEnd = workingString.getSpanEnd(span)
                if (spanStart < 0 || spanEnd < spanStart) {
                    workingString.removeSpan(span)
                    continue
                }

                var removeEnd = spanEnd
                if (removeEnd < workingString.length &&
                    (workingString[removeEnd] == ' ' || workingString[removeEnd] == '\t')
                ) {
                    removeEnd++
                }

                removedBeforeSelection += Math.max(0, Math.min(removeEnd, previousSelection - start) - spanStart)
                workingString.replace(spanStart, removeEnd, "")
                workingString.removeSpan(span)
            }

            editable.replace(start, end, workingString)

            if (checkableSpans.size == 1) {
                val newSelection = Math.max(previousSelection - removedBeforeSelection, 0)
                if (editable.length >= newSelection) {
                    setSelection(newSelection)
                }
            }
        } else {
            // Insert a checklist for each line
            // Pattern.split drops trailing empty strings, like String.split in Java, which Kotlin's split does not.
            val lines = Pattern.compile("(?<=\n)").split(workingString.toString())
            val resultString = StringBuilder()

            for (line in lines) {
                var lineString = line
                // Preserve the spaces before the text
                val leadingSpaceCount: Int
                // Java's String.trim() strips every character up to ' ', unlike Kotlin's trim().
                if (lineString.trim { it <= ' ' }.length == 0) {
                    // Only whitespace content, get count of spaces
                    leadingSpaceCount = lineString.length - lineString.replace(" ", "").length
                } else {
                    // Get count of spaces up to first non-whitespace character
                    leadingSpaceCount = lineString.indexOf(lineString.trim { it <= ' ' })
                }

                if (leadingSpaceCount > 0) {
                    resultString.append(String(CharArray(leadingSpaceCount)).replace('\u0000', ' '))
                    lineString = lineString.substring(leadingSpaceCount)
                }

                resultString
                    .append(ChecklistUtils.UNCHECKED_MARKDOWN)
                    .append(" ")
                    .append(lineString)
            }

            editable.replace(start, end, resultString)

            val newSelection = Math.max(previousSelection, 0) + (lines.size * CHECKBOX_LENGTH)
            if (editable.length >= newSelection) {
                setSelection(newSelection)
            }
        }
    }

    /**
     * TextView reports the whole text to the autofill service after every change. A conversion makes one change per
     * checklist, and that many reports can overflow the Binder buffer: one then throws out of replace(), which stops
     * the conversion and leaves that line to be saved without its marker.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    override fun getAutofillType(): Int {
        return if (mIsConvertingChecklists) AUTOFILL_TYPE_NONE else super.getAutofillType()
    }

    open fun fixLineSpacing() {
        // Prevents line heights from compacting
        // https://issuetracker.google.com/issues/37009353
        val lineSpacingExtra = lineSpacingExtra
        val lineSpacingMultiplier = lineSpacingMultiplier
        setLineSpacing(0.0f, 1.0f)
        setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
    }

    fun interface OnSelectionChangedListener {
        fun onSelectionChanged(selStart: Int, selEnd: Int)
    }

    /** Shows a note's [content] to be edited, or only holds it if it is too long to lay out. */
    fun setNoteText(content: String) {
        if (LongLines.isTooLongToLayOut(content)) {
            mTextToHold = content
            setText("")
        } else {
            setText(content)
        }
    }

    // Replaces any CheckableSpans with their markdown counterpart (e.g. '- [ ]')
    open val plainTextContent: String
        get() = heldText
            ?: serializeChecklists(ChecklistUtils.CHECKED_MARKDOWN, ChecklistUtils.UNCHECKED_MARKDOWN)

    // Replaces any CheckableSpans with their markdown preview counterpart (e.g. '- [⨯]')
    open val previewTextContent: String
        get() = heldText
            ?: serializeChecklists(ChecklistUtils.CHECKED_MARKDOWN_PREVIEW, ChecklistUtils.UNCHECKED_MARKDOWN)

    private fun serializeChecklists(
        checkedMarker: String,
        uncheckedMarker: String,
        from: Int = 0,
        to: Int = text?.length ?: 0,
    ): String {
        val editable = text ?: return ""
        val spans = editable.getSpans(from, to, CheckableSpan::class.java)
        if (spans.isNullOrEmpty()) {
            return TextUtils.substring(editable, from, to)
        }

        val entries = ArrayList<ChecklistSpanEntry>(spans.size)
        for (span in spans) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            if (start >= from && start <= to && end >= start) {
                entries.add(ChecklistSpanEntry(start, minOf(end, to), span.isChecked))
            }
        }
        if (entries.isEmpty()) {
            return TextUtils.substring(editable, from, to)
        }

        entries.sort()

        val builder = StringBuilder(to - from + entries.size * 4)
        var cursor = from
        for (entry in entries) {
            if (entry.start < cursor) {
                if (entry.end > cursor) {
                    cursor = entry.end
                }
                continue
            }
            if (entry.start > cursor) {
                builder.append(editable, cursor, entry.start)
            }
            builder.append(if (entry.isChecked) checkedMarker else uncheckedMarker)
            cursor = entry.end
        }
        if (cursor < to) {
            builder.append(editable, cursor, to)
        }
        return builder.toString()
    }

    private class ChecklistSpanEntry(
        val start: Int,
        val end: Int,
        val isChecked: Boolean
    ) : Comparable<ChecklistSpanEntry> {
        override fun compareTo(other: ChecklistSpanEntry): Int {
            val startCmp = start.compareTo(other.start)
            return if (startCmp != 0) startCmp else end.compareTo(other.end)
        }
    }

    open fun processChecklists() {
        if (text == null || text.length == 0 || context == null) {
            return
        }
        processChecklists(0, text.length)
    }

    open fun processChecklists(start: Int, count: Int) {
        if (mIsSettingText) {
            processChecklistsOutsideUndoHistory(start, count)
        } else {
            convertChecklists(start, count)
        }
    }

    private fun convertChecklists(start: Int, count: Int) {
        // Each replacement is reported to the text watchers, and one of them converts after a change. A conversion
        // started from there would move the text under the offsets the running one is working through.
        if (mIsConvertingChecklists) {
            return
        }
        if (text == null || text.length == 0 || context == null) {
            return
        }

        val editable = text
        val safeStart = Math.max(0, Math.min(start, editable.length))
        val safeEnd = Math.max(safeStart, Math.min(start + Math.max(0, count), editable.length))

        var paraStart = 0
        for (i in safeStart - 1 downTo 0) {
            if (editable[i] == '\n') {
                paraStart = i + 1
                break
            }
        }
        val nextNewline = TextUtils.indexOf(editable, '\n', safeEnd)
        val paraEnd = if (nextNewline == -1) editable.length else nextNewline

        if (TextUtils.indexOf(editable, '[', paraStart, paraEnd) == -1) {
            scheduleChecklistIconWindowUpdate()
            return
        }

        val scrollView = findChecklistScrollView()
        // Without a layout there is nothing to reflow, so icons left out now call for no rebuild later.
        val hadLayout = layout != null
        val iconLimitProvider: () -> Int = if (scrollView == null) {
            { editable.length }
        } else if (!hadLayout) {
            // Only the first screen gets icons until a layout can say where the window ends.
            mChecklistIconWindowPendingLayout = true
            val firstScreenLimit by lazy { firstScreenIconLimit(editable) }
            val untilLayout = { maxOf(firstScreenLimit, mChecklistIconPinnedLimit) }
            untilLayout
        } else {
            val iconWindow = ensureChecklistIconWindow()
            val viewportHeight = scrollView.height
            val visibleBottom = scrollView.scrollY - topWithin(scrollView) + viewportHeight
            {
                val currentLayout = layout
                if (currentLayout == null) {
                    mChecklistIconPinnedLimit
                } else {
                    var limit = iconWindow.limitOffset(currentLayout, visibleBottom, viewportHeight, editable.length)
                    if (isFocused && mCursorScrollOwed && selectionEnd >= 0) {
                        limit = maxOf(limit, selectionEnd)
                    }
                    if (mChecklistIconPinnedLimit >= 0) maxOf(limit, mChecklistIconPinnedLimit) else limit
                }
            }
        }

        var hasMatches = false
        mIsConvertingChecklists = true
        try {
            ChecklistUtils.addEditorChecklistSpans(
                context = context,
                editable = editable,
                checkedColor = ThemeUtils.getColorResourceFromAttribute(context, R.attr.colorAccent),
                uncheckedColor = ThemeUtils.getColorResourceFromAttribute(context, R.attr.colorOnSurfaceVariant),
                rangeStart = paraStart,
                rangeEnd = paraEnd,
                iconLimitProvider = iconLimitProvider,
                onIconsLeftOut = { if (hadLayout) mChecklistIconsLeftOut += it }
            ) {
                hasMatches = true
                sortSpans(editable)
            }
        } catch (e: Exception) {
            if (!mHasReportedChecklistException) {
                mHasReportedChecklistException = true
                reportChecklistError(e)
            }
        } finally {
            mIsConvertingChecklists = false
        }

        if (hasMatches) {
            discardLayoutIfOutOfSync()
            mChecklistAccessibilityHelper?.invalidateRoot()
        }
        scheduleChecklistIconWindowUpdate()
    }

    /**
     * The end of the text that can be on the first screen, for use before there is a layout: no line is lower than
     * [getLineHeight], so a quarter more than a display of them covers it.
     */
    private fun firstScreenIconLimit(editable: CharSequence): Int {
        val lines = resources.displayMetrics.heightPixels * 5 / 4 / maxOf(1, lineHeight) + 1
        var end = -1
        repeat(lines) {
            end = TextUtils.indexOf(editable, '\n', end + 1)
            if (end < 0) {
                return editable.length
            }
        }
        return end
    }

    /**
     * Keeps a [CenteredImageSpan] checkbox only for the checklists around the visible area. Every other
     * [CenteredImageSpan] is an UpdateLayout span, so DynamicLayout reflows its paragraph twice per keystroke.
     *
     * <p>The update is posted rather than run inline because [processChecklists] is called from inside a text change,
     * where adding or removing a span re-enters DynamicLayout's span watchers. Posting also coalesces the several
     * updates a single keystroke can request into one.
     */
    private fun scheduleChecklistIconWindowUpdate() {
        if (mChecklistIconWindowUpdateQueued) {
            return
        }
        mChecklistIconWindowUpdateQueued = true
        val update = Runnable {
            mChecklistIconWindowUpdateQueued = false
            mChecklistIconWindowUpdate = null
            updateChecklistIconWindow()
        }
        mChecklistIconWindowUpdate = update
        mChecklistIconWindowHandler.post(update)
    }

    private fun cancelChecklistIconWindowUpdate() {
        val update = mChecklistIconWindowUpdate ?: return
        mChecklistIconWindowHandler.removeCallbacks(update)
        mChecklistIconWindowUpdate = null
        mChecklistIconWindowUpdateQueued = false
    }

    internal open fun updateChecklistIconWindow() {
        val editable: Editable? = text
        if (editable == null || editable.length == 0) {
            return
        }
        val iconWindow = ensureChecklistIconWindow()

        // Without a scrolling ancestor there is no viewport to window against, so every checklist keeps its icon.
        val scrollView = findChecklistScrollView()
        val awaitingFirstLayout = layout == null && mChecklistIconWindowPendingLayout
        if (scrollView != null && awaitingFirstLayout && mChecklistIconPinnedLimit < 0) {
            return
        }
        mChecklistIconWindowPendingLayout = false
        var limit = editable.length
        if (scrollView != null) {
            limit = checklistIconLimitAt(scrollView, scrollView.scrollY, editable.length)
        }

        if (mChecklistIconPinnedLimit >= 0) {
            if (layout == null) {
                // There is no window to compute, so icons are only added, up to the hold, until the layout is back.
                // Adding all of them would have the scroll that follows take them away again.
                limit = Math.max(mChecklistIconPinnedLimit, iconWindow.lastIconStart(editable))
            } else if (limit >= mChecklistIconPinnedLimit) {
                mChecklistIconPinnedLimit = -1
            } else {
                limit = mChecklistIconPinnedLimit
            }
        }

        val heightBefore = if (layout == null) 0 else layout.height
        // A layout that only the icons ask for must not undo a scroll away from the cursor, even one that has just
        // brought the cursor into view. It follows a cursor that has just changed, and one that is being scrolled to,
        // which has to be aimed again as icons arrive above it.
        val followCursor = mFollowCursorAtIconUpdate
        mFollowCursorAtIconUpdate = false
        val keepScroll = scrollView != null && isFocused && !followCursor && !mFollowingCursor && !mCursorScrollOwed &&
            !isLayoutRequested
        if (scrollView != null && isCursorInView(scrollView, scrollView.height)) {
            mFollowingCursor = false
        }
        val changes = iconWindow.apply(editable, limit, ::checkboxIconDrawable)
        // The conversion reflowed the paragraphs of the checklists it gave no icon, as taking icons away would have.
        val reflowed = changes + mChecklistIconsLeftOut
        mChecklistIconsLeftOut = 0
        // Up to Android 8.1 a reflow of part of the layout drops the line spacing of its last line. Later versions only
        // gain from a fresh layout after a bulk change, such as the note opening: each reflow splits the layout into
        // more blocks, which makes drawing the note while typing slower.
        if (reflowed > 0 && (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || reflowed >= CHECKLIST_ICON_BULK_CHANGE)) {
            fixLineSpacing()
        } else if (changes > 0 && layout != null && layout.height != heightBefore) {
            // Icons that fit their lines, as with large fonts, move nothing.
            redrawLinesBelowIconChanges(editable)
        }
        mKeepScrollPosition = mKeepScrollPosition or (keepScroll && isLayoutRequested)
        if (followCursor && isFocused) {
            bringPointIntoView(selectionEnd)
        }
    }

    /** Whether the whole of the cursor's line is inside the top [height] pixels of the viewport. */
    private fun isCursorInView(viewport: NestedScrollView, height: Int): Boolean {
        val layout: Layout? = layout
        val cursor = selectionEnd
        if (layout == null || cursor < 0) {
            return false
        }
        val line = layout.getLineForOffset(cursor)
        val textTop = topWithin(viewport) + totalPaddingTop - viewport.scrollY
        return textTop + layout.getLineTop(line) >= 0 && textTop + layout.getLineBottom(line) <= height
    }

    /**
     * The editor draws its text from blocks it recorded before, and DynamicLayout moves them only when a reflow changes
     * the number of lines. An icon changes a line's height alone, so without this the lines below a change stay drawn
     * where they were, over their neighbours.
     */
    private fun redrawLinesBelowIconChanges(editable: Editable) {
        if (!mChecklistIconWindow!!.changeLineCountForAMoment(editable, layout)) {
            // Records every block again, which costs far more on a long note.
            setShadowLayer(shadowRadius, shadowDx, shadowDy, shadowColor)
        }
    }

    private fun ensureChecklistIconWindow(): ChecklistIconWindow =
        mChecklistIconWindow ?: ChecklistIconWindow(context).also { mChecklistIconWindow = it }

    private fun checklistIconLimitAt(scrollView: NestedScrollView, scrollY: Int, textLength: Int): Int {
        val iconWindow = ensureChecklistIconWindow()
        val viewportHeight = scrollView.height
        val visibleBottom = scrollY - topWithin(scrollView) + viewportHeight
        return iconWindow.limitOffset(layout, visibleBottom, viewportHeight, textLength)
    }

    /**
     * Scrolls [viewport] so that the line of [offset] is at its top. A checkbox icon is taller than the
     * text line it replaces and the window gives the icons of the checklists above the viewport back only after a
     * scroll, so a position computed first, such as a search match, would land on other content once they arrive.
     * The checklists up to the target get their icons right away instead, and the scroll waits for the layout pass
     * that makes room for them: the scroll view clamps a scroll to the height it has laid out.
     *
     * <p>The line is read after that pass too: an icon can wrap a line above the target differently, and a note that
     * has only just loaded can be between layouts, where there is no line to read yet.
     */
    fun scrollViewportToOffset(viewport: NestedScrollView, offset: Int, animate: Boolean) {
        val editable: Editable? = text
        if (editable == null || editable.length == 0) {
            return
        }

        val target = Math.max(0, Math.min(offset, editable.length))
        // Up to the next paragraph's icon. A target in the last lines of a note can still stop short of the top,
        // because what follows it gets no icons until the scroll has arrived.
        val nextNewline = TextUtils.indexOf(editable, '\n', target)
        holdChecklistIcons(if (nextNewline < 0) editable.length else nextNewline + 1)
        viewport.post {
            restartChecklistIconHold()
            val layout = getLayout()
            if (layout != null) {
                val line = layout.getLineForOffset(Math.min(target, layout.text.length))
                scrollViewport(viewport, layout.getLineTop(line), animate)
            }
        }
    }

    /** Scrolls [viewport] to the saved position [scrollY], with the icons above it in place first. */
    fun scrollViewportTo(viewport: NestedScrollView, scrollY: Int) {
        val editable: Editable? = text
        val scrollView = findChecklistScrollView()
        if (editable != null && editable.length > 0 && layout != null && scrollView != null) {
            holdChecklistIcons(checklistIconLimitAt(scrollView, scrollY, editable.length))
        }
        viewport.post { scrollViewport(viewport, scrollY, false) }
    }

    private fun scrollViewport(viewport: NestedScrollView, y: Int, animate: Boolean) {
        if (animate) {
            // This replaces a scroll to the cursor. A plain one, restoring a position, lets it carry on.
            mFollowingCursor = false
            viewport.smoothScrollTo(0, y)
        } else {
            viewport.scrollTo(0, y)
        }
    }

    /**
     * Keeps the icons of the checklists up to [limit] until the window gets there, the text changes, or a second
     * has passed: the scroll the hold is for can be interrupted or clamped and never get there.
     */
    private fun holdChecklistIcons(limit: Int) {
        mChecklistIconPinnedLimit = limit
        // The scroll these icons are for goes somewhere else, which ends any scroll to the cursor.
        mFollowingCursor = false
        mFollowCursorAtIconUpdate = false
        // A queued update would run before the layout pass, find no layout and give every checklist its icon back.
        cancelChecklistIconWindowUpdate()
        updateChecklistIconWindow()
        // Armed after the icons are added: that can take longer than the hold on a long note.
        restartChecklistIconHold()
    }

    /**
     * Gives the hold its full time from now. The layout passes before the scroll can take longer than the hold lasts,
     * so it starts again with the scroll: ending while the scroll is on its way would leave it short of its target.
     */
    private fun restartChecklistIconHold() {
        if (mChecklistIconPinnedLimit >= 0) {
            mChecklistIconWindowHandler.removeCallbacks(mReleaseChecklistIconHold)
            mChecklistIconWindowHandler.postDelayed(mReleaseChecklistIconHold, CHECKLIST_ICON_HOLD_MILLIS)
        }
    }

    /**
     * The editor is wrapped in a NestedScrollView that is measured to its content and never scrolls, so the viewport
     * is the outermost scrolling ancestor instead.
     */
    private fun findChecklistScrollView(): NestedScrollView? {
        var scrollView: NestedScrollView? = null
        var parent: ViewParent? = getParent()
        while (parent is View) {
            val view: View = parent
            if (view is NestedScrollView) {
                scrollView = view
            }
            parent = view.parent
        }
        return scrollView
    }

    private fun topWithin(ancestor: View): Int {
        var top = 0
        var view: View = this
        var parent: ViewParent? = getParent()
        while (parent != null && parent !== ancestor) {
            top += view.top
            if (parent !is View) {
                break
            }
            view = parent
            parent = view.parent
        }
        return top
    }

    /**
     * Fallback for #1914: if a checklist conversion still missed the layout, discard the layout so that the next
     * draw does not read beyond the end of the text, and report it so that we know that sortSpans() is not enough.
     */
    private fun discardLayoutIfOutOfSync() {
        val layout: Layout = getLayout() ?: return

        val layoutEnd = layout.getLineEnd(layout.lineCount - 1)
        val textLength = layout.text.length
        if (layoutEnd == textLength) {
            return
        }

        fixLineSpacing()

        if (!mHasReportedLayoutOutOfSync) {
            mHasReportedLayoutOutOfSync = true
            reportChecklistError(
                IllegalStateException(
                    "Editor layout ends at $layoutEnd but the text length is $textLength"
                )
            )
        }
    }

    private fun reportChecklistError(error: Throwable) {
        AppLog.add(AppLog.Type.EDITOR, "Checklist conversion error: $error")

        mOnChecklistErrorListener?.onChecklistError(error)
    }

    open fun setOnChecklistErrorListener(listener: OnChecklistErrorListener?) {
        mOnChecklistErrorListener = listener
    }

    open fun setOnCheckboxToggledListener(listener: OnCheckboxToggledListener?) {
        mOnCheckboxToggledListener = listener
    }
}
