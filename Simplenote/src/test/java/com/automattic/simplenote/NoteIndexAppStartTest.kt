package com.automattic.simplenote

import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import org.junit.AfterClass
import org.junit.Assert.assertFalse
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Simperium re-indexes every stored note at each launch, so the app must not save notes again itself to fill new
 * columns: a save from a query's copy can overwrite a newer edit. The production application runs here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoteIndexAppStartTest {
    @Test
    fun startingTheAppStartsNoReindexOfItsOwn() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(ApplicationProvider.getApplicationContext())
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline && !preferences.contains(BACKFILL_MARKER)) Thread.sleep(50)

        assertFalse(preferences.contains(BACKFILL_MARKER))
    }

    companion object {
        private const val BACKFILL_MARKER = "pref_key_note_index_version"
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"

        @JvmStatic
        @BeforeClass
        fun allowSimperiumTrustStore() {
            System.setProperty(BKS_V1_PROPERTY, "true")
        }

        @JvmStatic
        @AfterClass
        fun restoreTrustStoreDefault() {
            System.clearProperty(BKS_V1_PROPERTY)
        }
    }
}
