package com.automattic.simplenote;

import android.app.Dialog;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.automattic.simplenote.utils.DisplayUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class ShortcutDialogFragment extends AppCompatDialogFragment {
    public final static String DIALOG_TAG = "shortcut_tag";
    public final static String DIALOG_VISIBLE = "shortcut_visible";

    private static final String ARG_IS_PREVIEW = "ARG_IS_PREVIEW";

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
        return DisplayUtils.isLargeScreenLandscape(requireContext()) ? R.layout.dialog_shortcuts_all :
                !(getActivity() instanceof NoteEditorActivity) ? R.layout.dialog_shortcuts_list :
                        isPreview ? R.layout.dialog_shortcuts_editor_preview :
                                R.layout.dialog_shortcuts_editor_edit;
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
