package com.automattic.simplenote;

import android.app.Dialog;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.KeyboardShortcutGroup;
import android.view.KeyboardShortcutInfo;
import android.view.View;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatDialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.automattic.simplenote.utils.DisplayUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ShortcutDialogFragment extends AppCompatDialogFragment {
    public final static String DIALOG_TAG = "shortcut_tag";
    public final static String DIALOG_VISIBLE = "shortcut_visible";

    private static final String ARG_IS_PREVIEW = "ARG_IS_PREVIEW";
    private static final int META_CTRL_SHIFT = KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON;

    enum Mode {
        ALL,
        LIST,
        EDITOR_EDIT,
        EDITOR_PREVIEW
    }

    static final class ShortcutEntry {
        @StringRes
        final int labelRes;
        final int keyCode;
        final int modifiers;

        ShortcutEntry(@StringRes int labelRes, int keyCode, int modifiers) {
            this.labelRes = labelRes;
            this.keyCode = keyCode;
            this.modifiers = modifiers;
        }
    }

    private static final ShortcutEntry SHORTCUT_NOTE_NEW =
            new ShortcutEntry(R.string.item_action_note_new, KeyEvent.KEYCODE_I, META_CTRL_SHIFT);
    private static final ShortcutEntry SHORTCUT_OPEN_SEARCH =
            new ShortcutEntry(R.string.item_action_open_search, KeyEvent.KEYCODE_S, META_CTRL_SHIFT);
    private static final ShortcutEntry SHORTCUT_TOGGLE_CHECKLIST =
            new ShortcutEntry(R.string.item_action_toggle_checklist, KeyEvent.KEYCODE_C, META_CTRL_SHIFT);
    private static final ShortcutEntry SHORTCUT_TOGGLE_PREVIEW =
            new ShortcutEntry(R.string.item_action_toggle_preview, KeyEvent.KEYCODE_P, META_CTRL_SHIFT);
    private static final ShortcutEntry SHORTCUT_TOGGLE_LIST =
            new ShortcutEntry(R.string.item_action_toggle_list, KeyEvent.KEYCODE_L, META_CTRL_SHIFT);
    private static final ShortcutEntry SHORTCUT_SHOW_INFORMATION =
            new ShortcutEntry(R.string.item_action_show_information, KeyEvent.KEYCODE_I, KeyEvent.META_CTRL_ON);
    private static final ShortcutEntry SHORTCUT_SHOW_HISTORY =
            new ShortcutEntry(R.string.item_action_show_history, KeyEvent.KEYCODE_H, KeyEvent.META_CTRL_ON);
    private static final ShortcutEntry SHORTCUT_SHOW_SHARE =
            new ShortcutEntry(R.string.item_action_show_share, KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON);

    private static final List<ShortcutEntry> SHORTCUTS_ALL = Collections.unmodifiableList(Arrays.asList(
            SHORTCUT_NOTE_NEW,
            SHORTCUT_OPEN_SEARCH,
            SHORTCUT_TOGGLE_CHECKLIST,
            SHORTCUT_TOGGLE_PREVIEW,
            SHORTCUT_TOGGLE_LIST,
            SHORTCUT_SHOW_INFORMATION,
            SHORTCUT_SHOW_HISTORY,
            SHORTCUT_SHOW_SHARE
    ));

    private static final List<ShortcutEntry> SHORTCUTS_LIST = Collections.unmodifiableList(Arrays.asList(
            SHORTCUT_NOTE_NEW,
            SHORTCUT_OPEN_SEARCH
    ));

    private static final List<ShortcutEntry> SHORTCUTS_EDITOR_EDIT = Collections.unmodifiableList(Arrays.asList(
            SHORTCUT_TOGGLE_CHECKLIST,
            SHORTCUT_TOGGLE_PREVIEW,
            SHORTCUT_SHOW_INFORMATION,
            SHORTCUT_SHOW_HISTORY,
            SHORTCUT_SHOW_SHARE
    ));

    private static final List<ShortcutEntry> SHORTCUTS_EDITOR_PREVIEW = Collections.singletonList(
            SHORTCUT_TOGGLE_PREVIEW
    );

    public ShortcutDialogFragment() {
    }

    @NonNull
    public static ShortcutDialogFragment newInstance(boolean isPreview) {
        ShortcutDialogFragment fragment = new ShortcutDialogFragment();
        Bundle arguments = new Bundle();
        arguments.putBoolean(ARG_IS_PREVIEW, isPreview);
        fragment.setArguments(arguments);
        return fragment;
    }

    @NonNull
    static Mode resolveMode(@NonNull Context context, boolean isEditor, boolean isPreview) {
        if (DisplayUtils.isLargeScreenLandscape(context)) {
            return Mode.ALL;
        }
        if (!isEditor) {
            return Mode.LIST;
        }
        return isPreview ? Mode.EDITOR_PREVIEW : Mode.EDITOR_EDIT;
    }

    @NonNull
    static List<ShortcutEntry> getShortcuts(@NonNull Mode mode) {
        switch (mode) {
            case ALL:
                return SHORTCUTS_ALL;
            case LIST:
                return SHORTCUTS_LIST;
            case EDITOR_PREVIEW:
                return SHORTCUTS_EDITOR_PREVIEW;
            case EDITOR_EDIT:
            default:
                return SHORTCUTS_EDITOR_EDIT;
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    @NonNull
    public static KeyboardShortcutGroup buildKeyboardShortcutGroup(
            @NonNull Context context,
            boolean isEditor,
            boolean isPreview
    ) {
        List<ShortcutEntry> entries = getShortcuts(resolveMode(context, isEditor, isPreview));
        List<KeyboardShortcutInfo> items = new ArrayList<>(entries.size());
        for (ShortcutEntry entry : entries) {
            items.add(new KeyboardShortcutInfo(
                    context.getString(entry.labelRes),
                    entry.keyCode,
                    entry.modifiers
            ));
        }
        return new KeyboardShortcutGroup(context.getString(R.string.app_name), items);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        if (getContext() != null && getActivity() != null) {
            View view = View.inflate(requireContext(), getLayout(), null);
            return new MaterialAlertDialogBuilder(requireContext())
                .setView(view)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        } else {
            return super.onCreateDialog(savedInstanceState);
        }
    }

    private @LayoutRes int getLayout() {
        Bundle arguments = getArguments();
        boolean isPreview = arguments != null && arguments.getBoolean(ARG_IS_PREVIEW, false);
        switch (resolveMode(requireContext(), getActivity() instanceof NoteEditorActivity, isPreview)) {
            case ALL:
                return R.layout.dialog_shortcuts_all;
            case LIST:
                return R.layout.dialog_shortcuts_list;
            case EDITOR_PREVIEW:
                return R.layout.dialog_shortcuts_editor_preview;
            case EDITOR_EDIT:
            default:
                return R.layout.dialog_shortcuts_editor_edit;
        }
    }

    public static void showShortcuts(@NonNull FragmentActivity activity, boolean isPreview) {
        FragmentManager fragmentManager = activity.getSupportFragmentManager();
        if (activity.isFinishing() || activity.isDestroyed() || fragmentManager.isStateSaved()) {
            return;
        }

        FragmentTransaction transaction = fragmentManager.beginTransaction();
        Fragment fragment = fragmentManager.findFragmentByTag(DIALOG_TAG);

        if (fragment != null) {
            transaction.remove(fragment);
        }

        ShortcutDialogFragment dialog = newInstance(isPreview);
        dialog.show(transaction, DIALOG_TAG);
    }
}
