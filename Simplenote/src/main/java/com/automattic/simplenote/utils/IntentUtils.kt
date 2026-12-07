package com.automattic.simplenote.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.automattic.simplenote.NotesActivity

object IntentUtils {
    @JvmStatic
    fun getMainActivityClassName(context: Context): String {
        val packageName = context.packageName
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
        val componentName = launchIntent?.component
        if (componentName != null) {
            return componentName.className
        }
        return NotesActivity::class.java.name
    }

    @JvmStatic
    fun maybeAliasedIntent(context: Context): Intent {
        val packageName = context.packageName
        val intent = Intent()
        intent.component = ComponentName(packageName, getMainActivityClassName(context))
        return intent
    }
}
