package com.automattic.simplenote

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.utils.AuthUtils
import com.simperium.android.WebSocketManager
import com.simperium.client.Bucket
import com.simperium.client.BucketObjectMissingException
import com.simperium.client.ChannelProvider
import com.simperium.client.Syncable
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Logs out as the app does, over the Simperium client the app builds, with its own pool and database. Robolectric's
 * Bouncy Castle refuses version 1 BKS key stores unless told otherwise, and the client loads one when the application
 * starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogoutWithWaitingSavesTest {
    @Test
    fun notesStillBeingStoredDoNotComeBackAfterTheLogout() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        val notes = application.mBuckets.notes
        val text = "x".repeat(20_000)
        repeat(NOTE_COUNT) { number ->
            notes.newObject("old$number").apply {
                content = text
                tags = listOf("secret")
                save()
            }
        }

        val storedCount = notes.count()
        val logoutDone = CountDownLatch(1)
        AuthUtils.logOut(application) { logoutDone.countDown() }
        val deadline = System.currentTimeMillis() + 30_000
        while (logoutDone.count > 0 && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for logout", logoutDone.await(1, TimeUnit.SECONDS))
        assertTrue("every save was stored before the logout", storedCount < NOTE_COUNT)

        // The pool takes writes in order, so this one is stored after the old ones have run.
        notes.newObject(NEW_KEY).apply { content = "new" }.save()
        waitUntilStored(notes)

        assertEquals(listOf(NEW_KEY), keys(notes))
        assertEquals(emptyList<String>(), keys(application.mBuckets.tags))
    }

    @Test
    fun theAppsSocketsTellWhichLoginTheirMessagesBelongTo() {
        val application = ApplicationProvider.getApplicationContext<Simplenote>()
        val guardedChannels = ReflectionHelpers.getField<ChannelProvider>(application.mSimperium, "mChannelProvider")
        val sockets = ReflectionHelpers.getField<WebSocketManager>(guardedChannels, "\$\$delegate_0")
        val provider = ReflectionHelpers.getField<Any>(sockets, "mConnectionProvider")

        assertTrue(provider.javaClass.name, provider.javaClass.name.startsWith(BackgroundWrites::class.java.name))
        val queue = ReflectionHelpers.getField<Any>(sockets, "mSerializer")
        assertTrue(queue.javaClass.name, queue.javaClass.name.startsWith(BackgroundWrites::class.java.name))
    }

    private fun waitUntilStored(notes: Bucket<Note>) {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            try {
                notes.get(NEW_KEY)
                // The pool's other threads can still be busy with the last of the old ones, and BackgroundWrites' timer
                // could store one again 200 ms later.
                RobolectricTestSync.awaitQuiet(Duration.ofMillis(500), runMainLooper = false)
                return
            } catch (_: BucketObjectMissingException) {
                Thread.sleep(20)
            }
        }
        throw AssertionError("Timed out waiting for the new note")
    }

    private fun keys(bucket: Bucket<out Syncable>): List<String> =
        bucket.allObjects().use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.simperiumKey) }
        }

    companion object {
        private const val BKS_V1_PROPERTY = "org.bouncycastle.bks.enable_v1"
        private const val NOTE_COUNT = 300
        private const val NEW_KEY = "new"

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
