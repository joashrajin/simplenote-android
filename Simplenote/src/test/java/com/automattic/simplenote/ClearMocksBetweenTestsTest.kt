package com.automattic.simplenote

import android.app.Application
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ClearMocksBetweenTestsTest {
    @Test
    fun step1_undestroyedActivityRegistersDelegate() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
        activity.delegate
        assertFalse(activeDelegates().isEmpty())
    }

    @Test
    fun step2_staleDelegateIsClearedBeforeNextTest() {
        assertTrue(activeDelegates().isEmpty())
    }

    private fun activeDelegates(): Collection<*> {
        val field = AppCompatDelegate::class.java.getDeclaredField("sActivityDelegates").apply {
            isAccessible = true
        }
        return field.get(null) as Collection<*>
    }
}
