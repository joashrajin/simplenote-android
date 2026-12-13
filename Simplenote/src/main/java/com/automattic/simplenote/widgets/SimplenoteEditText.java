package com.automattic.simplenote.widgets;

import static com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_ID;
import static com.automattic.simplenote.utils.SimplenoteLinkify.SIMPLENOTE_LINK_PREFIX;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ImageSpan;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.AdapterView;

import androidx.annotation.DrawableRes;
import androidx.annotation.RequiresApi;
import androidx.appcompat.widget.AppCompatMultiAutoCompleteTextView;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;

import com.automattic.simplenote.R;
import com.automattic.simplenote.analytics.AnalyticsTracker;
import com.automattic.simplenote.models.Note;
import com.automattic.simplenote.utils.AppLog;
import com.automattic.simplenote.utils.ChecklistUtils;
import com.automattic.simplenote.utils.DisplayUtils;
import com.automattic.simplenote.utils.DrawableUtils;
import com.automattic.simplenote.utils.HapticFeedbackUtils;
import com.automattic.simplenote.utils.LinkTokenizer;
import com.automattic.simplenote.utils.SimplenoteLinkify;
import com.automattic.simplenote.utils.ThemeUtils;
import com.simperium.client.Bucket;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SimplenoteEditText extends AppCompatMultiAutoCompleteTextView implements AdapterView.OnItemClickListener {
    private static final Pattern INTERNOTE_LINK_PATTERN_EDIT = Pattern.compile("([^]]*)(]\\(" + SIMPLENOTE_LINK_PREFIX + SIMPLENOTE_LINK_ID + "\\))");
    private static final Pattern INTERNOTE_LINK_PATTERN_FULL = Pattern.compile("(?s)(.)*(\\[)" + INTERNOTE_LINK_PATTERN_EDIT);
    private static final int CHECKBOX_LENGTH = 2; // one ClickableSpan character + one space character
    private static final int MAX_SAFE_LINE_WINDOW = 2048;
    private static final long CHECKLIST_ICON_HOLD_MILLIS = 1000;
    private static final int CHECKLIST_ICON_BULK_CHANGE = 64;

    private LinkTokenizer mTokenizer;
    private ChecklistAccessibilityHelper mChecklistAccessibilityHelper;
    private final List<OnSelectionChangedListener> listeners;
    private OnCheckboxToggledListener mOnCheckboxToggledListener;
    private OnChecklistErrorListener mOnChecklistErrorListener;
    private boolean mHasReportedChecklistException;
    private boolean mIsConvertingChecklists;
    private boolean mHasReportedLayoutOutOfSync;
    private boolean mFollowingCursor;
    private boolean mKeepScrollPosition;
    private boolean mCursorScrollOwed;
    private boolean mFollowAfterResize;
    private ChecklistIconWindow mChecklistIconWindow;
    private ViewTreeObserver mChecklistViewTreeObserver;
    private boolean mChecklistIconWindowUpdateQueued;
    private final Handler mChecklistIconWindowHandler = new Handler(Looper.getMainLooper());
    private Runnable mChecklistIconWindowUpdate;
    private final ViewTreeObserver.OnScrollChangedListener mChecklistScrollListener =
            this::scheduleChecklistIconWindowUpdate;
    private final View.OnLayoutChangeListener mChecklistViewportListener = (view, left, top, right, bottom,
            oldLeft, oldTop, oldRight, oldBottom) -> {
        if (bottom - top != oldBottom - oldTop || right - left != oldRight - oldLeft) {
            // A keyboard opening over a cursor that was in view has to bring it back. The editor is not measured again
            // for that, so the update below does it.
            if (isCursorInView((NestedScrollView) view, oldBottom - oldTop)) {
                mFollowAfterResize = true;
                mKeepScrollPosition = false;
            }
            scheduleChecklistIconWindowUpdate();
        }
    };
    // A scroll view keeps a touch to itself while it is scrolling, and takes the ones beside the editor, so the editor
    // hears of neither. Either way the user has taken over from a scroll to the cursor.
    private final View.OnTouchListener mChecklistViewportTouchListener = (view, event) -> {
        stopFollowingCursor();
        return false;
    };
    private final View.OnGenericMotionListener mChecklistViewportWheelListener = (view, event) -> {
        if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            stopFollowingCursor();
        }
        return false;
    };
    private View mChecklistViewport;
    private int mChecklistIconPinnedLimit = -1;
    private final Runnable mReleaseChecklistIconHold = () -> {
        mChecklistIconPinnedLimit = -1;
        scheduleChecklistIconWindowUpdate();
    };

    @Override
    public boolean enoughToFilter() {
        Editable text = getText();
        if (text == null || text.length() == 0) {
            return false;
        }

        int end = getSelectionEnd();
        if (end < 0 || end > text.length()) {
            return false;
        }

        if (mTokenizer == null) {
            return false;
        }

        int nextNewline = TextUtils.indexOf(text, '\n', end);
        int maxLineEnd = nextNewline >= 0 ? nextNewline : text.length();
        int windowEnd = Math.min(maxLineEnd, end + MAX_SAFE_LINE_WINDOW);
        CharSequence substringCursor = text.subSequence(end, windowEnd);
        Matcher matcherEdit = INTERNOTE_LINK_PATTERN_EDIT.matcher(substringCursor);

        // When an internote link title is being edited, don't show an autocomplete popup.
        if (matcherEdit.lookingAt()) {
            CharSequence substringEdit = substringCursor.subSequence(0, matcherEdit.end());
            Matcher matcherFull = INTERNOTE_LINK_PATTERN_FULL.matcher(substringEdit);

            if (!matcherFull.lookingAt()) {
                return false;
            }
        }

        int start = mTokenizer.findTokenStart(text, end);
        return start > 0 && end - start >= 1;
    }

    public interface OnCheckboxToggledListener {
        void onCheckboxToggled();
    }

    public interface OnChecklistErrorListener {
        void onChecklistError(Throwable error);
    }

    public SimplenoteEditText(Context context) {
        super(context);
        listeners = new ArrayList<>();
        setLinkTokenizer();
    }

    public SimplenoteEditText(Context context, AttributeSet attrs) {
        super(context, attrs);
        listeners = new ArrayList<>();
        setLinkTokenizer();
    }

    public SimplenoteEditText(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        listeners = new ArrayList<>();
        setLinkTokenizer();
    }

    public void addOnSelectionChangedListener(OnSelectionChangedListener o) {
        listeners.add(o);
    }

    private void setLinkTokenizer() {
        setEmojiCompatEnabled(false);
        mTokenizer = new LinkTokenizer();
        setOnItemClickListener(this);
        setTokenizer(mTokenizer);
        setThreshold(1);
        mChecklistAccessibilityHelper = new ChecklistAccessibilityHelper(this);
        ViewCompat.setAccessibilityDelegate(this, mChecklistAccessibilityHelper);
    }

    private boolean shouldOverridePredictiveTextBehavior() {
        String currentKeyboard = Settings.Secure.getString(
                getContext().getContentResolver(),
                Settings.Secure.DEFAULT_INPUT_METHOD
        );

        return "samsung".equals(Build.MANUFACTURER.toLowerCase(Locale.US)) && Build.VERSION.SDK_INT >= 33 &&
                (currentKeyboard != null && currentKeyboard.startsWith("com.samsung.android.honeyboard"));
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        InputConnection baseInputConnection = super.onCreateInputConnection(outAttrs);

        if (shouldOverridePredictiveTextBehavior()) {
            AppLog.add(AppLog.Type.EDITOR, "Samsung keyboard detected, overriding predictive text behavior");
            return new SamsungInputConnection(this, baseInputConnection);
        }

        return baseInputConnection;
    }

    @Override
    public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
        AnalyticsTracker.track(
                AnalyticsTracker.Stat.INTERNOTE_LINK_CREATED,
                AnalyticsTracker.CATEGORY_LINK,
                "internote_link_created"
        );
        @SuppressWarnings("unchecked")
        Bucket.ObjectCursor<Note> cursor = (Bucket.ObjectCursor<Note>) parent.getAdapter().getItem(position);
        String key = cursor.getString(cursor.getColumnIndexOrThrow(Note.KEY_PROPERTY)).replace("note", "");
        String text = SimplenoteLinkify.getNoteLink(key);
        int start = Math.max(getSelectionStart(), 0);
        int end = Math.max(getSelectionEnd(), 0);
        getEditableText().replace(Math.min(start, end), Math.max(start, end), text, 0, text.length());
    }

    @Override
    protected void onSelectionChanged(int selStart, int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        mKeepScrollPosition = false;
        mCursorScrollOwed = true;
        if (listeners != null) {
            for (OnSelectionChangedListener l : listeners)
                l.onSelectionChanged(selStart, selEnd);
        }
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            clearFocus();
        }

        return super.onKeyPreIme(keyCode, event);
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, Rect previouslyFocusedRect) {
        if (focused) {
            setCursorVisible(true);
        }

        super.onFocusChanged(focused, direction, previouslyFocusedRect);
        if (mChecklistAccessibilityHelper != null) {
            mChecklistAccessibilityHelper.onFocusChanged(focused, direction, previouslyFocusedRect);
        }
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        // Another text altogether, so a scroll to the old one's cursor is over.
        mFollowingCursor = false;
        super.setText(text, type);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            stopFollowingCursor();
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        // A wheel over the text: the inner scroll view takes it after this, so the outer one's listener never sees it.
        if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
            stopFollowingCursor();
        }
        return super.dispatchGenericMotionEvent(event);
    }

    /** The user has the scroll now. A scroll to the cursor under way is off, its next aim too if a layout waits. */
    private void stopFollowingCursor() {
        mKeepScrollPosition |= mFollowingCursor && isLayoutRequested();
        mFollowingCursor = false;
    }

    /** TextView scrolls to its cursor through here, also after a new layout that left the cursor where it was. */
    @Override
    public boolean bringPointIntoView(int offset) {
        if (mKeepScrollPosition) {
            return false;
        }
        boolean scrolled = super.bringPointIntoView(offset);
        mFollowingCursor |= scrolled;
        return scrolled;
    }

    @Override
    public boolean onPreDraw() {
        boolean draw = super.onPreDraw();
        mKeepScrollPosition = false;
        mCursorScrollOwed = false;
        return draw;
    }

    @Override
    protected boolean dispatchHoverEvent(MotionEvent event) {
        if (mChecklistAccessibilityHelper != null && mChecklistAccessibilityHelper.dispatchHoverEvent(event)) {
            return true;
        }
        return super.dispatchHoverEvent(event);
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int lengthBefore, int lengthAfter) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter);
        mChecklistIconPinnedLimit = -1;
        mKeepScrollPosition = false;
        if (mChecklistAccessibilityHelper != null) {
            mChecklistAccessibilityHelper.invalidateRoot();
        }
    }

    @Override
    public void setTextSize(int unit, float size) {
        super.setTextSize(unit, size);
        scheduleChecklistIconWindowUpdate();
    }

    @Override
    @SuppressLint("ClickableViewAccessibility") // The viewport's touches are only watched, never taken.
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mChecklistViewTreeObserver = getViewTreeObserver();
        mChecklistViewTreeObserver.addOnScrollChangedListener(mChecklistScrollListener);
        // A taller viewport exposes checklists without any scroll event: rotation, the keyboard going away.
        mChecklistViewport = findChecklistScrollView();
        if (mChecklistViewport != null) {
            mChecklistViewport.addOnLayoutChangeListener(mChecklistViewportListener);
            mChecklistViewport.setOnTouchListener(mChecklistViewportTouchListener);
            mChecklistViewport.setOnGenericMotionListener(mChecklistViewportWheelListener);
        }
        scheduleChecklistIconWindowUpdate();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelChecklistIconWindowUpdate();
        mChecklistIconWindowHandler.removeCallbacks(mReleaseChecklistIconHold);
        if (mChecklistViewTreeObserver != null) {
            mChecklistViewTreeObserver.removeOnScrollChangedListener(mChecklistScrollListener);
            mChecklistViewTreeObserver = null;
        }
        if (mChecklistViewport != null) {
            mChecklistViewport.removeOnLayoutChangeListener(mChecklistViewportListener);
            mChecklistViewport.setOnTouchListener(null);
            mChecklistViewport.setOnGenericMotionListener(null);
            mChecklistViewport = null;
        }
        mFollowingCursor = false;
        mKeepScrollPosition = false;
        mCursorScrollOwed = false;
        mFollowAfterResize = false;
        super.onDetachedFromWindow();
    }

    // Updates the ImageSpan drawable to the new checked state
    public void toggleCheckbox(final CheckableSpan checkableSpan) {
        final Editable editable = getText();

        final int checkboxStart = editable.getSpanStart(checkableSpan);
        final int checkboxEnd = editable.getSpanEnd(checkableSpan);
        if (checkboxStart < 0) {
            // The checklist was removed while the tap was being handled, so there is no state left to report.
            return;
        }

        setCursorVisible(false);
        HapticFeedbackUtils.performClockTick(this);

        if (mChecklistAccessibilityHelper != null) {
            mChecklistAccessibilityHelper.invalidateVirtualView(checkboxStart);
        }

        final int selectionStart = getSelectionStart();
        final int selectionEnd = getSelectionEnd();

        final ImageSpan[] imageSpans = editable.getSpans(checkboxStart, checkboxEnd, ImageSpan.class);
        // A checklist outside the icon window has no ImageSpan yet, but its state still changed.
        final CenteredImageSpan newImageSpan = imageSpans.length > 0
                ? new CenteredImageSpan(getContext(), checkboxIconDrawable(checkableSpan.isChecked()))
                : null;
        new Handler().post(() -> {
            if (newImageSpan != null) {
                // ImageSpans are static, so we need to remove the old one and replace :|
                editable.setSpan(newImageSpan, checkboxStart, checkboxEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                editable.removeSpan(imageSpans[0]);
                fixLineSpacing();
            }

            // Restore the selection
            if (selectionStart >= 0
                    && selectionStart <= editable.length()
                    && selectionEnd <= editable.length() && hasFocus()) {
                setSelection(selectionStart, selectionEnd);
                setCursorVisible(true);
            }

            if (mOnCheckboxToggledListener != null) {
                mOnCheckboxToggledListener.onCheckboxToggled();
            }
            scheduleChecklistIconWindowUpdate();
        });
    }

    private Drawable checkboxIconDrawable(boolean checked) {
        Context context = getContext();
        @DrawableRes int resDrawable = checked
                ? R.drawable.ic_checkbox_editor_checked_24dp
                : R.drawable.ic_checkbox_editor_unchecked_24dp;
        Drawable iconDrawable = DrawableUtils.tintDrawableWithAttribute(
                context,
                resDrawable,
                checked ? R.attr.colorAccent : R.attr.colorOnSurfaceVariant
        );
        int iconSize = DisplayUtils.getChecklistIconSize(context, false);
        iconDrawable.setBounds(0, 0, iconSize, iconSize);
        return iconDrawable;
    }

    private int findStartOfLineOfSelection() {
        int position = getSelectionStart();
        // getSelectionStart may return -1 if there is no selection nor cursor
        if (position == -1) {
            return 0;
        }
        Editable editable = getText();
        for (int i = position - 1; i >= 0; i--) {
            if (editable.charAt(i) == '\n') {
                return i + 1;
            }
        }
        return 0;
    }

    private int findEndOfLineOfSelection() {
        // getSelectionEnd may return -1 if there is no selection nor cursor
        // and as the minimum position is 0, use the max value between 0 and getSelectionEnd()
        int position = Math.max(0, getSelectionEnd());
        Editable editable = getText();
        for (int i = position; i < editable.length(); i++) {
            if (editable.charAt(i) == '\n') {
                // We return the max here, because when the cursor is at an empty line,
                // i-1 would point to the start of line
                return Math.max(i - 1, position);
            }
        }
        return editable.length();
    }

    public void insertChecklist() {
        final int start = findStartOfLineOfSelection();
        final int end = findEndOfLineOfSelection();

        SpannableStringBuilder workingString = new SpannableStringBuilder(getText().subSequence(start, end));
        Editable editable = getText();
        if (editable.length() < start || editable.length() < end) {
            return;
        }

        int previousSelection = getSelectionStart();
        CheckableSpan[] checkableSpans = workingString.getSpans(0, workingString.length(), CheckableSpan.class);
        if (checkableSpans.length > 0) {
            // Remove any CheckableSpans found
            for (CheckableSpan span: checkableSpans) {
                workingString.replace(
                        workingString.getSpanStart(span),
                        workingString.getSpanEnd(span) + 1,
                        ""
                );
                workingString.removeSpan(span);
            }

            editable.replace(start, end, workingString);

            if (checkableSpans.length == 1) {
                int newSelection = Math.max(previousSelection - CHECKBOX_LENGTH, 0);
                if (editable.length() >= newSelection) {
                    setSelection(newSelection);
                }
            }
        } else {
            // Insert a checklist for each line
            String[] lines = workingString.toString().split("(?<=\n)");
            StringBuilder resultString = new StringBuilder();

            for (String lineString: lines) {
                // Preserve the spaces before the text
                int leadingSpaceCount;
                if (lineString.trim().length() == 0) {
                    // Only whitespace content, get count of spaces
                    leadingSpaceCount = lineString.length() - lineString.replaceAll(" ", "").length();
                } else {
                    // Get count of spaces up to first non-whitespace character
                    leadingSpaceCount = lineString.indexOf(lineString.trim());
                }

                if (leadingSpaceCount > 0) {
                    resultString.append(new String(new char[leadingSpaceCount]).replace('\0', ' '));
                    lineString = lineString.substring(leadingSpaceCount);
                }

                resultString
                        .append(ChecklistUtils.UNCHECKED_MARKDOWN)
                        .append(" ")
                        .append(lineString);
            }

            editable.replace(start, end, resultString);

            int newSelection = Math.max(previousSelection, 0) + (lines.length * CHECKBOX_LENGTH);
            if (editable.length() >= newSelection) {
                setSelection(newSelection);
            }
        }
    }

    // Returns true if the current editor selection is on the same line
    private boolean selectionIsOnSameLine() {
        int selectionStart = getSelectionStart();
        int selectionEnd = getSelectionEnd();
        Layout layout = getLayout();

        if (selectionStart >= 0 && selectionEnd >= 0) {
            return layout.getLineForOffset(selectionStart) == layout.getLineForOffset(selectionEnd);
        }

        return false;
    }

    /**
     * TextView reports the whole text to the autofill service after every change. A conversion makes one change per
     * checklist, and that many reports can overflow the Binder buffer: one then throws out of replace(), which stops
     * the conversion and leaves that line to be saved without its marker.
     */
    @Override
    @RequiresApi(Build.VERSION_CODES.O)
    public int getAutofillType() {
        return mIsConvertingChecklists ? AUTOFILL_TYPE_NONE : super.getAutofillType();
    }

    public void fixLineSpacing() {
        // Prevents line heights from compacting
        // https://issuetracker.google.com/issues/37009353
        float lineSpacingExtra = getLineSpacingExtra();
        float lineSpacingMultiplier = getLineSpacingMultiplier();
        setLineSpacing(0.0f, 1.0f);
        setLineSpacing(lineSpacingExtra, lineSpacingMultiplier);
    }

    public interface OnSelectionChangedListener {
        void onSelectionChanged(int selStart, int selEnd);
    }

    // Replaces any CheckableSpans with their markdown counterpart (e.g. '- [ ]')
    public String getPlainTextContent() {
        if (getText() == null) {
            return "";
        }

        SpannableStringBuilder content = new SpannableStringBuilder(getText());
        CheckableSpan[] spans = content.getSpans(0, content.length(), CheckableSpan.class);
        for(CheckableSpan span: spans) {
            int start = content.getSpanStart(span);
            int end = content.getSpanEnd(span);
            ((Editable) content).replace(
                    start,
                    end,
                    span.isChecked() ? ChecklistUtils.CHECKED_MARKDOWN : ChecklistUtils.UNCHECKED_MARKDOWN);
        }

        return content.toString();
    }

    // Replaces any CheckableSpans with their markdown preview counterpart (e.g. '- [\u2a2f]')
    public String getPreviewTextContent() {
        if (getText() == null) {
            return "";
        }

        SpannableStringBuilder content = new SpannableStringBuilder(getText());
        CheckableSpan[] spans = content.getSpans(0, content.length(), CheckableSpan.class);
        for(CheckableSpan span: spans) {
            int start = content.getSpanStart(span);
            int end = content.getSpanEnd(span);
            ((Editable) content).replace(
                    start,
                    end,
                    span.isChecked() ? ChecklistUtils.CHECKED_MARKDOWN_PREVIEW : ChecklistUtils.UNCHECKED_MARKDOWN);
        }

        return content.toString();
    }


    public void processChecklists() {
        if (getText() == null || getText().length() == 0 || getContext() == null) {
            return;
        }
        processChecklists(0, getText().length());
    }

    public void processChecklists(int start, int count) {
        // Each replacement is reported to the text watchers, and one of them converts after a change. A conversion
        // started from there would move the text under the offsets the running one is working through.
        if (mIsConvertingChecklists) {
            return;
        }
        if (getText() == null || getText().length() == 0 || getContext() == null) {
            return;
        }

        Editable editable = getText();
        int safeStart = Math.max(0, Math.min(start, editable.length()));
        int safeEnd = Math.max(safeStart, Math.min(start + Math.max(0, count), editable.length()));

        int paraStart = 0;
        for (int i = safeStart - 1; i >= 0; i--) {
            if (editable.charAt(i) == '\n') {
                paraStart = i + 1;
                break;
            }
        }
        int nextNewline = TextUtils.indexOf(editable, '\n', safeEnd);
        int paraEnd = (nextNewline == -1) ? editable.length() : nextNewline;

        if (TextUtils.indexOf(editable, '[', paraStart, paraEnd) == -1) {
            scheduleChecklistIconWindowUpdate();
            return;
        }

        sortSpans(editable);

        mIsConvertingChecklists = true;
        try {
            ChecklistUtils.addEditorChecklistSpans(
                getContext(),
                editable,
                ThemeUtils.getColorResourceFromAttribute(getContext(), R.attr.colorAccent),
                ThemeUtils.getColorResourceFromAttribute(getContext(), R.attr.colorOnSurfaceVariant)
            );
        } catch (Exception e) {
            if (!mHasReportedChecklistException) {
                mHasReportedChecklistException = true;
                reportChecklistError(e);
            }
        } finally {
            mIsConvertingChecklists = false;
        }

        discardLayoutIfOutOfSync();
        scheduleChecklistIconWindowUpdate();
        if (mChecklistAccessibilityHelper != null) {
            mChecklistAccessibilityHelper.invalidateRoot();
        }
    }

    /**
     * Keeps a [CenteredImageSpan] checkbox only for the checklists around the visible area. Every other
     * [CenteredImageSpan] is an UpdateLayout span, so DynamicLayout reflows its paragraph twice per keystroke.
     *
     * <p>The update is posted rather than run inline because [processChecklists] is called from inside a text change,
     * where adding or removing a span re-enters DynamicLayout's span watchers. Posting also coalesces the several
     * updates a single keystroke can request into one.
     */
    private void scheduleChecklistIconWindowUpdate() {
        if (mChecklistIconWindowUpdateQueued) {
            return;
        }
        mChecklistIconWindowUpdateQueued = true;
        mChecklistIconWindowUpdate = () -> {
            mChecklistIconWindowUpdateQueued = false;
            mChecklistIconWindowUpdate = null;
            updateChecklistIconWindow();
        };
        mChecklistIconWindowHandler.post(mChecklistIconWindowUpdate);
    }

    private void cancelChecklistIconWindowUpdate() {
        if (mChecklistIconWindowUpdate == null) {
            return;
        }
        mChecklistIconWindowHandler.removeCallbacks(mChecklistIconWindowUpdate);
        mChecklistIconWindowUpdate = null;
        mChecklistIconWindowUpdateQueued = false;
    }

    void updateChecklistIconWindow() {
        Editable editable = getText();
        if (editable == null || editable.length() == 0) {
            return;
        }
        ensureChecklistIconWindow();

        // Without a scrolling ancestor there is no viewport to window against, so every checklist keeps its icon.
        NestedScrollView scrollView = findChecklistScrollView();
        int limit = editable.length();
        if (scrollView != null) {
            limit = checklistIconLimitAt(scrollView, scrollView.getScrollY(), editable.length());
        }

        if (mChecklistIconPinnedLimit >= 0) {
            if (getLayout() == null) {
                // There is no window to compute, so icons are only added, up to the hold, until the layout is back.
                // Adding all of them would have the scroll that follows take them away again.
                limit = Math.max(mChecklistIconPinnedLimit, mChecklistIconWindow.lastIconStart(editable));
            } else if (limit >= mChecklistIconPinnedLimit) {
                mChecklistIconPinnedLimit = -1;
            } else {
                limit = mChecklistIconPinnedLimit;
            }
        }

        int heightBefore = getLayout() == null ? 0 : getLayout().getHeight();
        // A layout that only the icons ask for must not undo a scroll away from the cursor, even one that has just
        // brought the cursor into view. It follows a cursor that has just changed, and one that is being scrolled to,
        // which has to be aimed again as icons arrive above it.
        boolean resized = mFollowAfterResize;
        mFollowAfterResize = false;
        boolean keepScroll = scrollView != null && isFocused() && !resized && !mFollowingCursor && !mCursorScrollOwed
                && !isLayoutRequested();
        if (scrollView != null && isCursorInView(scrollView, scrollView.getHeight())) {
            mFollowingCursor = false;
        }
        int changes = mChecklistIconWindow.apply(editable, limit, this::checkboxIconDrawable);
        // Up to Android 8.1 a reflow of part of the layout drops the line spacing of its last line. Later versions only
        // gain from a fresh layout after a bulk change, such as the note opening: each reflow splits the layout into
        // more blocks, which makes drawing the note while typing slower.
        if (changes > 0 && (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || changes >= CHECKLIST_ICON_BULK_CHANGE)) {
            fixLineSpacing();
        } else if (changes > 0 && getLayout() != null && getLayout().getHeight() != heightBefore) {
            // Icons that fit their lines, as with large fonts, move nothing.
            redrawLinesBelowIconChanges(editable);
        }
        mKeepScrollPosition |= keepScroll && isLayoutRequested();
        if (resized && isFocused()) {
            bringPointIntoView(getSelectionEnd());
        }
    }

    /** Whether the whole of the cursor's line is inside the top {@code height} pixels of the viewport. */
    private boolean isCursorInView(NestedScrollView viewport, int height) {
        Layout layout = getLayout();
        int cursor = getSelectionEnd();
        if (layout == null || cursor < 0) {
            return false;
        }
        int line = layout.getLineForOffset(cursor);
        int textTop = topWithin(viewport) + getTotalPaddingTop() - viewport.getScrollY();
        return textTop + layout.getLineTop(line) >= 0 && textTop + layout.getLineBottom(line) <= height;
    }

    /**
     * The editor draws its text from blocks it recorded before, and DynamicLayout moves them only when a reflow changes
     * the number of lines. An icon changes a line's height alone, so without this the lines below a change stay drawn
     * where they were, over their neighbours.
     */
    private void redrawLinesBelowIconChanges(Editable editable) {
        if (!mChecklistIconWindow.changeLineCountForAMoment(editable, getLayout())) {
            // Records every block again, which costs far more on a long note.
            setShadowLayer(getShadowRadius(), getShadowDx(), getShadowDy(), getShadowColor());
        }
    }

    private void ensureChecklistIconWindow() {
        if (mChecklistIconWindow == null) {
            mChecklistIconWindow = new ChecklistIconWindow(getContext());
        }
    }

    private int checklistIconLimitAt(NestedScrollView scrollView, int scrollY, int textLength) {
        ensureChecklistIconWindow();
        int viewportHeight = scrollView.getHeight();
        int visibleBottom = scrollY - topWithin(scrollView) + viewportHeight;
        return mChecklistIconWindow.limitOffset(getLayout(), visibleBottom, viewportHeight, textLength);
    }

    /**
     * Scrolls {@code viewport} so that the line of {@code offset} is at its top. A checkbox icon is taller than the
     * text line it replaces and the window gives the icons of the checklists above the viewport back only after a
     * scroll, so a position computed first, such as a search match, would land on other content once they arrive.
     * The checklists up to the target get their icons right away instead, and the scroll waits for the layout pass
     * that makes room for them: the scroll view clamps a scroll to the height it has laid out.
     *
     * <p>The line is read after that pass too: an icon can wrap a line above the target differently, and a note that
     * has only just loaded can be between layouts, where there is no line to read yet.
     */
    public void scrollViewportToOffset(NestedScrollView viewport, int offset, boolean animate) {
        Editable editable = getText();
        if (editable == null || editable.length() == 0) {
            return;
        }

        int target = Math.max(0, Math.min(offset, editable.length()));
        // Up to the next paragraph's icon. A target in the last lines of a note can still stop short of the top,
        // because what follows it gets no icons until the scroll has arrived.
        int nextNewline = TextUtils.indexOf(editable, '\n', target);
        holdChecklistIcons(nextNewline < 0 ? editable.length() : nextNewline + 1);
        viewport.post(() -> {
            restartChecklistIconHold();
            Layout layout = getLayout();
            if (layout != null) {
                int line = layout.getLineForOffset(Math.min(target, layout.getText().length()));
                scrollViewport(viewport, layout.getLineTop(line), animate);
            }
        });
    }

    /** Scrolls {@code viewport} to the saved position {@code scrollY}, with the icons above it in place first. */
    public void scrollViewportTo(NestedScrollView viewport, int scrollY) {
        Editable editable = getText();
        if (editable != null && editable.length() > 0 && getLayout() != null && findChecklistScrollView() != null) {
            holdChecklistIcons(checklistIconLimitAt(findChecklistScrollView(), scrollY, editable.length()));
        }
        viewport.post(() -> scrollViewport(viewport, scrollY, false));
    }

    private void scrollViewport(NestedScrollView viewport, int y, boolean animate) {
        if (animate) {
            // This replaces a scroll to the cursor. A plain one, restoring a position, lets it carry on.
            mFollowingCursor = false;
            viewport.smoothScrollTo(0, y);
        } else {
            viewport.scrollTo(0, y);
        }
    }

    /**
     * Keeps the icons of the checklists up to {@code limit} until the window gets there, the text changes, or a second
     * has passed: the scroll the hold is for can be interrupted or clamped and never get there.
     */
    private void holdChecklistIcons(int limit) {
        mChecklistIconPinnedLimit = limit;
        // The scroll these icons are for goes somewhere else, which ends any scroll to the cursor.
        mFollowingCursor = false;
        // A queued update would run before the layout pass, find no layout and give every checklist its icon back.
        cancelChecklistIconWindowUpdate();
        updateChecklistIconWindow();
        // Armed after the icons are added: that can take longer than the hold on a long note.
        restartChecklistIconHold();
    }

    /**
     * Gives the hold its full time from now. The layout passes before the scroll can take longer than the hold lasts,
     * so it starts again with the scroll: ending while the scroll is on its way would leave it short of its target.
     */
    private void restartChecklistIconHold() {
        if (mChecklistIconPinnedLimit >= 0) {
            mChecklistIconWindowHandler.removeCallbacks(mReleaseChecklistIconHold);
            mChecklistIconWindowHandler.postDelayed(mReleaseChecklistIconHold, CHECKLIST_ICON_HOLD_MILLIS);
        }
    }

    /**
     * The editor is wrapped in a NestedScrollView that is measured to its content and never scrolls, so the viewport
     * is the outermost scrolling ancestor instead.
     */
    private NestedScrollView findChecklistScrollView() {
        NestedScrollView scrollView = null;
        ViewParent parent = getParent();
        while (parent instanceof View) {
            View view = (View) parent;
            if (view instanceof NestedScrollView) {
                scrollView = (NestedScrollView) view;
            }
            parent = view.getParent();
        }
        return scrollView;
    }

    private int topWithin(View ancestor) {
        int top = 0;
        View view = this;
        ViewParent parent = getParent();
        while (parent != null && parent != ancestor) {
            top += view.getTop();
            if (!(parent instanceof View)) {
                break;
            }
            view = (View) parent;
            parent = view.getParent();
        }
        return top;
    }

    /**
     * After an insertion, SpannableStringBuilder does not sort its spans again until a span is added or removed.
     * Until then, the replace() calls that convert checklists can miss the TextWatcher of the DynamicLayout, which
     * then keeps line offsets beyond the end of the text and crashes the next draw (#1914). Adding and removing a
     * span sorts the spans again. A span at the end of the text is added at the end of the span array, so only the
     * spans that are out of order move.
     */
    private static void sortSpans(Editable editable) {
        Object marker = new Object();
        editable.setSpan(marker, editable.length(), editable.length(), Spanned.SPAN_POINT_POINT);
        editable.removeSpan(marker);
    }

    /**
     * Fallback for #1914: if a checklist conversion still missed the layout, discard the layout so that the next
     * draw does not read beyond the end of the text, and report it so that we know that sortSpans() is not enough.
     */
    private void discardLayoutIfOutOfSync() {
        Layout layout = getLayout();
        if (layout == null) {
            return;
        }

        int layoutEnd = layout.getLineEnd(layout.getLineCount() - 1);
        int textLength = layout.getText().length();
        if (layoutEnd == textLength) {
            return;
        }

        fixLineSpacing();

        if (!mHasReportedLayoutOutOfSync) {
            mHasReportedLayoutOutOfSync = true;
            reportChecklistError(new IllegalStateException(
                "Editor layout ends at " + layoutEnd + " but the text length is " + textLength
            ));
        }
    }

    private void reportChecklistError(Throwable error) {
        AppLog.add(AppLog.Type.EDITOR, "Checklist conversion error: " + error);

        if (mOnChecklistErrorListener != null) {
            mOnChecklistErrorListener.onChecklistError(error);
        }
    }

    public void setOnChecklistErrorListener(OnChecklistErrorListener listener) {
        mOnChecklistErrorListener = listener;
    }

    public void setOnCheckboxToggledListener(OnCheckboxToggledListener listener) {
        mOnCheckboxToggledListener = listener;
    }
}
