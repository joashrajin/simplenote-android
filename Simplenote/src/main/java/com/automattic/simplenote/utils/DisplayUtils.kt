package com.automattic.simplenote.utils

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Point
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.RelativeLayout
import com.automattic.simplenote.R
import org.wordpress.passcodelock.AppLockManager

object DisplayUtils {
    @JvmStatic
    fun isLandscape(context: Context?): Boolean {
        return context != null && context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    @JvmStatic
    fun getDisplayPixelSize(context: Context): Point {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val size = Point()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout()
            )
            size.set(
                bounds.width() - insets.left - insets.right,
                bounds.height() - insets.top - insets.bottom
            )
        } else {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getSize(size)
        }
        return size
    }

    @JvmStatic
    fun getDisplaySizeAndOrientation(context: Context): String {
        val isLarge = isLarge(context) || isXLarge(context)
        val isLandscape = isLandscape(context)

        return if (isLarge && isLandscape) {
            "Large, landscape"
        } else if (isLarge && !isLandscape) {
            "Large, portrait"
        } else if (!isLarge && isLandscape) {
            "Small, landscape"
        } else if (!isLarge && !isLandscape) {
            "Small, portrait"
        } else {
            "Unknown"
        }
    }

    @JvmStatic
    fun dpToPx(context: Context, dp: Int): Int {
        val px = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            context.resources.displayMetrics
        )
        return px.toInt()
    }

    @JvmStatic
    fun isLarge(context: Context): Boolean {
        return (context.resources.configuration.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK) ==
            Configuration.SCREENLAYOUT_SIZE_LARGE
    }

    @JvmStatic
    fun isXLarge(context: Context): Boolean {
        return (context.resources.configuration.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK) ==
            Configuration.SCREENLAYOUT_SIZE_XLARGE
    }

    @JvmStatic
    fun isLargeScreen(context: Context): Boolean {
        return isLarge(context) || isXLarge(context)
    }

    @JvmStatic
    fun isLargeScreenLandscape(context: Context): Boolean {
        return isLargeScreen(context) && isLandscape(context)
    }

    /**
     * returns the height of the ActionBar if one is enabled - supports both the native ActionBar
     * and ActionBarSherlock - http://stackoverflow.com/a/15476793/1673548
     */
    @JvmStatic
    fun getActionBarHeight(context: Context?): Int {
        if (context == null) {
            return 0
        }
        val tv = TypedValue()
        if (context.theme != null &&
            context.theme.resolveAttribute(android.R.attr.actionBarSize, tv, true)
        ) {
            return TypedValue.complexToDimensionPixelSize(tv.data, context.resources.displayMetrics)
        }

        // if we get this far, it's because the device doesn't support an ActionBar,
        // so return the standard ActionBar height (48dp)
        return dpToPx(context, 48)
    }

    /**
     * Get the size of the checkbox drawable.
     *
     * @param context   {@link Context} from which to determine size of font plus checkbox extra.
     * @param isList    {@link Boolean} if checkbox is in list to determine size.
     *
     * @return          {@link Integer} value of checkbox in pixels.
     */
    @JvmStatic
    fun getChecklistIconSize(context: Context, isList: Boolean): Int {
        val extra = context.resources.getInteger(R.integer.default_font_size_checkbox_extra)
        val size = PrefUtils.getFontSize(context)
        return dpToPx(context, if (isList) size else size + extra)
    }

    // Disable screenshots if app PIN lock is on
    @JvmStatic
    fun disableScreenshotsIfLocked(activity: Activity) {
        if (AppLockManager.getInstance().getAppLock()!!.isPasswordLocked()) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /**
     * Hides the keyboard for the given {@link View}.  Since no {@link InputMethodManager} flag is
     * used, the keyboard is forcibly hidden regardless of the circumstances.
     */
    @JvmStatic
    fun hideKeyboard(view: View?) {
        if (view == null) {
            return
        }

        val inputMethodManager = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

        inputMethodManager?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    /**
     * Shows the keyboard for the given {@link View}.  Since a {@link InputMethodManager} flag is
     * used, the keyboard is implicitly shown regardless of the user request.
     */
    @JvmStatic
    fun showKeyboard(view: View?) {
        if (view == null) {
            return
        }

        val inputMethodManager = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

        inputMethodManager?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    /**
     * Apply window insets for a {@link FloatingActionButton} in a {@link RelativeLayout} to the given {@link View}.
     *
     * @param insets     {@link WindowInsets} to apply to {@link View}.
     * @param resources  {@link Resources} to get dimension value from.
     * @param view       {@link View} to apply {@link WindowInsets} to.
     *
     * @return           {@link WindowInsets} supplied from a listener.
     */
    @JvmStatic
    fun applyWindowInsetsForFloatingActionButton(
        insets: WindowInsets,
        resources: Resources,
        view: View
    ): WindowInsets {
        val bottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.systemBars()).bottom
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsetBottom
        }

        val button = resources.getDimension(R.dimen.button_floating).toInt()
        val margin = resources.getDimension(R.dimen.margin_default).toInt()

        val buttonLayoutParams = RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.WRAP_CONTENT,
            RelativeLayout.LayoutParams.WRAP_CONTENT
        )
        buttonLayoutParams.setMargins(margin, 0, margin, bottom + margin)
        buttonLayoutParams.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        buttonLayoutParams.addRule(RelativeLayout.ALIGN_PARENT_END)
        buttonLayoutParams.height = button
        buttonLayoutParams.width = button
        view.layoutParams = buttonLayoutParams

        return insets
    }
}
