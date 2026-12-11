package com.automattic.simplenote

import android.app.Application
import android.view.View
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.drawerlayout.widget.DrawerLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DrawerToggleContentDescriptionTest {

    private lateinit var activity: AppCompatActivity
    private lateinit var toolbar: Toolbar

    private fun buildToggle(): ActionBarDrawerToggle {
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        toolbar = Toolbar(activity)
        val drawerLayout = DrawerLayout(activity)
        return ActionBarDrawerToggle(
            activity,
            drawerLayout,
            toolbar,
            R.string.open_drawer,
            R.string.menu_close_drawer,
        )
    }

    @Test
    fun openDrawerAnnouncesCloseDrawerAction() {
        val toggle = buildToggle()
        toggle.onDrawerOpened(View(activity))
        assertEquals("Close drawer", toolbar.navigationContentDescription?.toString())
    }

    @Test
    fun closedDrawerAnnouncesOpenDrawerAction() {
        val toggle = buildToggle()
        toggle.onDrawerClosed(View(activity))
        assertEquals("Open drawer", toolbar.navigationContentDescription?.toString())
    }
}