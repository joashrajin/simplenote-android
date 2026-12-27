package com.automattic.simplenote

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.core.view.children
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.compose.FontSizeChoices
import com.automattic.simplenote.compose.SettingsChoice
import com.automattic.simplenote.compose.SettingsDialogTags
import com.automattic.simplenote.compose.SettingsScreenTags
import com.automattic.simplenote.compose.SortOrderChoices
import com.automattic.simplenote.compose.ThemeChoices
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.screenshottest.ScreenshotDataOverrides
import com.automattic.simplenote.utils.PrefUtils
import com.simperium.Simperium
import com.simperium.client.Bucket
import com.simperium.client.User
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.wordpress.passcodelock.AppLockManager
import java.time.Duration

/** A window tall enough for every Settings row. */
const val SETTINGS_TALL = "w360dp-h2000dp-xhdpi"

private fun idle() = SettingsFrames.idle()

/**
 * The only part of the Settings tests that knows how the screen is built. Rows are addressed by preference key.
 * The mocks reach the screen through [ScreenshotDataOverrides], so call [reset] after each test.
 *
 * It reads the screen's semantics from the views, and taps through them, so that tests need no Compose rule of
 * their own.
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
            preferences(),
            Dispatchers.Unconfined,
            Dispatchers.Unconfined,
        )
        ScreenshotDataOverrides.notesRepository = notesRepository
        ScreenshotDataOverrides.tagsRepository = tagsRepository
        SettingsFrames.start()
        controller = Robolectric.buildActivity(PreferencesActivity::class.java).create()
        controller.start().resume().visible()
        idle()
    }

    fun recreate() {
        controller.recreate()
        idle()
    }

    // Rows

    /** Headers, as "# Title", and rows in the order shown. A row without a title goes by its summary. */
    fun rows(): List<String> {
        idle()
        val column = nodes().single { it.tag() == SettingsScreenTags.COLUMN }
        val rows = column.descendants()
            .filter { it.tag() in KEYS || it.config.contains(SemanticsProperties.Heading) }
            .sortedBy { it.positionInRoot.y }
            .map { node ->
                val text = node.texts().first()
                if (node.config.contains(SemanticsProperties.Heading)) Row(null, "# $text") else Row(node.tag(), text)
            }
            .toMutableList()
        // A hidden row is not on screen at all, so it is listed where it would be
        OPTIONAL_ROWS.filter { optional -> rows.none { it.key == optional.key } }.forEach { optional ->
            val after = rows.indexOfFirst { it.key == optional.after }
            rows.add(after + 1, Row(optional.key, "${activity.getString(optional.title)} (hidden)"))
        }
        return rows.map { it.name }
    }

    fun isShown(key: String): Boolean {
        require(key in KEYS) { "No row $key" }
        return rowOrNull(key) != null
    }

    fun title(key: String): String? = row(key).texts().takeIf { key != SettingsScreenTags.COOKIE_POLICY }?.first()

    fun summary(key: String): String? {
        val texts = row(key).texts()
        return texts.getOrNull(if (key == SettingsScreenTags.COOKIE_POLICY) 0 else 1)
    }

    fun isEnabled(key: String): Boolean = !row(key).config.contains(SemanticsProperties.Disabled)

    fun isChecked(key: String): Boolean =
        row(key).config[SemanticsProperties.ToggleableState] == ToggleableState.On

    /** Whether the row shows work in progress, which is the only way an import or export row is disabled. */
    fun isBusy(key: String): Boolean {
        require(key == SettingsScreenTags.IMPORT || key == SettingsScreenTags.EXPORT) { "$key is never busy" }
        return !isEnabled(key)
    }

    /** Label and stored value of each choice offered. */
    fun choices(key: String): List<Pair<String, String>> {
        tap(key)
        val labels = options().map { it.texts().single() }
        latestDialog().dismiss()
        return labels.zip(choiceList(key).map { it.value.toString() })
    }

    fun choiceLabel(key: String, index: Int): String =
        activity.getString(choiceList(key).single { it.value == index }.label)

    /** Taps the row, unless it is disabled. */
    fun tap(key: String): Boolean {
        val row = row(key)
        if (row.config.contains(SemanticsProperties.Disabled)) return false
        row.click()
        return true
    }

    /** Picks [value], a Boolean for a switch and the stored String for a list, as a user would. */
    fun choose(key: String, value: Any): Boolean {
        if (value is Boolean) {
            if (isChecked(key) != value) tap(key)
            return isChecked(key) == value
        }
        val index = choiceList(key).indexOfFirst { it.value.toString() == value }
        tap(key)
        options()[index].click()
        return true
    }

    /** Sets the row's value without telling the screen it was picked. */
    fun preset(key: String, value: Any) {
        preferences().edit().apply {
            if (value is Boolean) putBoolean(key, value) else putString(key, value as String)
        }.commit()
        idle()
    }

    fun hasUpArrow(): Boolean {
        idle()
        val up = activity.getString(androidx.appcompat.R.string.abc_action_bar_up_description)
        return nodes().any { up in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
    }

    // Messages

    fun snackbarText(): String? = snackbar()?.let { bar ->
        val action = snackbarAction()?.texts().orEmpty()
        bar.descendants().flatMap { it.texts() }.firstOrNull { it !in action }
    }

    fun snackbarActionText(): String? = snackbarAction()?.texts()?.single()

    fun tapSnackbarAction() {
        snackbarAction()!!.click()
    }

    /** Shows [text] the way the result of an import or export arrives, leaving the main looper as it is. */
    fun showTransferMessage(text: String) {
        ReflectionHelpers.callInstanceMethod<Boolean>(
            activity,
            "showTransferMessage",
            ReflectionHelpers.ClassParameter.from(
                SettingsTransfers.Message::class.java,
                SettingsTransfers.Message(text),
            ),
        )
    }

    fun isDeleteAccountProgressShowing(): Boolean {
        idle()
        return latestDialogOrNull()?.message == activity.getString(R.string.requesting_message)
    }

    // The newest one is last, while an older one may still be fading out
    private fun snackbar(): SemanticsNode? {
        idle()
        return nodes().lastOrNull { it.tag() == SettingsScreenTags.SNACKBAR }
    }

    private fun snackbarAction(): SemanticsNode? =
        snackbar()?.descendants()?.firstOrNull { it.config.contains(SemanticsActions.OnClick) }

    private fun nodes(merged: Boolean = true): List<SemanticsNode> = nodes(activity.window.decorView, merged)

    private fun rowOrNull(key: String): SemanticsNode? {
        idle()
        return nodes().singleOrNull { it.tag() == key }
    }

    private fun row(key: String): SemanticsNode = checkNotNull(rowOrNull(key)) { "No row $key" }

    private fun options(): List<SemanticsNode> = latestDialog().options()

    private fun choiceList(key: String): List<SettingsChoice> = when (key) {
        PrefUtils.PREF_SORT_ORDER -> SortOrderChoices
        PrefUtils.PREF_THEME -> ThemeChoices
        SettingsScreenTags.FONT_SIZE -> FontSizeChoices
        else -> error("$key has no choices")
    }

    private fun preferences() =
        PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())

    private data class Row(val key: String?, val name: String)

    private data class OptionalRow(val key: String, val after: String, val title: Int)

    companion object {
        private val KEYS = with(SettingsScreenTags) {
            setOf(
                CONDENSED_LIST, SORT_ORDER, SORT_TAGS, THEME, STYLE, APP_LANGUAGE, SUSTAINER_ICON, FONT_SIZE,
                DETECT_LINKS, PASSCODE_TOGGLE, CHANGE_PASSCODE, FINGERPRINT_UNLOCK, AUTHENTICATE, IMPORT, EXPORT,
                DELETE_ACCOUNT, ANALYTICS, COOKIE_POLICY, ABOUT, HELP, SEND_LOGS, WEBSITE,
            )
        }

        private val OPTIONAL_ROWS = listOf(
            OptionalRow(
                SettingsScreenTags.SUSTAINER_ICON,
                SettingsScreenTags.APP_LANGUAGE,
                R.string.sustainer_app_icon,
            ),
            OptionalRow(
                SettingsScreenTags.FINGERPRINT_UNLOCK,
                SettingsScreenTags.CHANGE_PASSCODE,
                R.string.passcode_fingerprint_unlock,
            ),
            OptionalRow(SettingsScreenTags.DELETE_ACCOUNT, SettingsScreenTags.EXPORT, R.string.delete_account),
        )

        /** For a test that builds the activity itself. [launch] does this, and [reset] ends it. */
        fun startDrawing() = SettingsFrames.start()

        fun reset() {
            SettingsFrames.stop()
            ScreenshotDataOverrides.simperium = null
            ScreenshotDataOverrides.preferencesBucket = null
            ScreenshotDataOverrides.preferencesRepository = null
            ScreenshotDataOverrides.notesRepository = null
            ScreenshotDataOverrides.tagsRepository = null
            AppLockManager.getInstance().setCurrentAppLock(null)
        }

        fun latestDialogOrNull(): SettingsDialog? {
            idle()
            return ShadowDialog.getShownDialogs().lastOrNull { it.isShowing }?.let(::SettingsDialog)
        }

        fun latestDialog(): SettingsDialog = latestDialogOrNull()!!

        /** Hands the screen the answer of the check it makes before logging out. */
        fun answerUnsyncedNotesCheck(activity: PreferencesActivity, hasUnsyncedNotes: Boolean) {
            ReflectionHelpers.callInstanceMethod<Unit>(
                activity,
                "onUnsyncedNotesChecked",
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, hasUnsyncedNotes),
            )
            idle()
        }
    }
}

enum class DialogButton(val which: Int, val tag: String) {
    POSITIVE(DialogInterface.BUTTON_POSITIVE, SettingsDialogTags.CONFIRM),
    NEUTRAL(DialogInterface.BUTTON_NEUTRAL, SettingsDialogTags.NEUTRAL),
    NEGATIVE(DialogInterface.BUTTON_NEGATIVE, SettingsDialogTags.DISMISS),
}

class SettingsDialog(private val dialog: Dialog) {
    val message: String
        get() = nodes(false).single { it.tag() == SettingsDialogTags.TEXT }
            .descendants().flatMap { it.texts() }.joinToString("\n")

    val isShowing: Boolean
        get() {
            idle()
            return dialog.isShowing
        }

    fun label(button: DialogButton): String = button(button).texts().single()

    /** Like a platform dialog's button, leaves the tap to a message on the main thread. */
    fun tap(button: DialogButton) {
        val onClick = button(button).config[SemanticsActions.OnClick].action!!
        Handler(Looper.getMainLooper()).post { onClick.invoke() }
    }

    internal fun options(): List<SemanticsNode> =
        nodes(true).filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }

    /** Closes a list of choices by its only button. */
    internal fun dismiss() {
        nodes(true).single { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }.click()
    }

    private fun button(button: DialogButton): SemanticsNode = nodes(true).single { it.tag() == button.tag }

    private fun nodes(merged: Boolean): List<SemanticsNode> = nodes(dialog.window!!.decorView, merged)
}

private fun nodes(view: View, merged: Boolean): List<SemanticsNode> = composeRoots(view)
    .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = merged) }

private fun composeRoots(view: View): List<ViewRootForTest> = when (view) {
    is ViewRootForTest -> listOf(view)
    is ViewGroup -> view.children.flatMap(::composeRoots).toList()
    else -> emptyList()
}

private fun SemanticsNode.descendants(): List<SemanticsNode> = children.flatMap { listOf(it) + it.descendants() }

private fun SemanticsNode.tag(): String? = config.getOrNull(SemanticsProperties.TestTag)

private fun SemanticsNode.texts(): List<String> =
    config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

private fun SemanticsNode.click() {
    config[SemanticsActions.OnClick].action!!.invoke()
    idle()
}

/**
 * Draws Settings from this thread, since a test's Compose rule only draws while that rule is asked something.
 *
 * Compose's own dispatcher is shared by every test in the process. It posts to the main looper once and waits, so if
 * Robolectric clears the looper before that message has run, Compose draws nothing for the rest of the process.
 * [stop] therefore ends what was drawn and runs what that left on the looper.
 */
private object SettingsFrames : Application.ActivityLifecycleCallbacks {
    private const val FRAME_NANOS = 16_000_000L
    private const val MAX_FRAMES = 20

    private val clock = BroadcastFrameClock()
    private var scope: CoroutineScope? = null
    private var recomposer: Recomposer? = null
    private var frameTime = 0L
    private val contents = mutableListOf<ComposeView>()

    fun start() {
        if (recomposer != null) return
        val context = Dispatchers.Main + clock
        val newRecomposer = Recomposer(context)
        scope = CoroutineScope(context).also { it.launch { newRecomposer.runRecomposeAndApplyChanges() } }
        recomposer = newRecomposer
        ApplicationProvider.getApplicationContext<Application>().registerActivityLifecycleCallbacks(this)
    }

    fun stop() {
        if (recomposer == null) return
        ApplicationProvider.getApplicationContext<Application>().unregisterActivityLifecycleCallbacks(this)
        contents.forEach { it.disposeComposition() }
        contents.clear()
        recomposer?.cancel()
        scope?.cancel()
        recomposer = null
        scope = null
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofNanos(FRAME_NANOS))
    }

    // An animation asks for frames without end, hence the limit
    fun idle() {
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        repeat(MAX_FRAMES) {
            Snapshot.sendApplyNotifications()
            looper.idle()
            if (!clock.hasAwaiters) return
            frameTime += FRAME_NANOS
            clock.sendFrame(frameTime)
            looper.idle()
        }
    }

    // After onCreate has set the content, and before the window that would draw it
    override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (activity is PreferencesActivity) {
            val content = activity.findViewById<ViewGroup>(android.R.id.content).children
                .filterIsInstance<ComposeView>().single()
            content.setParentCompositionContext(recomposer)
            contents.add(content)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
