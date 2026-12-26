package com.automattic.simplenote

import android.content.DialogInterface
import android.os.Looper
import android.text.Spanned
import android.text.style.URLSpan
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.TwoStatePreference
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import kotlinx.coroutines.Dispatchers
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.AppLockManager

/** A window tall enough for every Settings row, which [SettingsRobot.isShown] relies on. */
const val SETTINGS_TALL = "w360dp-h2000dp-xhdpi"

/**
 * The only part of the Settings tests that knows how the screen is built. Rows are addressed by preference key.
 * The mocks reach the screen through [ScreenshotDataOverrides], so call [reset] after each test.
 */
class SettingsRobot(
    private val simperium: Simperium,
    private val preferencesBucket: Bucket<Preferences>,
    private val notesRepository: NotesRepository,
    private val tagsRepository: TagsRepository,
) {
    lateinit var controller: ActivityController<PreferencesActivity>
        private set
    val activity: PreferencesActivity get() = controller.get()

    private val fragment: PreferencesFragment
        get() = activity.supportFragmentManager.findFragmentByTag("tag_preferences") as PreferencesFragment

    val userStatusListener: User.StatusChangeListener
        get() = argumentCaptor<User.StatusChangeListener>()
            .also { verify(simperium, atLeastOnce()).setUserStatusChangeListener(it.capture()) }
            .lastValue

    val userCreatedListener: Simperium.OnUserCreatedListener
        get() = argumentCaptor<Simperium.OnUserCreatedListener>()
            .also { verify(simperium, atLeastOnce()).setOnUserCreatedListener(it.capture()) }
            .lastValue

    fun launch() {
        ScreenshotDataOverrides.simperium = simperium
        ScreenshotDataOverrides.preferencesBucket = preferencesBucket
        ScreenshotDataOverrides.preferencesRepository = SimperiumPreferencesRepository(
            preferencesBucket,
            PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext()),
            Dispatchers.Unconfined,
            Dispatchers.Unconfined,
        )
        ScreenshotDataOverrides.notesRepository = notesRepository
        ScreenshotDataOverrides.tagsRepository = tagsRepository
        controller = Robolectric.buildActivity(PreferencesActivity::class.java).create()
        activity.supportFragmentManager.executePendingTransactions()
        controller.start().resume().visible()
        idle()
    }

    fun recreate() {
        controller.recreate()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
    }

    // Rows

    /** Headers, as "# Title", and rows in the order shown. A row without a title goes by its summary. */
    fun rows(): List<String> = fragment.preferenceScreen.children().flatMap { header ->
        listOf("# ${header.title}") + (header as PreferenceGroup).children().map { row ->
            val name = (row.title ?: row.summary).toString()
            if (isShown(row)) name else "$name (hidden)"
        }
    }

    /** Fails, rather than answering "hidden", for an unknown row or when not every row fits on screen. */
    fun isShown(key: String): Boolean = isShown(row(key))

    fun title(key: String): String? = row(key).title?.toString()

    fun summary(key: String): String? = row(key).summary?.toString()

    /** The addresses the summary links to, or null if it is plain text. */
    fun summaryLinks(key: String): List<String>? = (row(key).summary as? Spanned)?.let { summary ->
        summary.getSpans(0, summary.length, URLSpan::class.java).map { it.url }
    }

    fun isEnabled(key: String): Boolean = row(key).isEnabled

    fun isChecked(key: String): Boolean = (row(key) as TwoStatePreference).isChecked

    /** Whether the row shows its progress indicator. */
    fun isBusy(key: String): Boolean = when (val widget = row(key).widgetLayoutResource) {
        0 -> false
        R.layout.preference_progress_widget -> true
        else -> error("Unexpected widget $widget on $key")
    }

    /** Label and stored value of each choice offered. */
    fun choices(key: String): List<Pair<String, String>> {
        val list = row(key) as ListPreference
        return list.entries.map { it.toString() }.zip(list.entryValues.map { it.toString() })
    }

    fun choiceLabel(key: String, index: Int): String = (row(key) as ListPreference).entries[index].toString()

    /** Runs the row's own click action and reports whether it was handled. */
    fun tap(key: String): Boolean = tap(row(key))

    fun hasOwnClickAction(key: String): Boolean = row(key).onPreferenceClickListener != null

    /** A tap as the list delivers it, which also follows a link declared for the whole row. */
    fun tapWholeRow(key: String) = row(key).performClick()

    // Only the View screen can lose its rows while they are still tappable.
    fun tapAfterScreenRemoved(key: String): Boolean {
        val row = row(key)
        activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
        return tap(row)
    }

    /** Picks [value], a Boolean for a switch and the stored String for a list. False if the screen refused it. */
    fun choose(key: String, value: Any): Boolean {
        val accepted = row(key).callChangeListener(value)
        if (accepted) preset(key, value)
        return accepted
    }

    /** Sets the row's value without telling the screen it was picked. */
    fun preset(key: String, value: Any) {
        when (val row = row(key)) {
            is ListPreference -> row.value = value as String
            is TwoStatePreference -> row.isChecked = value as Boolean
            else -> error("$key holds no value")
        }
    }

    // Messages

    fun snackbarText(): String? =
        activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString()

    fun snackbarActionText(): String? = snackbarAction()?.text?.toString()

    fun tapSnackbarAction() {
        snackbarAction()!!.performClick()
        idle()
    }

    private fun snackbarAction(): TextView? =
        activity.findViewById(com.google.android.material.R.id.snackbar_action)

    private fun row(key: String): Preference = checkNotNull(fragment.findPreference<Preference>(key)) { "No row $key" }

    private fun isShown(row: Preference): Boolean {
        val list = fragment.listView
        check(list.findViewHolderForAdapterPosition(list.adapter!!.itemCount - 1) != null) {
            "Cannot tell whether ${row.key} is shown: the last row is not laid out"
        }
        return row.isShown
    }

    private fun tap(row: Preference): Boolean = row.onPreferenceClickListener!!.onPreferenceClick(row)

    private fun PreferenceGroup.children(): List<Preference> = (0 until preferenceCount).map(::getPreference)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    companion object {
        fun reset() {
            ScreenshotDataOverrides.simperium = null
            ScreenshotDataOverrides.preferencesBucket = null
            ScreenshotDataOverrides.preferencesRepository = null
            ScreenshotDataOverrides.notesRepository = null
            ScreenshotDataOverrides.tagsRepository = null
            AppLockManager.getInstance().setCurrentAppLock(null)
        }

        fun latestDialogOrNull(): SettingsDialog? =
            ShadowDialog.getLatestDialog()?.let { SettingsDialog(it as AlertDialog) }

        fun latestDialog(): SettingsDialog = latestDialogOrNull()!!

        /** Hands the screen the answer of the check it makes before logging out. */
        fun answerUnsyncedNotesCheck(activity: PreferencesActivity, hasUnsyncedNotes: Boolean) {
            val fragment = activity.supportFragmentManager.fragments.filterIsInstance<PreferencesFragment>().single()
            ReflectionHelpers.callInstanceMethod<Unit>(
                fragment,
                "onUnsyncedNotesChecked",
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, hasUnsyncedNotes),
            )
        }
    }
}

enum class DialogButton(val which: Int) {
    POSITIVE(DialogInterface.BUTTON_POSITIVE),
    NEUTRAL(DialogInterface.BUTTON_NEUTRAL),
    NEGATIVE(DialogInterface.BUTTON_NEGATIVE),
}

class SettingsDialog(private val dialog: AlertDialog) {
    val message: String get() = dialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
    val isShowing: Boolean get() = dialog.isShowing

    fun label(button: DialogButton): String = dialog.getButton(button.which).text.toString()

    fun tap(button: DialogButton) {
        dialog.getButton(button.which).performClick()
    }
}
