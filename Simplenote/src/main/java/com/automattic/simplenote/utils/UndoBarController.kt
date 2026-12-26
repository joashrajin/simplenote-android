/*
 * Copyright 2012 Roman Nurik
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.automattic.simplenote.utils

import android.view.View
import com.automattic.simplenote.R
import com.google.android.material.snackbar.Snackbar

class UndoBarController(private val undoListener: UndoListener?) {
    enum class UndoAction {
        RESTORE_TRASHED,
        TRASH_RESTORED,
    }

    var deletedNoteIds: List<String>? = null
    var undoAction: UndoAction = UndoAction.RESTORE_TRASHED

    // Nothing else holds a Snackbar that waits for another one to go, and a collected one is never shown.
    private var snackbar: Snackbar? = null

    @JvmOverloads
    fun showUndoBar(
        view: View?,
        message: CharSequence,
        action: UndoAction = UndoAction.RESTORE_TRASHED,
    ) {
        if (view == null) return

        undoAction = action
        val snapshotIds = deletedNoteIds?.toList()
        val snapshotAction = action

        val undoBar = Snackbar
            .make(view, message, Snackbar.LENGTH_LONG)
            .setAction(R.string.undo) {
                if (undoListener != null) {
                    deletedNoteIds = snapshotIds
                    undoAction = snapshotAction
                    undoListener.onUndo()
                }
            }
        snackbar = undoBar
        undoBar.show()
    }

    fun interface UndoListener {
        fun onUndo()
    }
}
