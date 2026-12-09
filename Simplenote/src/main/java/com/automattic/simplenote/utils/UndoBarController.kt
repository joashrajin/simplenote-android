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
    var deletedNoteIds: List<String>? = null

    fun showUndoBar(view: View?, message: CharSequence) {
        if (view == null) return

        val snapshotIds = deletedNoteIds?.toList()

        Snackbar
            .make(view, message, Snackbar.LENGTH_LONG)
            .setAction(R.string.undo) {
                if (undoListener != null) {
                    deletedNoteIds = snapshotIds
                    undoListener.onUndo()
                }
            }
            .show()
    }

    fun interface UndoListener {
        fun onUndo()
    }
}
