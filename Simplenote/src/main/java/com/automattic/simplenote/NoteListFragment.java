package com.automattic.simplenote;

import static com.automattic.simplenote.analytics.AnalyticsTracker.CATEGORY_SEARCH;
import static com.automattic.simplenote.analytics.AnalyticsTracker.Stat.RECENT_SEARCH_TAPPED;
import static com.automattic.simplenote.models.Suggestion.Type.HISTORY;
import static com.automattic.simplenote.models.Suggestion.Type.QUERY;
import static com.automattic.simplenote.models.Suggestion.Type.TAG;
import static com.automattic.simplenote.search.SearchQueryBuilder.TAG_PREFIX;
import static com.automattic.simplenote.utils.TagsAdapter.TRASH_ID;
import static com.automattic.simplenote.utils.PrefUtils.ALPHABETICAL_ASCENDING;
import static com.automattic.simplenote.utils.PrefUtils.ALPHABETICAL_DESCENDING;
import static com.automattic.simplenote.utils.PrefUtils.DATE_CREATED_ASCENDING;
import static com.automattic.simplenote.utils.PrefUtils.DATE_CREATED_DESCENDING;
import static com.automattic.simplenote.utils.PrefUtils.DATE_MODIFIED_ASCENDING;
import static com.automattic.simplenote.utils.PrefUtils.DATE_MODIFIED_DESCENDING;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.os.Bundle;
import android.os.Handler;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.TextAppearanceSpan;
import android.util.SparseBooleanArray;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.CursorAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.appcompat.widget.PopupMenu;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.automattic.simplenote.analytics.AnalyticsTracker;
import com.automattic.simplenote.models.Note;
import com.automattic.simplenote.models.Suggestion;
import com.automattic.simplenote.repositories.NoteQueryResult;
import com.automattic.simplenote.utils.AppLog;
import com.automattic.simplenote.utils.AppLog.Type;
import com.automattic.simplenote.utils.BrowserUtils;
import com.automattic.simplenote.utils.ChecklistUtils;
import com.automattic.simplenote.utils.DateTimeUtils;
import com.automattic.simplenote.utils.DisplayUtils;
import com.automattic.simplenote.utils.DrawableUtils;
import com.automattic.simplenote.utils.NetworkUtils;
import com.automattic.simplenote.utils.PrefUtils;
import com.automattic.simplenote.utils.SearchSnippetFormatter;
import com.automattic.simplenote.utils.SimplenoteLinkify;
import com.automattic.simplenote.utils.StrUtils;
import com.automattic.simplenote.utils.TextHighlighter;
import com.automattic.simplenote.utils.ThemeUtils;
import com.automattic.simplenote.utils.WidgetUtils;
import com.automattic.simplenote.viewmodels.NoteListUpdate;
import com.automattic.simplenote.viewmodels.NoteListViewModel;
import com.automattic.simplenote.viewmodels.SuggestionsUpdate;
import com.automattic.simplenote.widgets.RobotoRegularTextView;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.snackbar.Snackbar;
import com.simperium.client.Bucket;
import com.simperium.client.Bucket.ObjectCursor;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dagger.hilt.android.AndroidEntryPoint;

/**
 * A list fragment representing a list of Notes. This fragment also supports
 * tablet devices by allowing list items to be given an 'activated' state upon
 * selection. This helps indicate which item is currently being viewed in a
 * {@link NoteEditorFragment}.
 * <p>
 * Activities containing this fragment MUST implement the {@link Callbacks}
 * interface.
 */
@AndroidEntryPoint
public class NoteListFragment extends Fragment {
    /**
     * The preferences key representing the activated item position. Only used on tablets.
     */
    private static final String STATE_ACTIVATED_POSITION = "activated_position";
    private static final int POPUP_MENU_FIRST_ITEM_POSITION = 0;
    public static final String ACTION_NEW_NOTE = "com.automattic.simplenote.NEW_NOTE";
    /**
     * A dummy implementation of the {@link Callbacks} interface that does
     * nothing. Used only when this fragment is not attached to an activity.
     */
    private static Callbacks sCallbacks = new Callbacks() {
        @Override
        public void onActionModeCreated() {
        }

        @Override
        public void onActionModeDestroyed() {
        }

        @Override
        public void onNoteSelected(String noteID, String matchOffsets, boolean isMarkdownEnabled, boolean isPreviewEnabled) {
        }
    };
    protected NoteListAdapter mListAdapter;
    private RecyclerView mRecyclerView;
    private View mEmptyView;
    private ActionMode mActionMode;
    private View mRootView;
    private RobotoRegularTextView mEmptyViewButton;
    private ImageView mEmptyViewImage;
    private TextView mEmptyViewText;
    private View mDividerLine;
    private FloatingActionButton mFloatingActionButton;
    private boolean mIsCondensedNoteList;
    private final Set<Integer> mSelectedPositions = new HashSet<>();
    private RecyclerView mSuggestionList;
    private RelativeLayout mSuggestionLayout;
    private String mSelectedNoteId;
    private SuggestionAdapter mSuggestionAdapter;
    private NoteListViewModel mViewModel;
    /**
     * The search string the adapter's current cursor was built against — the delivered
     * NoteQueryResult.Notes searchSnapshot, never the live query text. Rendering decisions
     * keyed on it can never disagree with the columns the cursor actually carries (issue #142).
     */
    private String mRenderedSearchSnapshot;
    private int mTitleFontSize;
    private int mPreviewFontSize;
    /**
     * The fragment's current callback object, which is notified of list item
     * clicks.
     */
    private Callbacks mCallbacks = sCallbacks;
    /**
     * The current activated item position. Only used on tablets.
     */
    private int mActivatedPosition = ListView.INVALID_POSITION;

    /**
     * Mandatory empty constructor for the fragment manager to instantiate the
     * fragment (e.g. upon screen orientation changes).
     */
    public NoteListFragment() {
    }

    private final ActionMode.Callback mActionModeCallback = new ActionMode.Callback() {
        @Override
        public boolean onCreateActionMode(ActionMode actionMode, Menu menu) {
            mCallbacks.onActionModeCreated();
            MenuInflater inflater = actionMode.getMenuInflater();
            inflater.inflate(R.menu.bulk_edit, menu);
            DrawableUtils.tintMenuWithAttribute(getActivity(), menu, R.attr.colorPrimary);
            mActionMode = actionMode;
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            return false;
        }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            if (!mSelectedPositions.isEmpty()) {
                int itemId = item.getItemId();
                if (itemId == R.id.menu_link) {
                    AnalyticsTracker.track(
                        AnalyticsTracker.Stat.INTERNOTE_LINK_COPIED,
                        AnalyticsTracker.CATEGORY_LINK,
                        "internote_link_copied_list"
                    );
                    BrowserUtils.copyToClipboard(requireContext(), getSelectedNoteLinks());
                    mode.finish();
                    return true;
                } else if (itemId == R.id.menu_trash) {
                    trashSelectedNotes();
                    return true;
                } else if (itemId == R.id.menu_pin) {
                    pinSelectedNotes();
                    return true;
                }
            }
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode) {
            mCallbacks.onActionModeDestroyed();
            mActionMode = null;
            mSelectedPositions.clear();
            if (mListAdapter != null) {
                mListAdapter.setSelectedPositions(mSelectedPositions);
                mListAdapter.notifyDataSetChanged();
            }
            if (getActivity() != null) {
                NotesActivity notesActivity = (NotesActivity) getActivity();
                if (mSelectedNoteId == null) {
                    notesActivity.showDetailPlaceholder();
                }
            }
        }
    };

    private void startActionMode() {
        if (getActivity() != null) {
            mActionMode = getActivity().startActionMode(mActionModeCallback);
        }
    }

    private void togglePositionSelection(int position) {
        if (mSelectedPositions.contains(position)) {
            mSelectedPositions.remove(position);
        } else {
            mSelectedPositions.add(position);
        }
        if (mSelectedPositions.isEmpty() && mActionMode != null) {
            mActionMode.finish();
        } else if (mActionMode != null) {
            int checkedCount = mSelectedPositions.size();
            mActionMode.setTitle(getResources().getQuantityString(R.plurals.selected_notes, checkedCount, checkedCount));
            if (mListAdapter != null) {
                mListAdapter.setSelectedPositions(mSelectedPositions);
                mListAdapter.notifyDataSetChanged();
            }
        }
    }

    private void pinSelectedNotes() {
        List<String> notesToPin = new ArrayList<>();
        List<String> notesToUnpin = new ArrayList<>();

        for (int position : mSelectedPositions) {
            if (position >= 0 && position < mListAdapter.getItemCount()) {
                Note note = mListAdapter.getNote(position);
                if (note.isPinned()) {
                    notesToUnpin.add(note.getSimperiumKey());
                } else {
                    notesToPin.add(note.getSimperiumKey());
                }
            }
        }

        mViewModel.pinNotes(notesToPin, notesToUnpin, () -> {
            if (mActionMode != null) {
                mActionMode.finish();
            }
            refreshList();
        });
    }

    private void trashSelectedNotes() {
        List<String> notesToTrash = new ArrayList<>();
        List<String> notesToRestore = new ArrayList<>();
        final List<String> deletedNoteIds = new ArrayList<>();

        for (int position : mSelectedPositions) {
            if (position >= 0 && position < mListAdapter.getItemCount()) {
                Note note = mListAdapter.getNote(position);
                deletedNoteIds.add(note.getSimperiumKey());

                if (note.isDeleted()) {
                    notesToRestore.add(note.getSimperiumKey());
                } else {
                    notesToTrash.add(note.getSimperiumKey());
                }
            }
        }

        mViewModel.trashNotes(notesToTrash, notesToRestore, () -> {
            NotesActivity notesActivity = (NotesActivity) getActivity();

            if (notesActivity != null) {
                notesActivity.showUndoBarWithNoteIds(deletedNoteIds);
            }

            if (!isDetached()) {
                updateSelectionAfterTrashAction();
                if (mActionMode != null) {
                    mActionMode.finish();
                }
                refreshList();
            }
        });
    }

    private String getSelectedNoteLinks() {
        StringBuilder links = new StringBuilder();
        for (int position : mSelectedPositions) {
            if (position >= 0 && position < mListAdapter.getItemCount()) {
                Note note = mListAdapter.getNote(position);
                links.append(SimplenoteLinkify.getNoteLinkWithTitle(note.getTitle(), note.getSimperiumKey())).append("\n");
            }
        }
        return links.toString();
    }

    public List<Integer> getSelectedNotesPositions() {
        List<Integer> positions = new ArrayList<>(mSelectedPositions);
        Collections.sort(positions);
        return positions;
    }

    public void updateSelectionAfterTrashAction() {
        if (DisplayUtils.isLargeScreenLandscape(getActivity())) {
            List<Integer> deletedNotesPositions = getSelectedNotesPositions();
            if (deletedNotesPositions.isEmpty()) return;

            int firstDeletedNote = deletedNotesPositions.get(0);
            int positionToSelect = -1;
            for (int i = firstDeletedNote + 1; i < mListAdapter.getItemCount(); i++) {
                if (!deletedNotesPositions.contains(i)) {
                    positionToSelect = i;
                    break;
                }
            }
            if (positionToSelect == -1) {
                for (int i = firstDeletedNote - 1; i >= 0; i--) {
                    if (!deletedNotesPositions.contains(i)) {
                        positionToSelect = i;
                        break;
                    }
                }
            }

            if (positionToSelect != -1 && positionToSelect < mListAdapter.getItemCount()) {
                Note noteToSelect = mListAdapter.getNote(positionToSelect);
                mCallbacks.onNoteSelected(noteToSelect.getSimperiumKey(), null, noteToSelect.isMarkdownEnabled(), noteToSelect.isPreviewEnabled());
                mSelectedNoteId = noteToSelect.getSimperiumKey();
                if (mListAdapter != null) {
                    mListAdapter.setSelectedNoteId(mSelectedNoteId);
                }
            } else {
                if (getActivity() != null) {
                    ((NotesActivity) getActivity()).showDetailPlaceholder();
                }
            }
        }
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppLog.add(Type.NETWORK, NetworkUtils.getNetworkInfo(requireContext()));
        AppLog.add(Type.SCREEN, "Created (NoteListFragment)");
        mViewModel = new ViewModelProvider(this).get(NoteListViewModel.class);

        if (savedInstanceState != null) {
            // The legacy search fields died with the fragment instance; the view model outlives
            // it across a recreation, so restore their fresh-instance defaults explicitly.
            // The sticky pre-rotation search delivery may render one stale search frame
            // before the resume refresh supersedes it; legacy showed an empty list here.
            mViewModel.stopSearching();
            mViewModel.clearSearchQuery();
        }
    }

    protected void getPrefs() {
        mIsCondensedNoteList = PrefUtils.getBoolPref(getActivity(), PrefUtils.PREF_CONDENSED_LIST, false);
        mTitleFontSize = PrefUtils.getFontSize(getActivity());
        mPreviewFontSize = mTitleFontSize - 2;
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_notes_list, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        NotesActivity notesActivity = (NotesActivity) requireActivity();

        if (ACTION_NEW_NOTE.equals(notesActivity.getIntent().getAction()) &&
            !notesActivity.userIsUnauthorized()) {
            //if user tap on "app shortcut", create a new note
            createNewNote("", "new_note_shortcut");
        }

        mRootView = view.findViewById(R.id.list_root);

        mEmptyView = view.findViewById(android.R.id.empty);
        mEmptyView.setVisibility(View.GONE);
        mEmptyViewButton = mEmptyView.findViewById(R.id.button);
        mEmptyViewImage = mEmptyView.findViewById(R.id.image);
        mEmptyViewText = mEmptyView.findViewById(R.id.text);
        setEmptyListImage(R.drawable.ic_notes_24dp);
        setEmptyListMessage(getString(R.string.empty_notes_all));
        mDividerLine = view.findViewById(R.id.divider_line);

        if (DisplayUtils.isLargeScreenLandscape(notesActivity)) {
            mDividerLine.setVisibility(View.VISIBLE);
        }

        mFloatingActionButton = view.findViewById(R.id.fab_button);
        mFloatingActionButton.setOnClickListener(v -> createNewNote("", "action_bar_button"));
        mFloatingActionButton.setOnLongClickListener(v -> {
            if (v.isHapticFeedbackEnabled()) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }

            Toast.makeText(getContext(), requireContext().getString(R.string.new_note), Toast.LENGTH_SHORT).show();
            return true;
        });

        mSuggestionLayout = view.findViewById(R.id.suggestion_layout);
        mSuggestionList = view.findViewById(R.id.suggestion_list);
        mSuggestionAdapter = new SuggestionAdapter(new ArrayList<Suggestion>());
        mSuggestionList.setAdapter(mSuggestionAdapter);
        mSuggestionList.setLayoutManager(new LinearLayoutManager(requireContext()));

        mRecyclerView = view.findViewById(R.id.note_list);
        mRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        mListAdapter = new NoteListAdapter(
            (note, position) -> {
                if (mActionMode != null) {
                    togglePositionSelection(position);
                } else {
                    onNoteClicked(note, position);
                }
                return kotlin.Unit.INSTANCE;
            },
            (note, position) -> {
                if (mActionMode == null) {
                    NotesActivity activity = (NotesActivity) getActivity();
                    if (activity != null && activity.getSelectedTag() != null && activity.getSelectedTag().id != TRASH_ID) {
                        startActionMode();
                        togglePositionSelection(position);
                        return true;
                    }
                }
                return false;
            }
        );
        mRecyclerView.setAdapter(mListAdapter);

        ItemTouchHelper itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT) {
            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder, @NonNull RecyclerView.ViewHolder target) {
                return false;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
                int position = viewHolder.getAdapterPosition();
                if (position != RecyclerView.NO_POSITION && position < mListAdapter.getItemCount()) {
                    Note note = mListAdapter.getNote(position);
                    NotesActivity activity = (NotesActivity) getActivity();
                    if (activity != null) {
                        activity.trashNote(note);
                    }
                }
            }

            @Override
            public int getSwipeDirs(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
                NotesActivity activity = (NotesActivity) getActivity();
                if (activity != null && activity.getSelectedTag() != null && activity.getSelectedTag().id == TRASH_ID) {
                    return 0;
                }
                return super.getSwipeDirs(recyclerView, viewHolder);
            }
        });
        itemTouchHelper.attachToRecyclerView(mRecyclerView);

        mViewModel.getNoteList().observe(getViewLifecycleOwner(), this::onNoteListUpdated);
        mViewModel.getSuggestions().observe(getViewLifecycleOwner(), this::onSuggestionsUpdated);
    }

    /**
     * Applies a suggestion feed exactly as the legacy inline queries did: getSearchItems
     * diffed the recent searches into whichever adapter was live (even the tag-suggestion one,
     * as the preference-bucket listeners fired), while getTagSuggestions installed a fresh
     * adapter.
     */
    private void onSuggestionsUpdated(SuggestionsUpdate update) {
        if (update.isRecentSearches()) {
            mSuggestionAdapter.updateItems(update.getSuggestions());
        } else {
            mSuggestionAdapter = new SuggestionAdapter(update.getSuggestions());
            mSuggestionList.setAdapter(mSuggestionAdapter);
        }
    }

    /**
     * Renders a refresh delivered by {@link NoteListViewModel}, running the exact callback
     * chain RefreshListTask.onPostExecute ran. The adapter closes the previous cursor inside
     * changeCursor; the invalid-query contract clears the list. On a sticky redelivery (view
     * recreated, same update instance) only the idempotent cursor swap repeats.
     */
    private void onNoteClicked(Note note, int position) {
        if (note == null) return;
        mSelectedNoteId = note.getSimperiumKey();
        if (mListAdapter != null) {
            mListAdapter.setSelectedNoteId(mSelectedNoteId);
            mListAdapter.notifyDataSetChanged();
        }

        String matchOffsets = null;
        if (mViewModel.isSearching()) {
            matchOffsets = mRenderedSearchSnapshot;
        }

        mCallbacks.onNoteSelected(
            note.getSimperiumKey(),
            matchOffsets,
            note.isMarkdownEnabled(),
            note.isPreviewEnabled()
        );
    }

    private void onNoteListUpdated(NoteListUpdate update) {
        int count;

        if (getActivity() == null || getActivity().isFinishing()) {
            return;
        }

        if (update.getResult() instanceof NoteQueryResult.Notes) {
            NoteQueryResult.Notes notes = (NoteQueryResult.Notes) update.getResult();
            Bucket.ObjectCursor<Note> cursor = notes.getCursor();

            if (cursor.isClosed()) {
                if (mViewModel.isSearching()) {
                    mViewModel.refreshListForSearch();
                } else {
                    refreshList();
                }
                return;
            }

            mRenderedSearchSnapshot = notes.getSearchSnapshot();
            List<Note> list = cursorToNotesList(cursor);
            if (mListAdapter != null) {
                mListAdapter.setCondensed(mIsCondensedNoteList);
                mListAdapter.setSearching(mViewModel.isSearching());
                mListAdapter.setTitleFontSize(mTitleFontSize);
                mListAdapter.setPreviewFontSize(mPreviewFontSize);
                mListAdapter.setSortPreference(PrefUtils.getIntPref(requireContext(), PrefUtils.PREF_SORT_ORDER));
                mListAdapter.setSelectedNoteId(mSelectedNoteId);
                mListAdapter.setSelectedPositions(mSelectedPositions);
                mListAdapter.submitList(list);
            }
            count = list.size();
        } else {
            mRenderedSearchSnapshot = null;
            if (mListAdapter != null) {
                mListAdapter.submitList(Collections.emptyList());
            }
            count = 0;
        }

        if (!update.consumeSideEffects()) {
            return;
        }

        NotesActivity notesActivity = (NotesActivity) getActivity();

        if (notesActivity != null) {
            if (update.isFromNavSelect() && DisplayUtils.isLargeScreenLandscape(notesActivity)) {
                if (count == 0) {
                    notesActivity.showDetailPlaceholder();
                } else {
                    selectFirstNote();
                }
            } else if (mSelectedNoteId != null && count > 0) {
                notesActivity.hideDetailPlaceholder();
            }

            notesActivity.updateTrashMenuItem(true);
        }

        updateEmptyViewVisibility(count);
    }

    private List<Note> cursorToNotesList(Bucket.ObjectCursor<Note> cursor) {
        List<Note> list = new ArrayList<>();
        if (cursor != null && !cursor.isClosed()) {
            cursor.moveToPosition(-1);
            while (cursor.moveToNext()) {
                list.add(cursor.getObject());
            }
        }
        return list;
    }

    private void updateEmptyViewVisibility(int count) {
        if (mEmptyView != null && mRecyclerView != null) {
            if (count == 0) {
                mEmptyView.setVisibility(View.VISIBLE);
                mRecyclerView.setVisibility(View.GONE);
            } else {
                mEmptyView.setVisibility(View.GONE);
                mRecyclerView.setVisibility(View.VISIBLE);
            }
        }
    }

    public void scrollToNote(String id) {
        if (mRecyclerView != null && mListAdapter != null && id != null) {
            for (int i = 0; i < mListAdapter.getItemCount(); i++) {
                Note note = mListAdapter.getNote(i);
                if (id.equals(note.getSimperiumKey())) {
                    mRecyclerView.smoothScrollToPosition(i);
                    break;
                }
            }
        }
    }

    public void setLongClickable(boolean clickable) {
        if (mRecyclerView != null) {
            mRecyclerView.setLongClickable(clickable);
        }
    }

    public void clearSelection() {
        if (mActionMode != null) {
            mActionMode.finish();
        }
        mSelectedNoteId = null;
        mSelectedPositions.clear();
        if (mListAdapter != null) {
            mListAdapter.setSelectedNoteId(null);
            mListAdapter.setSelectedPositions(mSelectedPositions);
            mListAdapter.notifyDataSetChanged();
        }
    }

    public void selectFirstNote() {
        if (mListAdapter != null && mListAdapter.getItemCount() > 0) {
            Note selectedNote = mListAdapter.getNote(0);
            onNoteClicked(selectedNote, 0);
        }
    }

    public void setNoteSelected(String selectedNoteID) {
        mSelectedNoteId = selectedNoteID;
        if (mListAdapter != null) {
            mListAdapter.setSelectedNoteId(selectedNoteID);
            mListAdapter.notifyDataSetChanged();
        }
    }

    public void removeNote(String noteId) {
        if (mSelectedNoteId != null && mSelectedNoteId.equals(noteId)) {
            mSelectedNoteId = null;
            if (mListAdapter != null) {
                mListAdapter.setSelectedNoteId(null);
                mListAdapter.notifyDataSetChanged();
            }
        }
    }

    public void showListPadding(boolean show) {
        if (mRecyclerView != null) {
            mRecyclerView.setPadding(
                mRecyclerView.getPaddingLeft(),
                mRecyclerView.getPaddingTop(),
                mRecyclerView.getPaddingRight(),
                show ? (int) getResources().getDimension(R.dimen.note_list_item_padding_bottom_button) : 0
            );
        }
    }

    public void createNewNote(String title, String label) {
        if (!isAdded()) {
            return;
        }

        addNote(title);
        AnalyticsTracker.track(
            AnalyticsTracker.Stat.LIST_NOTE_CREATED,
            AnalyticsTracker.CATEGORY_NOTE,
            label
        );
    }

    @Override
    public void onAttach(@NonNull Context activity) {
        super.onAttach(activity);

        // Activities containing this fragment must implement its callbacks.
        if (!(activity instanceof Callbacks)) {
            throw new IllegalStateException("Activity must implement fragment's callbacks.");
        }

        mCallbacks = (Callbacks) activity;
    }

    @Override
    public void onResume() {
        super.onResume();
        getPrefs();

        if (mViewModel.isSearching()) {
            mViewModel.refreshListForSearch();
        } else {
            refreshList();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        AppLog.add(Type.SCREEN, "Paused (NoteListFragment)");
    }

    @Override
    public void onDetach() {
        super.onDetach();
        // Reset the active callbacks interface to the dummy implementation.
        mCallbacks = sCallbacks;
    }

    public void setEmptyListButton(String message) {
        if (mEmptyViewButton != null) {
            if (!message.isEmpty()) {
                mEmptyViewButton.setVisibility(View.VISIBLE);
                mEmptyViewButton.setText(message);
            } else {
                mEmptyViewButton.setVisibility(View.GONE);
            }
        }
    }

    public void setEmptyListImage(@DrawableRes int image) {
        if (mEmptyViewImage != null) {
            if (image != -1) {
                mEmptyViewImage.setVisibility(View.VISIBLE);
                mEmptyViewImage.setImageResource(image);
            } else {
                mEmptyViewImage.setVisibility(View.GONE);
            }
        }
    }

    public void setEmptyListMessage(String message) {
        if (mEmptyViewText != null && message != null) {
            mEmptyViewText.setText(message);
        }
    }

    public View getRootView() {
        return mRootView;
    }

    public void setDividerVisible(boolean visible) {
        mDividerLine.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    public void setFloatingActionButtonVisible(boolean visible) {
        if (mFloatingActionButton == null) return;

        if (visible) {
            mFloatingActionButton.show();
        } else {
            mFloatingActionButton.hide();
        }
    }

    public void refreshList() {
        refreshList(false);
    }

    public void refreshList(boolean fromNav) {
        // Detached-refresh contract, pinned by NoteListFragmentLifecycleTest: schedule nothing,
        // throw nothing. The guard must run before any view model access because a never-attached
        // fragment has no view model at all.
        Context context = getContext();
        if (context == null) {
            return;
        }

        NotesActivity notesActivity = (NotesActivity) getActivity();
        if (notesActivity == null) {
            return;
        }

        mViewModel.refreshList(notesActivity.getSelectedTag().getFilter(), fromNav);

        WidgetUtils.updateNoteWidgets(context.getApplicationContext());
    }

    public void refreshListFromNavSelect() {
        refreshList(true);
    }

    public void addNote(String title) {
        // Prevents jarring 'New note...' from showing in the list view when creating a new note
        NotesActivity notesActivity = (NotesActivity) requireActivity();

        if (!DisplayUtils.isLargeScreenLandscape(notesActivity)) {
            notesActivity.muteNoteChanges();
        }

        // Create & save new note
        Simplenote simplenote = (Simplenote) requireActivity().getApplication();
        Bucket<Note> notesBucket = simplenote.getNotesBucket();
        final Note note = notesBucket.newObject();
        note.setContent(title);
        note.setCreationDate(Calendar.getInstance());
        note.setModificationDate(note.getCreationDate());
        note.setMarkdownEnabled(PrefUtils.getBoolPref(getActivity(), PrefUtils.PREF_MARKDOWN_ENABLED, false));

        if (notesActivity.getSelectedTag() != null && notesActivity.getSelectedTag().name != null) {
            String tagName = notesActivity.getSelectedTag().name;

            if (!tagName.equals(getString(R.string.all_notes)) && !tagName.equals(getString(R.string.trash)) && !tagName.equals(getString(R.string.untagged_notes))) {
                note.setTagString(tagName);
            }
        }

        note.save();

        if (DisplayUtils.isLargeScreenLandscape(getActivity())) {
            // Hack: Simperium saves async so we add a small delay to ensure the new note is truly
            // saved before proceeding.
            new Handler().postDelayed(new Runnable() {
                @Override
                public void run() {
                    mCallbacks.onNoteSelected(note.getSimperiumKey(), null, note.isMarkdownEnabled(), note.isPreviewEnabled());
                }
            }, 50);
        } else {
            Bundle arguments = new Bundle();
            arguments.putString(NoteEditorFragment.ARG_ITEM_ID, note.getSimperiumKey());
            arguments.putBoolean(NoteEditorFragment.ARG_NEW_NOTE, true);
            arguments.putBoolean(NoteEditorFragment.ARG_MARKDOWN_ENABLED, note.isMarkdownEnabled());
            arguments.putBoolean(NoteEditorFragment.ARG_PREVIEW_ENABLED, note.isPreviewEnabled());
            Intent editNoteIntent = new Intent(getActivity(), NoteEditorActivity.class);
            editNoteIntent.putExtras(arguments);

            requireActivity().startActivityForResult(editNoteIntent, Simplenote.INTENT_EDIT_NOTE);
        }
    }

    /**
     * The search entry point NotesActivity's query listeners drive. State, suggestions, and
     * the submit refresh live in the view model; only the overlay visibility stays here (the
     * legacy method showed it, then hid it again in the same pass when submitting).
     */
    public void searchNotes(String searchString, boolean isSubmit) {
        mSuggestionLayout.setVisibility(isSubmit ? View.GONE : View.VISIBLE);
        mViewModel.searchNotes(searchString, isSubmit);
    }

    /**
     * Clear search and load all notes. The double refresh reproduces the legacy sequence: a
     * tag-filtered pass while the query is still set, then the final unfiltered pass — the
     * second superseding the first through the view model pipeline exactly as the legacy task
     * cancellation did.
     */
    public void clearSearch() {
        mViewModel.stopSearching();
        mSuggestionLayout.setVisibility(View.GONE);
        refreshList();

        if (mViewModel.hasSearchQuery()) {
            mViewModel.clearSearchQuery();
            refreshList();
        }
    }

    public void addSearchItem(String item, int index) {
        mViewModel.addRecentSearch(item, index);
    }

    /**
     * A callback interface that all activities containing this fragment must
     * implement. This mechanism allows activities to be notified of item
     * selections.
     */
    public interface Callbacks {
        /**
         * Callback for when action mode is created.
         */
        void onActionModeCreated();

        /**
         * Callback for when action mode is destroyed.
         */
        void onActionModeDestroyed();

        /**
         * Callback for when a note has been selected.
         */
        void onNoteSelected(String noteID, String matchOffsets, boolean isMarkdownEnabled, boolean isPreviewEnabled);
    }

    private class SuggestionAdapter extends RecyclerView.Adapter<SuggestionAdapter.ViewHolder> {
        private final List<Suggestion> mSuggestions;

        private SuggestionAdapter(List<Suggestion> suggestions) {
            mSuggestions = new ArrayList<>(suggestions);
        }

        @Override
        public int getItemCount() {
            return mSuggestions.size();
        }

        @Override
        public int getItemViewType(int position) {
            return mSuggestions.get(position).getType();
        }

        @SuppressLint("SetTextI18n")
        @Override
        public void onBindViewHolder(@NonNull final ViewHolder holder, final int position) {
            switch (holder.mViewType) {
                case HISTORY:
                    holder.mSuggestionText.setText(mSuggestions.get(position).getName());
                    holder.mSuggestionIcon.setImageResource(R.drawable.ic_history_24dp);
                    holder.mButtonDelete.setVisibility(View.VISIBLE);
                    break;
                case QUERY:
                    holder.mSuggestionText.setText(mSuggestions.get(position).getName());
                    holder.mSuggestionIcon.setImageResource(R.drawable.ic_search_24dp);
                    holder.mButtonDelete.setVisibility(View.GONE);
                    break;
                case TAG:
                    holder.mSuggestionText.setText(TAG_PREFIX + mSuggestions.get(position).getName());
                    holder.mSuggestionIcon.setImageResource(R.drawable.ic_tag_24dp);
                    holder.mButtonDelete.setVisibility(View.GONE);
                    break;
            }

            holder.mButtonDelete.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (!isAdded()) {
                        return;
                    }

                    final String item = holder.mSuggestionText.getText().toString();
                    mViewModel.removeRecentSearch(item);
                    Snackbar
                        .make(getRootView(), R.string.snackbar_deleted_recent_search, Snackbar.LENGTH_LONG)
                        .setAction(
                            getString(R.string.undo),
                            new View.OnClickListener() {
                                @Override
                                public void onClick(View view) {
                                    mViewModel.restoreRemovedRecentSearch(item);
                                }
                            }
                        )
                        .show();
                }
            });
            holder.mButtonDelete.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    if (v.isHapticFeedbackEnabled()) {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    }

                    Toast.makeText(getContext(), requireContext().getString(R.string.description_delete_item), Toast.LENGTH_SHORT).show();
                    return true;
                }
            });

            holder.mView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    ((NotesActivity) requireActivity()).submitSearch(holder.mSuggestionText.getText().toString());

                    if (holder.mViewType == HISTORY) {
                        AnalyticsTracker.track(
                            RECENT_SEARCH_TAPPED,
                            CATEGORY_SEARCH,
                            "recent_search_tapped"
                        );
                    }
                }
            });
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new ViewHolder(LayoutInflater.from(requireContext()).inflate(R.layout.search_suggestion, parent, false), viewType);
        }

        private class ViewHolder extends RecyclerView.ViewHolder {
            private ImageButton mButtonDelete;
            private ImageView mSuggestionIcon;
            private TextView mSuggestionText;
            private View mView;
            private int mViewType;

            private ViewHolder(View itemView, int viewType) {
                super(itemView);
                mView = itemView;
                mViewType = viewType;
                mSuggestionText = itemView.findViewById(R.id.suggestion_text);
                mSuggestionIcon = itemView.findViewById(R.id.suggestion_icon);
                mButtonDelete = itemView.findViewById(R.id.suggestion_delete);
            }
        }

        private void updateItems(List<Suggestion> suggestions) {
            DiffUtil.DiffResult diffResult = DiffUtil.calculateDiff(new SuggestionDiffCallback(mSuggestions, suggestions));
            mSuggestions.clear();
            mSuggestions.addAll(suggestions);
            diffResult.dispatchUpdatesTo(this);
        }
    }

    private class SuggestionDiffCallback extends DiffUtil.Callback {
        private List<Suggestion> mListNew;
        private List<Suggestion> mListOld;

        private SuggestionDiffCallback(List<Suggestion> oldList, List<Suggestion> newList) {
            mListOld = oldList;
            mListNew = newList;
        }

        @Override
        public boolean areContentsTheSame(int itemPositionOld, int itemPositionNew) {
            Suggestion itemOld = mListOld.get(itemPositionOld);
            Suggestion itemNew = mListNew.get(itemPositionNew);
            return itemOld.getName().equalsIgnoreCase(itemNew.getName());
        }

        @Override
        public boolean areItemsTheSame(int itemPositionOld, int itemPositionNew) {
            Suggestion itemOld = mListOld.get(itemPositionOld);
            Suggestion itemNew = mListNew.get(itemPositionNew);
            return itemOld.getName().equalsIgnoreCase(itemNew.getName());
        }

        @Override
        public int getNewListSize() {
            return mListNew.size();
        }

        @Override
        public int getOldListSize() {
            return mListOld.size();
        }
    }

    private Calendar getDateByPreference(Note note) {
        switch (PrefUtils.getIntPref(requireContext(), PrefUtils.PREF_SORT_ORDER)) {
            case DATE_CREATED_ASCENDING:
            case DATE_CREATED_DESCENDING:
                return note.getCreationDate();
            case DATE_MODIFIED_ASCENDING:
            case DATE_MODIFIED_DESCENDING:
                return note.getModificationDate();
            case ALPHABETICAL_ASCENDING:
            case ALPHABETICAL_DESCENDING:
            default:
                return null;
        }
    }

    private void showPopupMenuAtPosition(View view, int position) {
        if (view.getContext() == null || mListAdapter == null) {
            return;
        }

        final Note note = mListAdapter.getNote(position);
        if (note == null) {
            return;
        }

        PopupMenu popup = new PopupMenu(view.getContext(), view, Gravity.END);
        MenuInflater inflater = popup.getMenuInflater();
        inflater.inflate(R.menu.bulk_edit, popup.getMenu());

        NotesActivity activity = (NotesActivity) getActivity();
        if (activity != null && activity.getSelectedTag() != null && activity.getSelectedTag().id == TRASH_ID) {
            popup.getMenu().removeItem(R.id.menu_pin);
            if (popup.getMenu().getItem(POPUP_MENU_FIRST_ITEM_POSITION) != null) {
                popup.getMenu().getItem(POPUP_MENU_FIRST_ITEM_POSITION).setTitle(R.string.restore);
            }
        } else if (popup.getMenu().getItem(POPUP_MENU_FIRST_ITEM_POSITION) != null) {
            int pinTitle = note.isPinned() ? R.string.unpin_from_top : R.string.pin_to_top;
            popup.getMenu().getItem(POPUP_MENU_FIRST_ITEM_POSITION).setTitle(pinTitle);
        }

        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                switch (item.getItemId()) {
                    case R.id.menu_pin:
                        note.setPinned(!note.isPinned());
                        note.setModificationDate(Calendar.getInstance());
                        note.save();
                        refreshList();
                        return true;
                    case R.id.menu_trash:
                        if (getActivity() != null) {
                            ((NotesActivity) getActivity()).trashNote(note);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        popup.show();
    }

}
