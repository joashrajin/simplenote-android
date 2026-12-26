package com.automattic.simplenote

import android.os.Looper
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StopSimperiumThreadsBetweenTestsTest {
    @Test
    fun noThreadOfSimperiumIsLeft() {
        val before = simperiumThreads()
        val app = SyncedEditor()
        app.open("text")
        app.type(" and more")
        app.settle()
        val started = simperiumThreads() - before
        assertEquals(setOf("pool", "Timer", "simperium.processor"), started.map(::kind).toSet())
        app.destroy()
        shadowOf(Looper.getMainLooper()).idle()
        app.server.stop()

        StopSimperiumThreadsBetweenTests().onSetupApplicationState()

        // A cancelled timer's thread ends on its own, a moment later.
        started.forEach { it.join(5_000) }
        assertEquals(emptyList<String>(), (simperiumThreads() - before).map { it.name })
    }

    private fun simperiumThreads(): Set<Thread> =
        Thread.getAllStackTraces().keys.filter { it.isAlive && NAMES.matches(it.name) }.toSet()

    private fun kind(thread: Thread) = NAMES.matchEntire(thread.name)!!.groupValues[1]

    private companion object {
        val NAMES = Regex("""(pool|Timer|simperium\.processor)([-.].*)""")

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
