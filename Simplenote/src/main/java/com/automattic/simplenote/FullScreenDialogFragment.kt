package com.automattic.simplenote

import android.app.Dialog
import android.content.Context
import android.content.res.Resources
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.annotation.DimenRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentFactory
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import com.automattic.simplenote.utils.DrawableUtils
import com.automattic.simplenote.utils.SystemBarUtils
import java.util.UUID

/**
 * A [DialogFragment] implementing the full-screen dialog pattern defined in the
 * [Material Design guidelines](https://material.io/guidelines/components/dialogs.html#dialogs-full-screen-dialogs).
 */
class FullScreenDialogFragment : DialogFragment() {
    interface FullScreenDialogContent {
        fun onConfirmClicked(controller: FullScreenDialogController): Boolean
        fun onDismissClicked(controller: FullScreenDialogController): Boolean
        fun onViewCreated(controller: FullScreenDialogController)
    }

    interface FullScreenDialogController {
        fun confirm(result: Bundle?)
        fun dismiss()
    }

    fun interface OnConfirmListener {
        fun onConfirm(result: Bundle?)
    }

    fun interface OnDismissListener {
        fun onDismiss()
    }

    private var fragment: Fragment? = null
    private lateinit var controller: FullScreenDialogController
    private var confirmListener: OnConfirmListener? = null
    private var dismissListener: OnDismissListener? = null
    private var action: String? = null
    private var backStackName: String? = null
    private var subtitle: String? = null
    private var title: String? = null
    private lateinit var toolbar: Toolbar
    private var hideActivityBar: Boolean = false
    private var elevation: Float = 0f
    @IdRes private var containerId: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initBuilderArguments()

        if (savedInstanceState != null) {
            fragment = childFragmentManager.findFragmentById(R.id.full_screen_dialog_fragment_content)
        }

        controller = object : FullScreenDialogController {
            override fun confirm(result: Bundle?) {
                this@FullScreenDialogFragment.confirm(result)
            }

            override fun dismiss() {
                this@FullScreenDialogFragment.dismiss()
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = ComponentDialog(requireContext(), theme)
        dialog.onBackPressedDispatcher.addCallback(
            dialog,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    onBackPressed()
                }
            }
        )

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        return dialog
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        if (hideActivityBar) {
            hideActivityBar()
        }

        val view = inflater.inflate(R.layout.fragment_full_screen_dialog, container, false) as ViewGroup
        initToolbar(view)
        setThemeBackground(view)
        // Added to android.R.id.content over the editor, so nothing else keeps it clear of the system bars.
        // Under the notes drawer the DrawerLayout consumes the insets first, so they are not applied twice.
        SystemBarUtils.applyInsets(view, null, view.findViewById(R.id.full_screen_dialog_fragment_content))
        // Padding rather than a margin, so the status bar strip takes the toolbar colour.
        val toolbarTopPadding = toolbar.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(toolbar) { toolbarView, windowInsets ->
            val statusBar = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            toolbarView.updatePadding(top = toolbarTopPadding + statusBar)
            windowInsets
        }
        view.isFocusableInTouchMode = true
        view.requestFocus()

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // The view can be created again while the child fragment manager still holds the content.
        if (childFragmentManager.findFragmentById(R.id.full_screen_dialog_fragment_content) == null) {
            childFragmentManager
                .beginTransaction()
                .setCustomAnimations(
                    R.anim.full_screen_dialog_fragment_none,
                    0,
                    0,
                    R.anim.full_screen_dialog_fragment_none
                )
                .add(R.id.full_screen_dialog_fragment_content, requireNotNull(fragment))
                .commitNow()
        }

        (content as FullScreenDialogContent).onViewCreated(controller)
    }

    override fun dismiss() {
        // Already detached, e.g. after an earlier dismiss(). DialogFragment ignores this too.
        if (activity == null) {
            return
        }

        // If isStateSaved() is true, it means that the application is not in the foreground, thus, we cannot
        // dismiss the dialog because it would cause an IllegalStateException
        if (isStateSaved) {
            return
        }

        dismissListener?.onDismiss()

        if (hideActivityBar) {
            showActivityBar()
        }

        // show() does not call super, so DialogFragment.dismiss() would only remove the fragment and leave its
        // entry on the back stack. A later back gesture would then bring the fragment back.
        val name = backStackName
        if (name != null) {
            parentFragmentManager.popBackStack(name, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        } else {
            // State saved by an older app version has no name, and popping a null name would clear the back stack.
            super.dismiss()
        }
    }

    override fun show(manager: FragmentManager, tag: String?) {
        show(manager.beginTransaction(), tag)
    }

    override fun show(transaction: FragmentTransaction, tag: String?): Int {
        initBuilderArguments()
        transaction.setCustomAnimations(
            R.anim.full_screen_dialog_fragment_slide_up,
            0,
            0,
            R.anim.full_screen_dialog_fragment_slide_down
        )
        val container = if (containerId != 0) containerId else android.R.id.content
        return transaction.add(container, this, tag).addToBackStack(backStackName).commit()
    }

    protected fun confirm(result: Bundle?) {
        confirmListener?.onConfirm(result)
        dismiss()
    }

    /**
     * Get the [Fragment] dialog content, to be able to interact directly with it.
     */
    val content: Fragment?
        get() = fragment

    /**
     * Hide the [AppCompatActivity] bar when showing the fullscreen dialog.
     */
    fun hideActivityBar() {
        val currentActivity = activity

        if (currentActivity is AppCompatActivity) {
            val actionBar = currentActivity.supportActionBar

            if (actionBar != null && actionBar.isShowing) {
                actionBar.hide()
            }
        }
    }

    /**
     * Initialize arguments passed in the [Builder].
     */
    private fun initBuilderArguments() {
        arguments?.let { bundle ->
            action = bundle.getString(ARG_ACTION)
            backStackName = bundle.getString(ARG_BACK_STACK_NAME)
            containerId = bundle.getInt(ARG_CONTAINER)
            elevation = bundle.getFloat(ARG_ELEVATION)
            title = bundle.getString(ARG_TITLE)
            subtitle = bundle.getString(ARG_SUBTITLE)
            hideActivityBar = bundle.getBoolean(ARG_HIDE_ACTIVITY_BAR)
        }
    }

    /**
     * Initialize the toolbar title and action.
     */
    private fun initToolbar(view: View) {
        toolbar = view.findViewById(R.id.full_screen_dialog_fragment_toolbar)
        toolbar.elevation = elevation
        toolbar.title = title
        toolbar.subtitle = subtitle
        toolbar.setNavigationIcon(
            DrawableUtils.tintDrawableWithAttribute(view.context, R.drawable.ic_cross_24dp, R.attr.toolbarIconColor)
        )
        toolbar.setNavigationContentDescription(R.string.description_close)
        toolbar.setNavigationOnClickListener { onDismissClicked() }

        val actionText = action
        if (!actionText.isNullOrEmpty()) {
            val menu = toolbar.menu
            val actionItem = menu.add(0, ID_ACTION, 0, actionText)
            actionItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            actionItem.setOnMenuItemClickListener { item ->
                if (item.itemId == ID_ACTION) {
                    onConfirmClicked()
                    true
                } else {
                    false
                }
            }
        }
    }

    fun onBackPressed() {
        if (isAdded) {
            onDismissClicked()
        }
    }

    protected fun onConfirmClicked() {
        val isConsumed = (fragment as FullScreenDialogContent).onConfirmClicked(controller)

        if (!isConsumed) {
            controller.confirm(null)
        }
    }

    protected fun onDismissClicked() {
        val isConsumed = (fragment as FullScreenDialogContent).onDismissClicked(controller)

        if (!isConsumed) {
            controller.dismiss()
        }
    }

    /**
     * Set the [Fragment] as dialog content.
     */
    private fun setContent(fragment: Fragment) {
        this.fragment = fragment
    }

    /**
     * Set the flag to hide the activity bar when showing the fullscreen dialog.
     */
    fun setHideActivityBar(hide: Boolean) {
        hideActivityBar = hide
    }

    /**
     * Set the callback to call when the dialog is closed due to a confirm click.
     */
    fun setOnConfirmListener(listener: OnConfirmListener?) {
        confirmListener = listener
    }

    /**
     * Set the callback to call when the dialog is closed due to a dismiss click.
     */
    fun setOnDismissListener(listener: OnDismissListener?) {
        dismissListener = listener
    }

    /**
     * Set the subtitle text.
     */
    fun setSubtitle(text: String) {
        subtitle = text
        toolbar.subtitle = subtitle
    }

    /**
     * Set the subtitle text resource.
     */
    fun setSubtitle(@StringRes textId: Int) {
        subtitle = requireContext().getString(textId)
        toolbar.subtitle = subtitle
    }

    /**
     * Set the theme background for the dialog view.
     */
    private fun setThemeBackground(view: View) {
        val value = TypedValue()
        requireActivity().theme.resolveAttribute(android.R.attr.windowBackground, value, true)

        if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            view.setBackgroundColor(value.data)
        } else {
            try {
                view.setBackground(
                    ResourcesCompat.getDrawable(requireActivity().resources, value.resourceId, requireActivity().theme)
                )
            } catch (ignore: Resources.NotFoundException) {
            }
        }
    }

    /**
     * Show the [AppCompatActivity] bar when hiding the fullscreen dialog.
     */
    fun showActivityBar() {
        val currentActivity = activity

        if (currentActivity is AppCompatActivity) {
            val actionBar = currentActivity.supportActionBar

            if (actionBar != null && !actionBar.isShowing) {
                actionBar.show()
            }
        }
    }

    class Builder(internal val context: Context) {
        internal var arguments: Bundle? = null
        internal lateinit var contentClass: Class<out Fragment>
        internal var onConfirmListener: OnConfirmListener? = null
        internal var onDismissListener: OnDismissListener? = null
        internal var action: String = ""
        internal var subtitle: String = ""
        internal var title: String = ""
        internal var hideActivityBar: Boolean = false
        internal var elevation: Float = context.resources.getDimension(R.dimen.elevation_toolbar)
        @IdRes internal var containerId: Int = 0

        /**
         * Creates the [FullScreenDialogFragment] with the provided parameters.
         */
        fun build(): FullScreenDialogFragment = newInstance(this)

        /**
         * Set the action text.
         */
        fun setAction(text: String): Builder {
            action = text
            return this
        }

        /**
         * Set the action text resource.
         */
        fun setAction(@StringRes textId: Int): Builder = setAction(context.getString(textId))

        /**
         * Set the [Fragment] to be added as dialog content, which must implement [FullScreenDialogContent].
         *
         * @throws IllegalArgumentException if the content class does not implement [FullScreenDialogContent].
         */
        fun setContent(contentClass: Class<out Fragment>, contentArguments: Bundle?): Builder {
            if (!FullScreenDialogContent::class.java.isAssignableFrom(contentClass)) {
                throw IllegalArgumentException("The fragment class must implement FullScreenDialogContent interface")
            }

            this.contentClass = contentClass
            arguments = contentArguments
            return this
        }

        /**
         * Set the flag to hide the activity bar when showing the fullscreen dialog.
         */
        fun setHideActivityBar(hide: Boolean): Builder {
            hideActivityBar = hide
            return this
        }

        /**
         * Set the subtitle text.
         */
        fun setSubtitle(text: String): Builder {
            subtitle = text
            return this
        }

        /**
         * Set the subtitle text resource.
         */
        fun setSubtitle(@StringRes textId: Int): Builder {
            subtitle = context.getString(textId)
            return this
        }

        /**
         * Set the title text.
         */
        fun setTitle(text: String): Builder {
            title = text
            return this
        }

        /**
         * Set the title text resource.
         */
        fun setTitle(@StringRes textId: Int): Builder {
            title = context.getString(textId)
            return this
        }

        /**
         * Set the toolbar elevation.
         */
        fun setToolbarElevation(elevation: Float): Builder {
            this.elevation = elevation
            return this
        }

        /**
         * Set the toolbar elevation dimension resource.
         */
        fun setToolbarElevation(@DimenRes dimension: Int): Builder {
            if (dimension == 0) {
                return setToolbarElevation(dimension.toFloat())
            }
            elevation = context.resources.getDimension(dimension)
            return this
        }

        /**
         * Set the callback to call when the dialog is closed due to a confirm click.
         */
        fun setOnConfirmListener(listener: OnConfirmListener?): Builder {
            onConfirmListener = listener
            return this
        }

        /**
         * Set the callback to call when the dialog is closed due to a dismiss click.
         */
        fun setOnDismissListener(listener: OnDismissListener?): Builder {
            onDismissListener = listener
            return this
        }

        /**
         * Set the container view for the full-screen dialog.
         */
        fun setViewContainer(@IdRes container: Int): Builder {
            containerId = container
            return this
        }
    }

    companion object {
        @JvmField
        val TAG: String = FullScreenDialogFragment::class.java.simpleName

        private const val ARG_ACTION = "ARG_ACTION"
        private const val ARG_BACK_STACK_NAME = "ARG_BACK_STACK_NAME"
        private const val ARG_CONTAINER = "ARG_CONTAINER"
        private const val ARG_ELEVATION = "ARG_ELEVATION"
        private const val ARG_HIDE_ACTIVITY_BAR = "ARG_HIDE_ACTIVITY_BAR"
        private const val ARG_SUBTITLE = "ARG_SUBTITLE"
        private const val ARG_TITLE = "ARG_TITLE"
        private const val ID_ACTION = 1

        internal fun newInstance(builder: Builder): FullScreenDialogFragment {
            val dialog = FullScreenDialogFragment()
            dialog.setArguments(setArguments(builder))
            val contentFragment = FragmentFactory().instantiate(builder.context.classLoader, builder.contentClass.name)
            builder.arguments?.let { args ->
                args.setClassLoader(contentFragment.javaClass.classLoader)
                contentFragment.arguments = args
            }
            dialog.setContent(contentFragment)
            dialog.setOnConfirmListener(builder.onConfirmListener)
            dialog.setOnDismissListener(builder.onDismissListener)
            dialog.setHideActivityBar(builder.hideActivityBar)
            return dialog
        }

        private fun setArguments(builder: Builder): Bundle {
            return Bundle().apply {
                putString(ARG_ACTION, builder.action)
                // Unique per dialog, so dismiss() pops only this entry. A back stack id would not work: FragmentManager
                // gives the entry a new id when a cancelled predictive back gesture commits it again.
                putString(ARG_BACK_STACK_NAME, UUID.randomUUID().toString())
                putInt(ARG_CONTAINER, builder.containerId)
                putFloat(ARG_ELEVATION, builder.elevation)
                putString(ARG_TITLE, builder.title)
                putString(ARG_SUBTITLE, builder.subtitle)
                putBoolean(ARG_HIDE_ACTIVITY_BAR, builder.hideActivityBar)
            }
        }
    }
}
